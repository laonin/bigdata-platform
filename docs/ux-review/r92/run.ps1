param(
  [ValidateSet('before','after')][string]$Phase='after',
  [string]$Revision,
  [switch]$SkipBuild,
  [string]$Scenario="$PSScriptRoot/browser.mjs"
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot/../../..").Path
$lab=(Resolve-Path "$PSScriptRoot/../r83").Path
& "$lab/run.ps1" -Phase $Phase -Revision $Revision -Scenario $Scenario -SkipBuild:$SkipBuild
if ($LASTEXITCODE) {exit $LASTEXITCODE}
Set-Location "$lab/.local/ui"
foreach ($test in 'integration','stream-library') {
  Copy-Item -LiteralPath "$root/platform-ui/tests/$test.test.mjs" -Destination tests
}
node --test --test-concurrency=1 tests/integration.test.mjs tests/stream-library.test.mjs
exit $LASTEXITCODE
