# Sourced inside the private network. Compile only the source path under test.
J="$R/flink-dynamic-runtime/src/main/java/com/bdp/flink"
mkdir -p subset/com/bdp/flink/{source,control,parser,security} subset/com/bdp/common
dest=subset/com/bdp/flink
cp "$J"/source/{WorkloadKafkaSource,BdpKafkaRecordDeserializationSchema}.java "$dest/source/"
cp "$J"/control/{ControlPlaneClientConfig,ControlPlaneWorkloadClient,ControlPlaneTransientException,AttemptUnauthorizedException,TransientRuntimeCredentialManager}.java "$dest/control/"
cp "$J"/parser/{DefaultEventFormatParsers,FlatJsonFormatParser,CanalJsonFormatParser}.java "$dest/parser/"
cp "$J"/security/PemTlsHelper.java "$dest/security/"
# Only the used static helpers are needed from the topology and cutover classes.
# Copy their bodies verbatim so compiling the Kafka source does not build external sinks.
python3 -B "$here/helpers.py" "$J" "$dest"
COMMON="$R/platform-common/src/main/java"
FCP="$CP:$F/flink-dist-2.3.1.jar:$F/flink-connector-kafka-5.1.0-2.3.jar"
sha256sum "$J"/{source/WorkloadKafkaSource,source/BdpKafkaRecordDeserializationSchema,BdpDynamicFeatureJob,control/CutoverPlan}.java "$here"/{Mini49.java,helpers.py,flink.sh} >> hashes
grep 'WorkloadKafkaSource.java' hashes
javac -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-Xmx260m -encoding UTF-8 --release 17 -proc:none \
  -cp "$FCP" -sourcepath "subset:$COMMON" -d classes "$here/Mini49.java"
run_flink() {
  execute timeout -k 5 95 java "${base[@]}" -Xmx720m -XX:MaxMetaspaceSize=300m -XX:MaxDirectMemorySize=256m \
    --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED \
    --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.time=ALL-UNNAMED \
    -Dorg.slf4j.simpleLogger.defaultLogLevel=error -cp "$FCP" Mini49
}
