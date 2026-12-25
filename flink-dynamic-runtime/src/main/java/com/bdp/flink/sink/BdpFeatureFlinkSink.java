package com.bdp.flink.sink;

import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.common.spi.storage.FeatureStorageSinkRegistry;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Task 3.5: Flink 2.3.1 SinkV2 (org.apache.flink.api.connector.sink2.Sink) delegating to
 * pluggable FeatureStorageSinkRegistry (HBaseFeatureSink & DorisFeatureSink).
 */
public class BdpFeatureFlinkSink implements Sink<FeatureOutputRecord> {
    private static final long serialVersionUID = 1L;

    private final String defaultStorageType;
    private final Map<String, Object> hbaseConfig;
    private final Map<String, Object> dorisConfig;

    public BdpFeatureFlinkSink(String defaultStorageType,
                               Map<String, Object> hbaseConfig,
                               Map<String, Object> dorisConfig) {
        this.defaultStorageType = defaultStorageType == null ? "DORIS" : defaultStorageType.trim().toUpperCase();
        this.hbaseConfig = hbaseConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(hbaseConfig);
        this.dorisConfig = dorisConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(dorisConfig);
    }

    @Override
    public SinkWriter<FeatureOutputRecord> createWriter(WriterInitContext context) {
        return new BdpFeatureSinkWriter(defaultStorageType, hbaseConfig, dorisConfig);
    }

    private static class BdpFeatureSinkWriter implements SinkWriter<FeatureOutputRecord> {
        private final String defaultStorageType;
        private final FeatureStorageSinkRegistry registry;

        BdpFeatureSinkWriter(String defaultStorageType,
                             Map<String, Object> hbaseConfig,
                             Map<String, Object> dorisConfig) {
            this.defaultStorageType = defaultStorageType;
            this.registry = new FeatureStorageSinkRegistry();

            HBaseFeatureSink hbaseSink = new HBaseFeatureSink();
            hbaseSink.open(hbaseConfig);
            this.registry.register(hbaseSink);

            DorisFeatureSink dorisSink = new DorisFeatureSink();
            dorisSink.open(dorisConfig);
            this.registry.register(dorisSink);
        }

        @Override
        public void write(FeatureOutputRecord element, Context context) {
            if (element == null) {
                return;
            }
            String storage = resolveStorageType(element);
            FeatureStorageSink sink = registry.requireSink(storage);
            sink.writeFeature(element);
        }

        @Override
        public void flush(boolean endOfInput) {
            for (FeatureStorageSink sink : registry.listSinks()) {
                sink.flush();
            }
        }

        @Override
        public void close() throws IOException {
            for (FeatureStorageSink sink : registry.listSinks()) {
                sink.close();
            }
        }

        private String resolveStorageType(FeatureOutputRecord rec) {
            String tbl = rec.getTargetTable();
            if (tbl != null && tbl.toLowerCase().contains("hbase")) {
                return "HBASE";
            }
            if (tbl != null && tbl.toLowerCase().startsWith("bdp_rt_")) {
                return "HBASE";
            }
            return defaultStorageType;
        }
    }
}
