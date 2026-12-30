# Standalone Apache HiveServer2 4.2.1

**Result**  The platform's `HIVE_SQL` path created a database and table, inserted two records and ran an aggregate query over verified TLS. A fresh connection returned the exact rows and aggregate. This run used Apache's `org.apache.hive.service.server.HiveServer2`, an embedded Derby metastore and local Hadoop MapReduce. The [Spark Thrift Server run](README.md) is separate.

## Repeat the clean run

From the repository root in WSL Ubuntu-24.04 as `qilin`, run

```bash
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 taskset -c 12,13 nice -n 12 bash docs/ux-review/lab-hs29/standalone.sh
```

The script needs CPUs 12–13, unprivileged user, mount and network namespaces, OpenSSL, Python 3.12 with pip and development headers, a C++ compiler and current Ubuntu amd64 package metadata for OpenJDK 21. It refuses a pre-existing `/home/qilin/bdp-lab-hs29`. Keep the script's LF line endings.

- The [Apache binary archive](https://downloads.apache.org/hive/hive-4.2.1/apache-hive-4.2.1-bin.tar.gz) was 482,669,606 bytes. SHA-256 `525c2d8b8ba28b808df361a8277d2af655a257d063ea2c9799790009b843a245` matched the [Apache checksum](https://downloads.apache.org/hive/hive-4.2.1/apache-hive-4.2.1-bin.tar.gz.sha256) before extraction. No PGP verification was performed.
- The tested release uses Java class version 65. The final script extracts the Ubuntu OpenJDK 21.0.13.1 headless runtime after checking the SHA-256 from local APT metadata. Eclipse ECJ 3.40.0 from Maven Central compiles the lab's CUSTOM provider. The earlier exploratory run used the full Ubuntu JDK. The system Java 17 installation stayed unchanged.
- The script downloads six server dependency jars over HTTPS from Maven Central and checks pinned hashes. The Hadoop 3.4.1 HDFS jar supplies `SnapshotException`, required even on the local filesystem. No HDFS service runs. The lab venv uses the repository requirements from PyPI, including PyHive 0.7.0, thrift 0.22.0, thrift-sasl 0.4.3 and pure-sasl 0.6.2.
- Only loopback exists in the server namespace. The schema tool and server run sequentially as UID 1000 with zero effective capabilities. The lab uses private scratch space, a fresh Derby schema, generated credentials, a one-day CA, a DNS-only localhost server certificate and a CUSTOM SASL provider. The script stops its child JVM and removes the lab on exit.

## Evidence

`offline_sql.py` SHA-256 was `f2eb7e69f614af44f1e7d2383f9f0999947222d3d75f7ba0a565fa2a02c9a83f`. The child read its source via stdin and ran `CREATE DATABASE hs29_native` on the new default database. The in-process `OfflineDispatcher` then probed the new database and ran this script through the real SQL executor and child.

```sql
CREATE TABLE events (id INT, label STRING) STORED AS TEXTFILE;
INSERT INTO events VALUES (7, 'first;ok'), (11, 'second');
SELECT count(*), sum(id) FROM events;
```

The final clean run exited 0. OpenSSL verified the CA and `localhost` on port 19229 with TLS 1.3 and `TLS_AES_256_GCM_SHA384`. The server advertised TLS 1.3 and 1.2. The only listener shown by `ss -ltn` was loopback. Hive logged a completed local map task.

```text
dispatch SUCCESS 0
statement 1 affected 0
statement 2 affected 0
statement 3 affected 0
rejected probe 2 HS2_CONNECTION_FAILED 403
rejected probe 3 HS2_CONNECTION_FAILED 403
server 4.2.1 r0f4761a83b40a279560359fa611a65774e42324b hs29_native
fresh session [(7, 'first;ok'), (11, 'second')] [(2, 18)]
VmHWM: 720040 kB
Cpus_allowed_list: 12-13
```

The dispatcher returned success again for the same dispatch ID. A new verified session queried the server version, current database, filtered rows and aggregate. The stored count was two even though the runner's affected count was zero. The readback verifies persistence.

The server heap limit was 940 MiB. The final run downloaded 589,424,335 bytes of Hive, Ubuntu runtime and jar files, plus Python packages. Across all three standalone attempts the large files totaled about 1.93 GB before the small Python downloads. The final ECJ digest check was run separately against the downloaded jar and then added to the script. Cleanup checks found no lab JVM or lab directory.

The original exploratory run also loaded two synthetic CSV rows with `LOAD DATA LOCAL INPATH`, queried them through the child and confirmed both values in a fresh session. The clean reproduction script uses `INSERT VALUES` and needs no input file.

## TLS regression and boundaries

The two negative probes used an unrelated CA and an IP literal against the DNS-only certificate. Both failed closed. The direct child returned `HS2_CONNECTION_FAILED` and exit 1 for both. The dispatcher raised the same code with exception status 403. Each direct negative probe produced 51 bytes on stderr and no earlier null-handle traceback. A subsequent verified read succeeded.

An earlier exploratory run with `offline_sql.py` SHA-256 `f0dbb0209f320e67c4a8f0280e0fb65a4a87002569b08109889f28e7379db907` reproduced the Spark run's `PROCESS_FAILED` classification. The runner changed in the shared workspace during the next run. The old assertion stopped that run after successful SQL when the first negative probe returned the new code. The standalone test now asserts the new code on both negative probes. The original Spark evidence and its error-code assertion describe the earlier revision.

The tested path ends at the in-process dispatcher and SQL child. HTTP worker authentication, the scheduler and control plane, Kerberos, LDAP, remote metastore, distributed HDFS, YARN and Tez remain untested.
