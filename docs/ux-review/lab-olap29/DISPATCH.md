# OfflineDispatcher verification for 9.4

Doris passed the scoped worker cases below. StarRocks stayed blocked at cluster identity verification. A zero exit from this harness means the recorded behavior was reproduced, including the StarRocks rejection. **9.4 remains open.**

The in-process dispatcher used `build_registry`, the real `SqlExecutor` and its isolated `python -I` child. The protected `BDP_OFFLINE_SOURCES_FILE` had mode 0600. Normal requests referenced environment 29, datasource 1, database `olap29` and the actual engine-prefixed FE cluster ID. Only the database-scoped test account appeared in the mapping. The fresh bootstrap account handled provisioning and teardown. The lab used Java 17, Python 3.12, PyMySQL 1.1.1 and sqlparse 0.5.5.

## R32 independent replay

The R32 replay ran on 2026-12-30 from 04:58:27 to 05:00:42 UTC. Each engine had a fresh FE, BE, CA, worker store and synthetic database. The five worker file hashes below matched before and after the run. The two deployments ran sequentially. Both used verified TLS 1.3 with `TLS_AES_256_GCM_SHA384`.

| R32 case | Observed result |
| --- | --- |
| StarRocks 4.1.2, cluster 1890097680 | Ordinary reader returned `[(1,12),(2,17)]` over TLS before and after the test. On a single reader connection, raw `SHOW FRONTENDS` returned 5203 and `verify_connection` raised `CLUSTER_IDENTITY_UNAVAILABLE`. |
| StarRocks dispatcher | Probe raised `CLUSTER_IDENTITY_UNAVAILABLE` with in-process status 403. Submission and fresh-ID retry each returned `FAILED`, zero affected rows and just that one error code in the log. The same failure and log survived dispatcher reopen and replay. No task statement ran. |
| Doris 4.2.0, cluster 951757853 | Probe and scoped INSERT + SELECT succeeded. A separate TLS connection read `[(1,12),(2,17)]`. |
| Doris stale cluster ID | Probe returned `CLUSTER_MISMATCH` (403). The attempted synthetic insert failed with only `CLUSTER_MISMATCH` and zero affected rows. The marker `(32,32)` was absent from readback. |
| Doris missing synthetic table | A SELECT on `absent32` with the correct cluster mapping failed with only `SQL_EXECUTION_FAILED` and zero affected rows. Both negative cases retained their respective codes on replay after reopening the dispatcher. |

For the stale-ID case, the private mapping added datasource 2 with the same endpoint, account, database and CA as datasource 1. Its expected ID was `doris-cluster-1`. The submitted reference matched the trusted record, so rejection came from the live FE check. Neither Doris failure was classified as `CLUSTER_IDENTITY_UNAVAILABLE`.

The FE audit confirmed both successful `KILL QUERY` commands and target cancellations (1105). Both interrupted scripts left the original two rows intact.

| Dispatcher status | FE session | Target query ID | FE audit elapsed |
| --- | --- | --- | --- |
| `CANCEL_REQUESTED` → `KILLED` | 10 | `40f8e971d72e4b1d-89ff39fc73e043e4` | 372 ms |
| `TIMEOUT` | 14 | `b7aecb6777644880-b793b651506f5ec1` | 2,623 ms |

The timed-out script succeeded on explicit retry under a fresh ID and a longer deadline. The write and retry IDs were replayed after reopening the dispatcher. Final readback was exactly `[(1,12),(2,17),(3,13)]`.

Peak sampled RSS was 696,288 KiB for StarRocks and 1,997,540 KiB for Doris. Both runs checked that no attempt directory, SQL child or task session remained. Both removed their source file, user, database and private service directories. The harness exited 0. The expected StarRocks rejection still blocks normal task execution and server cancellation with this principal.

```text
0ab918764f74dfee6933058de25418e9fe2957778cec0ae2e0c8ce7caba446ec  dispatch_check.py
45bfd89f2cec77f66c64df8ebd6e389d144dc44f2b30036109b65ce4857172a9  check.py
ea92560be73b79bb46bc85f26397cdcc79ef54a665fe79221cf9d29e33abe682  run.sh
```

## Previous dispatcher run

| Previous run | Doris | StarRocks |
| --- | --- | --- |
| FE and BE | `doris-4.2.0-rc06-2eed2654dac` | `4.1.2-9e25dfb` |
| FE cluster ID | 1890617650 | 1345372494 |
| SQL / BE heartbeat | 32900 / 32911 | 33900 / 33911 |
| Task grant | `SELECT_PRIV, LOAD_PRIV ON olap29.*` | `SELECT ON ALL TABLES IN DATABASE olap29` |
| Probe | `SUCCESS` | `CLUSTER_IDENTITY_UNAVAILABLE` (403) |
| Submit | `SUCCESS`, two affected rows | `FAILED`, zero statement logs |
| Manual cancellation | `CANCEL_REQUESTED` → `KILLED` | Blocked before task SQL |
| Three-second deadline | `TIMEOUT` | Blocked before task SQL |
| New dispatch ID | Retry succeeded, one affected row | Same classified failure |
| Peak sampled RSS | 1,974,020 KiB | 700,656 KiB |

## Doris evidence

The two-statement write and read completed as `task29`. The original ID replayed successfully. An independent TLS session read exactly `[(1, 12), (2, 17)]`. Each interrupted script began with a bounded sleep query and ended with an insert. The harness first observed the active query using the same account's `SHOW PROCESSLIST`.

| Case | FE session | Target query ID | FE audit elapsed | Connection gone after observation |
| --- | --- | --- | --- | --- |
| Cancel | 6 | `4d06f0f595c54ff2-a838b9be2613a7ed` | 253 ms | 0.41 s |
| Timeout | 10 | `f148bb2fdf764764-b3811b382e34bfad` | 2,871 ms | 3.07 s |

The FE recorded both `KILL QUERY` commands as successful and each target as cancelled by the user (1105). The dispatcher supplied the cancellation and deadline statuses. Each child logged the generic `SQL_EXECUTION_FAILED`, so that log alone cannot establish cancellation. Neither trailing insert ran. An intermediate replay could not confirm the deadline audit entry within six seconds. The final harness waits up to 12.5 seconds and compares the hexadecimal query ID components ignoring leading zeroes. Only audit matching uses that normalization.

The harness resubmitted the timed-out script under a new ID with a 30-second timeout. It then closed and reopened the dispatcher on the same private SQLite directory and replayed the original write and retry IDs. Fresh readback was exactly `[(1, 12), (2, 17), (3, 13)]`. This tests an explicit worker retry and persisted deduplication. Scheduler backoff and automatic retry remain untested.

## StarRocks evidence

The fixture reader returned the original two rows directly over verified TLS before and after testing. Its real dispatcher probe raised `TaskExecutionException` with status 403. The submission and a new-ID retry both failed with only `CLUSTER_IDENTITY_UNAVAILABLE` in the log. Reopening the dispatcher and replaying the original ID retained the failure. A separate diagnostic using the same reader confirmed that `SHOW FRONTENDS` returned 5203. No task query reached execution, so no StarRocks cancellation or timeout is claimed. The 403 is an in-process exception status. No HTTP request occurred.

### StarRocks 4.1.2 identity review

I found no documented way for a database-only reader to obtain the physical FE cluster ID on the task's own SQL connection. This conclusion is limited to the official 4.1.2 references reviewed.

- [SHOW FRONTENDS](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/sql-reference/sql-statements/cluster-management/nodes_processes/SHOW_FRONTENDS.md) distinguishes the FE node ID from the cluster-wide `ClusterId`. Its stated prerequisites are system `OPERATE` or `cluster_admin`. The [role definition](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/_assets/commonMarkdown/role_cluster_admin.mdx) associates that role with `NODE`, consistent with the observed 5203. Both have broader administrative scope than reading metadata. See [system privileges](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/_assets/commonMarkdown/priv_create_warehouse.mdx).
- [SHOW PROC](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/sql-reference/sql-statements/cluster-management/nodes_processes/SHOW_PROC.md) shows `ClusterId` in its `/frontends` example and requires system `OPERATE`.
- The [system variable reference](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/sql-reference/System_variable.md), [utility functions](https://github.com/StarRocks/starrocks/tree/4.1.2/docs/en/sql-reference/sql-functions/utility-functions) and [information schema](https://github.com/StarRocks/starrocks/tree/4.1.2/docs/en/sql-reference/information_schema) reviewed did not establish a supported equivalent. For example, [fe_metrics](https://github.com/StarRocks/starrocks/blob/4.1.2/docs/en/sql-reference/information_schema/fe_metrics.md) documents an FE node identifier. The lab used only the runner's existing identity check. No privilege escalation, alternate identity source or fallback was attempted.

## Cleanup and limits

The harness checked for leftover attempt directories, Python child processes in its own PID namespace and FE connections for `task29`. It removed the mapping, dropped the synthetic user and database and confirmed the database was absent on both engines. Both per-run directories and the lab environment were removed. The original [resource limits and Doris launcher exception](README.md) still apply.

Coverage ends at the in-process worker and the real SQL services. HTTP transport, mTLS authentication to the worker, the scheduler, the control plane and distributed failover are outside this run. No StarRocks task SQL, timeout or server cancellation was possible under the required grants.

The parallel iteration changed StarRocks classification from `SQL_EXECUTION_FAILED` during the first run to `CLUSTER_IDENTITY_UNAVAILABLE` in the final run. The underlying restriction persisted. SHA-256 values for the final replay follow.

```text
f2eb7e69f614af44f1e7d2383f9f0999947222d3d75f7ba0a565fa2a02c9a83f  offline_sql.py
cb81543784c4ad2854bc327af14a1b59bf4c44dec7fdc9abd7da23ae94a5dc43  offline_dispatch.py
428a4ac3f092dd9d2c99fe4bb272dee89e21ee504ccbf5421efa1c4394f0553c  offline_process.py
63007bd50e7c9e0244e9f8d6189a4424b576b11172646507de1d710a3eca9772  offline_executor.py
dbd742f16805d41a52ce9bee7ddd675c76ad2751f26d1a9ff6657a8ec8b3eb31  worker_server.py
```

## Reproduce

Use Ubuntu 24.04 as `qilin` in this directory with CPUs 2 and 3 available, the installed distributions at the paths in `run.sh`, Java 17, OpenSSL, Python 3.12, pip and unprivileged namespaces. The isolated child uses Python `-I`, so install the pinned SQL dependencies in a fresh virtual environment. Only these wheels come from [PyPI](https://pypi.org/).

```bash
set -eu
umask 077
lab="$HOME/bdp-lab-olap29"
mkdir "$lab"
mkdir "$lab/tmp"
python3 -m venv --without-pip "$lab/venv"
HOME="$lab" TMPDIR="$lab/tmp" PIP_CONFIG_FILE=/dev/null python3 -m pip \
  --python "$lab/venv/bin/python" --disable-pip-version-check install \
  --index-url https://pypi.org/simple --only-binary=:all: --no-cache-dir --no-deps \
  PyMySQL==1.1.1 sqlparse==0.5.5
bash run.sh starrocks dispatch
bash run.sh doris dispatch
```

The script uses a private network namespace with loopback, a dummy interface and no default route. It mounts the distribution libraries read-only and drops capabilities before starting services. Each run has a 180-second timeout and a sampled RSS guard at 2,840,000 KiB. Exit tears down the PID namespace and removes the per-run directory. The outer lab directory contains the private Python environment until removed.

Remove the disposable Python environment after these runs.

```bash
test "$(realpath "$lab")" = /home/qilin/bdp-lab-olap29 &&
  rm -r --one-file-system -- /home/qilin/bdp-lab-olap29
```
