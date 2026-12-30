param([switch]$ReusePackages)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$local = [IO.Directory]::CreateDirectory("$PSScriptRoot/.local").FullName
$ui = [IO.Directory]::CreateDirectory("$local/ui").FullName
$proc = Get-Process -Id $PID
$proc.PriorityClass = 'BelowNormal'
$proc.ProcessorAffinity = 3
$env:BDP_PW = "$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
$env:npm_config_userconfig = "$local/empty-user"
$env:npm_config_globalconfig = "$local/empty-global"
$env:npm_config_offline = 'true'
$env:npm_config_update_notifier = 'false'
Set-Location $ui
foreach ($item in 'index.html','package.json','package-lock.json','vite.config.ts','tsconfig.json','tailwind.config.js','postcss.config.js') {
    Copy-Item -LiteralPath "$root/platform-ui/$item" -Destination $ui
}
if (!$ReusePackages) {
    Set-Content -Encoding ascii $env:npm_config_userconfig ''
    Set-Content -Encoding ascii $env:npm_config_globalconfig ''
    npm.cmd ci --offline --ignore-scripts --no-fund --no-audit
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
}
Copy-Item -LiteralPath "$root/platform-ui/src" -Destination $ui -Recurse -Force
node node_modules/typescript/bin/tsc
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node node_modules/vite/bin/vite.js build
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node "$PSScriptRoot/catalog.mjs"
exit $LASTEXITCODE
