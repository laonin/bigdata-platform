param(
  [ValidateSet('before','after')][string]$Phase='after',
  [string]$Revision,
  [switch]$BuildOnly,
  [switch]$SkipBuild,
  [string]$Scenario="$PSScriptRoot/browser.mjs"
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot/../../..").Path
$work=[IO.Directory]::CreateDirectory("$PSScriptRoot/../r83/.local").FullName
$ui=[IO.Directory]::CreateDirectory("$work/ui").FullName
$env:BDP_PW="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
$proc=Get-Process -Id $PID
$proc.PriorityClass='BelowNormal'
if ([Environment]::ProcessorCount -ge 12) { $proc.ProcessorAffinity=3072 }
elseif ([Environment]::ProcessorCount -ge 2) { $proc.ProcessorAffinity=3 }
Set-Location $ui
if (!$SkipBuild) {
  $env:npm_config_offline='true'
  $env:npm_config_update_notifier='false'
  $env:npm_config_userconfig="$work/user-empty"
  $env:npm_config_globalconfig="$work/global-empty"
  Set-Content -Encoding ascii $env:npm_config_userconfig ''
  Set-Content -Encoding ascii $env:npm_config_globalconfig ''
  $inputs=@('src','index.html','package.json','package-lock.json','vite.config.ts','tsconfig.json',
    'tailwind.config.js','postcss.config.js','tests/access.test.mjs','tests/offline.test.mjs','tests/review-contracts.test.mjs')
  if ($Revision) {
    git -C $root archive --format=tar -o "$work/src.tar" "${Revision}:platform-ui" -- @inputs
    if ($LASTEXITCODE) {exit $LASTEXITCODE}
    tar.exe -xf "$work/src.tar" -C $ui
    if ($LASTEXITCODE) {exit $LASTEXITCODE}
  } else {
    [IO.Directory]::CreateDirectory("$ui/tests") | Out-Null
    foreach ($item in $inputs) {
      if ($item -eq 'src') {Copy-Item -LiteralPath "$root/platform-ui/src" -Destination $ui -Recurse -Force}
      else {Copy-Item -LiteralPath "$root/platform-ui/$item" -Destination "$ui/$item"}
    }
  }
  if (!(Test-Path node_modules/typescript/bin/tsc)) {
    npm.cmd ci --offline --ignore-scripts --no-fund --no-audit
    if ($LASTEXITCODE) {exit $LASTEXITCODE}
  }
  node node_modules/typescript/bin/tsc
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  node --test tests/access.test.mjs
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  node --test --test-name-pattern='^(launch sends|Application form|disabled or deleted environment|job binding|all four locale|new job codes)' tests/review-contracts.test.mjs
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  node --test --test-name-pattern='^registry keeps reference visibility' tests/offline.test.mjs
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  node node_modules/vite/bin/vite.js build --logLevel warn
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
}
if (!$BuildOnly) {node $Scenario $Phase}
exit $LASTEXITCODE
