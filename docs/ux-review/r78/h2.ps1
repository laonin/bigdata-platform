param([switch]$Suite, [switch]$Baseline)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = '<TOOL_ROOT>/jdk/jdk-17.0.10'
$env:MAVEN_OPTS = '-Xmx384m -XX:ActiveProcessorCount=2'
(Get-Process -Id $PID).PriorityClass = 'BelowNormal'
$local = [IO.Directory]::CreateDirectory("$PSScriptRoot/.local").FullName
$settings = "$local/settings.xml"
Set-Content -LiteralPath $settings -Encoding ascii -Value '<settings><offline>true</offline><mirrors><mirror><id>aliyunmaven</id><mirrorOf>*</mirrorOf><url>file:///unused</url></mirror></mirrors></settings>'
$test = 'DatasourceMultiEnvIntegrationTest'
if (!$Suite) { $test += '#catalogIsolatesOnlyMissingDorisUsername' }
Set-Location "$PSScriptRoot/../../.."
if ($Baseline) {
    $scratch = New-Item -ItemType Directory -Path "$local/red-$([IO.Path]::GetRandomFileName())"
    git archive -o "$($scratch.FullName)/base.tar" 9f5a4bc -- pom.xml '*/pom.xml' platform-common/src/main/java platform-cluster/src/main/java platform-datasource/src/main/java platform-datasource/src/test/java 'platform-server/src/main/resources/db/migration/V[1-4]__*.sql'
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
    tar.exe -xf "$($scratch.FullName)/base.tar" -C $scratch.FullName
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
    $fixture = 'platform-datasource/src/test/java/com/bdp/datasource/DatasourceMultiEnvIntegrationTest.java'
    Copy-Item -LiteralPath $fixture -Destination "$($scratch.FullName)/$fixture"
    Set-Location $scratch.FullName
}
mvn.cmd -o -B -gs $settings -s $settings '-Dmaven.repo.local=<TOOL_ROOT>/maven/repo' -pl platform-datasource -am "-Dtest=$test" '-DargLine=-XX:ActiveProcessorCount=2 -Xmx384m' '-Dsurefire.failIfNoSpecifiedTests=false' test
exit $LASTEXITCODE
