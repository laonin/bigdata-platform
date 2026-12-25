# BDP Deployment Artifact & Runtime Dependency Matrix

This matrix defines artifact packaging boundaries, Flink 2.3.1 `provided` vs. shaded dependencies, filesystem plugins, checkpoint storage requirements, and container image separation across all supported deployment topologies.

---

## 1. Core Build Artifacts & Image Separation

| Artifact / Image | Source Module / Target | Bundled Contents | Mounted Secrets | Never Contains |
| --- | --- | --- | --- | --- |
| **Control-Plane JAR / Image** (`platform-server-*.jar` / `bdp-server:2.0.0`) | `platform-server` + compiled `platform-ui/dist` (`Dockerfile` target `bdp-server`) | Spring Boot 3.3.5 control plane, Flyway migrations (`V1`–`V3`), SPA static assets, `flink-dynamic-runtime.jar` (for `SESSION_REST` upload) | `BDP_MASTER_KEY`, `BDP_MYSQL_PASSWORD`, `BDP_ADMIN_PASSWORD`, `BDP_WORKER_SHARED_SECRET`, worker mTLS client cert | Python backfill execution inside control-plane JVM (`dev-mode=false`) |
| **Isolated Backfill Worker** (`worker_server.py` + `backfill_runner.py` / `bdp-backfill-worker:2.0.0`) | `offline-backfill-runner` (`Dockerfile` target `bdp-backfill-worker`) | Python 3.11 slim, `pymysql==1.1.1`, HTTPS/mTLS + HMAC worker server, AST validator | `BDP_WORKER_SHARED_SECRET`, worker mTLS server cert/key + client CA | `BDP_MASTER_KEY`, `BDP_MYSQL_PASSWORD`, `BDP_ADMIN_PASSWORD`, control-plane JARs, K8s SA token |
| **Flink Dynamic Job Runtime JAR / Image** (`flink-dynamic-runtime-*.jar` / `bdp-flink-job:2.3.1`) | `flink-dynamic-runtime` (`maven-shade-plugin` uber-JAR) | `com.bdp.flink.BdpDynamicFeatureJob`, `platform-common`, `hbase-shaded-client:2.6.2`, `groovy:4.0.23`, `caffeine:3.1.8`, `mysql-connector-j:8.4.0` | Per-attempt revocable `attemptToken` (`BDP_ATTEMPT_TOKEN` / `--attempt-token-file`) | `BDP_MASTER_KEY`, static cluster passwords in `job_config_json`, `BroadcastState`, or savepoints |

> **Strict Container Image Separation (Control-Plane vs. Flink Runtime)**:
> Never run `bdp-server` inside the Flink cluster image or embed Flink distribution binaries inside `bdp-backfill-worker`. For Native Kubernetes Application Mode (`K8S_APPLICATION`, **Experimental**), build a dedicated Flink job image (`FROM flink:2.3.1-java17`) placing `flink-connector-kafka-5.1.0-2.3.jar` in `/opt/flink/lib/` and `flink-dynamic-runtime.jar` in `/opt/flink/usrlib/flink-dynamic-runtime.jar` (referenced via `local:///opt/flink/usrlib/flink-dynamic-runtime.jar` and `-Dkubernetes.container.image.ref=...`).

---

## 2. Flink 2.3.1 Dependency Scope Matrix (`flink-dynamic-runtime`)

| Dependency | Version | Maven Scope in `flink-dynamic-runtime` | Where Provided at Runtime | Rationale |
| --- | --- | --- | --- | --- |
| `org.apache.flink:flink-streaming-java` | `2.3.1` | `provided` | Flink Cluster `$FLINK_HOME/lib/flink-dist-2.3.1.jar` | Must match cluster parent classloader |
| `org.apache.flink:flink-clients` | `2.3.1` | `provided` | Flink Cluster `$FLINK_HOME/lib/flink-dist-2.3.1.jar` | Must match cluster parent classloader |
| `org.apache.flink:flink-connector-kafka` (includes `kafka-clients:3.8.x`) | `5.1.0-2.3` | `provided` | Copy `flink-connector-kafka-5.1.0-2.3.jar` (and `kafka-clients-3.8.0.jar` if non-bundled) into `$FLINK_HOME/lib/` on all JobManager/TaskManager nodes or custom Flink image | Avoids duplicate Kafka consumer classloader leaks across dynamic job restarts; supports Kafka 3.8 inline PEM & JAAS |
| `org.apache.hbase:hbase-shaded-client` | `2.6.2` | `compile` (shaded into `flink-dynamic-runtime.jar`) | Bundled inside `flink-dynamic-runtime.jar` (with `slf4j-reload4j`/`reload4j` excluded) | Prevents Guava, Protobuf, and Netty version collisions with Flink 2.3.1 and Hadoop |
| `org.apache.groovy:groovy` | `4.0.23` | `compile` (shaded) | Bundled inside `flink-dynamic-runtime.jar` | Sandboxed dynamic feature expression evaluation |
| `com.github.ben-manes.caffeine:caffeine` | `3.1.8` | `compile` (shaded) | Bundled inside `flink-dynamic-runtime.jar` | Operator local dimension/FX LRU+TTL cache |
| `com.mysql:mysql-connector-j` | `8.4.0` | `compile` (shaded) | Bundled inside `flink-dynamic-runtime.jar` | Doris JDBC baseline queries |

---

## 3. Deployment Topology, Filesystem Plugins & Checkpoint Storage Matrix

| Topology | Maturity | Flink Submission Mode | Required Flink Filesystem Plugin (`$FLINK_HOME/plugins/<plugin>/`) | Cluster-Side Checkpoint & Savepoint URI (`bdp.flink.checkpoint-dir`) | Worker Egress Isolation Mechanism |
| --- | --- | --- | --- | --- | --- |
| **Local Developer Workstation** (`scripts/start_platform.ps1`) | GA (Dev only) | `SESSION_REST` | Local FS (built-in) | `file:///...` (single local machine only; configured in `.env`) | `dev-mode=true` (`LOCAL_DEV_SUBPROCESS` whitelisted env + timeout tree kill) |
| **Docker Compose** (`deploy/docker/`) | Phase A Static Verified<br>**Experimental** pending target DOCKER-USER and INPUT tests | `SESSION_REST` | `s3-fs-hadoop` / `oss-fs-hadoop` or shared NFS volume mounted on all Flink JM/TM containers | `s3://bucket/bdp-checkpoints` or shared `file:///mnt/flink-checkpoints` across JM/TMs | 3-network split + host `enforce-worker-egress.sh` on `DOCKER-USER` (`FORWARD`) & `INPUT` for `-s 172.28.240.10/32` |
| **Linux Tar.gz / systemd** (`deploy/linux/`) | Phase A Static Verified<br>**Experimental** pending target systemd and nftables tests | `SESSION_REST` | Plugin matching target Flink cluster (`HADOOP_CLASSPATH` for `hdfs://` or `s3-fs-hadoop`) | `hdfs:///bdp/flink-checkpoints` or `s3a://bucket/bdp-checkpoints` | `bdp-backfill-worker.service` (`User=bdp-worker`, `IPAddressDeny=any`) + `bdp-worker-egress.nft` (`meta skuid "bdp-worker"`) |
| **Kubernetes (Helm)** (`deploy/helm/bdp-platform/`) | Phase A Static Verified<br>**Experimental** pending target NetworkPolicy tests and `K8S_APPLICATION` submission | `SESSION_REST` / `K8S_APPLICATION` (**Experimental**) | `plugins/s3-fs-hadoop/` or `plugins/gs-fs-hadoop/` or `plugins/oss-fs-hadoop/` baked into Flink 2.3.1 image | `s3://...`, `gs://...`, or `oss://...` accessible by Flink JM/TM ServiceAccount (never pod-local `file://`) | `worker-networkpolicy.yaml` (`Ingress` server:8443 only; default-deny `Egress` whitelist) + `automountServiceAccountToken: false` |
| **YARN / CDH / CDP Edge Node** (`deploy/yarn-cdh/`) | **Experimental** pending target `YARN_APPLICATION` submission and external KDC validation | `SESSION_REST` / `YARN_APPLICATION` (**Experimental**) | `HADOOP_CLASSPATH` (`hadoop classpath`) exported on Edge Node & NodeManagers for `hdfs://` | `hdfs://nameservice1/user/bdp/flink-checkpoints` (Kerberos HDFS delegation tokens managed by YARN/Flink) | Edge Node `systemd` `IPAddressDeny=any` + `bdp-worker-egress.nft` (`meta skuid "bdp-worker"`) |

**Phase A Static Verified** covers local static and syntax checks only. Docker, Linux and Kubernetes remain **Experimental** until each target passes all four checks. Verify control-plane egress and worker access to approved storage, then verify that unauthorized external destinations and host-local ports are blocked. Live YARN and Kubernetes Application submissions and external KDC, Kerberos, SASL and SSL integration tests are target release gates wherever applicable.

## Protected Flink volume and restart procedure

1. Provision a persistent, encrypted, access-controlled shared filesystem supporting atomic rename, with a dedicated directory per trusted platform installation. Exclude it from ordinary backups. Use the same service UID on the server and the dedicated JM and TM nodes. Restrict directory and file access to that owner (0700 and 0600). Do not expose this mount to unrelated jobs, tenants or the backfill worker.
2. Mount it read-write for the server and read-only for every JM and TM, including replacement nodes. Set `BDP_FLINK_SHARED_DIR` to the server mount and `BDP_FLINK_RUNTIME_DIR` to the absolute runtime mount. They may differ. Set `flinkShare.existingClaim` and `flinkShare.runtimeDir` for Helm. For Linux, update the systemd `ReadWritePaths` entry if the mount changes. Keep PrivateTmp enabled. For GSSAPI in Application mode, provision the same mapping through both JM and TM pod templates or YARN node mounts.
3. Before commissioning, create an empty `.bdp-flink-share` on the mounted volume as the service UID. Verify it is visible from both JM and TM and cannot be changed there. Verify the server can atomically rename files on the volume. A missing marker rejects Session and GSSAPI launches. The marker alone cannot verify a remote mount.
4. Session REST passes only the runtime token filename. Kafka GSSAPI publishes a versioned keytab per attempt and supplies only the runtime keytab path in JAAS. The temporary control-plane lease closes after publication. The shared files survive JVM shutdown. On restart remount the original volume before starting the platform or Flink. Verify active jobs through status sync. After revocation the server removes files and retries cleanup every minute. A lost volume cannot be rebuilt from token hashes. Confirm remote termination and revoke the old attempt before relaunching.

## Native Kubernetes Application deployment (Experimental)

The server image contains `kubectl` and the Flink CLI under `/opt/flink`. Pin compatible `KUBECTL_IMAGE` and `FLINK_CLI_IMAGE` build arguments for the target cluster, including required plugins. Enable `flinkRbac.enabled` and set `flinkRbac.targetNamespace` to an existing, dedicated runtime namespace distinct from the platform namespace. Configure the cluster with this namespace, `flinkHome=/opt/flink`, the runtime image, and its own Flink service account with runtime pod and ConfigMap permissions. The submitter has only create and delete verbs for Secrets. It writes the manifest via stdin and stores only the namespace and correlation key for cleanup. Keep audit logging for Secret requests at metadata level. Validate the provided connectors before checking the confirmation field. Verify the REST Service is reachable at `<cluster-id>-rest.<namespace>.svc:8081` or configure the cluster REST proxy.

## Linux worker network settings

Edit `linux/conf/worker-egress.json` and run `python3 linux/bin/generate_worker_egress.py` from the deploy directory. Inspect both generated files and run the generator with `--check`. Install the systemd unit and nftables file together, reload systemd and nftables, then restart the worker. The listener needs loopback replies. DNS and offline storage use exact host addresses and nftables enforces each allowed port.
