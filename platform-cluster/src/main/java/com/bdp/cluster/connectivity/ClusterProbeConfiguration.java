package com.bdp.cluster.connectivity;

import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClusterProbeConfiguration {
    @Bean
    @ConditionalOnMissingBean(ClusterPhysicalProber.class)
    public LiveClusterPhysicalProber liveClusterPhysicalProber(
            KeytabMaterializer files, HBaseConfigurationFactory hbase, DorisJdbcFactory doris,
            FlinkEndpointResolver flink, ComponentOpsRegistry providers, ObjectMapper mapper) {
        return new LiveClusterPhysicalProber(files, hbase, doris, flink, providers, mapper);
    }
}
