$ErrorActionPreference = 'Stop'
$process = [System.Diagnostics.Process]::GetCurrentProcess()
$process.ProcessorAffinity = 3
$process.PriorityClass = 'BelowNormal'
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$env:ESBUILD_WORKER_THREADS = '0'
$local = Join-Path $PSScriptRoot '.local'
$build = Join-Path $local 'ui'
$ui = [IO.Path]::GetFullPath("$PSScriptRoot/../../../platform-ui")
[void][IO.Directory]::CreateDirectory($build)
$env:TEMP = $local
$env:TMP = $local
$env:PLAYWRIGHT_BROWSERS_PATH = "$local/browsers"
$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = '1'
$pwPackage = Get-ChildItem "$env:LOCALAPPDATA\npm-cache\_npx\*\node_modules\playwright\package.json" -File |
    Where-Object { (Get-Content -LiteralPath $_.FullName -Raw | ConvertFrom-Json).version -eq '1.51.1' } |
    Select-Object -First 1
if (!$pwPackage) { throw 'Need cached Playwright 1.51.1' }
$env:BDP_PW = $pwPackage.DirectoryName
$tree = git -C $ui rev-parse HEAD:platform-ui
if ($tree -ne '869df1d70ccd571064d42305d1a95cda57d0d7e3') { throw 'Expected QA71 platform-ui tree' }
Push-Location $build
try {
    if (!(Test-Path -LiteralPath 'dist/index.html')) {
        foreach ($name in 'index.html','package.json','package-lock.json','postcss.config.js','tailwind.config.js','tsconfig.json','vite.config.ts') {
            Copy-Item -LiteralPath "$ui/$name" -Destination .
        }
        Get-ChildItem -LiteralPath "$ui/src" -File -Recurse -Include *.ts,*.tsx,*.css,*.svg,*.json | ForEach-Object {
            $target = Join-Path $build $_.FullName.Substring($ui.Length+1)
            [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
            Copy-Item -LiteralPath $_.FullName -Destination $target
        }
        $npm = Join-Path (Split-Path (Get-Command node.exe).Source) 'node_modules/npm/bin/npm-cli.js'
        [IO.File]::WriteAllText("$local/user.ini",'')
        [IO.File]::WriteAllText("$local/global.ini",'')
        node $npm ci --offline --ignore-scripts --no-fund --no-audit --no-update-notifier --logs-max=0 "--userconfig=$local/user.ini" "--globalconfig=$local/global.ini"
        if ($LASTEXITCODE) { throw 'Offline install failed' }
        node --max-old-space-size=1024 node_modules/vite/bin/vite.js build
        if ($LASTEXITCODE) { throw 'Build failed' }
    }
    node "$PSScriptRoot/qa71.mjs"
    $code = $LASTEXITCODE
    if ($code -notin 0,2) { throw 'Incomplete run. See .local/replay and console.' }
    node "$PSScriptRoot/verify.mjs" --replay
    if ($LASTEXITCODE) { throw 'Incomplete or inconsistent evidence' }
    if ($code -eq 2) {
        Write-Warning 'Browser cases completed with product findings. See .local/replay/report.json.'
        exit 2
    }
} finally { Pop-Location }
