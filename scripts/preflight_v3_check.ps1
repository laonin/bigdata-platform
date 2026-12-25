param(
    [string]$EnvFile = "",
    [string]$MysqlExe = "C:\mysql-9.7.1-winx64\bin\mysql.exe",
    [string]$TargetDatabase = "",
    [string]$DorisDatabase = "bdp_demo",
    [string]$DorisOfflineTable = "",
    [string]$DorisEventTimeColumn = "event_time",
    [Nullable[Int64]]$CutoverTsMs = $null,
    [Nullable[Int64]]$StopTsMs = $null,
    [switch]$SkipDorisCheck,
    [switch]$StrictCutoverGate
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = Split-Path -Parent $scriptDir

if (-not $EnvFile) {
    $EnvFile = Join-Path $projectRoot ".env"
}

if (-not (Test-Path $MysqlExe)) {
    throw "mysql.exe not found at '$MysqlExe'. Pass -MysqlExe explicitly."
}

$cfg = @{}
if (Test-Path $EnvFile) {
    Get-Content $EnvFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $parts = $line -split "=", 2
            $cfg[$parts[0].Trim()] = $parts[1].Trim()
        }
    }
} else {
    throw ".env file not found at '$EnvFile'."
}

function Get-Cfg([string]$key, [string]$defaultVal = "") {
    if ($cfg.ContainsKey($key) -and $cfg[$key] -ne "") {
        return $cfg[$key]
    }
    $envVal = [System.Environment]::GetEnvironmentVariable($key)
    if ($envVal) {
        return $envVal
    }
    return $defaultVal
}

$mysqlHost = Get-Cfg "BDP_MYSQL_HOST" "127.0.0.1"
$mysqlPort = Get-Cfg "BDP_MYSQL_PORT" "3306"
$mysqlDb   = if ($TargetDatabase) { $TargetDatabase } else { Get-Cfg "BDP_MYSQL_DB" "bigdata_platform" }
$mysqlUser = Get-Cfg "BDP_MYSQL_USER" "root"
$mysqlPass = Get-Cfg "BDP_MYSQL_PASSWORD" ""

$dorisHost = Get-Cfg "BDP_DORIS_FE_HOST" "127.0.0.1"
$dorisPort = Get-Cfg "BDP_DORIS_FE_QUERY_PORT" "9030"
$dorisUser = Get-Cfg "BDP_DORIS_USER" "root"
$dorisPass = Get-Cfg "BDP_DORIS_PASSWORD" ""

function Invoke-MysqlScalar([string]$dbHost, [string]$dbPort, [string]$dbUser, [string]$dbPass, [string]$dbName, [string]$sql) {
    if ($dbPass -ne "") {
        $env:MYSQL_PWD = $dbPass
    } else {
        if (Test-Path Env:MYSQL_PWD) { Remove-Item Env:MYSQL_PWD }
    }
    try {
        $argsList = @("-h", $dbHost, "-P", $dbPort, "-u", $dbUser, "-N", "-B", "--raw")
        if ($dbName) {
            $argsList += @("-D", $dbName)
        }
        $argsList += @("-e", $sql)
        $out = & $MysqlExe @argsList
        if ($LASTEXITCODE -ne 0) {
            throw "MySQL query failed (exit=$LASTEXITCODE) on ${dbHost}:${dbPort}/${dbName}"
        }
        if ($null -eq $out) { return "" }
        return ($out | Out-String).Trim()
    } finally {
        if (Test-Path Env:MYSQL_PWD) { Remove-Item Env:MYSQL_PWD }
    }
}

function Invoke-MysqlLines([string]$dbHost, [string]$dbPort, [string]$dbUser, [string]$dbPass, [string]$dbName, [string]$sql) {
    $raw = Invoke-MysqlScalar $dbHost $dbPort $dbUser $dbPass $dbName $sql
    if (-not $raw) { return @() }
    return @($raw -split "`r?`n" | Where-Object { $_.Trim() -ne "" })
}

$issues = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

Write-Output "========================================================================"
Write-Output " BDP Flyway V3 Pre-Flight Check"
Write-Output " MySQL Target : ${mysqlHost}:${mysqlPort}/${mysqlDb} (user=${mysqlUser})"
Write-Output " Gate Mode    : $(if ($StrictCutoverGate) { 'STRICT_CUTOVER_GATE' } else { 'INSPECT' })"
Write-Output "========================================================================"

# 1. Verify expected V1 + V2 tables & inspect existing schema state
$expectedV2Tables = @(
    "bdp_component_instance",
    "bdp_datasource",
    "bdp_compute_job",
    "bdp_feature_meta",
    "bdp_feature_load_ack",
    "bdp_feature_verify_log",
    "bdp_feature_ai_session",
    "bdp_feature_ai_turn",
    "bdp_feature_draft",
    "bdp_feature_knowledge"
)

$existingTables = Invoke-MysqlLines $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SHOW TABLES;"
Write-Output ""
Write-Output "[1/5] Existing Table Inventory & Row Counts (${mysqlDb}):"
foreach ($reqTable in $expectedV2Tables) {
    if ($existingTables -notcontains $reqTable) {
        $issues.Add("Missing required V1/V2 table: $reqTable")
        Write-Output ("  [FAIL] {0,-28} : MISSING" -f $reqTable)
    } else {
        $cnt = Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM ``$reqTable``;"
        Write-Output ("  [OK]   {0,-28} : {1} rows" -f $reqTable, $cnt)
    }
}

if ($existingTables -contains "flyway_schema_history") {
    $fwVer = Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COALESCE(MAX(version), 'NONE') FROM flyway_schema_history WHERE success = 1;"
    $warnings.Add("flyway_schema_history already exists (max successful version = $fwVer). Do NOT re-run baseline-version=2 if already baselined.")
    Write-Output "  [INFO] flyway_schema_history already present (max version=$fwVer)"
} else {
    Write-Output "  [INFO] flyway_schema_history not present yet (ready for one-time baseline-version=2 -> V3)"
}

if ($issues.Count -gt 0) {
    Write-Output ""
    Write-Output "[ABORT] Required V1/V2 tables are missing. Cannot continue structural checks."
    exit 1
}

# 2. Check duplicate business codes that would collide under (default_env_id, *_code)
Write-Output ""
Write-Output "[2/5] Business Code Uniqueness Check (for 'default' environment backfill):"
$dupChecks = @(
    @{ Label = "bdp_datasource.datasource_code"; Sql = "SELECT COUNT(*) FROM (SELECT datasource_code FROM bdp_datasource GROUP BY datasource_code HAVING COUNT(*) > 1) d;" },
    @{ Label = "bdp_compute_job.job_code";       Sql = "SELECT COUNT(*) FROM (SELECT job_code FROM bdp_compute_job GROUP BY job_code HAVING COUNT(*) > 1) d;" },
    @{ Label = "bdp_feature_meta.feature_code";  Sql = "SELECT COUNT(*) FROM (SELECT feature_code FROM bdp_feature_meta GROUP BY feature_code HAVING COUNT(*) > 1) d;" },
    @{ Label = "bdp_feature_knowledge.feature_code"; Sql = "SELECT COUNT(*) FROM (SELECT feature_code FROM bdp_feature_knowledge GROUP BY feature_code HAVING COUNT(*) > 1) d;" },
    @{ Label = "bdp_feature_knowledge.feature_id";   Sql = "SELECT COUNT(*) FROM (SELECT feature_id FROM bdp_feature_knowledge GROUP BY feature_id HAVING COUNT(*) > 1) d;" }
)
foreach ($dc in $dupChecks) {
    $dupCount = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb $dc.Sql)
    if ($dupCount -gt 0) {
        $issues.Add("Duplicate key values found in $($dc.Label): $dupCount duplicate group(s)")
        Write-Output ("  [FAIL] {0,-36} : {1} duplicate group(s)" -f $dc.Label, $dupCount)
    } else {
        Write-Output ("  [OK]   {0,-36} : 0 duplicates" -f $dc.Label)
    }
}

# 3. Check R1 Legacy ACK remote Flink JobID mapping readiness
Write-Output ""
Write-Output "[3/5] R1 Legacy ACK & Remote Flink JobID Mapping Check:"
$totalAcks = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM bdp_feature_load_ack;")
$nullOrBlankAckJids = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM bdp_feature_load_ack WHERE job_id IS NULL OR TRIM(job_id) = '';")
$overlongAckJids = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM bdp_feature_load_ack WHERE CHAR_LENGTH(job_id) > 128;")
$overlongJobJids = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM bdp_compute_job WHERE flink_job_id IS NOT NULL AND CHAR_LENGTH(flink_job_id) > 128;")
$distinctUnionJids = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM (SELECT DISTINCT job_id AS jid FROM bdp_feature_load_ack WHERE job_id IS NOT NULL UNION SELECT DISTINCT flink_job_id AS jid FROM bdp_compute_job WHERE flink_job_id IS NOT NULL AND TRIM(flink_job_id) <> '') u;")
$unmappedHistoricalAckJids = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(DISTINCT ack.job_id) FROM bdp_feature_load_ack ack LEFT JOIN bdp_compute_job cj ON cj.flink_job_id = ack.job_id WHERE cj.id IS NULL;")
$multiJidSubtaskGroups = [int](Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COUNT(*) FROM (SELECT feature_id, feature_version, subtask_index FROM bdp_feature_load_ack GROUP BY feature_id, feature_version, subtask_index HAVING COUNT(DISTINCT job_id) > 1) m;")

Write-Output "  Total ACK rows                                  : $totalAcks"
Write-Output "  Distinct remote Flink JobIDs (ACK UNION Job)    : $distinctUnionJids (-> 1:1 LEGACY_MIGRATED attempts)"
Write-Output "  Historical ACK JobIDs without bdp_compute_job   : $unmappedHistoricalAckJids (mapped with attempt.job_id = NULL)"
Write-Output "  Multi-JobID (feature,ver,subtask) ACK groups    : $multiJidSubtaskGroups (protected by R1 1:1 attempt_id mapping)"

if ($nullOrBlankAckJids -gt 0) {
    $warnings.Add("Found $nullOrBlankAckJids bdp_feature_load_ack row(s) with NULL or blank job_id.")
}
if ($overlongAckJids -gt 0 -or $overlongJobJids -gt 0) {
    $issues.Add("Found remote Flink JobID longer than 128 chars (ack=$overlongAckJids, job=$overlongJobJids), which would overflow idempotency_key VARCHAR(144).")
}

# 4. Check active RUNNING compute jobs
Write-Output ""
Write-Output "[4/5] Active Compute Job Quiescence Check:"
$runningJobs = Invoke-MysqlLines $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT CONCAT('id=', id, ', job_code=', job_code, ', flink_job_id=', COALESCE(flink_job_id, 'NULL'), ', status=', status) FROM bdp_compute_job WHERE status IN ('RUNNING', 'SUBMITTING', 'REPLAYING');"
if ($runningJobs.Count -gt 0) {
    foreach ($rj in $runningJobs) {
        Write-Output "  [ACTIVE] $rj"
    }
    $msg = "Detected $($runningJobs.Count) active compute job(s). Stop all v1 Flink jobs (and discard secret-bearing v1 savepoints) before executing V3 cutover."
    if ($StrictCutoverGate) {
        $issues.Add($msg)
    } else {
        $warnings.Add($msg)
    }
} else {
    Write-Output "  [OK] 0 active RUNNING compute jobs."
}

# 5. Install scripts/doris/bdp_etl_watermark.sql in each offline database.
# After all partitions commit, ETL publishes one inclusive, gap-free epoch-ms frontier
# per unqualified source table. The application and this check need SELECT only.
Write-Output ""
Write-Output "[5/5] Doris Offline Table Watermark vs T_cutover Check (R2):"
if ($SkipDorisCheck) {
    Write-Output "  [SKIP] Doris check skipped via -SkipDorisCheck."
} else {
    $tablesToCheck = @()
    if ($DorisOfflineTable) {
        $tablesToCheck += $DorisOfflineTable
    } else {
        $discovered = Invoke-MysqlLines $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT DISTINCT source_table FROM bdp_feature_meta WHERE source_table IS NOT NULL AND TRIM(source_table) <> '';"
        $tablesToCheck += $discovered
    }

    $effectiveCutover = $CutoverTsMs
    if ($null -eq $effectiveCutover) {
        $maxMetaCutoff = Invoke-MysqlScalar $mysqlHost $mysqlPort $mysqlUser $mysqlPass $mysqlDb "SELECT COALESCE(MAX(cutoff_ts), 0) FROM bdp_feature_meta;"
        if ($maxMetaCutoff -and [Int64]$maxMetaCutoff -gt 0) {
            $effectiveCutover = [Int64]$maxMetaCutoff
            Write-Output "  Using max(bdp_feature_meta.cutoff_ts) as reference T_cutover = $effectiveCutover"
        }
    } else {
        Write-Output "  Using explicit -CutoverTsMs T_cutover = $effectiveCutover"
    }

    if ($tablesToCheck.Count -eq 0) {
        Write-Output "  [INFO] No source_table found in bdp_feature_meta and -DorisOfflineTable not specified."
    } else {
        foreach ($tbl in $tablesToCheck) {
            $safeTbl = $tbl
            $safeDb = $DorisDatabase
            $safeCol = $DorisEventTimeColumn
            try {
                foreach ($identifier in @($safeTbl, $safeDb, $safeCol)) {
                    if ($identifier -notmatch '^[A-Za-z_][A-Za-z0-9_]*$') { throw "Invalid Doris identifier" }
                }
                $colType = Invoke-MysqlScalar $dorisHost $dorisPort $dorisUser $dorisPass "information_schema" "SELECT DATA_TYPE FROM COLUMNS WHERE TABLE_SCHEMA = '$safeDb' AND TABLE_NAME = '$safeTbl' AND COLUMN_NAME = '$safeCol' LIMIT 1;"
                if (-not $colType) { throw "Missing offline table or event-time column" }
                $evidence = Invoke-MysqlScalar $dorisHost $dorisPort $dorisUser $dorisPass $safeDb "SELECT complete_through_ms FROM bdp_etl_watermark WHERE source_table = '$safeTbl';"
                if ($evidence -notmatch '^[0-9]+$' -or [Int64]$evidence -le 0) {
                    throw "Expected one positive ETL frontier in bdp_etl_watermark"
                }
                $offlineWm = [Int64]$evidence
                Write-Output "  Doris ${safeDb}.${safeTbl} (type=${colType}): T_offline_wm=${offlineWm}"

                if ($null -ne $effectiveCutover) {
                    if ($offlineWm -lt $effectiveCutover) {
                        $wmMsg = "Doris ${safeDb}.${safeTbl} watermark T_offline_wm ($offlineWm) < T_cutover ($effectiveCutover)! Anchor T_cutover <= $offlineWm so Kafka replay covers ($offlineWm, T_stop]."
                        if ($StrictCutoverGate) {
                            $issues.Add($wmMsg)
                        } else {
                            $warnings.Add($wmMsg)
                        }
                        Write-Output "  [WARN] $wmMsg"
                    } else {
                        Write-Output "  [OK]   Watermark completeness satisfied: T_cutover ($effectiveCutover) <= T_offline_wm ($offlineWm)"
                    }
                }
                if ($null -ne $StopTsMs) {
                    if ($offlineWm -lt $StopTsMs) {
                        Write-Output "  [INFO] T_offline_wm ($offlineWm) < T_stop ($StopTsMs): anchor T_cutover = $offlineWm; events in ($offlineWm, $StopTsMs] will be replayed from Kafka."
                    } else {
                        Write-Output "  [OK]   T_offline_wm ($offlineWm) >= T_stop ($StopTsMs): Doris covers full stop boundary."
                    }
                }
            } catch {
                $errMsg = "Could not verify Doris ETL evidence on ${dorisHost}:${dorisPort}. Check scripts/doris/bdp_etl_watermark.sql and ETL commits."
                if ($StrictCutoverGate) {
                    $issues.Add($errMsg)
                } else {
                    $warnings.Add($errMsg)
                }
                Write-Output "  [WARN] $errMsg"
            }
        }
    }
}

Write-Output ""
Write-Output "========================================================================"
Write-Output " Pre-Flight Summary: $($issues.Count) fatal issue(s), $($warnings.Count) warning(s)"
foreach ($w in $warnings) {
    Write-Output "  [WARN] $w"
}
foreach ($err in $issues) {
    Write-Output "  [FAIL] $err"
}
Write-Output "========================================================================"

if ($issues.Count -gt 0) {
    exit 1
}
exit 0
