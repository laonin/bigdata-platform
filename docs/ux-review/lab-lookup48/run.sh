#!/usr/bin/env bash
# Run under WSL as a normal user. Only the installed server libraries are on the server classpath.
set -euo pipefail
umask 077
[[ $# == 0 || ( $# == 1 && ( $1 == --compile || $1 == --fence ) ) ]] || exit 64
ulimit -c 0
here=$(cd "$(dirname "$0")" && pwd -P)
R=$(cd "$here/../../.." && pwd -P)
H=/home/qilin/bigdata/hbase-3.0.1
M=/mnt/d/service/maven/repo
[[ $(id -un) == qilin && -f "$H/lib/hbase-server-3.0.1.jar" ]]
work=$(mktemp -d /home/qilin/bdp-lab-lookup48.XXXXXXXX)
trap 'cd /home/qilin && [[ $(realpath "$work") == /home/qilin/bdp-lab-lookup48.???????? ]] && rm -r --one-file-system -- "$work" && test ! -e "$work" && echo "private run directory absent"' EXIT
cd "$work"
mkdir tmp server classes deps conf
env -i PATH=/usr/lib/jvm/java-17-openjdk-amd64/bin:/usr/bin:/bin LANG=C.UTF-8 HOME="$work" TMPDIR="$work/tmp" \
  R="$R" H="$H" M="$M" here="$here" mode="${1:-fx}" \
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
java -Xmx48m -version
F=$R/platform-feature-center/src/main/java/com/bdp/feature
B=$R/flink-dynamic-runtime/src/main/java/com/bdp/flink
common=$R/platform-common/src/main/java/com/bdp/common
cp48="$PWD/classes:$PWD/deps"
jar48() {
  local f="$M/$1/$2/$3/$2-$3.jar"
  test -f "$f" || { echo "missing $f"; exit 2; }
  cp48="$cp48:$f"
}
jar48 org/apache/hbase hbase-shaded-client 2.6.2
jar48 org/apache/htrace htrace-core4 4.1.0-incubating
jar48 org/apache/yetus audience-annotations 0.13.0
jar48 io/opentelemetry opentelemetry-api 1.15.0
jar48 io/opentelemetry opentelemetry-context 1.15.0
jar48 io/opentelemetry opentelemetry-semconv 1.15.0-alpha
jar48 org/apache/groovy groovy 4.0.23
jar48 com/github/ben-manes/caffeine caffeine 3.1.8
jar48 jakarta/annotation jakarta.annotation-api 2.1.1
for a in context beans core jcl tx; do jar48 org/springframework spring-$a 6.1.14; done
for a in api simple; do jar48 org/slf4j slf4j-$a 2.0.16; done
for a in annotations core databind; do jar48 com/fasterxml/jackson/core jackson-$a 2.17.2; done
# Isolate the type signatures required by FeatureBindings and EnvironmentRequest.
for rel in cluster/context/EnvironmentContextResolver cluster/context/EnvironmentContext \
           datasource/service/DatasourceService; do
  mkdir -p "deps/com/bdp/$(dirname "$rel")"
  cp "$R/platform-${rel%%/*}/target/classes/com/bdp/$rel.class" "deps/com/bdp/$rel.class"
done
sources=(
 "$common"/domain/{ChangeKind,UnifiedEvent,BaselineNamespace,HBaseTableName}.java
 "$common"/dto/flink/ResolvedStorageSpecDto.java
 "$common"/security/KeytabMaterializer.java
 "$common"/exception/BdpException.java
 "$common"/spi/VerifiedDatasourceResolver.java
 "$common"/spi/{lookup,script,accumulator}/*.java
 "$B"/lookup/{HBaseConnectionPool,HBaseLookupProvider}.java
 "$B"/control/StorageIdentity.java
 "$B"/script/{GroovySandboxEngine,UnifiedEventRow}.java
 "$B"/accumulator/{TimeBucketWindowView,BuiltInAccumulators}.java
 "$F"/ai/dto/StructuredFeatureIntent.java
 "$F"/dto/{CoreLogicSummary,CrossSourceMetadataContext,FeatureDraftRequest,EnvironmentRequest}.java
 "$F"/service/{FeatureBindings,FeatureScriptGeneratorService}.java
)
entry=Lookup48
zkport=34881
if [[ $mode == --fence ]]; then
  # BaselineFenceLiveTest uses 127.0.0.1:2181 and /hbase in its own new network namespace.
  entry=Fence48
  zkport=2181
  jar48 jakarta/persistence jakarta.persistence-api 3.1.0
  jar48 org/springframework spring-jdbc 6.1.14
  for a in commons jpa; do jar48 org/springframework/data spring-data-$a 3.3.5; done
  jar48 org/apiguardian apiguardian-api 1.1.2
  jar48 org/opentest4j opentest4j 1.3.0
  for a in api engine; do jar48 org/junit/jupiter junit-jupiter-$a 5.10.5; done
  for a in commons engine launcher; do jar48 org/junit/platform junit-platform-$a 1.10.5; done
  jar48 org/mockito mockito-core 5.11.0
  for a in byte-buddy byte-buddy-agent; do jar48 net/bytebuddy "$a" 1.14.12; done
  jar48 org/objenesis objenesis 3.3
  # Mockito only needs type definitions. No application config or application classpath roots.
  mkdir -p types/com/bdp deps/mockito-extensions
  echo mock-maker-subclass > deps/mockito-extensions/org.mockito.plugins.MockMaker
  for module in common cluster datasource; do
    ln -s "$R/platform-$module/target/classes/com/bdp/$module" "types/com/bdp/$module"
  done
  cp48="$cp48:$PWD/types"
  sources+=(
    "$R"/platform-cluster/src/main/java/com/bdp/cluster/connectivity/{HBaseConfigurationFactory,DorisJdbcFactory}.java
    "$F"/service/{FeatureStorageAccessor,LiveFeatureStorageAccessor}.java
    "$R"/platform-feature-center/src/test/java/com/bdp/feature/BaselineFenceLiveTest.java
  )
fi
sha256sum "${sources[@]}" "$here/$entry.java" "$here/run.sh" "$H/lib/hbase-server-3.0.1.jar" \
 "$M/org/apache/hbase/hbase-shaded-client/2.6.2/hbase-shaded-client-2.6.2.jar" \
 "$M/org/apache/groovy/groovy/4.0.23/groovy-4.0.23.jar" deps/com/bdp/{cluster/context,datasource/service}/*.class > hashes
awk -F/ '{print substr($0,1,64),$NF}' hashes
javac -J-Xmx224m -parameters --release 17 -encoding UTF-8 -proc:none -cp "$cp48" -d classes "${sources[@]}" "$here/$entry.java"
sha256sum -c --quiet hashes
echo "compiled ${#sources[@]} repository sources and $entry"
if [[ $mode == --compile ]]; then exit 0; fi
python3 -I -B - <<'PY'
import os
from pathlib import Path
from xml.etree import ElementTree as et
root=Path.cwd()/'server'
config={
 'hbase.cluster.distributed':'false','hbase.rootdir':(root/'data').as_uri(),
 'hbase.tmp.dir':root/'tmp','hbase.local.dir':root/'local','hadoop.tmp.dir':root/'hadoop',
 'hbase.zookeeper.quorum':'127.0.0.1','hbase.zookeeper.property.dataDir':root/'zk',
 'hbase.zookeeper.property.clientPort':2181 if os.environ['mode']=='--fence' else 34881,
 'zookeeper.znode.parent':'/hbase' if os.environ['mode']=='--fence' else '/lab48',
 'hbase.master.port':34800,'hbase.regionserver.port':34820,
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
HADOOP_USER_NAME=lab48server java -Xms160m -Xmx896m -Xss768k -XX:MaxDirectMemorySize=192m \
  -Duser.name=lab48server -Dhbase.log.dir="$PWD/server" -Dzookeeper.admin.enableServer=false \
  -cp "$PWD/conf:$H/lib/*:$H/lib/client-facing-thirdparty/*" \
  org.apache.hadoop.hbase.master.HMaster start >server.log 2>&1 &
server=$!
peak=0
sample48() {
  local rss
  rss=$(ps -e -o rss= 2>/dev/null | awk '{s+=$1}END{print s}')
  if ((rss>peak)); then peak=$rss; fi
  if ((rss>2700000)); then echo "RSS guard $rss KiB"; exit 3; fi
}
diag48() {
  grep -Ei 'ERROR|FATAL|Exception|Caused by:|initialized|ABORT' server.log | tail -16 | cut -c1-350 || true
}
for ((i=0;i<180;i++)); do
  sample48
  if ! kill -0 "$server" 2>/dev/null; then diag48; tail -6 server.log; exit 4; fi
  if grep -qi 'Master has completed initialization' server.log; then break; fi
  sleep .5
done
if ((i>=180)); then diag48; tail -8 server.log; exit 5; fi
grep -Ei 'Master has completed initialization|HBase Version' server.log | tail -3
ss -H -ltn | awk -v zk="$zkport" '{print "private listener", $4; if ($4 != "127.0.0.1:" zk && $4 !~ /^127[.]0[.]0[.]1:(34800|34820)$/) exit 1} END {if (NR!=3) exit 1}'
HADOOP_USER_NAME=lab48fixture java -Xms48m -Xmx384m -XX:MaxDirectMemorySize=96m \
  -Duser.name=lab48fixture -Dorg.slf4j.simpleLogger.defaultLogLevel=error \
  -cp "$cp48" "$entry" >client.log 2>&1 &
client=$!
while kill -0 "$client" 2>/dev/null; do sample48; sleep .35; done
rc=0
wait "$client" || rc=$?
cat client.log
if [[ $mode == --fence ]]; then grep -E "Finished pid=.*(CreateTableProcedure|DeleteTableProcedure).*bdp_it_fence_" server.log | tail -4 || true; fi
if ((rc)); then
  diag48
else
  grep -m1 'Connection from 127.0.0.1:.*ugi=lab48fixture .*service=ClientService' server.log
fi
for ((i=0;i<160;i++)); do
  kill -0 "$server" 2>/dev/null || break
  sample48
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
echo 'source hashes unchanged'
((rc==0 && status==0)) || exit 1
LAB
NS
