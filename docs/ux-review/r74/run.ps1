# PowerShell 7. Build only an allowlisted copy. Never run Vite dev/preview.
param(
    [switch]$Baseline,
    [string]$Qa71,
    [string]$Playwright = "$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
if (!$Qa71) { $Qa71 = "$root/../bdp-r71-qa/docs/ux-review/independent-qa71/qa71.mjs" }
$qa = (Resolve-Path -LiteralPath $Qa71).Path
$run = Join-Path $PSScriptRoot ('.local/' + [guid]::NewGuid().ToString('N'))
$ui = New-Item -ItemType Directory -Path "$run/.local/ui"
Write-Host "Isolated run $run"
Copy-Item -LiteralPath $qa -Destination "$run/qa71.mjs"
if ((Get-FileHash "$run/qa71.mjs").Hash -ne 'ED2BF83AA762C7C7D4EB3809DD3BACC1937F3733CFC6DFBCE9B55FC58EF92A40') {
    throw 'Unexpected QA71 source. Check revision and line endings.'
}
$env:BDP_PW = (Resolve-Path -LiteralPath $Playwright).Path
if (!(Test-Path "$env:BDP_PW/package.json")) { throw 'Playwright 1.51.1 required' }
$proc = Get-Process -Id $PID
$proc.PriorityClass = 'BelowNormal'
$proc.ProcessorAffinity = 3
$env:npm_config_userconfig = (New-Item -ItemType File "$run/empty-user").FullName
$env:npm_config_globalconfig = (New-Item -ItemType File "$run/empty-global").FullName
$env:npm_config_offline = 'true'
$env:npm_config_update_notifier = 'false'
$inputs = @('src','index.html','package.json','package-lock.json','vite.config.ts','tsconfig.json',
    'tailwind.config.js','postcss.config.js','tests/access.test.mjs','tests/review-contracts.test.mjs')
if ($Baseline) {
    git -C $root archive --format=tar -o "$run/base.tar" '57c2319:platform-ui' -- @inputs
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
    tar.exe -xf "$run/base.tar" -C $ui.FullName
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
} else {
    New-Item -ItemType Directory "$($ui.FullName)/tests" | Out-Null
    foreach ($item in $inputs) {
        Copy-Item -LiteralPath "$root/platform-ui/$item" -Destination "$($ui.FullName)/$item" -Recurse
    }
}
Set-Location $ui.FullName
npm.cmd ci --offline --ignore-scripts --no-fund --no-audit
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node node_modules/typescript/bin/tsc
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node --test tests/access.test.mjs
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node --test --test-name-pattern='^(launch sends|Application form|disabled or deleted environment|job binding|all four locale|new job codes)' tests/review-contracts.test.mjs
if ($LASTEXITCODE) { exit $LASTEXITCODE }
node node_modules/vite/bin/vite.js build
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Set-Location $run
node qa71.mjs
if ($LASTEXITCODE -or $Baseline) { exit $LASTEXITCODE }
node "$PSScriptRoot/state.mjs"
exit $LASTEXITCODE
