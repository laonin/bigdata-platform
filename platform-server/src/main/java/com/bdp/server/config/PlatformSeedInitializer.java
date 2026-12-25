package com.bdp.server.config;

import com.bdp.common.domain.ComponentType;
import com.bdp.jobops.entity.BdpComponentInstanceEntity;
import com.bdp.jobops.repository.BdpComponentInstanceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Seeds explicitly configured managed component instances (Kafka 4.4.0, HBase 3.0.1, Flink 2.3.1, Doris 4.2.0)
 * in bdp_component_instance when not already registered.
 */
@Component
@ConditionalOnProperty(name = "bdp.seed.components.enabled", havingValue = "true")
public class PlatformSeedInitializer implements ApplicationRunner {

    private final BdpComponentInstanceRepository componentRepository;
    private final ObjectMapper objectMapper;

    @Value("${bdp.kafka.bootstrap:}")
    private String kafkaBootstrap;

    @Value("${bdp.hbase.zk-quorum:}")
    private String hbaseZkQuorum;

    @Value("${bdp.hbase.zk-port:2181}")
    private int hbaseZkPort;

    @Value("${bdp.hbase.web-ui:}")
    private String hbaseWebUi;

    @Value("${bdp.flink.rest-url:}")
    private String flinkRestUrl;

    @Value("${bdp.doris.fe-host:}")
    private String dorisFeHost;

    @Value("${bdp.doris.query-port:9030}")
    private int dorisQueryPort;

    @Value("${bdp.doris.fe-http-port:8030}")
    private int dorisFeHttpPort;

    @Value("${bdp.doris.be-http-port:8040}")
    private int dorisBeHttpPort;

    public PlatformSeedInitializer(BdpComponentInstanceRepository componentRepository,
                                   ObjectMapper objectMapper) {
        this.componentRepository = componentRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (java.util.stream.Stream.of(kafkaBootstrap, hbaseZkQuorum, flinkRestUrl, dorisFeHost).anyMatch(String::isBlank))
            throw new IllegalStateException("Component seeding requires all four configured endpoints");
        seedIfAbsent("kafka-seed", ComponentType.KAFKA, "Kafka KRaft", "4.4.0",
                Map.of("bootstrapServers", kafkaBootstrap));

        Map<String, Object> hbaseCfg = new LinkedHashMap<>();
        hbaseCfg.put("zkQuorum", hbaseZkQuorum);
        hbaseCfg.put("zkPort", hbaseZkPort);
        hbaseCfg.put("webUiUrl", hbaseWebUi);
        seedIfAbsent("hbase-seed", ComponentType.HBASE, "HBase Standalone", "3.0.1", hbaseCfg);

        seedIfAbsent("flink-seed", ComponentType.FLINK, "Flink Session Cluster", "2.3.1",
                Map.of("restUrl", flinkRestUrl));

        Map<String, Object> dorisCfg = new LinkedHashMap<>();
        dorisCfg.put("feHost", dorisFeHost);
        dorisCfg.put("queryPort", dorisQueryPort);
        dorisCfg.put("feHttpPort", dorisFeHttpPort);
        dorisCfg.put("beHttpPort", dorisBeHttpPort);
        seedIfAbsent("doris-seed", ComponentType.DORIS, "Doris FE+BE", "4.2.0", dorisCfg);
    }

    private void seedIfAbsent(String code, ComponentType type, String name, String version, Map<String, Object> cfg)
            throws Exception {
        if (!componentRepository.existsByInstanceCode(code)) {
            BdpComponentInstanceEntity entity = new BdpComponentInstanceEntity();
            entity.setInstanceCode(code);
            entity.setComponentType(type.name());
            entity.setDisplayName(name);
            entity.setVersion(version);
            entity.setEndpointConfig(objectMapper.writeValueAsString(cfg));
            entity.setStatus("UNKNOWN");
            componentRepository.save(entity);
        }
    }
}
