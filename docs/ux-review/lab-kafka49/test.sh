#!/bin/bash
set -euo pipefail
[[ $$ == 1 && $LAB_K49 == 1 && $PWD == "$HOME" && $(ip -o link | wc -l) == 1 && -z $(ip route show default) ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ip -br a
grep Cpus_allowed_list /proc/self/status
date -u
echo "127.0.0.1 localhost $(hostname)" >hosts
java -version
base=(-XX:ActiveProcessorCount=1 -XX:+UseSerialGC -XX:ReservedCodeCacheSize=64m -Xms48m -Xss512k
  -Duser.home="$HOME" -Djava.io.tmpdir="$TMPDIR" -Djdk.net.hosts.file="$PWD/hosts"
  -Dlog4j2.configurationFile="file:$PWD/log4j2.xml")
echo '<Configuration><Appenders><Console name="C"><PatternLayout pattern="%p %c{1} %m%n"/></Console></Appenders><Loggers><Root level="error"><AppenderRef ref="C"/></Root></Loggers></Configuration>' >log4j2.xml
E="$R/platform-data-explorer/src/main/java/com/bdp/explorer"
C="$R/platform-common/src/main/java/com/bdp/common"
sources=("$E/kafka"/{KafkaExplorerService,KafkaMessageDecoder,KafkaExplorerDtos,KafkaBrowsePage}.java
 "$E/cluster/ExplorerClientCache.java" "$C/security"/{KeytabMaterializer,KafkaClientPropertiesFactory}.java
 "$C/exception/BdpException.java" "$here"/{ExplorerClusterRegistry,HBaseConfigurationFactory,MaintenanceGateService,Explorer49}.java)
for a in context beans core jcl tx; do cp "$M/org/springframework/spring-$a/6.1.14/spring-$a-6.1.14.jar" lib/; done
for a in core databind annotations; do cp "$M/com/fasterxml/jackson/core/jackson-$a/2.17.2/jackson-$a-2.17.2.jar" lib/; done
cp "$M"/jakarta/annotation/jakarta.annotation-api/2.1.1/*.jar "$M"/org/slf4j/{slf4j-api,slf4j-simple}/2.0.16/*.jar lib/
cp "$M"/org/apache/kafka/kafka-clients/3.8.0/kafka-clients-3.8.0.jar lib/
cp "$M"/com/github/luben/zstd-jni/1.5.6-3/zstd-jni-1.5.6-3.jar "$M"/org/lz4/lz4-java/1.8.0/lz4-java-1.8.0.jar "$M"/org/xerial/snappy/snappy-java/1.1.10.5/snappy-java-1.1.10.5.jar lib/
CP="classes:lib/*"
sha256sum "${sources[@]}" > hashes
awk -F/ '/KafkaExplorerService|KafkaBrowsePage|KafkaExplorerDtos|ExplorerClientCache|KafkaMessageDecoder/{print substr($0,1,64),$NF}' hashes
javac -J-XX:ActiveProcessorCount=1 -J-Xmx220m -J-XX:+UseSerialGC -encoding UTF-8 --release 17 -proc:none -cp "$CP" -d classes "${sources[@]}"
if [[ $MODE == unit || $MODE == r51 ]]; then
  tests=("$R"/platform-data-explorer/src/test/java/com/bdp/explorer/kafka/{KafkaMessageDecoderTest,KafkaBrowsePageTest}.java "$here/Tests51.java")
  sha256sum "${tests[@]}" >> hashes
  mkdir junit
  for a in engine api; do cp "$M/org/junit/jupiter/junit-jupiter-$a/5.10.5/junit-jupiter-$a-5.10.5.jar" junit/; done
  for a in commons engine launcher; do cp "$M/org/junit/platform/junit-platform-$a/1.10.5/junit-platform-$a-1.10.5.jar" junit/; done
  cp "$M"/org/opentest4j/opentest4j/1.3.0/opentest4j-1.3.0.jar "$M"/org/apiguardian/apiguardian-api/1.1.2/apiguardian-api-1.1.2.jar junit/
  javac -J-XX:ActiveProcessorCount=1 -J-Xmx180m -J-XX:+UseSerialGC -encoding UTF-8 --release 17 -proc:none -cp "$CP:junit/*" -d classes "${tests[@]}"
  java "${base[@]}" -Xmx210m -cp "$CP:junit/*" Tests51
  sha256sum -c --quiet hashes
  if [[ $MODE == unit ]]; then exit 0; fi
fi
if [[ $MODE == flink ]]; then source "$here/flink.sh"; fi
sha256sum -c --quiet hashes
cd keys
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=ca49 -addext basicConstraints=critical,CA:TRUE -keyout ca.key -out ca.crt 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj /CN=localhost -keyout broker.key -out broker.csr 2>/dev/null
printf 'extendedKeyUsage=serverAuth,clientAuth\nsubjectAltName=IP:127.0.0.1,DNS:localhost\n' > ext
openssl x509 -req -days 1 -in broker.csr -CA ca.crt -CAkey ca.key -CAcreateserial -extfile ext -out broker.crt
openssl verify -verify_ip 127.0.0.1 -CAfile ca.crt broker.crt
cat broker.key broker.crt ca.crt >node.pem
cd ..
cat >broker.properties <<EOF
process.roles=broker,controller
node.id=1
controller.quorum.bootstrap.servers=127.0.0.1:19049
listeners=BROKER://127.0.0.1:19048,CONTROLLER://127.0.0.1:19049
advertised.listeners=BROKER://127.0.0.1:19048
controller.listener.names=CONTROLLER
inter.broker.listener.name=BROKER
listener.security.protocol.map=BROKER:SSL,CONTROLLER:SSL
ssl.keystore.type=PEM
ssl.keystore.location=$PWD/keys/node.pem
ssl.truststore.type=PEM
ssl.truststore.location=$PWD/keys/ca.crt
ssl.endpoint.identification.algorithm=https
log.dirs=$PWD/logs
auto.create.topics.enable=false
offsets.topic.replication.factor=1
offsets.topic.num.partitions=2
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
group.initial.rebalance.delay.ms=0
num.network.threads=2
num.io.threads=2
num.replica.fetchers=1
num.recovery.threads.per.data.dir=1
log.segment.bytes=16777216
EOF
cluster=$(openssl rand 16 | base64 | tr '+/' '-_' | tr -d '=\n')
kjava=(java "${base[@]}" -Xmx480m -XX:MaxDirectMemorySize=128m -XX:MaxMetaspaceSize=196m -cp "$K/*")
"${kjava[@]}" kafka.tools.StorageTool format --standalone -t "$cluster" -c broker.properties
"${kjava[@]}" kafka.Kafka broker.properties >broker.out 2>&1 &
broker=$!
trap 'kill -TERM "$broker" 2>/dev/null || true; wait "$broker" || true' EXIT
peak=0
sample(){
  local rss
  rss=$(ps -e -o rss= | awk '{s+=$1} END{print s}')
  if ((rss>peak)); then peak=$rss; fi
  if ((peak>2650000)); then echo "RSS limit exceeded"; exit 2; fi
}
for i in {1..160}; do
  sample
  if ! kill -0 "$broker" 2>/dev/null; then tail -30 broker.out; exit 1; fi
  if [[ -n $(ss -Hltn 'sport = :19048') ]]; then break; fi
  sleep .3
done
openssl s_client -connect 127.0.0.1:19048 -CAfile keys/ca.crt -verify_ip 127.0.0.1 -verify_return_error -brief </dev/null
echo "Kafka 4.4.0 cluster=$cluster"
execute(){
  "$@" &
  local pid=$!
  while kill -0 "$pid" 2>/dev/null; do sample; sleep .3; done
  wait "$pid"
}
execute java "${base[@]}" -Xmx240m -XX:MaxDirectMemorySize=96m -Dorg.slf4j.simpleLogger.defaultLogLevel=error -cp "$CP" Explorer49 "$cluster"
if [[ $MODE == flink ]]; then run_flink; fi
kill -TERM "$broker"
wait "$broker" || [[ $? == 143 ]]
trap - EXIT
[[ -z $(ss -Hltn) ]]
sha256sum -c --quiet hashes
echo "Kafka stopped, no listeners, sources unchanged, sampled peak KiB=$peak"
date -u
