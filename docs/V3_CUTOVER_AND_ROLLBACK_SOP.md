# BDP v1 -> v2 (Flyway V3) Cutover & Rollback Standard Operating Procedure (SOP)

## 1. Purpose & Safety Invariants

This SOP governs upgrading an existing Big Data Platform **v1 (Schema V2)** deployment to **v2 (Flyway Schema V3 — Configurable Multi-Environment & Multi-Cluster Security/RBAC)** and rolling back safely if any acceptance gate fails.

### Core Cutover Invariants
1. **Discard Secret-Bearing v1 Savepoints**: v1 Flink savepoints embed legacy operator UIDs and plaintext `connection_config` credentials in operator state/parameters. v2 introduces `*-v2` operator UIDs and short-lived/revocable per-attempt `attemptToken` identities (`bdp_service_identity`). **Never restore a v2 Flink job from a v1 savepoint.**
2. **R1 Lossless 1:1 Legacy ACK Migration**: `V3__environments_clusters_security_rbac.sql` maps every distinct remote Flink JobID across `bdp_feature_load_ack.job_id UNION bdp_compute_job.flink_job_id` `1:1` into `bdp_job_submission_attempt` (`LEGACY_MIGRATED`) before upgrading `bdp_feature_load_ack` to `UNIQUE (feature_id, feature_version, attempt_id, subtask_index)`. Zero historical ACK rows are dropped or collapsed to constant `0`.
3. **R2 Unified `<= T_cutover` Boundary, `L_skew` Buffer & `endOffsetsAtLaunch` Catch-Up Gate**:
   - Doris offline watermark `T_offline_wm` MUST cover `T_cutover` (`T_cutover <= min(T_offline_wm, T_stop)`).
   - **`LIFETIME` cumulative features**: offline backfill computes scalar `base_val` for `event_time <= T_cutover`; realtime Flink operator enables `if (isLifetime && eventTimeMs <= cutoffTs) return;` ONLY for `LIFETIME` features so only `event_time > T_cutover` accumulates into `rt_delta`.
   - **`ROLLING` / `TUMBLING` / `PERIOD_COMPARE` windowed features**: do **NOT** use scalar `base_val` and **NEVER** apply the `event_time <= T_cutover` discard guard. Time-bucket `MapState` across `T_cutover` is reconstructed directly from Kafka replay starting at `T_cutover - maxWindowLookbackMs - L_skew`.
   - A v2 job transitions from `REPLAYING` (or `WARMING_UP`) to `ONLINE` ONLY after **all partitions reach `>= endOffsetsAtLaunch[tp]` AND at least one post-catchup checkpoint completes**.
4. **R4 `PENDING_VERIFICATION` & Maintenance Gate**: Clusters and datasources remain blocked from writes/submissions until `UpgradeBackfillRunner` verifies remote `physical_cluster_id`, populates `bdp_storage_coordinate_lock`, and encrypts legacy credentials (`AES-256-GCM`).
5. **Credential Hygiene**: Read `.env` in memory and pass `MYSQL_PWD` via process environment only; **never** pass `BDP_MYSQL_PASSWORD` or `BDP_DORIS_PASSWORD` on CLI flags or print them to stdout/logs.

---

## 2. Phase 1 — Quiesce v1 Writes, Stop v1 Jobs & Run Pre-Flight Check

1. **Freeze Control-Plane Changes**: Notify operators and stop creating/editing datasources, drafts, features, or jobs.
2. **Stop All v1 Flink Jobs & Backfill Processes**:
   - Cancel all running v1 Flink jobs via Flink REST / CLI (do **not** pass v1 savepoints to v2; if taking a final v1 savepoint strictly for emergency v1 rollback, store it in an isolated v1-only backup folder and treat it as secret-bearing).
   - Ensure no offline Python `backfill_runner.py` subprocesses are running.
   - Update stopped v1 job rows in `bdp_compute_job` to `CANCELED` (or confirm via job ops API) and record the wall-clock stop timestamp **`T_stop`** (epoch milliseconds).
3. **Anchor `T_cutover` Against Doris Offline Watermark (`T_offline_wm`)**:
   - Apply [the Doris initialization SQL](../scripts/doris/bdp_etl_watermark.sql) in **each offline source database**. Adjust replication for production. Grant SELECT to the platform and preflight accounts. Reserve writes for the ETL publisher.
   - After all partitions have committed and late arrivals and gaps through the boundary are reconciled, a single serialized ETL publisher upserts one row per unqualified `source_table`. The positive `complete_through_ms` is the inclusive minimum contiguous frontier across all partitions in epoch milliseconds. Advance it monotonically. A maximum observed event timestamp cannot prove completeness. Invalidate the row before reloading data or repairing a gap, then recertify and rebuild affected baselines.
   - Run preflight for each database and table pair using `-DorisDatabase` and `-DorisOfflineTable`. Stop on missing, duplicate or invalid evidence. Choose the minimum across sources and the stop time. Confirm every lifetime baseline at this same cutoff before launching the existing job. Its attempt freezes the verified frontier, cutoff, maximum lookback and replay start. A window-only job verifies the source frontiers directly.
   - Run the pre-flight check script to inspect MySQL V2 integrity and Doris ETL evidence:
     ```powershell
     powershell -ExecutionPolicy Bypass -File .\scripts\preflight_v3_check.ps1 `
       -DorisDatabase bdp_demo `
       -StopTsMs <T_stop_epoch_ms>
     ```
   - Inspect `T_offline_wm` reported for every active `source_table` (e.g., `bdp_demo.fin_ledger`):
     - If `T_offline_wm >= T_stop`: set **`T_cutover = T_stop`**.
     - If `T_offline_wm < T_stop`: either wait for offline ingestion to catch up or anchor **`T_cutover = T_offline_wm`** so that `T_cutover <= min(T_offline_wm, T_stop)` holds and events in `(T_cutover, T_stop]` are seamlessly replayed from Kafka.
     - **Never** choose `T_cutover > T_offline_wm`.
4. **Re-run Strict Pre-Flight Gate**:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\preflight_v3_check.ps1 `
     -DorisDatabase bdp_demo `
     -CutoverTsMs <T_cutover_epoch_ms> `
     -StopTsMs <T_stop_epoch_ms> `
     -StrictCutoverGate
   ```
   Confirm exit code `0` (`0 fatal issue(s)` and `0 active RUNNING compute jobs`).
5. **Stop v1 `platform-server` Process**.

---

## 3. Phase 2 — Full `mysqldump` Backup & Isolated V3 Restore Drill

Execute the backup and isolated restore drill in PowerShell (loads `.env` into memory without printing secrets):

```powershell
$ErrorActionPreference = "Stop"
$cfg = @{}
Get-Content ".\.env" | ForEach-Object {
    $line = $_.Trim()
    if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
        $p = $line -split "=", 2
        $cfg[$p[0].Trim()] = $p[1].Trim()
    }
}
New-Item -ItemType Directory -Force -Path ".\backups" | Out-Null
$ts = Get-Date -Format "yyyyMMdd_HHmmss"
$backupFile = ".\backups\bigdata_platform_pre_v3_$ts.sql"
$mysqlBin = "C:\mysql-9.7.1-winx64\bin"

$env:MYSQL_PWD = $cfg["BDP_MYSQL_PASSWORD"]
try {
    & "$mysqlBin\mysqldump.exe" `
        -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] `
        --single-transaction --routines --triggers --events --hex-blob `
        --set-gtid-purged=OFF --default-character-set=utf8mb4 `
        $cfg["BDP_MYSQL_DB"] --result-file=$backupFile
    if ($LASTEXITCODE -ne 0) { throw "mysqldump failed with exit code $LASTEXITCODE" }

    $item = Get-Item $backupFile
    if ($item.Length -le 0) { throw "Backup file is empty!" }
    Write-Output "Backup created: $($item.FullName) ($($item.Length) bytes)"

    # Restore into temporary drill database and dry-run V3 migration
    & "$mysqlBin\mysql.exe" -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] `
        -e "DROP DATABASE IF EXISTS bigdata_platform_v3_drill; CREATE DATABASE bigdata_platform_v3_drill CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    cmd.exe /c "`"$mysqlBin\mysql.exe`" -h $($cfg['BDP_MYSQL_HOST']) -P $($cfg['BDP_MYSQL_PORT']) -u $($cfg['BDP_MYSQL_USER']) bigdata_platform_v3_drill < `"$backupFile`""
    if ($LASTEXITCODE -ne 0) { throw "Drill restore failed" }

    cmd.exe /c "`"$mysqlBin\mysql.exe`" -h $($cfg['BDP_MYSQL_HOST']) -P $($cfg['BDP_MYSQL_PORT']) -u $($cfg['BDP_MYSQL_USER']) bigdata_platform_v3_drill < `"platform-server\src\main\resources\db\migration\V3__environments_clusters_security_rbac.sql`""
    if ($LASTEXITCODE -ne 0) { throw "Drill V3 SQL execution failed" }

    & "$mysqlBin\mysql.exe" -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] -D bigdata_platform_v3_drill `
        -e "SELECT COUNT(*) AS ack_total, SUM(CASE WHEN attempt_id IS NULL THEN 1 ELSE 0 END) AS unmapped_acks FROM bdp_feature_load_ack;"
    & "$mysqlBin\mysql.exe" -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] `
        -e "DROP DATABASE bigdata_platform_v3_drill;"
} finally {
    if (Test-Path Env:MYSQL_PWD) { Remove-Item Env:MYSQL_PWD }
}
```

**Gate**: Proceed ONLY if `backupFile` is non-empty, row counts in `bigdata_platform_v3_drill` matched `bigdata_platform` 1:1 prior to V3, and `unmapped_acks = 0` after V3.

---

## 4. Phase 3 — One-Time Flyway Baseline (`version=2`) -> V3 Migration & Maintenance Gate

1. **Provision v2 Environment Variables**:
   - Configure `BDP_MASTER_KEY` (32-byte Base64 AES-256-GCM master key), `BDP_ADMIN_USERNAME`, `BDP_ADMIN_PASSWORD`, `BDP_PLATFORM_PUBLIC_URL`, `BDP_SECURITY_DEV_MODE` (`false` in production), `BDP_BACKFILL_MODE` (`ISOLATED_WORKER` with HTTPS/mTLS in production), and worker egress firewall rules (`DOCKER-USER` + `INPUT` / K8s `NetworkPolicy` / systemd `IPAddressDeny=any`).
2. **Execute One-Time Flyway `baseline-version=2` Startup**:
   - Because existing v1/v2 databases already contain V1 + V2 tables without `flyway_schema_history`, start v2 `platform-server` **once** with explicit baseline overrides:
     ```powershell
     & "$env:JAVA_HOME\bin\java.exe" -jar platform-server\target\platform-server-1.0.0-SNAPSHOT.jar `
       --spring.flyway.baseline-on-migrate=true `
       --spring.flyway.baseline-version=2 `
       --spring.flyway.validate-on-migrate=true
     ```
   - Verify in `flyway_schema_history`:
     - Version `2` recorded as `<< Flyway Baseline >>` (`success = 1`)
     - Version `3` (`environments clusters security rbac`) applied (`success = 1`)
3. **Lock Steady-State `baseline-on-migrate=false`**:
   - Immediately remove `--spring.flyway.baseline-on-migrate=true` from startup commands / service manifests so all subsequent restarts run with **`spring.flyway.baseline-on-migrate=false`** and **`spring.flyway.validate-on-migrate=true`** (protecting against accidental auto-baselining on misconfigured databases).
4. **Verify `UpgradeBackfillRunner` & Maintenance Gate Clearance**:
   - On startup, `UpgradeBackfillRunner` keeps the maintenance gate closed (blocking business writes, knowledge base sync, and background schedulers) while it probes clusters for remote `physical_cluster_id`, atomically acquires `bdp_storage_coordinate_lock` entries, binds legacy datasources/jobs/features (`sink_datasource_id`), and encrypts/scrubs legacy plaintext credentials into `secret_config`.
   - Confirm via `/api/v1/clusters` (as `ADMIN`) that all clusters transitioned from `PENDING_VERIFICATION` to `ACTIVE` and the maintenance gate in `bdp_system_state` is cleared (`0` unresolved items).

---

## 5. Phase 4 — Offline Backfill, Divergent Replay (`L_skew`) & `endOffsetsAtLaunch` Catch-Up Gate

1. **`LIFETIME` Features — Offline Backfill at `<= T_cutover`**:
   - Update/confirm `cutoff_ts = T_cutover` on features being cut over.
   - Trigger offline backfill (`WHERE t.event_time <= T_cutover`) so target HBase/Doris tables hold exact cumulative `base_val` up to `T_cutover`. Wait until `backfill_status = READY`.
2. **Compute Kafka Replay Start Timestamp with `L_skew` Out-of-Orderness Buffer**:
   - Let `L_skew = maxOutOfOrdernessMs` (default `900000` ms = 15 minutes) to account for skew between Kafka **record timestamp** (`OffsetsInitializer.timestamp`) and payload `event_time`:
     - **Job containing `LIFETIME` features only**:
       - Start Kafka consumption at **`T_start = T_cutover - L_skew`**.
       - Flink `DynamicFeatureComputeFunction` ignores `eventTimeMs <= T_cutover` for `LIFETIME` features and accumulates `eventTimeMs > T_cutover` into `rt_delta`.
     - **Job containing `ROLLING` / `TUMBLING` / `PERIOD_COMPARE` features (pure or mixed with `LIFETIME`)**:
       - Let `maxWindowLookbackMs` be the maximum lookback span across all windowed/period-compare features in the job (e.g., 7 days for `7d` rolling, 2 days for `DoD`, etc.).
       - Start Kafka consumption at **`T_start = T_cutover - maxWindowLookbackMs - L_skew`**.
       - During replay, windowed/period-compare features do **not** discard `eventTimeMs <= T_cutover`; they populate both pre-cutover and post-cutover time buckets in `MapState`, while any co-located `LIFETIME` features in the same job safely skip `eventTimeMs <= T_cutover` via their `isLifetime` guard.
   - Events arriving more than `L_skew` behind watermark are counted in `bdp_feature_meta.late_dropped_events`.
3. **Monitor `endOffsetsAtLaunch` + Post-Catchup Checkpoint Gate**:
   - Upon job submission, control plane snapshots per-partition `endOffsetsAtLaunch` into `bdp_job_submission_attempt.end_offsets_json` and places the attempt/features into `REPLAYING` (or `WARMING_UP` if earliest retained Kafka offset is newer than `T_start`).
   - Do **not** cut traffic or run reconciliation on the first checkpoint alone. Wait until **both**:
     1. Every Kafka topic-partition consumed offset `>= endOffsetsAtLaunch[tp]` (`catchup_completed = 1`), **and**
     2. At least one Flink checkpoint succeeds **after** catch-up (`post_catchup_checkpoint_id IS NOT NULL`), transitioning the job and features to **`ONLINE`**.
4. **Reconciliation Verification (`verifyFeature`)**:
   - Trigger `POST /api/v1/features/{id}/verify` (with `X-BDP-Environment: default`) for each `LIFETIME` and windowed feature and confirm `verify_status = PASSED` (`mismatch_count = 0`).

---

## 6. Phase 5 — Full Rollback SOP (Emergency Revert to v1 / Schema V2)

Trigger rollback immediately if V3 migration fails validation, `UpgradeBackfillRunner` detects unresolvable cross-environment physical storage collisions (`FENCED_COLLISION`), or post-catchup feature reconciliation fails beyond tolerance.

1. **Freeze Control Plane & Stop v2 Runtime**:
   - Block external API traffic to `platform-server`.
   - Cancel all active v2 Flink attempts (`SESSION_REST` / YARN / K8s) and verify 0 running jobs on Flink clusters.
   - Stop `bdp-backfill-worker` and stop the v2 `platform-server` process.
   - Discard v2 checkpoints/savepoints (`*-v2` operator UIDs are incompatible with v1).
2. **Fence External Storage Boundaries (HBase / Doris)**:
   - For features whose target HBase/Doris tables received v2 writes after `T_cutover`:
     - Truncate/clean v2 `rt_delta` / post-cutover rows in target feature tables (or prepare to re-run v1 offline backfill against immutable Doris `source_table` raw events after v1 control plane starts).
3. **Preserve Forensic Dump & Restore Pre-V3 MySQL Backup**:
   ```powershell
   $ErrorActionPreference = "Stop"
   $cfg = @{}
   Get-Content ".\.env" | ForEach-Object {
       $line = $_.Trim()
       if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
           $p = $line -split "=", 2
           $cfg[$p[0].Trim()] = $p[1].Trim()
       }
   }
   $mysqlBin = "C:\mysql-9.7.1-winx64\bin"
   $preV3Backup = ".\backups\bigdata_platform_pre_v3_<TIMESTAMP>.sql"
   $forensicDump = ".\backups\bigdata_platform_v3_rollback_forensic_$(Get-Date -Format 'yyyyMMdd_HHmmss').sql"
   $db = $cfg["BDP_MYSQL_DB"]

   $env:MYSQL_PWD = $cfg["BDP_MYSQL_PASSWORD"]
   try {
       # 1. Capture forensic dump of failed V3 state
       & "$mysqlBin\mysqldump.exe" -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] `
           --single-transaction --hex-blob --set-gtid-purged=OFF $db --result-file=$forensicDump

       # 2. Drop & recreate clean database so V3 tables and flyway_schema_history are completely removed
       & "$mysqlBin\mysql.exe" -h $cfg["BDP_MYSQL_HOST"] -P $cfg["BDP_MYSQL_PORT"] -u $cfg["BDP_MYSQL_USER"] `
           -e "DROP DATABASE IF EXISTS ``$db``; CREATE DATABASE ``$db`` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"

       # 3. Restore pre-V3 mysqldump backup
       cmd.exe /c "`"$mysqlBin\mysql.exe`" -h $($cfg['BDP_MYSQL_HOST']) -P $($cfg['BDP_MYSQL_PORT']) -u $($cfg['BDP_MYSQL_USER']) $db < `"$preV3Backup`""
       if ($LASTEXITCODE -ne 0) { throw "Pre-V3 MySQL restore failed!" }
   } finally {
       if (Test-Path Env:MYSQL_PWD) { Remove-Item Env:MYSQL_PWD }
   }
   ```
4. **Verify Restored V2 Schema & Start v1 Artifacts**:
   - Run `.\scripts\preflight_v3_check.ps1 -SkipDorisCheck` to confirm all 10 V1/V2 tables and row counts match pre-cutover counts and `flyway_schema_history` is absent.
   - Restore v1 `platform-server` + `flink-dynamic-runtime` JARs and v1 `.env`.
   - Start v1 `platform-server`, run v1 offline backfill at current Doris watermark `T0`, submit v1 Flink compute job, and verify feature load ACKs and reconciliation pass.
