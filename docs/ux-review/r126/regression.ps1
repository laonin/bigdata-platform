# Run the R113 assertions on the isolated dist built by the R107 runner.
# Use an untracked copy so R113 evidence, the original stub and its ports stay untouched.
$ErrorActionPreference='Stop'
$work=Join-Path $PSScriptRoot '../r83/.local'
if (!(Test-Path -LiteralPath "$work/ui/dist/index.html")) {throw 'Build the isolated UI first'}
$testRoot="$work/r126"
$scenario="$testRoot/docs/ux-review/r113/browser.mjs"
[IO.Directory]::CreateDirectory("$testRoot/docs/ux-review/r113") | Out-Null
[IO.Directory]::CreateDirectory("$testRoot/docs/ux-review/r107") | Out-Null
[IO.Directory]::CreateDirectory("$testRoot/platform-ui/tests") | Out-Null
Copy-Item -LiteralPath "$PSScriptRoot/lab.mjs" -Destination "$testRoot/docs/ux-review/r107/lab.mjs"
Copy-Item -LiteralPath "$PSScriptRoot/../../../platform-ui/tests/cluster-actions.browser.mjs" -Destination "$testRoot/platform-ui/tests/"
$source=Get-Content -LiteralPath "$PSScriptRoot/../r113/browser.mjs" -Encoding utf8 -Raw
$stub="state.save=body=>({json:{success:true,data:{...body,id:11,status:'ACTIVE',physicalClusterId:'mock-id'}}});"
if (!$source.Contains($stub)) {throw 'Review the R113 response fixture before replay'}
# R113 simulated no readback. Return the new revision and persist it in the GET fixture.
$updated=@"
state.save=(body,row)=>{
    state.current={...row,...body,optVersion:8,configVersion:4,status:'ACTIVE'};
    return {json:{success:true,data:state.current}};
  };
"@
[IO.File]::WriteAllText($scenario,$source.Replace($stub,$updated),[Text.UTF8Encoding]::new($false))
$env:R113_STATIC_ORIGIN=''
& "$PSScriptRoot/../r107/run.ps1" -Phase after -SkipBuild -Scenario $scenario
exit $LASTEXITCODE
