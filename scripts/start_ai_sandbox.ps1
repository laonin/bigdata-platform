param(
    [int]$BackendPort = 18280,
    [int]$UiPort = 18281,
    [string]$OllamaUrl = "http://127.0.0.1:11434",
    [string]$OllamaModel = "qwen3.5:4b",
    [string]$AiProvider = "ollama",
    [switch]$SkipUi
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$JavaExe = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$PythonExe = if ($env:BDP_PYTHON_EXE) { $env:BDP_PYTHON_EXE } else { "python" }
$SandboxJar = Join-Path $RepoRoot "platform-server\target\platform-server-ai-sandbox.jar"
$DistAiDir = Join-Path $RepoRoot "platform-ui\dist-ai"
$LogDir = Join-Path $RepoRoot "logs"
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

if (-not (Test-Path $SandboxJar)) {
    throw "Isolated JAR not found: $SandboxJar. Build it safely (without touching 18080's JAR) via: mvn -pl platform-server -Pai-sandbox-jar package -DskipTests"
}
if (-not $SkipUi -and -not (Test-Path (Join-Path $DistAiDir "index.html"))) {
    throw "Isolated UI dist-ai not found: $DistAiDir. Build via: cd platform-ui && npm run build:ai"
}

$backendListening = Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $BackendPort -State Listen -ErrorAction SilentlyContinue
if ($backendListening) {
    $backendPid = $backendListening[0].OwningProcess
    Write-Host "AI Sandbox backend on 127.0.0.1:$BackendPort is already listening (PID=$backendPid)."
} else {
    Write-Host "Starting isolated BDP AI Sandbox (H2, loopback-only) on 127.0.0.1:$BackendPort from $SandboxJar ..."
    $env:BDP_SERVER_PORT = "$BackendPort"
    $env:BDP_AI_PROVIDER = $AiProvider
    $env:BDP_AI_OLLAMA_BASE_URL = $OllamaUrl
    $env:BDP_AI_OLLAMA_MODEL = $OllamaModel

    $backendProc = Start-Process -FilePath $JavaExe `
        -WindowStyle Hidden `
        -ArgumentList @(
            "-jar", $SandboxJar,
            "--spring.profiles.active=ai-sandbox",
            "--server.address=127.0.0.1",
            "--server.port=$BackendPort"
        ) `
        -WorkingDirectory $RepoRoot `
        -RedirectStandardOutput (Join-Path $LogDir "ai-sandbox-$BackendPort.out.log") `
        -RedirectStandardError (Join-Path $LogDir "ai-sandbox-$BackendPort.err.log") `
        -PassThru
    $backendPid = $backendProc.Id
}

$uiPid = $null
if (-not $SkipUi) {
    $uiListening = Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $UiPort -State Listen -ErrorAction SilentlyContinue
    if ($uiListening) {
        $uiPid = $uiListening[0].OwningProcess
        Write-Host "UI preview on 127.0.0.1:$UiPort is already listening (PID=$uiPid)."
    } else {
        Write-Host "Starting isolated UI preview (dist-ai) on 127.0.0.1:$UiPort -> http://127.0.0.1:$BackendPort ..."
        $uiProc = Start-Process -FilePath $PythonExe `
            -WindowStyle Hidden `
            -ArgumentList @(
                "scripts/preview_ui_server.py",
                "--port", "$UiPort",
                "--dist-dir", "platform-ui/dist-ai",
                "--api-base", "http://127.0.0.1:$BackendPort"
            ) `
            -WorkingDirectory $RepoRoot `
            -RedirectStandardOutput (Join-Path $LogDir "ai-ui-$UiPort.out.log") `
            -RedirectStandardError (Join-Path $LogDir "ai-ui-$UiPort.err.log") `
            -PassThru
        $uiPid = $uiProc.Id
    }
}

Write-Host "READY_LAUNCHED backendPid=$backendPid uiPid=$uiPid jar=$SandboxJar"
