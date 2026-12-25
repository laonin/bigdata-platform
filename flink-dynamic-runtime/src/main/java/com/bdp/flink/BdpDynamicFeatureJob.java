package com.bdp.flink;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.TopicSourceBindingDto;
import com.bdp.common.spi.parser.EventFormatParser;
import com.bdp.common.spi.parser.EventFormatParserRegistry;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.callback.FeatureLoadAckClient;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.ControlPlaneWorkloadClient;
import com.bdp.flink.operator.BroadcastStateDescriptors;
import com.bdp.flink.operator.DynamicDimensionFanoutFunction;
import com.bdp.flink.operator.DynamicFeatureComputeFunction;
import com.bdp.flink.parser.DefaultEventFormatParsers;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.sink.BdpFeatureFlinkSink;
import com.bdp.flink.sink.RoutingFeatureFlinkSink;
import com.bdp.flink.source.BdpKafkaRecordDeserializationSchema;
import com.bdp.flink.source.HttpMetadataPollingSource;
import com.bdp.flink.source.MysqlMetadataPollingSource;
import com.bdp.flink.state.BaselineLoader;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import com.bdp.flink.state.StorageBaselineLoader;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.RichFlatMapFunction;
import org.apache.flink.api.common.serialization.AbstractDeserializationSchema;
import org.apache.flink.configuration.CheckpointingOptions;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.ExternalizedCheckpointRetention;
import org.apache.flink.connector.kafka.source.KafkaSource;
import com.bdp.flink.control.CutoverPlan;
import com.bdp.flink.source.WorkloadKafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.core.execution.CheckpointingMode;
import org.apache.flink.streaming.api.datastream.BroadcastStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.CheckpointConfig;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.util.Collector;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deployable Flink 2.3.1 Dynamic Real-Time Feature Job Entry Point ({@code com.bdp.flink.BdpDynamicFeatureJob}).
 * <p>
 * Supports:
 * <ul>
 *   <li><b>v2 Multi-Environment Attempt Mode</b> (activated whenever {@code --attempt-id} or
 *       {@code BDP_ATTEMPT_ID} is present): fetches {@link FlinkBootstrapSpecDto} using a revocable
 *       {@code attemptToken} from {@code --attempt-token-file} / {@code BDP_ATTEMPT_TOKEN}, validates
 *       single-Kafka-cluster topic bindings, wires {@link BdpKafkaRecordDeserializationSchema},
 *       {@link HttpMetadataPollingSource}, {@link ClusterAwareBaselineLoader},
 *       {@link DynamicFeatureComputeFunction}, and {@link RoutingFeatureFlinkSink} with {@code *-v2}
 *       operator UIDs.</li>
 *   <li><b>Legacy Direct CLI Mode</b> (preserved for backward-compatible local tests when no
 *       {@code attemptId} is supplied).</li>
 * </ul>
 */
public class BdpDynamicFeatureJob {
    private static final Logger LOG = LoggerFactory.getLogger(BdpDynamicFeatureJob.class);

    public static final String UID_KAFKA_SOURCE_V2 = "bdp-kafka-source-v2";
    public static final String UID_HTTP_META_POLLER_V2 = "bdp-http-meta-poller-v2";
    public static final String UID_DIMENSION_FANOUT_V2 = "bdp-dimension-fanout-v2";
    public static final String UID_FEATURE_COMPUTE_V2 = "bdp-feature-compute-v2";
    public static final String UID_FEATURE_SINK_V2 = "bdp-feature-sink-v2";

    public static void main(String[] args) throws Exception {
        Map<String, String> params = parseArgs(args);
        ControlPlaneClientConfig.rejectRawCliAttemptToken(params);

        int parallelism = Integer.parseInt(param(params, "parallelism", "BDP_FLINK_PARALLELISM", "2"));
        long stateTtlDays = Long.parseLong(param(params, "state-ttl-days", "BDP_STATE_TTL_DAYS",
                Long.toString(DynamicFeatureComputeFunction.MIN_WINDOW_TTL_DAYS)));
        long checkpointIntervalMs = Long.parseLong(param(params, "checkpoint-interval-ms", "BDP_CHECKPOINT_INTERVAL_MS", "30000"));
        long checkpointTimeoutMs = Long.parseLong(param(params, "checkpoint-timeout-ms", "BDP_CHECKPOINT_TIMEOUT_MS", "60000"));
        long checkpointMinPauseMs = Long.parseLong(param(params, "checkpoint-min-pause-ms", "BDP_CHECKPOINT_MIN_PAUSE_MS", "5000"));
        String checkpointDir = param(params, "checkpoint-dir", "BDP_CHECKPOINT_DIR", "");
        String checkpointModeRaw = param(params, "checkpoint-mode", "BDP_CHECKPOINT_MODE", "EXACTLY_ONCE");
        String kafkaStartingOffsets = param(params, "kafka-starting-offsets", "BDP_KAFKA_STARTING_OFFSETS", "committed-or-latest");
        String jobIdOverride = param(params, "job-id", "BDP_JOB_ID", "");

        String attemptIdRaw = param(params, "attempt-id", "BDP_ATTEMPT_ID", "");
        if (!attemptIdRaw.isEmpty()) {
            long attemptId = Long.parseLong(attemptIdRaw);
            String controlPlaneUrl = param(params, "control-plane-url", "BDP_CONTROL_PLANE_URL",
                    param(params, "platform-callback-url", "BDP_PLATFORM_CALLBACK_URL", ""));
            if (controlPlaneUrl.isEmpty()) {
                throw new IllegalArgumentException(
                        "Missing --control-plane-url / BDP_CONTROL_PLANE_URL for v2 attemptId=" + attemptId);
            }
            String attemptTokenFile = param(params, "attempt-token-file", "BDP_ATTEMPT_TOKEN_FILE", null);
            String caCertFile = param(params, "platform-ca-cert-file", "BDP_PLATFORM_CA_CERT_FILE", null);
            int maxStaleSeconds = Integer.parseInt(
                    param(params, "max-metadata-stale-seconds", "BDP_MAX_METADATA_STALE_SECONDS", "300"));
            long httpTimeoutMs = Long.parseLong(
                    param(params, "control-plane-timeout-ms", "BDP_CONTROL_PLANE_TIMEOUT_MS", "5000"));

            ControlPlaneClientConfig baseClientCfg = new ControlPlaneClientConfig(
                    controlPlaneUrl,
                    attemptId,
                    attemptTokenFile,
                    caCertFile,
                    maxStaleSeconds,
                    httpTimeoutMs
            );

            ControlPlaneWorkloadClient bootstrapClient = baseClientCfg.createClient();
            FlinkBootstrapSpecDto bootstrapSpec = bootstrapClient.fetchBootstrapSpec(attemptId);
            validateBootstrapSpec(bootstrapSpec);
            if (checkpointIntervalMs <= 0 && !bootstrapSpec.getEndOffsetsAtLaunch().isEmpty()) {
                throw new IllegalArgumentException("REPLAY_CHECKPOINT_REQUIRED");
            }
            var initialSnapshot = bootstrapClient.fetchMetadataSnapshot(attemptId);
            var subscribed = CutoverPlan.subscribedDatasourceIds(bootstrapSpec);
            for (var meta : initialSnapshot.getFeatures()) {
                if (meta.getDatasourceId() == null || !subscribed.contains(meta.getDatasourceId())) {
                    LOG.warn("FEATURE_SOURCE_UNSUBSCRIBED attemptId={} featureId={} featureVersion={} datasourceId={}",
                            attemptId, meta.getId(), meta.getVersion(), meta.getDatasourceId());
                    throw new IllegalArgumentException("FEATURE_SOURCE_UNSUBSCRIBED");
                }
            }
            CutoverPlan.validateSnapshot(bootstrapSpec.getCutoverTs(), bootstrapSpec.getMaxWindowLookbackMs(),
                    bootstrapSpec.getEndOffsetsAtLaunch(), initialSnapshot);

            ControlPlaneClientConfig effectiveClientCfg = bootstrapSpec.getMaxMetadataStaleSeconds() > 0
                    ? baseClientCfg.withMaxMetadataStaleSeconds(bootstrapSpec.getMaxMetadataStaleSeconds())
                    : baseClientCfg;

            String jobName = (bootstrapSpec.getFlinkJobName() != null && !bootstrapSpec.getFlinkJobName().isBlank())
                    ? bootstrapSpec.getFlinkJobName().trim()
                    : param(params, "job-name", "BDP_MYSQL_JOB_NAME", "BDP-Dynamic-Feature-Runtime-v2");
            String kafkaGroupId = param(params, "kafka-group-id", "BDP_KAFKA_GROUP_ID",
                    "bdp-dynamic-feature-job-" + bootstrapSpec.getJobId());

            LOG.info("Starting v2 Flink feature job '{}' (attemptId={}, env={}, kafkaCluster={}, topics={}, parallelism={})",
                    jobName, attemptId, bootstrapSpec.getEnvironmentCode(), bootstrapSpec.getKafkaClusterCode(),
                    bootstrapSpec.getTopicBindings().stream().map(TopicSourceBindingDto::getTopic).toList(),
                    parallelism);

            StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
            env.setParallelism(parallelism);
            configureCheckpointing(env, checkpointIntervalMs, checkpointTimeoutMs, checkpointMinPauseMs, checkpointDir, checkpointModeRaw);

            buildV2Topology(
                    env,
                    bootstrapSpec,
                    effectiveClientCfg,
                    kafkaGroupId,
                    kafkaStartingOffsets,
                    jobIdOverride,
                    stateTtlDays
            );

            env.execute(jobName);
            return;
        }

        // ==================== Legacy CLI Mode (Backward Compatibility) ====================
        runLegacyMysqlTopology(params, parallelism, stateTtlDays, checkpointIntervalMs,
                checkpointTimeoutMs, checkpointMinPauseMs, checkpointDir, checkpointModeRaw,
                kafkaStartingOffsets, jobIdOverride);
    }

    /**
     * Validates single-Kafka-cluster invariants on {@link FlinkBootstrapSpecDto}:
     * non-null spec, non-empty {@code topicBindings}, zero duplicate topics, and {@code datasourceId > 0}.
     */
    public static void validateBootstrapSpec(FlinkBootstrapSpecDto spec) {
        if (spec == null) {
            throw new IllegalArgumentException("FlinkBootstrapSpecDto must not be null");
        }
        BdpKafkaRecordDeserializationSchema.validateAndIndexBindings(spec.getTopicBindings());
        CutoverPlan.validate(spec);
    }

    /**
     * Wires the full v2 Flink DataStream topology with {@code *-v2} operator UIDs.
     */
    public static void buildV2Topology(StreamExecutionEnvironment env,
                                       FlinkBootstrapSpecDto bootstrapSpec,
                                       ControlPlaneClientConfig clientConfig,
                                       String kafkaGroupId,
                                       String fallbackStartingOffsetsMode,
                                       String jobIdOverride,
                                       long stateTtlDays) {
        Objects.requireNonNull(env, "env is required");
        validateBootstrapSpec(bootstrapSpec);
        Objects.requireNonNull(clientConfig, "clientConfig is required");

        WorkloadKafkaSource kafka = new WorkloadKafkaSource(bootstrapSpec, clientConfig,
                kafkaGroupId, fallbackStartingOffsetsMode);
        DataStream<UnifiedEvent> eventStream = env
                .fromSource(kafka, WatermarkStrategy.noWatermarks(), "BDP-Kafka-Source-v2",
                        org.apache.flink.api.common.typeinfo.TypeInformation.of(UnifiedEvent.class))
                .uid(UID_KAFKA_SOURCE_V2);

        long pollIntervalMs = bootstrapSpec.getPollIntervalMs() > 0
                ? bootstrapSpec.getPollIntervalMs()
                : 5_000L;
        HttpMetadataPollingSource metaSource = HttpMetadataPollingSource.continuous(clientConfig, pollIntervalMs);
        BroadcastStream<ControlBroadcastEvent> controlBroadcast = env
                .fromSource(metaSource, WatermarkStrategy.noWatermarks(), "BDP-HTTP-Metadata-Poller-v2")
                .uid(UID_HTTP_META_POLLER_V2)
                .setParallelism(1)
                .broadcast(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE);

        DynamicFeatureComputeFunction.V2RuntimeOptions v2Opts =
                DynamicFeatureComputeFunction.V2RuntimeOptions.fromBootstrapSpec(bootstrapSpec, clientConfig);

        DataStream<RoutedFeatureEvent> routedStream = eventStream
                .connect(controlBroadcast)
                .process(DynamicDimensionFanoutFunction.forRuntime(v2Opts))
                .name("BDP-Dynamic-Dimension-Fanout-v2")
                .uid(UID_DIMENSION_FANOUT_V2);

        BaselineLoader baselineLoader = new ClusterAwareBaselineLoader(clientConfig.getAttemptId());

        DataStream<FeatureOutputRecord> outputStream = routedStream
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(controlBroadcast)
                .process(new DynamicFeatureComputeFunction(
                        jobIdOverride,
                        3,
                        stateTtlDays,
                        baselineLoader,
                        null,
                        v2Opts
                ))
                .name("BDP-Dynamic-Feature-Compute-v2")
                .uid(UID_FEATURE_COMPUTE_V2);

        outputStream
                .sinkTo(new RoutingFeatureFlinkSink(clientConfig, pollIntervalMs))
                .name("BDP-Routing-Feature-Sink-v2")
                .uid(UID_FEATURE_SINK_V2);
    }

    /**
     * Resolves Kafka starting offsets for v2 bootstrap specs, honoring {@code replayStartTimestampMs}
     * via official Flink 2.3 {@link OffsetsInitializer#timestamp(long)} when cutover/replay is active.
     */
    public static OffsetsInitializer resolveBootstrapStartingOffsets(FlinkBootstrapSpecDto bootstrapSpec,
                                                                     String fallbackModeRaw) {
        if (bootstrapSpec != null) CutoverPlan.validate(bootstrapSpec);
        if (bootstrapSpec != null && bootstrapSpec.getReplayStartTimestampMs() != null) {
            return OffsetsInitializer.timestamp(bootstrapSpec.getReplayStartTimestampMs());
        }
        return resolveKafkaStartingOffsets(fallbackModeRaw);
    }

    private static void runLegacyMysqlTopology(Map<String, String> params,
                                               int parallelism,
                                               long stateTtlDays,
                                               long checkpointIntervalMs,
                                               long checkpointTimeoutMs,
                                               long checkpointMinPauseMs,
                                               String checkpointDir,
                                               String checkpointModeRaw,
                                               String kafkaStartingOffsets,
                                               String jobIdOverride) throws Exception {
        String jobName = param(params, "job-name", "BDP_MYSQL_JOB_NAME", "BDP-Dynamic-Feature-Runtime");
        String mysqlUrl = param(params, "mysql-url", "BDP_MYSQL_URL", "");
        String mysqlUser = param(params, "mysql-user", "BDP_MYSQL_USER", "root");
        String mysqlPassword = param(params, "mysql-password", "BDP_MYSQL_PASSWORD", "");
        long pollIntervalMs = Long.parseLong(param(params, "poll-interval-ms", "BDP_POLL_INTERVAL_MS", "5000"));

        String kafkaBootstrap = param(params, "kafka-bootstrap", "BDP_KAFKA_BOOTSTRAP", "");
        String kafkaTopicsRaw = param(params, "kafka-topics", "BDP_KAFKA_TOPICS", "bdp_fin_events");
        String kafkaGroupId = param(params, "kafka-group-id", "BDP_KAFKA_GROUP_ID", "bdp-dynamic-feature-group");
        String eventFormat = param(params, "event-format", "BDP_EVENT_FORMAT", "flat-json");
        String discriminatorField = param(params, "discriminator-field", "BDP_DISCRIMINATOR_FIELD", "table_name");
        long datasourceId = Long.parseLong(param(params, "datasource-id", "BDP_DATASOURCE_ID", "1"));
        if (datasourceId <= 0L) {
            throw new IllegalArgumentException("datasource-id must be > 0, got: " + datasourceId);
        }

        String hbaseZkQuorum = param(params, "hbase-zk-quorum", "BDP_HBASE_ZK_QUORUM", "");
        int hbaseZkPort = Integer.parseInt(param(params, "hbase-zk-port", "BDP_HBASE_ZK_PORT", "2181"));
        String hbaseCf = param(params, "hbase-cf", "BDP_HBASE_CF", "cf");

        String dorisFeHost = param(params, "doris-fe-host", "BDP_DORIS_FE_HOST", "");
        int dorisFeHttpPort = Integer.parseInt(param(params, "doris-fe-http-port", "BDP_DORIS_FE_HTTP_PORT", "8030"));
        int dorisQueryPort = Integer.parseInt(param(params, "doris-query-port", "BDP_DORIS_QUERY_PORT", "9030"));
        String dorisDb = param(params, "doris-db", "BDP_DORIS_DB", "bdp_dw");
        String dorisUser = param(params, "doris-user", "BDP_DORIS_USER", "root");
        String dorisPassword = param(params, "doris-password", "BDP_DORIS_PASSWORD", "");

        String defaultStorageType = param(params, "default-storage-type", "BDP_DEFAULT_STORAGE_TYPE", "DORIS");
        String callbackBaseUrl = param(params, "platform-callback-url", "BDP_PLATFORM_CALLBACK_URL", "");

        if (java.util.stream.Stream.of(mysqlUrl, kafkaBootstrap, hbaseZkQuorum, dorisFeHost, callbackBaseUrl)
                .anyMatch(String::isBlank))
            throw new IllegalArgumentException("Legacy mode requires MySQL, Kafka, HBase, Doris and callback endpoints");

        List<String> topics = Arrays.stream(kafkaTopicsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(parallelism);
        configureCheckpointing(env, checkpointIntervalMs, checkpointTimeoutMs, checkpointMinPauseMs, checkpointDir, checkpointModeRaw);

        KafkaSource<byte[]> kafkaSource = KafkaSource.<byte[]>builder()
                .setBootstrapServers(kafkaBootstrap)
                .setTopics(topics)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(resolveKafkaStartingOffsets(kafkaStartingOffsets))
                .setProperty("enable.auto.commit", "false")
                .setProperty("commit.offsets.on.checkpoint", "true")
                .setValueOnlyDeserializer(new RawBytesSchema())
                .build();

        DataStream<UnifiedEvent> eventStream = env
                .fromSource(kafkaSource, WatermarkStrategy.noWatermarks(), "BDP-Kafka-Source")
                .uid(UID_KAFKA_SOURCE_V2)
                .flatMap(new EventParsingFlatMap(datasourceId, eventFormat, discriminatorField))
                .name("BDP-EventFormatParser-" + eventFormat)
                .uid("bdp-event-parser-v2");

        Set<Long> boundIds = Set.of(datasourceId);
        MysqlMetadataPollingSource metaSource = new MysqlMetadataPollingSource(
                mysqlUrl, mysqlUser, mysqlPassword, pollIntervalMs, 0, boundIds);
        BroadcastStream<ControlBroadcastEvent> controlBroadcast = env
                .fromSource(metaSource, WatermarkStrategy.noWatermarks(), "BDP-MySQL-Metadata-Poller")
                .uid("bdp-mysql-meta-poller-v2")
                .setParallelism(1)
                .broadcast(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE);

        DataStream<RoutedFeatureEvent> routedStream = eventStream
                .connect(controlBroadcast)
                .process(new DynamicDimensionFanoutFunction())
                .name("BDP-Dynamic-Dimension-Fanout")
                .uid(UID_DIMENSION_FANOUT_V2);

        String dorisJdbcUrl = "jdbc:mysql://" + dorisFeHost + ":" + dorisQueryPort + "/" + dorisDb
                + "?useSSL=false&allowPublicKeyRetrieval=true";
        BaselineLoader baselineLoader = new StorageBaselineLoader(
                hbaseZkQuorum, hbaseZkPort, hbaseCf, dorisJdbcUrl, dorisUser, dorisPassword);
        FeatureLoadAckClient ackClient = new FeatureLoadAckClient(callbackBaseUrl);

        DataStream<FeatureOutputRecord> outputStream = routedStream
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(controlBroadcast)
                .process(new DynamicFeatureComputeFunction(
                        jobIdOverride, 3, stateTtlDays, baselineLoader, ackClient))
                .name("BDP-Dynamic-Feature-Compute")
                .uid(UID_FEATURE_COMPUTE_V2);

        Map<String, Object> hbaseSinkCfg = new LinkedHashMap<>();
        hbaseSinkCfg.put("zkQuorum", hbaseZkQuorum);
        hbaseSinkCfg.put("zkPort", hbaseZkPort);
        hbaseSinkCfg.put("columnFamily", hbaseCf);
        hbaseSinkCfg.put("batchSize", 1);

        Map<String, Object> dorisSinkCfg = new LinkedHashMap<>();
        dorisSinkCfg.put("feHost", dorisFeHost);
        dorisSinkCfg.put("feHttpPort", dorisFeHttpPort);
        dorisSinkCfg.put("database", dorisDb);
        dorisSinkCfg.put("username", dorisUser);
        dorisSinkCfg.put("password", dorisPassword);
        dorisSinkCfg.put("batchSize", 1);

        outputStream.sinkTo(new BdpFeatureFlinkSink(defaultStorageType, hbaseSinkCfg, dorisSinkCfg))
                .name("BDP-Feature-Storage-Sink")
                .uid(UID_FEATURE_SINK_V2);

        env.execute(jobName);
    }

    public static void configureCheckpointing(StreamExecutionEnvironment env,
                                              long intervalMs,
                                              long timeoutMs,
                                              long minPauseMs,
                                              String checkpointDir,
                                              String modeRaw) {
        if (intervalMs <= 0L) {
            LOG.warn("Periodic checkpointing explicitly disabled (checkpointIntervalMs={})", intervalMs);
            return;
        }
        CheckpointingMode mode = "AT_LEAST_ONCE".equalsIgnoreCase(modeRaw)
                ? CheckpointingMode.AT_LEAST_ONCE
                : CheckpointingMode.EXACTLY_ONCE;

        env.enableCheckpointing(intervalMs, mode);
        CheckpointConfig cpCfg = env.getCheckpointConfig();
        cpCfg.setCheckpointTimeout(Math.max(5_000L, timeoutMs));
        cpCfg.setMinPauseBetweenCheckpoints(Math.max(0L, Math.min(minPauseMs, intervalMs)));
        cpCfg.setMaxConcurrentCheckpoints(1);
        cpCfg.setTolerableCheckpointFailureNumber(3);
        cpCfg.setExternalizedCheckpointRetention(ExternalizedCheckpointRetention.RETAIN_ON_CANCELLATION);

        if (checkpointDir != null && !checkpointDir.isBlank()) {
            Configuration fsConf = new Configuration();
            fsConf.set(CheckpointingOptions.CHECKPOINT_STORAGE, "filesystem");
            fsConf.set(CheckpointingOptions.CHECKPOINTS_DIRECTORY, checkpointDir.trim());
            env.configure(fsConf);
        }
    }

    public static OffsetsInitializer resolveKafkaStartingOffsets(String modeRaw) {
        String mode = modeRaw == null ? "committed-or-latest" : modeRaw.trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "earliest" -> OffsetsInitializer.earliest();
            case "latest" -> OffsetsInitializer.latest();
            case "committed-or-earliest" -> OffsetsInitializer.committedOffsets(OffsetResetStrategy.EARLIEST);
            default -> OffsetsInitializer.committedOffsets(OffsetResetStrategy.LATEST);
        };
    }

    private static class RawBytesSchema extends AbstractDeserializationSchema<byte[]> {
        private static final long serialVersionUID = 1L;

        @Override
        public byte[] deserialize(byte[] message) {
            return message;
        }
    }

    private static class EventParsingFlatMap extends RichFlatMapFunction<byte[], UnifiedEvent> {
        private static final long serialVersionUID = 1L;
        private final long datasourceId;
        private final String eventFormat;
        private final String discriminatorField;
        private transient EventFormatParser parser;

        EventParsingFlatMap(long datasourceId, String eventFormat, String discriminatorField) {
            this.datasourceId = datasourceId;
            this.eventFormat = eventFormat;
            this.discriminatorField = discriminatorField;
        }

        @Override
        public void flatMap(byte[] payload, Collector<UnifiedEvent> out) {
            if (payload == null || payload.length == 0) {
                return;
            }
            if (parser == null) {
                EventFormatParserRegistry reg = DefaultEventFormatParsers.createDefaultRegistry();
                parser = reg.requireParser(eventFormat);
            }
            try {
                List<UnifiedEvent> events = parser.parse(
                        datasourceId, payload, Map.of("discriminatorField", discriminatorField));
                for (UnifiedEvent ev : events) {
                    out.collect(ev);
                }
            } catch (Exception ex) {
                LOG.warn("Skipping malformed {} event: {}", eventFormat, ex.getMessage());
            }
        }
    }

    public static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new LinkedHashMap<>();
        if (args == null) return map;
        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if (token.startsWith("--")) {
                String key = token.substring(2);
                int eq = key.indexOf('=');
                if (eq > 0) {
                    map.put(key.substring(0, eq), key.substring(eq + 1));
                } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    map.put(key, args[++i]);
                } else {
                    map.put(key, "true");
                }
            }
        }
        return map;
    }

    private static String param(Map<String, String> args, String cliKey, String envKey, String defaultVal) {
        String v = args.get(cliKey);
        if (v != null && !v.isBlank()) {
            return v.trim();
        }
        String env = System.getenv(envKey);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return defaultVal;
    }
}
