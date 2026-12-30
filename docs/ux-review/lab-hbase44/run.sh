#!/usr/bin/env bash
# Run under WSL as a normal user. Only the installed server libraries are on the server classpath.
set -euo pipefail
umask 077
[[ $# == 0 || ( $# == 1 && $1 == --unit ) ]] || exit 64
ulimit -c 0
here=$(cd "$(dirname "$0")" && pwd -P)
R=$(cd "$here/../../.." && pwd -P)
H=/home/qilin/bigdata/hbase-3.0.1
M=/mnt/d/service/maven/repo
[[ $(id -un) == qilin && -f "$H/lib/hbase-server-3.0.1.jar" ]]
work=$(mktemp -d /home/qilin/bdp-lab-hbase44.XXXXXXXX)
trap 'cd /home/qilin && [[ $(realpath "$work") == /home/qilin/bdp-lab-hbase44.???????? ]] && rm -r --one-file-system -- "$work" && test ! -e "$work" && echo "private run directory absent"' EXIT
cd "$work"
mkdir tmp server classes deps conf
env -i PATH=/usr/lib/jvm/java-17-openjdk-amd64/bin:/usr/bin:/bin LANG=C.UTF-8 HOME="$work" TMPDIR="$work/tmp" \
  R="$R" H="$H" M="$M" here="$here" mode="${1:-all}" \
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
E=$R/platform-data-explorer/src/main/java/com/bdp/explorer
common=$R/platform-common/src/main/java/com/bdp/common
cp44="$PWD/classes:$PWD/deps"
jar44() {
  local f="$M/$1/$2/$3/$2-$3.jar"
  test -f "$f" || { echo "missing $f"; exit 2; }
  cp44="$cp44:$f"
}
jar44 org/apache/hbase hbase-shaded-client 2.6.2
jar44 org/apache/htrace htrace-core4 4.1.0-incubating
jar44 org/apache/yetus audience-annotations 0.13.0
jar44 io/opentelemetry opentelemetry-api 1.15.0
jar44 io/opentelemetry opentelemetry-context 1.15.0
jar44 io/opentelemetry opentelemetry-semconv 1.15.0-alpha
jar44 org/apache/kafka kafka-clients 3.7.0
jar44 jakarta/persistence jakarta.persistence-api 3.1.0
jar44 jakarta/annotation jakarta.annotation-api 2.1.1
jar44 com/github/jsqlparser jsqlparser 4.9
jar44 org/apiguardian apiguardian-api 1.1.2
jar44 org/opentest4j opentest4j 1.3.0
for a in api engine; do jar44 org/junit/jupiter junit-jupiter-$a 5.10.5; done
for a in commons engine launcher; do jar44 org/junit/platform junit-platform-$a 1.10.5; done
jar44 org/apache/tomcat/embed tomcat-embed-core 10.1.31
jar44 com/fasterxml/jackson/datatype jackson-datatype-jsr310 2.17.2
jar44 org/hamcrest hamcrest 2.2
for a in commons observation; do jar44 io/micrometer micrometer-$a 1.13.6; done
for a in commons jpa; do jar44 org/springframework/data spring-data-$a 3.3.5; done
for a in context beans core jcl tx web webmvc aop expression test; do jar44 org/springframework spring-$a 6.1.14; done
for a in api simple; do jar44 org/slf4j slf4j-$a 2.0.16; done
for a in annotations core databind; do jar44 com/fasterxml/jackson/core jackson-$a 2.17.2; done
# Read only selected registry and controller dependencies. No project resources or application config.
for rel in cluster/service/ClusterService cluster/repository/BdpClusterRepository \
           cluster/context/EnvironmentContextResolver common/spi/plugin/ComponentPluginRegistry \
           cluster/repository/BdpEnvironmentRepository \
           common/security/RequirePermission common/api/ApiResponse \
           cluster/context/EnvironmentContext cluster/context/EnvironmentContextHolder \
           datasource/service/DatasourceService; do
  mkdir -p "deps/com/bdp/$(dirname "$rel")"
  cp "$R/platform-${rel%%/*}/target/classes/com/bdp/$rel.class" "deps/com/bdp/$rel.class"
done
mkdir -p deps/com/bdp/explorer/cluster
cp "$R"/platform-data-explorer/target/classes/com/bdp/explorer/cluster/ExplorerClusterRegistry*.class deps/com/bdp/explorer/cluster/
sources=(
 "$E"/hbase/{HBaseExplorerService,HBaseExplorerDtos,HBaseCellCodec,HBaseExplorerController,HBaseRowCursor,HBaseRowRange}.java
 "$E"/hbase/sql/{HBaseSqlExecutor,HBaseSqlTranslator,HBaseQueryPlan}.java
 "$E"/cluster/{ExplorerClientCache,HBaseClusterInfo,KafkaClusterInfo}.java
 "$R"/platform-cluster/src/main/java/com/bdp/cluster/connectivity/HBaseConfigurationFactory.java
 "$common"/security/{KeytabMaterializer,KafkaClientPropertiesFactory}.java
 "$common"/exception/BdpException.java
)
tests=("$R"/platform-data-explorer/src/test/java/com/bdp/explorer/hbase/{HBaseRowAccessTest,sql/HBaseRowPredicateTest,sql/HBaseSqlTranslatorTest}.java)
sha256sum "${sources[@]}" "${tests[@]}" "$here"/{Explorer44.java,Unit47.java,run.sh} "$H/lib/hbase-server-3.0.1.jar" \
 "$M/org/apache/hbase/hbase-shaded-client/2.6.2/hbase-shaded-client-2.6.2.jar" deps/com/bdp/{cluster/*,common/spi/plugin,common/security,common/api,datasource/service,explorer/cluster}/*.class > hashes
awk -F/ '{print substr($0,1,64),$NF}' hashes
javac -J-Xmx224m -parameters --release 17 -encoding UTF-8 -proc:none -cp "$cp44" -d classes "${sources[@]}" "${tests[@]}" "$here/Explorer44.java" "$here/Unit47.java"
sha256sum -c --quiet hashes
echo "compiled ${#sources[@]} platform sources"
java -Xmx160m -cp "$cp44" Unit47 com.bdp.explorer.hbase.{HBaseRowAccessTest,sql.HBaseRowPredicateTest,sql.HBaseSqlTranslatorTest}
if [[ $mode == --unit ]]; then exit 0; fi
python3 -I -B - <<'PY'
from pathlib import Path
from xml.etree import ElementTree as et
root=Path.cwd()/'server'
config={
 'hbase.cluster.distributed':'false','hbase.rootdir':(root/'data').as_uri(),
 'hbase.tmp.dir':root/'tmp','hbase.local.dir':root/'local','hadoop.tmp.dir':root/'hadoop',
 'hbase.zookeeper.quorum':'127.0.0.1','hbase.zookeeper.property.dataDir':root/'zk',
 'hbase.zookeeper.property.clientPort':34481,'zookeeper.znode.parent':'/lab44',
 'hbase.master.port':34400,'hbase.regionserver.port':34420,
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
HADOOP_USER_NAME=lab44server java -Xms160m -Xmx896m -Xss768k -XX:MaxDirectMemorySize=192m \
  -Duser.name=lab44server -Dhbase.log.dir="$PWD/server" -Dzookeeper.admin.enableServer=false \
  -cp "$PWD/conf:$H/lib/*:$H/lib/client-facing-thirdparty/*" \
  org.apache.hadoop.hbase.master.HMaster start >server.log 2>&1 &
server=$!
peak=0
sample44() {
  local rss
  rss=$(ps -e -o rss= 2>/dev/null | awk '{s+=$1}END{print s}')
  if ((rss>peak)); then peak=$rss; fi
  if ((rss>2700000)); then echo "RSS guard $rss KiB"; exit 3; fi
}
diag44() {
  grep -Ei 'ERROR|FATAL|Exception|Caused by:|initialized|ABORT' server.log | tail -16 | cut -c1-350 || true
}
for ((i=0;i<180;i++)); do
  sample44
  if ! kill -0 "$server" 2>/dev/null; then diag44; tail -6 server.log; exit 4; fi
  if grep -qi 'Master has completed initialization' server.log; then break; fi
  sleep .5
done
if ((i>=180)); then diag44; tail -8 server.log; exit 5; fi
grep -Ei 'Master has completed initialization|HBase Version' server.log | tail -3
ss -H -ltn | awk '{print "private listener", $4; if ($4 !~ /^127[.]0[.]0[.]1:(34400|34420|34481)$/) exit 1} END {if (NR!=3) exit 1}'
HADOOP_USER_NAME=lab44fixture java -Xms48m -Xmx288m -XX:MaxDirectMemorySize=96m \
  -Duser.name=lab44fixture -Dorg.slf4j.simpleLogger.defaultLogLevel=error \
  -cp "$cp44" Explorer44 >client.log 2>&1 &
client=$!
while kill -0 "$client" 2>/dev/null; do sample44; sleep .35; done
rc=0
wait "$client" || rc=$?
cat client.log
if ((rc)); then
  diag44
else
  for who in lab44fixture lab44reader; do
    grep -m1 "Connection from 127.0.0.1:.*ugi=$who .*service=ClientService" server.log
  done
fi
for ((i=0;i<160;i++)); do
  kill -0 "$server" 2>/dev/null || break
  sample44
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
if grep -q '^DIFF ' client.log; then echo "completed with semantic differences"; exit 2; fi
LAB
NS
