package com.bdp.explorer.doris;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.ExplorerTestApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end Spring Boot + MockMvc live dual-version functional verification against both
 * Doris 4.2.0 ({@code 127.0.0.1:9030}) and Doris 5.0 ({@code 127.0.0.1:29030}) registered
 * concurrently inside the SAME environment via the real {@code ExplorerClusterRegistry},
 * {@code ExplorerClustersController}, {@code DorisExplorerController}, {@code DorisExplorerService},
 * and {@code DorisJdbcFactory}.
 */
@SpringBootTest(
        classes = {ExplorerTestApplication.class},
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=0123456789abcdef0123456789abcdef",
                "bdp.upgrade.runner.enabled=false"
        }
)
@AutoConfigureMockMvc
class DorisLiveDualVersionVerificationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EnvironmentService environmentService;

    @Autowired
    private ClusterService clusterService;

    @Autowired
    private BdpClusterRepository clusterRepository;

    @BeforeEach
    void cleanClusters() {
        clusterRepository.deleteAll();
    }

    private static boolean tcpOpen(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 1000);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static Path resolveRepoRoot() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (Files.exists(cwd.resolve("platform-data-explorer"))) {
            return cwd;
        }
        if (cwd.getParent() != null && Files.exists(cwd.getParent().resolve("platform-data-explorer"))) {
            return cwd.getParent();
        }
        return cwd;
    }

    private static String readOptionalFile(Path file) {
        try {
            if (Files.isRegularFile(file)) {
                return Files.readString(file, StandardCharsets.UTF_8).trim();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String readEnvDorisPassword(Path repoRoot) {
        String envVal = System.getenv("BDP_DORIS_PASSWORD");
        if (envVal != null) {
            return envVal.trim();
        }
        Path dotEnv = repoRoot.resolve(".env");
        if (Files.isRegularFile(dotEnv)) {
            try {
                for (String line : Files.readAllLines(dotEnv, StandardCharsets.UTF_8)) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("BDP_DORIS_PASSWORD=")) {
                        String val = trimmed.substring("BDP_DORIS_PASSWORD=".length()).trim();
                        if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                            val = val.substring(1, val.length() - 1);
                        }
                        return val;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    @Test
    void verifiesLiveDoris42AndDoris50MultiClusterSwitchingOverRealRestControllers() throws Exception {
        Assumptions.assumeTrue(tcpOpen("127.0.0.1", 9030), "Live Doris 4.2.0 (:9030) not reachable; skipping live check");
        Assumptions.assumeTrue(tcpOpen("127.0.0.1", 29030), "Live Doris 5.0 (:29030) not reachable; skipping live check");

        Path repoRoot = resolveRepoRoot();
        String doris4Pwd = readEnvDorisPassword(repoRoot);
        String doris5Pwd = readOptionalFile(repoRoot.resolve(".doris5_password"));
        Assumptions.assumeFalse(doris5Pwd.isBlank(), "Doris 5.0 local credential file absent; skipping live check");

        EnvironmentResponse env = ensureEnv("live_dual_doris", "Live Dual Doris 4.2 & 5.0");

        // Register BOTH live Doris 4.2.0 and live Doris 5.0 clusters in the SAME environment (probed via REAL ClusterPhysicalProber!)
        createDorisCluster(env.getId(), "doris-wsl-local", "Doris 4.2.0 (WSL2)", "4.2.0", true,
                Map.of("feHost", "127.0.0.1", "queryPort", 9030, "feHttpPort", 8030, "beHttpPort", 8040, "database", "bdp_demo", "username", "root"),
                Map.of("password", doris4Pwd));
        createDorisCluster(env.getId(), "doris-5-soak4h", "Apache Doris 5.0 (3FE+3BE)", "5.0", false,
                Map.of("feHost", "127.0.0.1", "queryPort", 29030, "feHttpPort", 28030, "beHttpPort", 28040, "username", "root"),
                Map.of("password", doris5Pwd));

        // 1. Verify GET /api/v1/explorer/clusters returns both clusters in default-first order with zero secrets
        String clustersRaw = mockMvc.perform(get("/api/v1/explorer/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, "live_dual_doris"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        if (!doris4Pwd.isBlank()) {
            assertFalse(clustersRaw.contains(doris4Pwd));
        }
        assertFalse(clustersRaw.contains(doris5Pwd));
        JsonNode dorisClusters = objectMapper.readTree(clustersRaw).path("data").path("doris");
        assertEquals(2, dorisClusters.size());
        assertEquals("doris-wsl-local", dorisClusters.get(0).path("id").asText());
        assertEquals("doris-5-soak4h", dorisClusters.get(1).path("id").asText());

        // 2. Live HTTP queries against Doris 4.2.0 (:9030)
        JsonNode dbs42 = getJson("/api/v1/explorer/doris/doris-wsl-local/databases?includeSystem=false");
        assertTrue(dbs42.size() >= 1);
        String sampleDb42 = dbs42.get(0).path("name").asText();
        JsonNode tables42 = getJson("/api/v1/explorer/doris/doris-wsl-local/databases/" + sampleDb42 + "/tables");
        int schemaCols42 = 0;
        if (tables42.size() > 0) {
            String sampleTbl42 = tables42.get(0).path("name").asText();
            JsonNode schema42 = getJson("/api/v1/explorer/doris/doris-wsl-local/databases/"
                    + sampleDb42 + "/tables/" + sampleTbl42 + "/schema");
            schemaCols42 = schema42.path("columns").size();
            assertTrue(schemaCols42 > 0);
        }

        JsonNode ver42 = postSql("doris-wsl-local", Map.of("sql", "SELECT @@version_comment AS ver, DATABASE() AS current_db", "limit", 10));
        String ver42Str = ver42.path("rows").get(0).path("ver").asText();
        assertTrue(ver42Str.contains("4.2"), "Expected Doris 4.2.x version_comment, got: " + ver42Str);
        assertEquals("bdp_demo", ver42.path("rows").get(0).path("current_db").asText());

        // Explicit empty database ("") clears defaultDatabase ("bdp_demo") over real HTTP controller
        JsonNode cleared42 = postSql("doris-wsl-local", Map.of("sql", "SELECT DATABASE() AS current_db", "database", "", "limit", 10));
        assertEquals("", cleared42.path("database").asText());
        String clearedDbVal = cleared42.path("rows").get(0).path("current_db").asText("");
        assertTrue(clearedDbVal.isEmpty());

        Set<String> vars42 = querySessionVariableNames("doris-wsl-local");

        // 3. Switch in the SAME environment to Doris 5.0 (:29030, 3FE + 3BE) over real HTTP controller
        JsonNode dbs50 = getJson("/api/v1/explorer/doris/doris-5-soak4h/databases?includeSystem=true");
        assertTrue(dbs50.size() >= 1);
        String sampleDb50 = "information_schema";
        int userDbCount50 = 0;
        for (JsonNode d : dbs50) {
            if (!d.path("system").asBoolean()) {
                if (userDbCount50 == 0) {
                    sampleDb50 = d.path("name").asText();
                }
                userDbCount50++;
            }
        }
        JsonNode tables50 = getJson("/api/v1/explorer/doris/doris-5-soak4h/databases/" + sampleDb50 + "/tables");
        int schemaCols50 = 0;
        if (tables50.size() > 0) {
            String sampleTbl50 = tables50.get(0).path("name").asText();
            JsonNode schema50 = getJson("/api/v1/explorer/doris/doris-5-soak4h/databases/"
                    + sampleDb50 + "/tables/" + sampleTbl50 + "/schema");
            schemaCols50 = schema50.path("columns").size();
            assertTrue(schemaCols50 > 0);
        }

        JsonNode ver50 = postSql("doris-5-soak4h", Map.of(
                "sql", "SELECT @@version_comment AS ver, 1 AS id, 2 AS id, 3 AS id_2",
                "database", "",
                "limit", 10));
        String ver50Str = ver50.path("rows").get(0).path("ver").asText();
        assertNotEquals(ver42Str, ver50Str, "Doris 5.0 and Doris 4.2.0 endpoints must report distinct engine builds");

        JsonNode fe50 = postSql("doris-5-soak4h", Map.of("sql", "SHOW FRONTENDS", "database", "", "limit", 20));
        JsonNode be50 = postSql("doris-5-soak4h", Map.of("sql", "SHOW BACKENDS", "database", "", "limit", 20));
        assertTrue(fe50.path("rowCount").asInt() >= 3, "Expected 3 FE nodes on Doris 5.0 cluster");
        assertTrue(be50.path("rowCount").asInt() >= 3, "Expected 3 BE nodes on Doris 5.0 cluster");
        String feBuildVersion50 = fe50.path("rows").get(0).path("Version").asText("");

        // Compute engine-level session variables introduced in Doris 5.0 build vs Doris 4.2.0
        Set<String> vars50 = querySessionVariableNames("doris-5-soak4h");
        List<String> newDoris50Variables = vars50.stream()
                .filter(v -> !vars42.contains(v))
                .sorted()
                .toList();
        assertFalse(newDoris50Variables.isEmpty(),
                "Doris 5.0 engine build should expose new session variables absent from Doris 4.2.0");

        // Write sanitized provenance report
        List<Map<String, Object>> clusterEvidence = new ArrayList<>();
        Map<String, Object> ev42 = new LinkedHashMap<>();
        ev42.put("clusterCode", "doris-wsl-local");
        ev42.put("endpoint", "127.0.0.1:9030");
        ev42.put("versionComment", ver42Str);
        ev42.put("sessionVariableCount", vars42.size());
        ev42.put("userDatabaseCount", dbs42.size());
        ev42.put("sampleDatabase", sampleDb42);
        ev42.put("tableCountInSampleDb", tables42.size());
        ev42.put("sampleTableSchemaColumns", schemaCols42);
        ev42.put("explicitEmptyDbCleared", true);
        clusterEvidence.add(ev42);

        Map<String, Object> ev50 = new LinkedHashMap<>();
        ev50.put("clusterCode", "doris-5-soak4h");
        ev50.put("endpoint", "127.0.0.1:29030");
        ev50.put("buildProvenanceNote", "Local CMake build from Doris 5.0 development branch (DORIS_BUILD_VERSION=0.0.0-<git_sha>) running 3FE+3BE in isolated NetNS");
        ev50.put("versionComment", ver50Str);
        ev50.put("feReportedVersion", feBuildVersion50);
        ev50.put("frontendsCount", fe50.path("rowCount").asInt());
        ev50.put("backendsCount", be50.path("rowCount").asInt());
        ev50.put("sessionVariableCount", vars50.size());
        ev50.put("newEngineVariablesVs420Count", newDoris50Variables.size());
        ev50.put("newEngineVariablesVs420Sample", newDoris50Variables.subList(0, Math.min(15, newDoris50Variables.size())));
        ev50.put("totalDatabaseCount", dbs50.size());
        ev50.put("userDatabaseCount", userDbCount50);
        ev50.put("sampleDatabase", sampleDb50);
        ev50.put("tableCountInSampleDb", tables50.size());
        ev50.put("sampleTableSchemaColumns", schemaCols50);
        clusterEvidence.add(ev50);

        Path reportDir = repoRoot.resolve("target/wave5-evidence");
        Files.createDirectories(reportDir);
        Path reportFile = reportDir.resolve("doris-dual-version-explorer-verify.json");
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("verifiedAt", Instant.now().toString());
        report.put("verificationStack", "Real SpringBootTest + MockMvc + ExplorerClusterRegistry + DorisExplorerController + DorisJdbcFactory");
        report.put("environmentCode", "live_dual_doris");
        report.put("sameEnvironmentClusterSwitchingVerified", true);
        report.put("clusters", clusterEvidence);
        ObjectMapper pretty = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        Files.writeString(reportFile, pretty.writeValueAsString(report), StandardCharsets.UTF_8);
    }

    private Set<String> querySessionVariableNames(String clusterCode) throws Exception {
        JsonNode res = postSql(clusterCode, Map.of("sql", "SHOW VARIABLES", "database", "", "limit", 1000));
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode row : res.path("rows")) {
            String name = row.path("Variable_name").asText("");
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    private JsonNode getJson(String path) throws Exception {
        String raw = mockMvc.perform(get(path)
                        .header(EnvironmentContextResolver.HEADER_NAME, "live_dual_doris"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(raw).path("data");
    }

    private JsonNode postSql(String clusterCode, Map<String, Object> body) throws Exception {
        String raw = mockMvc.perform(post("/api/v1/explorer/doris/" + clusterCode + "/sql")
                        .header(EnvironmentContextResolver.HEADER_NAME, "live_dual_doris")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(raw).path("data");
    }

    private EnvironmentResponse ensureEnv(String code, String name) {
        try {
            return environmentService.getByCode(code);
        } catch (BdpException ex) {
            EnvironmentRequest req = new EnvironmentRequest();
            req.setEnvCode(code);
            req.setEnvName(name);
            req.setDefaultEnv(false);
            return environmentService.create(req);
        }
    }

    private void createDorisCluster(Long envId,
                                    String code,
                                    String name,
                                    String version,
                                    boolean makeDefault,
                                    Map<String, Object> conn,
                                    Map<String, Object> sec) {
        ClusterRequest req = new ClusterRequest();
        req.setClusterCode(code);
        req.setClusterName(name);
        req.setClusterType("DORIS");
        req.setVersion(version);
        req.setDefaultCluster(makeDefault);
        req.setConnectionConfig(conn);
        req.setSecretConfig(sec);
        req.setVerifyNow(true);
        req.setStatus(BdpClusterEntity.STATUS_ACTIVE);
        clusterService.createCluster(envId, req);
    }
}
