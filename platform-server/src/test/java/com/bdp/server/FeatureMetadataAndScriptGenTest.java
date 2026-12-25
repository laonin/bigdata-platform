package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.service.CrossSourceMetadataRetriever;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.bdp.feature.service.ScriptPreFlightValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tasks 2.1 & 2.2 verification:
 * - Cross-source metadata retrieval for "financial ledger without currency prices + HBase FX rate table"
 * - High-standardization 4-stage Groovy & 3-stage Python script generation across multi-dim, HBase lookup,
 *   lifetime sum, Welford stddev, and YoY/DoD period comparisons.
 */
@SpringBootTest
@ActiveProfiles("h2")
class FeatureMetadataAndScriptGenTest extends FeatureTestAssets {

    @Autowired
    private DatasourceService datasourceService;

    @Autowired
    private BdpDatasourceRepository datasourceRepository;

    @Autowired
    private CrossSourceMetadataRetriever metadataRetriever;

    @Autowired
    private FeatureScriptGeneratorService scriptGenerator;

    @Autowired
    private ScriptPreFlightValidator validator;

    private DatasourceResponse kafkaSource;
    private DatasourceResponse hbaseFxSource;

    @BeforeEach
    void seedCrossSourceAssets() {
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger");
        kafka.setDatasourceName("無幣價財務流水 Kafka 源");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger"));
        kafka.setSchemaMetadata(Map.of(
                "tableName", "fin_ledger",
                "fields", Map.of("user_id", "STRING", "currency", "STRING", "amount", "DECIMAL", "biz_type", "STRING", "event_time", "BIGINT")
        ));
        kafka.setVerifyConnectivity(false);
        kafkaSource = datasourceService.create(kafka);

        DatasourceRequest doris = new DatasourceRequest();
        doris.setDatasourceCode("doris_dwd_fin_ledger");
        doris.setDatasourceName("Doris 離線財務流水表");
        doris.setDatasourceType(DatasourceType.DORIS);
        doris.setConnectionConfig(Map.of("host", "127.0.0.1", "queryPort", 9030, "database", "bdp_dw", "table", "dwd_fin_ledger"));
        doris.setSchemaMetadata(Map.of("tableName", "dwd_fin_ledger", "columns", List.of("user_id", "currency", "amount", "biz_type", "event_time")));
        doris.setVerifyConnectivity(false);
        offlineId = datasourceService.create(doris).getId();

        DatasourceRequest hbase = new DatasourceRequest();
        hbase.setDatasourceCode("dim_fx_rate");
        hbase.setDatasourceName("HBase 實時匯率表");
        hbase.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        hbase.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate", "cacheTtlSeconds", 30));
        hbase.setSchemaMetadata(Map.of("rowKeyRule", "${currency}", "columnFamily", "cf", "qualifiers", List.of("rate_usd")));
        hbase.setVerifyConnectivity(false);
        dorisSinkId = storage(DatasourceType.DORIS_SINK, "ads_bdp_feature_result");
        hbaseFxSource = datasourceService.create(hbase);
    }

    @Test
    void recallsFullCrossSourceMetadataForLedgerPlusHBaseFxRate() {
        CrossSourceMetadataContext ctx = metadataRetriever.retrieve(
                "基於無幣價財務流水關聯 HBase 匯率表，按用戶和幣種計算歷史至今 USD 出金總額", null, List.of());

        assertEquals(1, ctx.getKafkaSources().size());
        assertEquals("kafka_fin_ledger", ctx.getKafkaSources().get(0).getDatasourceCode());
        assertTrue(ctx.getKafkaSources().get(0).getCandidateDimensions().containsAll(List.of("user_id", "currency", "channel")));
        assertEquals(1, ctx.getDorisSources().size());
        assertEquals("dwd_fin_ledger", ctx.getDorisSources().get(0).getTableName());
        assertEquals(1, ctx.getHbaseLookups().size());
        assertEquals("dim_fx_rate", ctx.getHbaseLookups().get(0).getDatasourceCode());
        assertEquals("${currency}", ctx.getHbaseLookups().get(0).getRowKeyRule());
        assertEquals("cf", ctx.getHbaseLookups().get(0).getColumnFamily());
        assertTrue(ctx.getMatchedHints().stream().anyMatch(h -> h.contains("dim_fx_rate")));
    }

    @Test
    void generatesValidStandardizedScriptsForMultiDimHBaseLookupLifetimeStddevAndGrowth() {
        // Case A: Multi-dimension + HBase FX hot lookup + Lifetime Sum
        FeatureDraftRequest lifetimeReq = new FeatureDraftRequest();
        lifetimeReq.setPrompt("按用戶 user_id 與幣種 currency 關聯 HBase 匯率表計算歷史至今 USD 出金總額");
        lifetimeReq.setSinkDatasourceId(dorisSinkId);
        lifetimeReq.setTargetTable("ads_bdp_feature_result");
        lifetimeReq.setDatasourceId(kafkaSource.getId());
        lifetimeReq.setDimensions(List.of("user_id", "currency"));

        CrossSourceMetadataContext ctxA = metadataRetriever.retrieve(lifetimeReq.getPrompt(), kafkaSource.getId(), List.of());
        FeatureScriptGeneratorService.GeneratedFeatureBundle bundleA = scriptGenerator.generate(lifetimeReq, ctxA);

        assertEquals(List.of("user_id", "currency"), bundleA.summary().getDimensions());
        assertEquals(List.of(hbaseFxSource.getId()), bundleA.lookupDatasourceIds());
        assertTrue(bundleA.groovyScript().contains("ctx.lookupHBaseDecimal('dim_fx_rate'"));
        assertTrue(bundleA.groovyScript().contains("window.getStitchedSum()"));
        assertTrue(bundleA.groovyScript().contains("RoundingMode.HALF_UP"));
        assertTrue(bundleA.pythonScript().contains("CONFIG_HEADER"));
        assertTrue(bundleA.pythonScript().contains("def build_baseline_sql"));
        assertTrue(bundleA.pythonScript().contains("def execute_and_write_target"));
        assertFalse(bundleA.pythonScript().toUpperCase().contains("SELECT *"));

        ScriptValidationResult valA = validator.validateDualScripts(bundleA.groovyScript(), bundleA.pythonScript());
        assertTrue(valA.isValid(), "Expected Case A scripts to pass validation, violations: " + valA.getViolations());

        // Case B: Welford STDDEV over multi-dimension USD amounts
        FeatureDraftRequest stddevReq = new FeatureDraftRequest();
        stddevReq.setPrompt("按用戶 user_id 計算近7天 USD 出金標準差");
        stddevReq.setSinkDatasourceId(dorisSinkId);
        stddevReq.setTargetTable("ads_bdp_feature_result");
        stddevReq.setDatasourceId(kafkaSource.getId());
        FeatureScriptGeneratorService.GeneratedFeatureBundle bundleB = scriptGenerator.generate(stddevReq, ctxA);

        assertEquals("STDDEV", bundleB.summary().getMetricType());
        assertEquals("WELFORD_STATS", bundleB.summary().getAccumulatorType());
        assertTrue(bundleB.groovyScript().contains("window.getStdDev()"));
        assertTrue(validator.validateDualScripts(bundleB.groovyScript(), bundleB.pythonScript()).isValid());

        // Case C: Period-over-period DoD / YoY growth rate with zero-division guard
        FeatureDraftRequest dodReq = new FeatureDraftRequest();
        dodReq.setPrompt("按用戶與渠道統計 USD 出金金額日環比增長率");
        dodReq.setSinkDatasourceId(dorisSinkId);
        dodReq.setTargetTable("ads_bdp_feature_result");
        dodReq.setDatasourceId(kafkaSource.getId());
        dodReq.setDimensions(List.of("user_id", "channel"));
        FeatureScriptGeneratorService.GeneratedFeatureBundle bundleC = scriptGenerator.generate(dodReq, ctxA);

        assertEquals("DOD", bundleC.summary().getMetricType());
        assertEquals(FeatureScriptGeneratorService.GENERATOR_MODE, bundleC.summary().getGenerationMode());
        assertNotNull(bundleC.summary().getGenerationModeNotice());
        assertFalse(bundleC.summary().isRequiresOfflineBackfill());
        assertTrue(bundleC.groovyScript().contains("window.safeGrowthRate("));
        assertTrue(validator.validateDualScripts(bundleC.groovyScript(), bundleC.pythonScript()).isValid());
    }
}
