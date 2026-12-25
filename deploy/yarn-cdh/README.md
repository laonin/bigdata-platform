# BDP YARN / CDH / CDP Edge Node Deployment Guide

> **[Experimental Notice]** `YARN_APPLICATION` Flink job submission, Native `K8S_APPLICATION` submission, and external enterprise KDC / Kerberos / SASL live cluster integrations are marked **Experimental** until full target-cluster acceptance and the mandatory 4-way network isolation verification checklist below pass in the target environment. `SESSION_REST` submission against verified Flink 2.3.1 clusters is production-ready.

---

## 1. Edge Node Prerequisites & Directory Layout

Deploy the Linux distribution tarball (`bdp-platform-1.0.0-SNAPSHOT-linux.tar.gz` assembled via `deploy/linux/assembly.xml`) onto a dedicated Hadoop / YARN Edge Node (Gateway Node) with client configurations installed:

| Requirement | Recommended Path / Version | Notes |
| --- | --- | --- |
| JDK | OpenJDK / Temurin **17** (`JAVA_HOME`) | Required by Spring Boot 3.3 & Flink 2.3.1 |
| Python | Python **3.10+** + `pymysql==1.1.1` | Used exclusively by `bdp-backfill-worker.service` |
| Hadoop / YARN Client Config | `HADOOP_CONF_DIR=/etc/hadoop/conf`, `YARN_CONF_DIR=/etc/hadoop/conf` | Contains `core-site.xml`, `hdfs-site.xml`, `yarn-site.xml` |
| Flink Client Distribution | `FLINK_HOME=/opt/flink-2.3.1` | Must include `flink-connector-kafka-5.1.0-2.3.jar` in `$FLINK_HOME/lib/` |
| Kerberos Config | `/etc/krb5.conf` (`KRB5_CONFIG`) | Single realm configuration consistent across JVM |
| BDP Installation | `/opt/bdp/{bin,conf,lib,runner,systemd}` | Owned by `root:root`; `logs/work/run` owned by `bdp:bdp` |

Create two strictly separated unprivileged OS accounts on the Edge Node:

```sh
sudo groupadd --system bdp && sudo useradd --system --gid bdp --home-dir /opt/bdp --shell /usr/sbin/nologin bdp
sudo groupadd --system bdp-worker && sudo useradd --system --gid bdp-worker --home-dir /opt/bdp --shell /usr/sbin/nologin bdp-worker
```

---

## 2. Environment Separation (`bdp-platform.env` vs `bdp-worker.env`)

1. **Control-Plane Config (`/opt/bdp/conf/bdp-platform.env`, `0600`, `bdp:bdp`)**:
   - Configure `BDP_SECURITY_DEV_MODE=false`, `BDP_BACKFILL_MODE=ISOLATED_WORKER`, `BDP_MASTER_KEY`, `BDP_MYSQL_*`, `BDP_ADMIN_USERNAME`, `BDP_ADMIN_PASSWORD`, `BDP_PLATFORM_PUBLIC_URL` (must be HTTPS and routable from YARN NodeManagers!), `HADOOP_CONF_DIR`, `YARN_CONF_DIR`, and `FLINK_HOME`.
   - Configure mTLS client certificates (`BDP_WORKER_TLS_CA_CERT`, `BDP_WORKER_TLS_CLIENT_CERT`, `BDP_WORKER_TLS_CLIENT_KEY`) and `BDP_WORKER_SHARED_SECRET` to dispatch tasks to `https://127.0.0.1:8443`.
2. **Isolated Worker Config (`/opt/bdp/conf/bdp-worker.env`, `0600`, `bdp-worker:bdp-worker`)**:
   - Contains **ONLY** `BDP_WORKER_SHARED_SECRET`, `BDP_WORKER_TLS_CERT`, `BDP_WORKER_TLS_KEY`, `BDP_WORKER_TLS_CLIENT_CA`, and optional `BDP_DORIS_CA_CERT`.
   - **NEVER** grant `bdp-worker` read access to `bdp-platform.env`, Hadoop superuser keytabs, or `BDP_MASTER_KEY`.

---

## 3. Kerberos Keytab Lifecycle & Inline PEM / JAAS Security

### 3.1 HBase / HDFS Kerberos Isolation (`KeytabMaterializer` & Isolated UGI)
- Cluster keytabs uploaded via `/admin` are stored encrypted with AES-256-GCM (`v1:<base64>`) under `BDP_MASTER_KEY` in `bdp_cluster`.
- At runtime, `KeytabMaterializer` materializes keytabs into temporary files protected with `0600` POSIX permissions and reference-counted lifecycle management so in-flight requests and TGT renewals (`checkTGTAndReloginFromKeytab`) never hit deleted keytab files.
- `HBaseConfigurationFactory` authenticates via `UserGroupInformation.loginUserFromKeytabAndReturnUGI(principal, keytabPath)` + `ugi.doAs(...)` keyed by `(clusterCode, principal, configVersion)` with graceful drain on config updates—never mutating global static UGI state.
- **Single-JVM Realm Rule**: All Kerberized HBase/YARN clusters managed by a single `bdp-server` JVM must share a compatible `/etc/krb5.conf` and ZooKeeper SASL configuration; conflicting JVM-global `java.security.krb5.conf` overrides are rejected cleanly.

### 3.2 Kafka 3.8 Inline SASL JAAS & Inline PEM TLS (Zero NodeManager JKS Files)
- Do **not** distribute JKS truststore/keystore files across YARN NodeManagers.
- `KafkaClientPropertiesFactory` injects credentials directly into consumer properties using Kafka 3.8 inline PEM properties (`ssl.truststore.type=PEM`, `ssl.truststore.certificates`, `ssl.keystore.type=PEM`, `ssl.keystore.certificate.chain`, `ssl.keystore.key`) and inline `sasl.jaas.config`.
- Flink operators pull these runtime specifications dynamically over HTTPS during `open()` using a revocable per-attempt `attemptToken` (`BDP_ATTEMPT_TOKEN` / localized `--attempt-token-file`), keeping CLI arguments, Flink `BroadcastState`, and HDFS checkpoints/savepoints completely free of plaintext secrets.

---

## 4. Edge Node Host Firewall & Dual-Unit Isolation

Because `bdp-backfill-worker` executes Python backfill scripts on the Edge Node, you **must** enforce both cgroup IP filtering and per-UID `nftables` port filtering before starting services:

1. Edit `/opt/bdp/systemd/bdp-backfill-worker.service` (`IPAddressAllow=127.0.0.1/32` + your authorized Doris/HBase storage CIDRs) and `/opt/bdp/systemd/bdp-worker-egress.nft` (`@allowed_dns_v4` and `@allowed_offline_storage_v4`).
2. Apply the `nftables` policy and start both systemd units:
   ```sh
   sudo cp /opt/bdp/systemd/bdp-worker-egress.nft /etc/nftables.d/bdp-worker-egress.nft
   sudo nft -f /etc/nftables.d/bdp-worker-egress.nft
   sudo cp /opt/bdp/systemd/bdp-backfill-worker.service /etc/systemd/system/
   sudo cp /opt/bdp/systemd/bdp-platform.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemctl enable --now bdp-backfill-worker.service bdp-platform.service
   ```

### Mandatory 4-Way Network Acceptance Verification on the Edge Node
Run all 4 tests as part of production sign-off:
1. **Control-Plane Outbound & mTLS Dispatch (`bdp` user)**: Verify `bdp-server` connects to Kafka/YARN/HBase/Doris and dispatches HTTPS/mTLS requests to `https://127.0.0.1:8443/healthz`.
2. **Worker Authorized Storage (`bdp-worker` user)**: `sudo -u bdp-worker python3 -c "import socket; socket.create_connection(('<DORIS_FE_IP>', 9030), 3)"` **SUCCEEDS**.
3. **Worker External & IMDS Block (`bdp-worker` user)**: `sudo -u bdp-worker python3 -c "import socket; socket.create_connection(('169.254.169.254', 80), 2)"` **FAILS / DROPPED**.
4. **Worker Host-Local Port Block (`bdp-worker` user)**: `sudo -u bdp-worker python3 -c "import socket; socket.create_connection(('127.0.0.1', 3306), 2)"` and `('127.0.0.1', 8080)` **FAIL / DROPPED**.
