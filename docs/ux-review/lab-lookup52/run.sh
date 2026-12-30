#!/usr/bin/env bash
# Run under WSL as a normal user. Only the installed server libraries are on the server classpath.
set -euo pipefail
umask 077
[[ $# -le 1 && ${1:---current} =~ ^--(original|current|compile|parity|parity-check|export)$ ]] || exit 64
ulimit -c 0
here=$(cd "$(dirname "$0")" && pwd -P)
R=$(cd "$here/../../.." && pwd -P)
H=/home/qilin/bigdata/hbase-3.0.1
M=/mnt/d/service/maven/repo
[[ $(id -un) == qilin && -f "$H/lib/hbase-server-3.0.1.jar" ]]
work=$(mktemp -d /home/qilin/bdp-lab-lookup52.XXXXXXXX)
trap 'cd /home/qilin && [[ $(realpath "$work") == /home/qilin/bdp-lab-lookup52.???????? ]] && rm -r --one-file-system -- "$work" && test ! -e "$work" && echo "private run directory absent"' EXIT
cd "$work"
mkdir tmp server classes deps conf
env -i PATH=/usr/lib/jvm/java-17-openjdk-amd64/bin:/usr/bin:/bin LANG=C.UTF-8 HOME="$work" TMPDIR="$work/tmp" \
  R="$R" H="$H" M="$M" here="$here" mode="${1:---current}" \
  nice -n 15 taskset -c 2,3 timeout -k 8 195 \
  unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash -eu <<'NS'
mount --bind "$PWD/tmp" /tmp
ip link set lo up
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu <<'LAB'
set -o pipefail
[[ $$ == 1 && $UID != 0 && $(ip -o link | wc -l) == 1 && -z "$(ip route show default)" ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ip -br addr
grep -E '^(Uid|CapEff|Cpus_allowed_list):' /proc/self/status
printf '127.0.0.1 localhost %s\n' "$(hostname)" > hosts
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:-UsePerfData -XX:+UseSerialGC -Duser.home=$PWD -Djava.io.tmpdir=$PWD/tmp -Djava.net.preferIPv4Stack=true -Djdk.net.hosts.file=$PWD/hosts"
java -Xmx52m -version
# Compare the integrated implementation with the source used for the R51 build.
mkdir source
for module in platform-common platform-cluster platform-datasource platform-feature-center flink-dynamic-runtime; do
  mkdir -p "source/$module/src/main"
  cp -r "$R/$module/src/main/java" "source/$module/src/main/"
done
testfile=platform-feature-center/src/test/java/com/bdp/feature/service/FxQualifierTest.java
if [[ $mode != --original ]]; then
  mkdir -p "source/$(dirname "$testfile")"
  cp "$R/$testfile" "source/$testfile"
else
  base=a291fd3cbfa2c7250dfe4be3a23c6e98a92f00e7
  db="$R/.git"
  # Windows linked worktrees contain a drive-letter gitdir that Linux Git cannot resolve.
  if [[ -f "$db" && -d "$R/../bigdata-platform/.git/objects" ]]; then
    db="$R/../bigdata-platform/.git"
  fi
  for file in ai/service/StructuredIntentValidator dto/FeatureDraftRequest service/{FeatureBindings,FeatureOnboardingService,FeatureScriptGeneratorService}; do
    path=platform-feature-center/src/main/java/com/bdp/feature/$file.java
    git --git-dir="$db" show "$base:$path" > "source/$path"
  done
fi
python3 -I -B - <<'NORMALIZE'
from pathlib import Path
for f in Path('source/platform-feature-center').rglob('*.java'):
    raw=f.read_bytes()
    if b'\r\n' in raw:
        f.write_bytes(raw.replace(b'\r\n',b'\n'))
NORMALIZE
fixed=true
if [[ $mode == --original ]]; then fixed=false; fi
echo "mode=$mode candidate=$fixed"
F=$PWD/source/platform-feature-center/src/main/java/com/bdp/feature
sp=$(printf '%s:' source/platform-{cluster,datasource,common,feature-center}/src/main/java source/flink-dynamic-runtime/src/main/java)
entry=Lookup52
zkport=35281
cp52="$PWD/classes:$PWD/deps"
jar52() {
  local f="$M/$1/$2/$3/$2-$3.jar"
  test -f "$f" || { echo "missing $f"; exit 2; }
  cp52="$cp52:$f"
}
jar52 org/apache/hbase hbase-shaded-client 2.6.2
jar52 org/apache/htrace htrace-core4 4.1.0-incubating
jar52 org/apache/yetus audience-annotations 0.13.0
jar52 io/opentelemetry opentelemetry-api 1.15.0
jar52 io/opentelemetry opentelemetry-context 1.15.0
jar52 io/opentelemetry opentelemetry-semconv 1.15.0-alpha
jar52 org/apache/groovy groovy 4.0.23
jar52 com/github/ben-manes/caffeine caffeine 3.1.8
jar52 jakarta/annotation jakarta.annotation-api 2.1.1
for a in context beans core jcl tx; do jar52 org/springframework spring-$a 6.1.14; done
for a in api simple; do jar52 org/slf4j slf4j-$a 2.0.16; done
for a in annotations core databind; do jar52 com/fasterxml/jackson/core jackson-$a 2.17.2; done
jar52 jakarta/persistence jakarta.persistence-api 3.1.0
jar52 org/springframework spring-jdbc 6.1.14
for a in commons jpa; do jar52 org/springframework/data spring-data-$a 3.3.5; done
jar52 org/mockito mockito-core 5.11.0
for a in byte-buddy byte-buddy-agent; do jar52 net/bytebuddy "$a" 1.14.12; done
jar52 org/objenesis objenesis 3.3
jar52 com/h2database h2 2.2.224
jar52 org/apache/kafka kafka-clients 3.7.0
jar52 org/apache/tomcat/embed tomcat-embed-core 10.1.31
for a in web webmvc aop expression; do jar52 org/springframework spring-$a 6.1.14; done
for a in spring-boot spring-boot-autoconfigure; do jar52 org/springframework/boot "$a" 3.3.5; done
jar52 org/apiguardian apiguardian-api 1.1.2
jar52 org/opentest4j opentest4j 1.3.0
for a in api engine; do jar52 org/junit/jupiter junit-jupiter-$a 5.10.5; done
for a in commons engine launcher; do jar52 org/junit/platform junit-platform-$a 1.10.5; done
mkdir -p deps/mockito-extensions
echo mock-maker-subclass > deps/mockito-extensions/org.mockito.plugins.MockMaker

sources=("$F"/service/{FeatureScriptGeneratorService,FeatureOnboardingService,FeatureInspectionService,FeatureBindings,CrossSourceMetadataRetriever}.java
 "$F"/dto/FeatureDraftRequest.java "$F"/ai/service/StructuredIntentValidator.java "$here/$entry.java")
if [[ $mode == --parity || $mode == --parity-check || $mode == --export ]]; then
  entry=LookupParity
  sources+=("$here/$entry.java")
fi
if [[ $mode == --parity-check ]]; then export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Dlab.enforce=true"; fi
if [[ $fixed == true ]]; then
cat > RunFxTests.java <<'JUNIT'
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

public class RunFxTests {
    public static void main(String[] args) {
        var tests = LauncherDiscoveryRequestBuilder.request()
            .selectors(selectClass("com.bdp.feature.service.FxQualifierTest")).build();
        var report = new SummaryGeneratingListener();
        LauncherFactory.create().execute(tests, report);
        var summary = report.getSummary();
        var out = new java.io.PrintWriter(System.out, true);
        summary.printTo(out);
        summary.printFailuresTo(out);
        if (summary.getTestsSucceededCount()==0 || summary.getTotalFailureCount()!=0) System.exit(1);
    }
}
JUNIT
  sources+=("source/$testfile" RunFxTests.java)
fi
sha256sum "${sources[@]}" "$here/run.sh" "$H/lib/hbase-server-3.0.1.jar" \
 "$M/org/apache/hbase/hbase-shaded-client/2.6.2/hbase-shaded-client-2.6.2.jar" \
 "$M/com/h2database/h2/2.2.224/h2-2.2.224.jar" "$M/org/apache/groovy/groovy/4.0.23/groovy-4.0.23.jar" > hashes
awk -F/ '{print substr($0,1,64),$NF}' hashes
javac -J-Xmx384m -parameters --release 17 -encoding UTF-8 -proc:none -sourcepath "${sp%:}" -cp "$cp52" -d classes "${sources[@]}"
sha256sum -c --quiet hashes
echo "private javac complete"
if [[ $mode == --export ]]; then
  java -Xmx288m -Dlab.fixed=true -cp "$cp52" LookupParity --export
  exit 0
fi
if [[ $fixed == true ]]; then java -Xmx288m -cp "$cp52" RunFxTests; fi
if [[ $mode == --compile ]]; then exit 0; fi
python3 -I -B - <<'PY'
from pathlib import Path
from xml.etree import ElementTree as et
root=Path.cwd()/'server'
config={
 'hbase.cluster.distributed':'false','hbase.rootdir':(root/'data').as_uri(),
 'hbase.tmp.dir':root/'tmp','hbase.local.dir':root/'local','hadoop.tmp.dir':root/'hadoop',
 'hbase.zookeeper.quorum':'127.0.0.1','hbase.zookeeper.property.dataDir':root/'zk',
 'hbase.zookeeper.property.clientPort':35281,
 'zookeeper.znode.parent':'/lab52',
 'hbase.master.port':35200,'hbase.regionserver.port':35220,
 'hbase.master.info.port':-1,'hbase.regionserver.info.port':-1,
 'hbase.master.ipc.address':'127.0.0.1','hbase.regionserver.ipc.address':'127.0.0.1',
 'hbase.master.hostname':'localhost','hbase.unsafe.regionserver.hostname':'localhost',
 'hbase.regionserver.handler.count':4,'hbase.master.handler.count':4,
 'hbase.regionserver.metahandler.count':2,'hbase.master.procedure.threads':4,
 'hbase.regionserver.global.memstore.size':'0.2','hfile.block.cache.size':'0.15'}
tree=et.Element('configuration')
for name,val in config.items():
    prop=et.SubElement(tree,'property')
    et.SubElement(prop,'name').text=name
    et.SubElement(prop,'value').text=str(val)
et.ElementTree(tree).write('conf/hbase-site.xml',encoding='utf-8')
PY
cat > conf/log4j2.xml <<'XML'
<Configuration><Appenders><Console name="out"><PatternLayout pattern="%p %c{1} %m%n"/></Console></Appenders>
<Loggers><Root level="info"><AppenderRef ref="out"/></Root></Loggers></Configuration>
XML
HADOOP_USER_NAME=lab52server java -Xms160m -Xmx896m -Xss768k -XX:MaxDirectMemorySize=192m \
  -Duser.name=lab52server -Dhbase.log.dir="$PWD/server" -Dzookeeper.admin.enableServer=false \
  -cp "$PWD/conf:$H/lib/*:$H/lib/client-facing-thirdparty/*" \
  org.apache.hadoop.hbase.master.HMaster start >server.log 2>&1 &
server=$!
peak=0
sample52() {
  local rss
  rss=$(ps -e -o rss= 2>/dev/null | awk '{s+=$1}END{print s}')
  if ((rss>peak)); then peak=$rss; fi
  if ((rss>2700000)); then echo "RSS guard $rss KiB"; exit 3; fi
}
diag52() {
  grep -Ei 'ERROR|FATAL|Exception|Caused by:|initialized|ABORT' server.log | tail -16 | cut -c1-350 || true
}
for ((i=0;i<180;i++)); do
  sample52
  if ! kill -0 "$server" 2>/dev/null; then diag52; tail -6 server.log; exit 4; fi
  if grep -qi 'Master has completed initialization' server.log; then break; fi
  sleep .5
done
if ((i>=180)); then diag52; tail -8 server.log; exit 5; fi
grep -Ei 'Master has completed initialization|HBase Version' server.log | tail -3
ss -H -ltn | awk -v zk="$zkport" '{print "private listener", $4; if ($4 != "127.0.0.1:" zk && $4 !~ /^127[.]0[.]0[.]1:(35200|35220)$/) exit 1} END {if (NR!=3) exit 1}'
HADOOP_USER_NAME=lab52fixture java -Xms52m -Xmx384m -XX:MaxDirectMemorySize=96m \
  -Duser.name=lab52fixture -Dorg.slf4j.simpleLogger.defaultLogLevel=error \
  -Dlab.fixed="$fixed" -cp "$cp52" "$entry" >client.log 2>&1 &
client=$!
while kill -0 "$client" 2>/dev/null; do sample52; sleep .35; done
rc=0
wait "$client" || rc=$?
cat client.log
if ((rc)); then
  diag52
else
  grep -m1 'Connection from 127.0.0.1:.*ugi=lab52fixture .*service=ClientService' server.log
fi
for ((i=0;i<160;i++)); do
  kill -0 "$server" 2>/dev/null || break
  sample52
  sleep .5
done
grep -E 'Cluster shutdown|Stopping server on|Shutdown MiniZK|^ERROR |exiting with|non-daemon' server.log | tail -12 | cut -c1-200 || true
if kill -0 "$server" 2>/dev/null; then tail -8 server.log; kill -TERM "$server"; rc=6; fi
status=0
wait "$server" || status=$?
echo "server exit=$status client status=$rc peak sampled RSS=$peak KiB"
test -z "$(ss -H -ltn)"
echo 'no listeners remain in lab namespace'
sha256sum -c --quiet hashes
echo 'private source hashes unchanged'
((rc==0 && status==0)) || exit 1
LAB
NS
