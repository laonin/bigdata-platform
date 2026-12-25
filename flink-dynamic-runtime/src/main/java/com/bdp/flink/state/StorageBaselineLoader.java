package com.bdp.flink.state;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.flink.lookup.HBaseConnectionPool;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.Table;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.DriverManager;

/**
 * Production BaselineLoader lazily fetching T0 offline baseline (`base_val`) from live HBase 3.0.1
 * or Doris 4.2.0 (MySQL protocol port 9030) according to `feature.getStorageType()`.
 */
public class StorageBaselineLoader implements BaselineLoader {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(StorageBaselineLoader.class);

    private final String hbaseZkQuorum;
    private final int hbaseZkPort;
    private final String hbaseColumnFamily;
    private final String dorisJdbcUrl;
    private final String dorisUser;
    private final String dorisPassword;

    private transient HBaseConnectionPool hbasePool;

    public StorageBaselineLoader(String hbaseZkQuorum,
                                 int hbaseZkPort,
                                 String hbaseColumnFamily,
                                 String dorisJdbcUrl,
                                 String dorisUser,
                                 String dorisPassword) {
        this.hbaseZkQuorum = hbaseZkQuorum == null ? "" : hbaseZkQuorum;
        this.hbaseZkPort = hbaseZkPort <= 0 ? 2181 : hbaseZkPort;
        this.hbaseColumnFamily = (hbaseColumnFamily == null || hbaseColumnFamily.isBlank()) ? "cf" : hbaseColumnFamily;
        this.dorisJdbcUrl = dorisJdbcUrl;
        this.dorisUser = dorisUser == null ? "root" : dorisUser;
        this.dorisPassword = dorisPassword == null ? "" : dorisPassword;
    }

    @Override
    public BigDecimal loadBaseline(FeatureMetadataDto feature, String compositeKey) {
        if (feature == null || compositeKey == null
                || com.bdp.common.domain.BaselineNamespace.SENTINEL_KEY.equals(compositeKey)) {
            return BigDecimal.ZERO;
        }
        String storageType = feature.getStorageType() == null ? "DORIS" : feature.getStorageType().trim().toUpperCase();
        if ("HBASE".equals(storageType)) {
            return loadFromHBase(feature, compositeKey);
        }
        return loadFromDoris(feature, compositeKey);
    }

    private BigDecimal loadFromHBase(FeatureMetadataDto feature, String compositeKey) {
        try {
            if (hbasePool == null) {
                hbasePool = new HBaseConnectionPool();
            }
            Connection conn = hbasePool.getOrCreate(hbaseZkQuorum, hbaseZkPort, "/hbase", 3000);
            try (Table table = conn.getTable(TableName.valueOf(feature.getTargetTable()))) {
                return BaselineRow.loadHBase(feature, table, compositeKey, hbaseColumnFamily);
            }
        } catch (IllegalArgumentException invalidConfiguration) {
            throw invalidConfiguration;
        } catch (Exception ex) {
            LOG.warn("Failed to load HBase T0 baseline for {}|{}, defaulting to 0: {}",
                    feature.getFeatureCode(), compositeKey, ex.getMessage());
            return BigDecimal.ZERO;
        }
    }

    private BigDecimal loadFromDoris(FeatureMetadataDto feature, String compositeKey) {
        if (dorisJdbcUrl == null || dorisJdbcUrl.isBlank()) {
            return BigDecimal.ZERO;
        }
        String table = feature.getTargetTable();
        if (table == null || !table.matches("[a-zA-Z0-9_\\.]+")) {
            return BigDecimal.ZERO;
        }
        try (java.sql.Connection conn = DriverManager.getConnection(dorisJdbcUrl, dorisUser, dorisPassword)) {
            return BaselineRow.loadDoris(feature, conn, table, compositeKey);
        } catch (Exception ex) {
            LOG.warn("Failed to load Doris T0 baseline for {}|{}, defaulting to 0: {}",
                    feature.getFeatureCode(), compositeKey, ex.getMessage());
        }
        return BigDecimal.ZERO;
    }
}
