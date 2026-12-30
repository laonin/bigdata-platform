param(
  [ValidateSet('before','after')][string]$Phase='after',
  [string]$Revision,
  [switch]$SkipBuild,
  [switch]$RegressionOnly
)
$ErrorActionPreference='Stop'
$lab=(Resolve-Path "$PSScriptRoot/../r83").Path
if (!$RegressionOnly) {
  & "$lab/run.ps1" -Phase $Phase -Revision $Revision -Scenario "$PSScriptRoot/detail.mjs" -SkipBuild:$SkipBuild
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
}
if ($Phase -eq 'after') {
  # Re-run R83 against this same dist after stopping the first isolated server.
  # Write a separate report so R83's evidence remains unchanged.
  $copy=[IO.Directory]::CreateDirectory("$lab/.local/regression").FullName
  Copy-Item -LiteralPath "$lab/create.mjs","$lab/lab.mjs" -Destination $copy
  & "$lab/run.ps1" -Phase after -Scenario "$copy/create.mjs" -SkipBuild
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  Copy-Item -LiteralPath "$copy/evidence/after.json" -Destination "$PSScriptRoot/evidence/r83-regression.json"
  Get-ChildItem -LiteralPath "$copy/evidence" -Filter '*.png' -File | Copy-Item -Destination "$PSScriptRoot/evidence"
  Set-Location "$lab/.local/ui"
  node --test --test-name-pattern='^source selection stays pinned' "$lab/.local/ui/tests/review-contracts.test.mjs"
  exit $LASTEXITCODE
}
