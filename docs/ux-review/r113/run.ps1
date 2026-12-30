param(
  [ValidateSet('before','after')][string]$Phase='after',
  [string]$Revision,
  [string]$StaticOrigin,
  [switch]$BuildOnly,
  [switch]$SkipBuild
)
$ErrorActionPreference='Stop'
$env:R113_STATIC_ORIGIN=$StaticOrigin
if ($StaticOrigin) {
  if ($BuildOnly -or $Revision -or $Phase -ne 'after') {throw 'StaticOrigin requires an after run without a build.'}
  $SkipBuild=$true
}
if ($Phase -eq 'before' -and !$Revision) { $Revision='9953fbec2fec402d6c62799af86bcac244862c36' }
& "$PSScriptRoot/../r107/run.ps1" -Phase $Phase -Revision $Revision -BuildOnly:$BuildOnly -SkipBuild:$SkipBuild -Scenario "$PSScriptRoot/browser.mjs"
exit $LASTEXITCODE
