$ErrorActionPreference = "Stop"
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $projectRoot

$env:JAVA_HOME = "D:\service\jdk\jdk-17.0.10"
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
