package com.bdp.common.spi;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;

/** Allows cluster upgrade checks to use the same resolver as workload launches. */
public interface VerifiedDatasourceResolver {
    ResolvedStorageSpecDto requireActiveVerifiedDatasource(Long environmentId, Long datasourceId);
}
