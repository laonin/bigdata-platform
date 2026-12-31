$ErrorActionPreference = "Stop"
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $projectRoot

if (-not $env:JAVA_HOME) { throw "Please set JAVA_HOME to your JDK 17 installation directory (or configure it in .env)." }
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

$envFile = Join-Path $projectRoot ".env"
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $parts = $line -split "=", 2
            [System.Environment]::SetEnvironmentVariable($parts[0].Trim(), $parts[1].Trim(), "Process")
        }
    }
}

$jarPath = Join-Path $projectRoot "platform-server\target\platform-server-1.0.0-SNAPSHOT.jar"
Write-Output "Starting Big Data Platform Server on http://localhost:18080 ..."
& "$env:JAVA_HOME\bin\java.exe" -jar $jarPath --server.port=18080
