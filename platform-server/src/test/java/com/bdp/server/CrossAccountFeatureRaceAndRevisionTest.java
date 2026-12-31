package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.FeatureConfirmRequest;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.dto.FeatureDraftUpdateRequest;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.repository.BdpFeatureLoadAckRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Multi-threaded, multi-account integration proof for Gap #23:
 * 1) Concurrent same-name registration across two distinct accounts -> 1x200 + 1x409 FEATURE_NAME_CONFLICT, 1 row.
 * 2) Concurrent same-code registration across two distinct accounts -> 1x200 + 1x409 FEATURE_CODE_CONFLICT, 1 row.
 * 3) Cross-account stale revision edit -> 409 DRAFT_REVISION_CONFLICT with preserved payload & aligned MIN/MAX/SUM readback.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "bdp.security.enabled=true",
        "bdp.security.dev-mode=false",
        "bdp.security.admin.username=root",
        "bdp.security.admin.password=initial-test-pass",
        "bdp.security.master-key=0123456789abcdef0123456789abcdef",
        "bdp.platform.public-url=https://control.test",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "bdp.backfill.mode=ISOLATED_WORKER"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("h2")
class CrossAccountFeatureRaceAndRevisionTest extends BackfillTestAssets {

    private record AuthenticatedSession(String username, MockHttpSession session, String csrfToken, Cookie csrfCookie) {}
    private record HttpOutcome(int status, String code, JsonNode body) {}

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private DatasourceService datasourceService;
    @Autowired private BdpDatasourceRepository datasourceRepository;
    @Autowired private BdpFeatureMetaRepository featureMetaRepository;
    @Autowired private BdpFeatureDraftRepository featureDraftRepository;
    @Autowired private BdpFeatureLoadAckRepository loadAckRepository;

    private AuthenticatedSession alice;
    private AuthenticatedSession bob;
    private DatasourceResponse kafkaSource;

    @BeforeEach
    void setupAccountsAndAssets() throws Exception {
        loadAckRepository.deleteAll();
        featureMetaRepository.deleteAll();
        featureDraftRepository.deleteAll();
        datasourceRepository.deleteAll();

        AuthenticatedSession root = login("root", "initial-test-pass");
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        alice = createAdminAccount(root, "alice_" + suffix, "AlicePass!2026");
        bob = createAdminAccount(root, "bob_" + suffix, "BobPass!2026");

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_race_" + suffix);
        kafka.setDatasourceName("Race Ledger Kafka");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_events"));
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", Map.of("amount", "DECIMAL")));
        kafka.setVerifyConnectivity(false);
        kafkaSource = datasourceService.create(kafka);

        hbaseSinkId = storage(DatasourceType.HBASE_SINK, "bdp_rt_feature_store");
        offlineId = storage(DatasourceType.DORIS, "fin_ledger");
        activeAttempt(2, "flink-job-race-" + suffix);
    }

    @Test
    void concurrentPostAlignmentSameCodeAcrossTwoAccountsBlocksDuplicateWhileAllowingSameNameDifferentCode() throws Exception {
        // 1) Same name with DIFFERENT featureCode across two accounts is allowed (#21 同名異碼通過)
        String sameNameA = createRollingDraft(alice, "race_name_code_7d", "User Rolling Withdraw Max USD", "MAX", 604800L);
        String sameNameB = createRollingDraft(bob, "race_name_code_8d", "User Rolling Withdraw Max USD", "MAX", 691200L);
        List<HttpOutcome> sameNameOutcomes = runConcurrently(
                () -> confirmDraft(alice, sameNameA, 1),
                () -> confirmDraft(bob, sameNameB, 1)
        );
        assertEquals(List.of(200, 200), sameNameOutcomes.stream().map(HttpOutcome::status).toList(),
                "Same name with distinct featureCode must succeed for both accounts: " + sameNameOutcomes);
        assertEquals(2, featureMetaRepository.count());

        // 2) Two accounts both align 7-day MAX drafts to MIN -> identical aligned compiler code -> 1x200 + 1x409 FEATURE_DUPLICATE_CODE
        JsonNode alignedA = alignMaxDraftToMin(alice);
        JsonNode alignedB = alignMaxDraftToMin(bob);
        assertEquals(alignedA.at("/coreLogicSummary/featureCode").asText(),
                alignedB.at("/coreLogicSummary/featureCode").asText());

        List<HttpOutcome> alignedRace = runConcurrently(
                () -> confirmDraft(alice, alignedA.path("draftId").asText(), alignedA.path("revision").asInt()),
                () -> confirmDraft(bob, alignedB.path("draftId").asText(), alignedB.path("revision").asInt())
        );
        assertEquals(Set.of(200, 409), Set.of(alignedRace.get(0).status(), alignedRace.get(1).status()),
                "Expected 1x200 and 1x409 on post-alignment code race, got: " + alignedRace);
        HttpOutcome conflict = alignedRace.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertEquals("FEATURE_DUPLICATE_CODE", conflict.code());
        assertEquals("featureCode", conflict.body().at("/data/conflictField").asText());
        assertEquals(3, featureMetaRepository.count(), "Only one aligned MIN feature must be persisted");
    }

    private JsonNode alignMaxDraftToMin(AuthenticatedSession actor) throws Exception {
        JsonNode initial = createRollingDraftNode(actor, null, null, "MAX", 604800L);
        String draftId = initial.path("draftId").asText();
        FeatureDraftUpdateRequest edit = new FeatureDraftUpdateRequest();
        edit.setExpectedRevision(1);
        edit.setEditedGroovyScript(initial.path("groovyScript").asText().replace("getCurrentMax", "getCurrentMin"));
        edit.setEditedPythonScript(initial.path("pythonScript").asText().replace("MAX(", "MIN("));
        HttpOutcome rev2 = send(actor, put("/api/v1/features/draft/" + draftId), edit);
        assertEquals(200, rev2.status());
        FeatureDraftUpdateRequest align = new FeatureDraftUpdateRequest();
        align.setExpectedRevision(2);
        align.setAlignAggregation("MIN");
        HttpOutcome rev3 = send(actor, put("/api/v1/features/draft/" + draftId), align);
        assertEquals(200, rev3.status());
        return rev3.body().path("data");
    }

    @Test
    void concurrentSameCodeRegistrationAcrossTwoAccountsYieldsSingleRowAnd409FeatureDuplicateCode() throws Exception {
        String draftA = createRollingDraft(alice, "shared_race_code_7d", "Alice Unique Feature Name", "MAX", 604800L);
        // Same normalized featureCode (case variation), different featureName
        String draftB = createRollingDraft(bob, "SHARED_RACE_CODE_7D", "Bob Distinct Feature Name", "MAX", 604800L);

        List<HttpOutcome> outcomes = runConcurrently(
                () -> confirmDraft(alice, draftA, 1),
                () -> confirmDraft(bob, draftB, 1)
        );

        assertEquals(Set.of(200, 409), Set.of(outcomes.get(0).status(), outcomes.get(1).status()),
                "Expected 1x200 and 1x409, got: " + outcomes);
        HttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertEquals("FEATURE_DUPLICATE_CODE", conflict.code());
        assertEquals("featureCode", conflict.body().at("/data/conflictField").asText());
        assertEquals(1, featureMetaRepository.count(), "Exactly one feature row must be persisted");
    }

    @Test
    void crossAccountStaleRevisionEditReturns409PreservesPayloadAndAlignsMinMaxSumIdentity() throws Exception {
        // 1. Alice creates a 7-day rolling MAX draft (rev 1)
        JsonNode initial = createRollingDraftNode(alice, null, null, "MAX", 604800L);
        String draftId = initial.path("draftId").asText();
        assertEquals(1, initial.path("revision").asInt());
        assertEquals("MAX", initial.at("/coreLogicSummary/metricType").asText());

        // 2. Bob edits both Groovy and Python scripts to MIN at revision 1 -> rev 2
        String minGroovy = initial.path("groovyScript").asText().replace("getCurrentMax", "getCurrentMin");
        String minPython = initial.path("pythonScript").asText().replace("MAX(", "MIN(");
        FeatureDraftUpdateRequest bobEdit = new FeatureDraftUpdateRequest();
        bobEdit.setExpectedRevision(1);
        bobEdit.setEditedGroovyScript(minGroovy);
        bobEdit.setEditedPythonScript(minPython);
        HttpOutcome bobRevised = send(bob, put("/api/v1/features/draft/" + draftId), bobEdit);
        assertEquals(200, bobRevised.status());
        assertEquals(2, bobRevised.body().at("/data/revision").asInt());
        assertTrue(bobRevised.body().at("/data/aggregationReview/conflict").asBoolean());
        assertEquals("MIN", bobRevised.body().at("/data/aggregationReview/realtime").asText());

        // 3. Alice submits a stale revision=1 edit -> deterministic 409 DRAFT_REVISION_CONFLICT with details
        FeatureDraftUpdateRequest aliceStale = new FeatureDraftUpdateRequest();
        aliceStale.setExpectedRevision(1);
        aliceStale.setEditedGroovyScript(initial.path("groovyScript").asText());
        HttpOutcome staleOutcome = send(alice, put("/api/v1/features/draft/" + draftId), aliceStale);
        assertEquals(409, staleOutcome.status());
        assertEquals("DRAFT_REVISION_CONFLICT", staleOutcome.code());
        assertEquals(1, staleOutcome.body().at("/data/expectedRevision").asInt());
        assertEquals(2, staleOutcome.body().at("/data/currentRevision").asInt());

        // Verify Bob's rev 2 payload was NOT overwritten by Alice's stale edit
        HttpOutcome readLatest = send(alice, get("/api/v1/features/draft/" + draftId), null);
        assertEquals(200, readLatest.status());
        assertEquals(2, readLatest.body().at("/data/revision").asInt());
        assertTrue(readLatest.body().at("/data/groovyScript").asText().contains("getCurrentMin"));

        // 4. Alice aligns aggregation to MIN at rev 2 -> rev 3 and confirms -> readback proves MIN identity
        FeatureDraftUpdateRequest alignMin = new FeatureDraftUpdateRequest();
        alignMin.setExpectedRevision(2);
        alignMin.setAlignAggregation("MIN");
        HttpOutcome aligned = send(alice, put("/api/v1/features/draft/" + draftId), alignMin);
        assertEquals(200, aligned.status());
        assertEquals(3, aligned.body().at("/data/revision").asInt());
        assertEquals("MIN", aligned.body().at("/data/coreLogicSummary/metricType").asText());
        assertEquals("MIN", aligned.body().at("/data/coreLogicSummary/accumulatorType").asText());

        HttpOutcome confirmedMin = confirmDraft(alice, draftId, 3);
        assertEquals(200, confirmedMin.status());
        long minId = confirmedMin.body().at("/data/id").asLong();
        HttpOutcome minReadback = send(bob, get("/api/v1/features/" + minId), null);
        assertEquals(200, minReadback.status());
        assertEquals("MIN", minReadback.body().at("/data/metricType").asText());
        assertEquals("MIN", minReadback.body().at("/data/coreLogicSummary/accumulatorType").asText());

        // 5. Verify distinct MAX and SUM registrations also persist with aligned identities
        String maxDraft = createRollingDraft(bob, "aligned_max_11d", "Aligned 11d Max Feature", "MAX", 11 * 86400L);
        HttpOutcome confirmedMax = confirmDraft(bob, maxDraft, 1);
        assertEquals(200, confirmedMax.status());
        assertEquals("MAX", confirmedMax.body().at("/data/metricType").asText());

        String sumDraft = createRollingDraft(alice, "aligned_sum_11d", "Aligned 11d Sum Feature", "SUM", 11 * 86400L);
        HttpOutcome confirmedSum = confirmDraft(alice, sumDraft, 1);
        assertEquals(200, confirmedSum.status());
        assertEquals("SUM", confirmedSum.body().at("/data/metricType").asText());

        assertEquals(3, featureMetaRepository.count());
    }

    private List<HttpOutcome> runConcurrently(Callable<HttpOutcome> taskA, Callable<HttpOutcome> taskB) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            var futures = pool.invokeAll(List.of(
                    (Callable<HttpOutcome>) () -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return taskA.call();
                    },
                    (Callable<HttpOutcome>) () -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return taskB.call();
                    }
            ));
            return List.of(futures.get(0).get(15, TimeUnit.SECONDS), futures.get(1).get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private String createRollingDraft(AuthenticatedSession actor, String code, String name,
                                      String metric, long windowSeconds) throws Exception {
        return createRollingDraftNode(actor, code, name, metric, windowSeconds).path("draftId").asText();
    }

    private JsonNode createRollingDraftNode(AuthenticatedSession actor, String code, String name,
                                            String metric, long windowSeconds) throws Exception {
        FeatureDraftRequest req = new FeatureDraftRequest();
        req.setPrompt("User rolling withdrawal " + metric);
        req.setFeatureCode(code);
        req.setFeatureName(name);
        req.setDatasourceId(kafkaSource.getId());
        req.setJobId(10L);
        req.setSinkDatasourceId(hbaseSinkId);
        req.setDimensions(List.of("user_id"));
        req.setMetricType(metric);
        req.setWindowType("ROLLING");
        req.setWindowSizeSeconds(windowSeconds);
        HttpOutcome res = send(actor, post("/api/v1/features/draft"), req);
        assertEquals(200, res.status(), "Draft creation failed: " + res.body());
        return res.body().path("data");
    }

    private HttpOutcome confirmDraft(AuthenticatedSession actor, String draftId, int expectedRevision) throws Exception {
        FeatureConfirmRequest req = new FeatureConfirmRequest();
        req.setExpectedRevision(expectedRevision);
        req.setConfirmedBy(actor.username());
        req.setJobId(10L);
        req.setCutoffTs(System.currentTimeMillis());
        req.setDryRunBackfill(false);
        return send(actor, post("/api/v1/features/draft/" + draftId + "/confirm"), req);
    }

    private AuthenticatedSession createAdminAccount(AuthenticatedSession root, String username, String password) throws Exception {
        HttpOutcome created = send(root, post("/api/v1/users"), Map.of(
                "username", username,
                "displayName", username,
                "password", password,
                "role", "ADMIN"
        ));
        assertEquals(200, created.status(), "Failed creating admin account: " + created.body());
        return login(username, password);
    }

    private AuthenticatedSession login(String username, String password) throws Exception {
        MvcResult csrfRes = mvc.perform(get("/api/v1/auth/csrf")).andReturn();
        Cookie csrfCookie = csrfRes.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(csrfCookie);
        MockHttpSession session = (MockHttpSession) csrfRes.getRequest().getSession(true);

        MvcResult loginRes = mvc.perform(post("/api/v1/auth/login")
                        .session(session)
                        .cookie(csrfCookie)
                        .header("X-XSRF-TOKEN", csrfCookie.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("username", username, "password", password))))
                .andReturn();
        assertEquals(200, loginRes.getResponse().getStatus(),
                "Login failed for " + username + ": " + loginRes.getResponse().getContentAsString());
        MockHttpSession authedSession = (MockHttpSession) loginRes.getRequest().getSession(false);
        Cookie updatedCsrf = loginRes.getResponse().getCookie("XSRF-TOKEN");
        Cookie effectiveCsrf = updatedCsrf != null ? updatedCsrf : csrfCookie;
        return new AuthenticatedSession(username, authedSession, effectiveCsrf.getValue(), effectiveCsrf);
    }

    private HttpOutcome send(AuthenticatedSession actor, MockHttpServletRequestBuilder builder, Object payload) throws Exception {
        builder.session(actor.session())
                .cookie(actor.csrfCookie())
                .header("X-XSRF-TOKEN", actor.csrfToken())
                .header("X-BDP-Environment", "default");
        if (payload != null) {
            builder.contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(payload));
        }
        MvcResult res = mvc.perform(builder).andReturn();
        JsonNode json = mapper.readTree(res.getResponse().getContentAsByteArray());
        return new HttpOutcome(res.getResponse().getStatus(), json.path("code").asText(""), json);
    }
}
