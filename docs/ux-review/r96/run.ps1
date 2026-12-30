param(
  [ValidateSet('before','after')][string]$Phase='after',
  [string]$Revision,
  [switch]$SkipBuild
)
$ErrorActionPreference='Stop'
& "$PSScriptRoot/../r92/run.ps1" -Phase $Phase -Revision $Revision -Scenario "$PSScriptRoot/browser.mjs" -SkipBuild:$SkipBuild
if ($LASTEXITCODE) {exit $LASTEXITCODE}
if ($Phase -eq 'after') {
  # Reuse the new build and restart the isolated UI without replacing R92 evidence.
  $replay=[IO.Directory]::CreateDirectory("$PSScriptRoot/../r83/.local/r92").FullName
  Copy-Item -LiteralPath "$PSScriptRoot/../r92/browser.mjs","$PSScriptRoot/../r92/lab.mjs" -Destination $replay
  & "$PSScriptRoot/../r83/run.ps1" -Phase after -SkipBuild -Scenario "$replay/browser.mjs"
  if ($LASTEXITCODE) {exit $LASTEXITCODE}
  $out=[IO.Directory]::CreateDirectory("$PSScriptRoot/regression").FullName
  Get-ChildItem -LiteralPath "$replay/evidence" -File | Copy-Item -Destination $out
}
