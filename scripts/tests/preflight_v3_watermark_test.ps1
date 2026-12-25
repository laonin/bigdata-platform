# No network or real credentials. Exercise the whole strict gate with a mysql fixture.
$ErrorActionPreference = "Stop"
$check = Join-Path (Split-Path -Parent $PSScriptRoot) "preflight_v3_check.ps1"
$work = Join-Path ([IO.Path]::GetTempPath()) ("preflight-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null
$mysql = Join-Path $work "mysql-fixture.ps1"
$config = Join-Path $work "test.env"
try {
    Set-Content -Path $config -Value "# empty test settings"
    @'
$sql = $args[-1]
if ($sql -eq "SHOW TABLES;") {
    "component_instance", "datasource", "compute_job", "feature_meta", "feature_load_ack", "feature_verify_log",
    "feature_ai_session", "feature_ai_turn", "feature_draft", "feature_knowledge" | ForEach-Object { "bdp_$_" }
} elseif ($sql -like "SELECT DATA_TYPE*") {
    "bigint"
} elseif ($sql -eq "SELECT complete_through_ms FROM bdp_etl_watermark WHERE source_table = 'events';") {
    $fixtureEvidence
} elseif ($sql -like "SELECT COUNT*") {
    "0"
}
exit 0
'@ | Set-Content -Path $mysql -Encoding ASCII
    foreach ($case in @(
        @{ value = "1000"; expected = 0 },
        @{ value = "999"; expected = 1 },
        @{ value = "0"; expected = 1 },
        @{ value = ""; expected = 1 },
        @{ value = "1000`n1001"; expected = 1 }
    )) {
        $fixtureEvidence = $case.value
        $output = & $check -EnvFile $config -MysqlExe $mysql -DorisOfflineTable events -CutoverTsMs 1000 -StrictCutoverGate
        if ($LASTEXITCODE -ne $case.expected) { throw "Unexpected preflight result: $output" }
    }
    Write-Output "5 ETL watermark cases passed."
} finally {
    Remove-Item -LiteralPath $mysql, $config -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $work
}
