package com.bdp.feature.service;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.ai.service.StructuredIntentValidator;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry.SkillDefinition;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FxQualifierTest {
    private final FeatureScriptGeneratorService compiler = new FeatureScriptGeneratorService();
    private final CrossSourceMetadataContext metadata = new CrossSourceMetadataContext();
    private final CrossSourceMetadataContext.HBaseLookupSchema lookup = new CrossSourceMetadataContext.HBaseLookupSchema();
    private final FeatureDraftRequest request = new FeatureDraftRequest();
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach void setup() {
        var kafka = new CrossSourceMetadataContext.KafkaSourceSchema();
        kafka.setDatasourceId(1L);
        kafka.setDatasourceCode("events");
        kafka.setCandidateDimensions(List.of("user_id"));
        kafka.setTableSchemas(Map.of("tableName", "events", "fields", Map.of("amount", "DECIMAL")));
        metadata.setKafkaSources(List.of(kafka));
        var history = new CrossSourceMetadataContext.DorisTableSchema();
        history.setDatasourceId(2L);
        history.setDatabase("lab");
        history.setTableName("dwd_events");
        metadata.setDorisSources(List.of(history));
        lookup.setDatasourceId(3L);
        lookup.setDatasourceCode("rates");
        lookup.setTableName("rates");
        lookup.setColumnFamily("cf");
        lookup.setRowKeyRule("currency");
        lookup.setQualifiers(List.of("points", "usd_rate"));
        metadata.setHbaseLookups(List.of(lookup));
        metadata.setApprovedTargetTables(Map.of("HBASE", List.of("metrics")));
        request.setDatasourceId(1L);
        request.setSourceTable("events");
        request.setDimensions(List.of("user_id"));
        request.setAmountField("amount");
        request.setMetricType("SUM");
        request.setWindowType("LIFETIME");
        request.setLookupDatasourceIds(List.of(3L));
        request.setStorageType("HBASE");
        request.setTargetTable("metrics");
        request.setSinkDatasourceId(4L);
    }

    @Test void explicitNamesStayLiteralEvenWhenTheyMatchTheGeneratedText() {
        request.setPrompt("withdraw by user_id");
        request.setWindowType("ROLLING");
        request.setWindowSizeSeconds(11L * 86400);
        request.setMetricType("MAX");
        request.setFxQualifier("usd_rate");
        var generated = compiler.generate(request,metadata).summary();
        var expected = "按 [user_id] ROLLING USD折算 MIN 特徵";
        assertEquals(expected,FeatureScriptGeneratorService.alignedName(generated,"MIN"));
        assertEquals("user_id_usd_withdraw_min",FeatureScriptGeneratorService.alignedCode(generated,"MIN"));
        request.setFeatureName(generated.getFeatureName());
        var manual = compiler.generate(request,metadata).summary();
        assertEquals(generated.getFeatureName(),FeatureScriptGeneratorService.alignedName(manual,"MIN"));
        assertEquals("user_id_usd_withdraw_min",FeatureScriptGeneratorService.alignedCode(manual,"MIN"));
        request.setFeatureName(null);
        request.setFeatureCode(generated.getFeatureCode());
        var namedCode = compiler.generate(request,metadata).summary();
        assertEquals(expected,FeatureScriptGeneratorService.alignedName(namedCode,"MIN"));
        assertEquals(generated.getFeatureCode(),FeatureScriptGeneratorService.alignedCode(namedCode,"MIN"));
        generated.setNaming(null); // old drafts have no trustworthy naming provenance
        assertEquals(generated.getFeatureName(),FeatureScriptGeneratorService.alignedName(generated,"MIN"));
        assertEquals(generated.getFeatureCode(),FeatureScriptGeneratorService.alignedCode(generated,"MIN"));
    }

    private void expectError(String code) {
        var ex = assertThrows(BdpException.class, () -> compiler.generate(request, metadata));
        assertEquals(400, ex.getHttpStatus());
        assertEquals(code, ex.getErrorCode());
    }

    @Test void countDescribesPositiveWithdrawalsAndPreservesExistingIdentity() {
        request.setPrompt("withdraw by user_id");
        request.setMetricType("COUNT");
        request.setFxQualifier("usd_rate");
        var count = compiler.generate(request, metadata);
        var summary = count.summary();
        assertEquals("user_id_usd_withdraw_count", summary.getFeatureCode());
        assertEquals("COUNT(1)", summary.getFormulaDescription());
        assertEquals("COUNT(1) · WITHDRAW · amount > 0 · [user_id] · LIFETIME", summary.getFeatureName());
        assertEquals(List.of(3L), count.lookupDatasourceIds());
        assertEquals("usd_rate", summary.getFxQualifier());
        for (String script : List.of(count.groovyScript(), count.pythonScript())) {
            assertTrue(script.contains(summary.getFeatureName()));
            assertTrue(script.contains("COUNT(1) per matching event after amount > 0 and biz_type = WITHDRAW"));
            assertTrue(script.contains("reject conflicting rates for usd_rate"));
            assertFalse(script.contains("USD折算"));
            assertFalse(script.contains("COUNT(BigDecimal"));
        }
        assertTrue(count.pythonScript().contains("AND UPPER(t.biz_type) = 'WITHDRAW'"));
        assertTrue(count.pythonScript().contains("AND t.amount > 0"));
        assertTrue(count.pythonScript().contains("FX_RATE_CONFLICT"));
        assertTrue(count.groovyScript().contains("return BigDecimal.ONE.setScale"));
        request.setFeatureName("稽核自訂");
        request.setFeatureCode("audit_count");
        request.setPrompt("count events");
        request.setLookupDatasourceIds(List.of());
        request.setFxQualifier(null);
        var custom = compiler.generate(request, metadata);
        assertEquals("稽核自訂", custom.summary().getFeatureName());
        assertEquals("audit_count", custom.summary().getFeatureCode());
        assertEquals("COUNT(1)", custom.summary().getFormulaDescription());
        assertFalse(custom.groovyScript().contains("WITHDRAW"));
        assertFalse(custom.pythonScript().contains("conflicting rates"));
        request.setFeatureName(null);
        request.setAmountField("amount_" + "a".repeat(100));
        var compact = compiler.generate(request, metadata);
        assertEquals("COUNT(1) · LIFETIME", compact.summary().getFeatureName());
        assertTrue(compact.groovyScript().contains(request.getAmountField() + " > 0"));
    }

    @Test void structuredCountsUseTheSameDefinitionAndKeepCustomNames() {
        lookup.setQualifiers(List.of("usd_rate"));
        var intent = new StructuredFeatureIntent();
        intent.setSourceTable("events");
        intent.setDimensions(List.of("user_id", "currency"));
        intent.setMetricType("COUNT");
        intent.setWindowType("LIFETIME");
        intent.setAmountField("amount");
        intent.setUseFxConversion(true);
        intent.setFilterBizType("deposit");
        intent.setTargetTable("metrics");
        intent.setStorageType("HBASE");
        intent.setSinkDatasourceId(4L);
        var trace = new FeatureScriptGeneratorService.AiTraceabilityMeta("test", "test", "1", "session", 1);
        var kafka = metadata.getKafkaSources().get(0);
        var result = compiler.compileFromStructuredIntent(intent, metadata, kafka, lookup, trace);
        assertEquals("COUNT(1)", result.summary().getFormulaDescription());
        assertTrue(result.summary().getFeatureName().contains("DEPOSIT"));
        assertTrue(result.pythonScript().contains("biz_type = DEPOSIT and nonblank currency"));
        assertFalse(result.groovyScript().contains("USD折算"));
        intent.setFeatureName("custom count");
        assertEquals("custom count", compiler.compileFromStructuredIntent(intent, metadata, kafka, lookup, trace)
                .summary().getFeatureName());
    }

    @Test void multiColumnNeedsSelectionEvenIfPromptNamesOne() {
        request.setPrompt("convert using usd_rate");
        expectError("FX_QUALIFIER_REQUIRED");
        request.setFxQualifier(" ");
        expectError("FX_QUALIFIER_REQUIRED");
        lookup.setQualifiers(List.of("usd_rate", "points"));
        expectError("FX_QUALIFIER_REQUIRED");
        request.setFxQualifier("points");
        var result = compiler.generate(request, metadata);
        assertEquals("points", result.summary().getFxQualifier());
        assertTrue(result.pythonScript().contains("fx.points AS fx_rate"));
        assertTrue(result.groovyScript().contains("currency, 'points', BigDecimal.ZERO"));
    }

    @Test void exactMembershipAndIdentifierRequiredEvenForOneColumn() {
        lookup.setQualifiers(List.of("usd_rate"));
        for (String value : List.of("other", "USD_RATE", " usd_rate", "usd.rate")) {
            request.setFxQualifier(value);
            expectError("INVALID_FX_QUALIFIER");
        }
        lookup.setQualifiers(List.of("usd.rate"));
        expectError("INVALID_FX_QUALIFIER");
        request.setFxQualifier(null);
        expectError("INVALID_FX_LOOKUP");
        lookup.setQualifiers(List.of());
        expectError("INVALID_FX_LOOKUP");
        request.setLookupDatasourceIds(List.of());
        request.setFxQualifier("usd_rate");
        expectError("INVALID_FX_QUALIFIER");
        request.setFxQualifier(null);
        assertNull(compiler.generate(request, metadata).summary().getFxQualifier());
    }

    @Test void inferredLookupAndColumnArePinnedAcrossDraftSnapshots() throws Exception {
        request.setPrompt("convert to USD");
        request.setLookupDatasourceIds(List.of());
        lookup.setQualifiers(List.of("usd_rate", "usd_rate"));
        var initial = compiler.generate(request, metadata);
        var snapshot = FeatureOnboardingService.snapshotRequest(request, initial.lookupDatasourceIds(), initial.summary());
        assertNull(request.getFxQualifier());
        assertTrue(request.getLookupDatasourceIds().isEmpty());
        var restored = mapper.readValue(mapper.writeValueAsString(snapshot), FeatureDraftRequest.class);
        assertEquals(List.of(3L), restored.getLookupDatasourceIds());
        assertEquals("usd_rate", restored.getFxQualifier());
        lookup.setQualifiers(List.of("points", "usd_rate"));
        assertEquals("usd_rate", compiler.generate(restored, metadata, 2).summary().getFxQualifier());
        lookup.setQualifiers(List.of("points"));
        assertEquals("INVALID_FX_QUALIFIER", assertThrows(BdpException.class,
                () -> compiler.generate(restored, metadata, 2)).getErrorCode());
    }

    @Test void chosenColumnDrivesScriptsReviewAndIndependentVerification() throws Exception {
        request.setFxQualifier("usd_rate");
        var result = compiler.generate(request, metadata, 2);
        var summary = result.summary();
        assertEquals("usd_rate", summary.getFxQualifier());
        assertTrue(summary.getHbaseLookups().get(0).contains("qualifier=usd_rate"));
        assertTrue(summary.getFormulaDescription().contains("HBase[rates].usd_rate"));
        assertTrue(result.groovyScript().contains("lookupHBaseDecimal('rates', currency, 'usd_rate', BigDecimal.ZERO)"));
        assertTrue(result.pythonScript().contains("\"feature_version\": 2"));
        assertTrue(result.pythonScript().contains("\"fx_qualifier\": \"usd_rate\""));
        assertTrue(result.pythonScript().contains("fx.usd_rate AS fx_rate"));
        assertEquals(List.of("points", "usd_rate"), lookup.getQualifiers());

        var catalog = mock(DatasourceService.class);
        when(catalog.requireActiveVerifiedDatasource(5L, 1L)).thenReturn(new ResolvedStorageSpecDto(
                1L, "events", "KAFKA", "lab", "KAFKA", 1, "events", Map.of(), Map.of()));
        when(catalog.getById(5L, 1L)).thenReturn(new DatasourceResponse());
        when(catalog.requireActiveVerifiedDatasource(5L, 2L)).thenReturn(new ResolvedStorageSpecDto(
                2L, "history", "DORIS", "lab", "DORIS", 1, "dwd_events", Map.of("database", "lab"), Map.of()));
        when(catalog.requireActiveVerifiedDatasource(5L, 3L)).thenReturn(new ResolvedStorageSpecDto(
                3L, "rates", "HBASE_LOOKUP", "lab", "HBASE", 1, "rates", Map.of(), Map.of()));
        var registered = new DatasourceResponse();
        registered.setSchemaMetadata(Map.of("qualifiers", lookup.getQualifiers()));
        when(catalog.getById(5L, 3L)).thenReturn(registered);
        var feature = new BdpFeatureMetaEntity();
        feature.setEnvironmentId(5L);
        feature.setDatasourceId(1L);
        feature.setLookupDatasourceIds("[3]");
        feature.setDimensionsJson(mapper.writeValueAsString(summary.getDimensions()));
        feature.setPythonScript(result.pythonScript());
        feature.setCoreLogicSummary(mapper.writeValueAsString(summary));
        var resolver = new OfflineDatasourceResolver(catalog);
        var inspector = new FeatureInspectionService(null, null, catalog, null, mapper, null, resolver, null, null);
        String sql = inspector.buildIndependentOfflineRecalcSql(feature, summary.getDimensions(), "lab", 1700000000000L);
        assertTrue(sql.contains("fx.usd_rate AS fx_rate"));
        registered.setSchemaMetadata(Map.of("qualifiers", List.of("points")));
        assertEquals("INVALID_FX_LOOKUP", assertThrows(BdpException.class, () -> resolver.resolve(feature)).getErrorCode());
    }

    @Test void aiRequiresManualChoiceForMultipleColumnsAndAcceptsOne() {
        var intent = new StructuredFeatureIntent();
        intent.setSourceTable("events");
        intent.setDimensions(request.getDimensions());
        intent.setMetricType("SUM");
        intent.setWindowType("LIFETIME");
        intent.setAmountField("amount");
        intent.setUseFxConversion(true);
        intent.setFxLookupCode("rates");
        intent.setTargetCurrency("USD");
        intent.setSinkDatasourceId(4L);
        intent.setStorageType("HBASE");
        intent.setTargetTable("metrics");
        var output = new LlmDialogueOutput();
        output.setIntent(intent);
        output.setAction("PRODUCE_INTENT");
        var skill = new SkillDefinition("test", "1", "1", "", "", List.of("SUM"),
                List.of("LIFETIME"), List.of(), List.of("USD"), "", Map.of());
        var validator = new StructuredIntentValidator(mapper);
        var ambiguous = validator.validate("convert to USD", "en", output, metadata, skill, 1L, "HBASE", "metrics");
        assertEquals("NEEDS_CLARIFICATION", ambiguous.status());
        assertNull(ambiguous.validatedIntent());
        assertTrue(ambiguous.assistantReply().contains("manual mode"));
        assertTrue(ambiguous.validationIssues().contains("FX_QUALIFIER_REQUIRED"));
        var trace = new FeatureScriptGeneratorService.AiTraceabilityMeta("test", "test", "1", "session", 1);
        var kafka = metadata.getKafkaSources().get(0);
        assertEquals("FX_QUALIFIER_REQUIRED", assertThrows(BdpException.class,
                () -> compiler.compileFromStructuredIntent(intent, metadata, kafka, lookup, trace)).getErrorCode());
        lookup.setQualifiers(List.of("usd_rate"));
        var missing = validator.validate("convert to USD", "en", output, metadata, skill, 1L, "HBASE", "metrics");
        assertEquals("NEEDS_CLARIFICATION", missing.status());
        kafka.setTableSchemas(Map.of("tableName", "events", "fields", Map.of("amount", "DECIMAL", "currency", "STRING", "user_id", "STRING")));
        var ready = validator.validate("convert to USD", "en", output, metadata, skill, 1L, "HBASE", "metrics");
        assertEquals("READY_FOR_DRAFT", ready.status(), ready::assistantReply);
        assertTrue(ready.assistantReply().contains("usd_rate"));
        var bundle = compiler.compileFromStructuredIntent(intent, metadata, kafka, lookup, trace);
        assertEquals("usd_rate", bundle.summary().getFxQualifier());
    }
}
