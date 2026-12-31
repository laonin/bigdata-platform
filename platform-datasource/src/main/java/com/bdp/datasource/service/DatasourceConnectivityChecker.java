package com.bdp.datasource.service;

import com.bdp.common.domain.DatasourceType;

import java.util.Map;
import java.util.Collection;

/**
 * Verifies live network/protocol connectivity for a candidate data source asset.
 */
public interface DatasourceConnectivityChecker {

    record ConnectivityCheckResult(boolean reachable, String endpoint, long latencyMs, String diagnostic) {
    }

    ConnectivityCheckResult check(DatasourceType type, Map<String, Object> connectionConfig);

    default ConnectivityCheckResult check(DatasourceType type,
                                          String clusterCode,
                                          int configVersion,
                                          Map<String, Object> connectionConfig,
                                          Map<String, Object> secretConfig) {
        return check(type, connectionConfig);
    }

    /** A generic connection test can never substitute for reading the actual table. */
    default ConnectivityCheckResult checkDorisRead(String clusterCode, int configVersion,
                                                   Map<String, Object> connection, Map<String, Object> secrets,
                                                   Collection<String> fields) {
        return new ConnectivityCheckResult(false, "", 0, "DORIS_READ_UNCONFIRMED");
    }
}
