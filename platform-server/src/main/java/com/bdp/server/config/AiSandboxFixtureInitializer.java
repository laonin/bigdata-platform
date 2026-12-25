package com.bdp.server.config;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.service.DatasourceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Isolated side-effect-free H2 metadata fixture seeder for parallel AI verification (profile: ai-sandbox).
 * Mirrors the exact approved schema of live 18080 bdp_datasource (kafka_fin_ledger_rt without order_status,
 * doris_demo_fin_ledger, hbase_rt_feature_store, and dim_fx_rate with usd_rate) without touching live DBs.
 */
@Component
@Profile("ai-sandbox")
public class AiSandboxFixtureInitializer implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(AiSandboxFixtureInitializer.class);

    private final DatasourceService datasourceService;

    public AiSandboxFixtureInitializer(DatasourceService datasourceService) {
        this.datasourceService = datasourceService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!datasourceService.list(null).isEmpty()) {
            return;
        }

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger_rt");
        kafka.setDatasourceName("無幣價財務流水 Kafka 實時源 (AI Sandbox Fixture)");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of(
                "bootstrapServers", "127.0.0.1:9092",
                "topic", "bdp_fin_ledger_rt"
        ));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("user_id", "STRING");
        fields.put("currency", "STRING");
        fields.put("channel", "STRING");
        fields.put("amount", "DECIMAL");
        fields.put("biz_type", "STRING");
        fields.put("event_time", "BIGINT");
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", fields));
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setVerifyConnectivity(false);
        datasourceService.create(kafka);

        DatasourceRequest doris = new DatasourceRequest();
        doris.setDatasourceCode("doris_demo_fin_ledger");
        doris.setDatasourceName("Doris 離線財務流水倉 (bdp_demo Fixture)");
        doris.setDatasourceType(DatasourceType.DORIS);
        doris.setConnectionConfig(Map.of(
                "host", "127.0.0.1",
                "queryPort", 9030,
                "feHttpPort", 8030,
                "database", "bdp_demo",
                "table", "fin_ledger"
        ));
        doris.setSchemaMetadata(Map.of("tableName", "fin_ledger"));
        doris.setVerifyConnectivity(false);
        datasourceService.create(doris);

        DatasourceRequest hbaseSink = new DatasourceRequest();
        hbaseSink.setDatasourceCode("hbase_rt_feature_store");
        hbaseSink.setDatasourceName("HBase 實時特徵存儲庫 (Fixture)");
        hbaseSink.setDatasourceType(DatasourceType.HBASE_SINK);
        hbaseSink.setConnectionConfig(Map.of(
                "zkQuorum", "127.0.0.1",
                "zkPort", 2181,
                "tableName", "bdp_rt_feature_store"
        ));
        hbaseSink.setSchemaMetadata(Map.of("tableName", "bdp_rt_feature_store", "columnFamily", "cf"));
        hbaseSink.setVerifyConnectivity(false);
        datasourceService.create(hbaseSink);

        DatasourceRequest fxLookup = new DatasourceRequest();
        fxLookup.setDatasourceCode("dim_fx_rate");
        fxLookup.setDatasourceName("HBase 實時幣種匯率維表 (Fixture)");
        fxLookup.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        fxLookup.setConnectionConfig(Map.of(
                "zkQuorum", "127.0.0.1",
                "zkPort", 2181,
                "tableName", "dim_fx_rate",
                "cacheTtlSeconds", 60,
                "negativeCacheTtlSeconds", 10
        ));
        fxLookup.setSchemaMetadata(Map.of(
                "tableName", "dim_fx_rate",
                "rowKeyRule", "${currency}",
                "columnFamily", "cf",
                "qualifiers", List.of("usd_rate")
        ));
        fxLookup.setVerifyConnectivity(false);
        datasourceService.create(fxLookup);

        LOG.info("Initialized 4 isolated H2 metadata fixtures for ai-sandbox (zero external DB side effects).");
    }
}
