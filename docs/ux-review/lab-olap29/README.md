# OLAP runner integration on WSL

See the [OfflineDispatcher report for 9.4](DISPATCH.md) for the current database-scoped tests, cancellation evidence, trusted mapping setup and StarRocks documentation review. The earlier CLI results below use the runner hash recorded here. The current CLI harness expects the revised StarRocks rejection code `CLUSTER_IDENTITY_UNAVAILABLE`.

Tested the working copy of `offline-backfill-runner/offline_sql.py` at HEAD `4bb065e`, SHA-256 `f0dbb0209f320e67c4a8f0280e0fb65a4a87002569b08109889f28e7379db907`. Ubuntu 24.04, OpenJDK 17, Python 3.12, PyMySQL 1.1.1 and sqlparse 0.5.5. Each engine ran alone with one fresh FE and one fresh BE.

## Results

| Pinned replay | Doris | StarRocks |
| --- | --- | --- |
| FE and BE build | `doris-4.2.0-rc06-2eed2654dac` | `4.1.2-9e25dfb` |
| FE cluster ID | 196667915 | 1167647745 |
| SQL / heartbeat ports | 32900 / 32911 | 33900 / 33911 |
| FE probe, fresh bootstrap account | exit 0 | exit 0 |
| Deliberately different synthetic ID | exit 1, `CLUSTER_MISMATCH` | exit 1, `CLUSTER_MISMATCH` |
| CREATE, INSERT, SELECT via CLI | exit 0, `rows 2` | exit 0, `rows 2` |
| Independent TLS readback | count 2, sum 29 | count 2, sum 29 |
| Database reader direct SELECT | sum 29 | sum 29 |
| Database reader runner probe / SELECT | both exit 0 | both exit 1, `SQL_EXECUTION_FAILED` |
| Peak sampled lab RSS | 2,193,460 KiB | 712,488 KiB |

**StarRocks compatibility issue.** A synthetic user granted only `SELECT ON ALL TABLES IN DATABASE olap29` could read the aggregate. The same account failed `offline_sql.verify_connection` at `SHOW FRONTENDS` with error 5203 requiring `OPERATE OR NODE` on SYSTEM. Both CLI calls stopped at verification. The lab granted neither system privilege. A least-privilege design still needs a trusted cluster identity check that works with this account. No fallback was enabled.

**Doris resource limits.** The reader with `SELECT_PRIV ON olap29.*` passed identity verification. In exploratory testing, FE metadata worked alone but `SELECT 29` needed a BE. The stock BE preflight stopped at WSL's `vm.max_map_count=65530`. Only the lab BE used the vendor's `SKIP_CHECK_ULIMIT=true` resource option, with a process-local open file limit of 65536. The initial 1152 MiB BE limit caused a memory rejection. The replay used 1856 MiB. No host resource settings changed. Across exploratory and pinned runs, the highest RSS sample was 2,503,748 KiB.

## Evidence and scope

The checker used the runner's real connection function with CA and hostname verification required. Both SQL sockets reported TLS 1.3, `TLS_AES_256_GCM_SHA384`, and an IP SAN for 127.0.0.1. The CLI was invoked with JSON over stdin. Both bootstrap runs printed the following cumulative affected counts for a one-bucket, one-replica table containing (1, 12) and (2, 17).

```text
statement 1 affected 0
statement 2 affected 2
statement 3 affected 2
rows 2
```

StarRocks logged a read-only `chmod` warning for the already executable BE binary and an `mlock` warning in the exploratory run. The BE joined and served SQL. The separate connection checked the stored values. A successful SELECT alone reports zero affected rows. Exploratory runs with WSL's PyMySQL 1.2.0 showed the same reader behavior. StarRocks FE alone also executed `SELECT 29`.

This covers client-to-FE SQL TLS and the SQL child process. It does not establish encrypted intra-cluster traffic, scheduler or UI behavior, cancellation, HA, production sizing, or full acceptance. The harness treats a reproduced StarRocks 5203 and both classified CLI failures as a **known limitation**, printing that result explicitly.

## Reproduce

Run from this directory in WSL as `qilin` with a fresh lab directory, the two installed distributions at the paths in `run.sh`, and CPUs 2 and 3 available. The only downloads are the two pinned Python wheels from [PyPI](https://pypi.org/). The script uses unprivileged namespaces, a private dummy interface without a default route, read-only distribution mounts, and drops capabilities before starting services. Each run has a 180-second timeout and a sampled RSS guard at 2,840,000 KiB. The per-run directories are removed on exit.

```bash
set -eu
umask 077
lab="$HOME/bdp-lab-olap29"
mkdir "$lab"
mkdir "$lab/tmp" "$lab/pins"
HOME="$lab" TMPDIR="$lab/tmp" python3 -m pip --isolated --disable-pip-version-check install \
  --index-url https://pypi.org/simple --only-binary=:all: --no-cache-dir --no-deps \
  --target "$lab/pins" PyMySQL==1.1.1 sqlparse==0.5.5
bash run.sh doris
bash run.sh starrocks
```

Only the private Python installation and temporary package directory remain after these commands. Remove the fresh lab directory when finished.
