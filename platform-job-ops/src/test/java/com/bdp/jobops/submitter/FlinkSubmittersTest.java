package com.bdp.jobops.submitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.bdp.cluster.connectivity.FlinkEndpointResolver;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.jobops.entity.*;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

class FlinkSubmittersTest {
    static final String TOKEN =
            "bdp_att_01234567890123456789012345678901_abcdefghijklmnopqrstuvwxyABCDEFGHIJKLMNOPQR";
    static final String JOB_ID = "0123456789abcdef0123456789abcdef";
    final ObjectMapper mapper = new ObjectMapper();
    final RuntimeArguments args = new RuntimeArguments(false, "https://platform.example", "");
    Path dir;

    @BeforeEach
    void setup() throws Exception {
        dir =
                Files.createDirectories(
                        Path.of("target", "submitter-tests", UUID.randomUUID().toString()));
    }

    @AfterEach
    void retireTestCredentials() throws Exception {
        if (Files.exists(dir.resolve("share/.bdp-flink-share"))) volume().sweep(id -> true);
    }

    private AttemptFiles volume() throws Exception {
        Path volume = Files.createDirectories(dir.resolve("share")).toAbsolutePath();
        if (!Files.exists(volume.resolve(".bdp-flink-share")))
            Files.createFile(volume.resolve(".bdp-flink-share"));
        return new AttemptFiles(volume.toString(), "/mnt/runtime");
    }

    /** The child has its own mount mapping. It receives no token or control-plane path in argv. */
    public static class RuntimeReader {
        public static void main(String[] args) throws Exception {
            Path relative = Path.of("/mnt/runtime").relativize(Path.of(args[0]));
            if (relative.getNameCount() != 1 || !Files.isRegularFile(relative)) System.exit(2);
            byte[] bytes = Files.readAllBytes(relative);
            System.exit(
                    java.security.MessageDigest.isEqual(bytes, System.in.readAllBytes()) ? 0 : 3);
        }
    }

    private int remoteRead(String path, Path mount) throws Exception {
        String javaBinary = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path tests =
                Path.of(
                        RuntimeReader.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        var process =
                new ProcessBuilder(
                                javaBinary,
                                "-cp",
                                tests.toString(),
                                RuntimeReader.class.getName(),
                                path)
                        .directory(mount.toFile())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try (var input = process.getOutputStream()) {
            input.write(TOKEN.getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        return process.exitValue();
    }

    SubmissionContext context(String mode, Map<String, Object> overrides) {
        Map<String, Object> cfg =
                new LinkedHashMap<>(
                        Map.of(
                                "flinkHome",
                                dir.toString(),
                                "jarUri",
                                "hdfs://namenode/jobs/runtime.jar",
                                "providedConnectorsVerified",
                                true,
                                "yarnQueue",
                                "streaming",
                                "k8sClusterId",
                                "bdp-runtime",
                                "k8sNamespace",
                                "analytics",
                                "k8sServiceAccount",
                                "bdp-runtime",
                                "k8sContainerImage",
                                "registry/runtime:2.3",
                                "deploymentMode",
                                mode));
        cfg.put("k8sApiUrl","https://kube.example:6443");
        cfg.put("hadoopConfDir",dir.toString());
        cfg.put("yarnResourceManagerUrl","https://rm.example:8090");
        cfg.putAll(overrides);
        var cluster =
                new ResolvedClusterConfig(
                        1L,
                        1L,
                        "flink",
                        "Flink",
                        "FLINK",
                        "2.3",
                        mode,
                        mode.equals("YARN_APPLICATION") ? "yarn-123" : "k8s-namespace-abc",
                        true,
                        "ACTIVE",
                        1,
                        cfg,
                        Map.of());
        var job = new BdpComputeJobEntity();
        job.setId(1L);
        job.setJobName("test");
        var a = new BdpJobSubmissionAttemptEntity();
        a.setId(2L);
        a.setJobId(1L);
        a.setCorrelationId(JOB_ID);
        a.setSubmissionMode(mode);
        a.setParallelism(2);
        return new SubmissionContext(job, a, cluster, Map.of(), TOKEN);
    }

    private void writeYarnSite(String host, int port) throws Exception {
        Files.writeString(dir.resolve("yarn-site.xml"), """
            <configuration>
              <property><name>yarn.resourcemanager.hostname</name><value>%s</value></property>
              <property><name>yarn.resourcemanager.webapp.https.address</name><value>%s:%d</value></property>
            </configuration>
            """.formatted(host,host,port));
    }

    @Test
    void mismatchedPlatformIsRejectedBeforeSecretCreationOrExecution() throws Exception {
        var runner = mock(CliProcessRunner.class);
        var rest = mock(FlinkRestOperations.class);
        var k8s = new KubernetesApplicationFlinkJobSubmitter(runner,rest,args,mapper);
        when(runner.run(anyList(),anyMap(),isNull(),any())).thenReturn(
                new CliProcessRunner.Result(0,"wrong-uid"), new CliProcessRunner.Result(0,"abc"),
                new CliProcessRunner.Result(0,"prod|https://wrong.example:6443"));
        for (int i = 0; i < 2; i++) {
            var ex = assertThrows(BdpException.class, () -> k8s.submit(context(k8s.supportedMode(),Map.of())));
            assertEquals("PLATFORM_TARGET_MISMATCH",ex.getErrorCode());
            assertEquals(409,ex.getHttpStatus());
        }
        verify(runner, times(3)).run(anyList(),anyMap(),isNull(),any());
        verifyNoMoreInteractions(runner);
        clearInvocations(runner);
        var yarn = new YarnApplicationFlinkJobSubmitter(runner,rest,args,mock(KeytabMaterializer.class));
        for (int i=0; i<3; i++) {
            writeYarnSite(i==0 ? "wrong.example" : "rm.example",i==1 ? 9090 : 8090);
            var ex = assertThrows(BdpException.class, () -> yarn.submit(context(yarn.supportedMode(),Map.of())));
            assertEquals(409,ex.getHttpStatus());
            assertEquals("PLATFORM_TARGET_MISMATCH",ex.getErrorCode());
        }
        verify(rest).matchesYarnIdentity(any());
        verifyNoInteractions(runner);
    }

    @Test
    void yarnContainerEnvironmentAndExternalApplicationId() throws Exception {
        var runner = mock(CliProcessRunner.class);
        var rest = mock(FlinkRestOperations.class);
        writeYarnSite("rm.example",8090);
        when(rest.matchesYarnIdentity(any())).thenReturn(true);
        AtomicReference<Path> confDir = new AtomicReference<>();
        when(runner.run(anyList(), anyMap(), isNull(), any()))
                .thenAnswer(
                        inv -> {
                            List<String> command = inv.getArgument(0);
                            Map<String, String> env = inv.getArgument(1);
                            confDir.set(Path.of(env.get("FLINK_CONF_DIR")));
                            assertTrue(command.contains("run-application"));
                            assertEquals("35",command.get(command.indexOf("--state-ttl-days")+1));
                            assertTrue(command.contains("yarn-application"));
                            assertTrue(command.contains("-Dyarn.application.queue=streaming"));
                            assertFalse(command.toString().contains(TOKEN));
                            String yaml = Files.readString(confDir.get().resolve("config.yaml"));
                            assertTrue(
                                    yaml.contains(
                                            "containerized.master.env.BDP_ATTEMPT_TOKEN: \""
                                                    + TOKEN
                                                    + "\""));
                            assertTrue(
                                    yaml.contains(
                                            "containerized.taskmanager.env.BDP_ATTEMPT_TOKEN"));
                            return new CliProcessRunner.Result(
                                    0,
                                    "Submitted application application_123456789_0001 JobID "
                                            + JOB_ID);
                        });
        try (var files = new KeytabMaterializer(dir.resolve("secrets"))) {
            var s = new YarnApplicationFlinkJobSubmitter(runner, rest, args, files);
            var result = s.submit(context("YARN_APPLICATION", Map.of()));
            assertTrue(s.isExperimental());
            assertEquals("application_123456789_0001", result.externalAppId());
            assertEquals(JOB_ID, result.flinkJobId());
            assertEquals("SUBMITTING", result.status());
            assertFalse(Files.exists(confDir.get()));
        }
    }

    @Test
    void kubernetesUsesImageRefAndSecretStdinWithoutCliToken() throws Exception {
        var runner = mock(CliProcessRunner.class);
        var rest = mock(FlinkRestOperations.class);
        when(runner.run(anyList(), anyMap(), any(), any()))
                .thenAnswer(
                        inv -> {
                            List<String> command = inv.getArgument(0);
                            assertFalse(command.toString().contains(TOKEN));
                            if (command.get(0).equals("kubectl")) {
                                if (command.contains("config"))
                                    return new CliProcessRunner.Result(0,"prod|https://kube.example:6443");
                                assertTrue(command.contains("--server=https://kube.example:6443"));
                                assertTrue(command.contains("--namespace=analytics"));
                                if (command.contains("get")) return new CliProcessRunner.Result(0,"abc");
                                JsonNode manifest = mapper.readTree((String) inv.getArgument(2));
                                assertEquals(
                                        TOKEN, manifest.path("stringData").path("token").asText());
                                return new CliProcessRunner.Result(0, "created");
                            }
                            assertTrue(
                                    command.contains(
                                            "-Dkubernetes.container.image.ref=registry/runtime:2.3"));
                            assertTrue(command.contains("-Dkubernetes.namespace=analytics"));
                            assertTrue(command.contains("-Dkubernetes.context=prod"));
                            assertTrue(command.contains("-Dkubernetes.master.url=https://kube.example:6443"));
                            assertTrue(
                                    command.contains("-Dkubernetes.service-account=bdp-runtime"));
                            assertTrue(
                                    command.stream()
                                            .anyMatch(
                                                    v ->
                                                            v.startsWith(
                                                                    "-Dkubernetes.env.secretKeyRef=env:BDP_ATTEMPT_TOKEN,secret:")));
                            return new CliProcessRunner.Result(
                                    0, "Cluster bdp-runtime-2 deployed; JobID " + JOB_ID);
                        });
        var s = new KubernetesApplicationFlinkJobSubmitter(runner, rest, args, mapper);
        assertTrue(s.isExperimental());
        assertEquals(
                "bdp-runtime-2", s.submit(context(s.supportedMode(), Map.of())).externalAppId());
    }

    @Test
    void applicationDiscoversAttemptEndpointIndependentlyOfSessionRest() throws Exception {
        var rest = mock(FlinkRestOperations.class);
        when(rest.confirmedStatus(any())).thenReturn("RUNNING");
        var submitter = new KubernetesApplicationFlinkJobSubmitter(mock(CliProcessRunner.class), rest, args, mapper);
        var c = context(submitter.supportedMode(), Map.of("restUrl","https://session.example:8081"));
        var result = submitter.observe(c);
        assertTrue(result.resolvedRestUrl().contains("bdp-runtime-2-rest."));
        assertFalse(result.resolvedRestUrl().contains("session.example"));
    }

    @Test
    void applicationCancelFallsBackToCliAndRequiresConfirmation() throws Exception {
        var runner = mock(CliProcessRunner.class);
        var rest = mock(FlinkRestOperations.class);
        when(rest.cancel(any())).thenThrow(new java.io.IOException("REST unavailable"));
        try (var files = new KeytabMaterializer(dir)) {
            List<ApplicationFlinkJobSubmitter> submitters =
                    List.of(
                            new YarnApplicationFlinkJobSubmitter(runner, rest, args, files),
                            new KubernetesApplicationFlinkJobSubmitter(runner, rest, args, mapper));
            for (var s : submitters) {
                var c = context(s.supportedMode(), Map.of());
                c.attempt().setFlinkJobId(JOB_ID);
                c.attempt()
                        .setExternalAppId(
                                s.supportedMode().equals("YARN_APPLICATION")
                                        ? "application_123_1"
                                        : "bdp-runtime-2");
                when(runner.run(anyList(), anyMap(), isNull(), any()))
                        .thenReturn(new CliProcessRunner.Result(0, "Cancelled job " + JOB_ID));
                assertTrue(s.cancel(c));
                assertTrue(s.buildCancelCommand(c).contains("cancel"));
                when(runner.run(anyList(), anyMap(), isNull(), any()))
                        .thenReturn(new CliProcessRunner.Result(1, "failed"));
                assertFalse(s.cancel(c));
                when(runner.run(anyList(), anyMap(), isNull(), any()))
                        .thenReturn(new CliProcessRunner.Result(0, "request accepted"));
                assertFalse(s.cancel(c));
            }
        }
    }

    @Test
    void applicationRequiresAccessibleJarAndConnectorVerification() {
        var s =
                new KubernetesApplicationFlinkJobSubmitter(
                        mock(CliProcessRunner.class),
                        mock(FlinkRestOperations.class),
                        args,
                        mapper);
        assertThrows(
                BdpException.class,
                () ->
                        s.buildCommand(
                                context(
                                        s.supportedMode(),
                                        Map.of("jarUri", "file:///tmp/runtime.jar"))));
        assertThrows(
                BdpException.class,
                () ->
                        s.buildCommand(
                                context(
                                        s.supportedMode(),
                                        Map.of("providedConnectorsVerified", false))));
        assertThrows(
                BdpException.class,
                () ->
                        s.buildCommand(
                                context(
                                        s.supportedMode(),
                                        Map.of("jarUri", "https://user:secret@host/runtime.jar"))));
    }

    @Test
    void sessionUploadsRealJarWithBasicAuthAndOnlyProtectedTokenFile() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<JsonNode> payload = new AtomicReference<>();
        AtomicInteger uploads = new AtomicInteger();
        AtomicReference<String> auth = new AtomicReference<>();
        server.createContext(
                "/jars/upload",
                e -> {
                    uploads.incrementAndGet();
                    auth.set(e.getRequestHeaders().getFirst("Authorization"));
                    assertTrue(
                            new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                                    .contains("jar-content"));
                    byte[] b = "{\"filename\":\"/tmp/runtime.jar\"}".getBytes();
                    e.sendResponseHeaders(200, b.length);
                    e.getResponseBody().write(b);
                    e.close();
                });
        server.createContext(
                "/jars/runtime.jar/run",
                e -> {
                    payload.set(mapper.readTree(e.getRequestBody()));
                    byte[] b = ("{\"jobid\":\"" + JOB_ID + "\"}").getBytes();
                    e.sendResponseHeaders(200, b.length);
                    e.getResponseBody().write(b);
                    e.close();
                });
        server.start();
        try (var files = new KeytabMaterializer(dir.resolve("secrets"))) {
            var c =
                    context(
                            "SESSION_REST",
                            Map.of("restUrl", "http://127.0.0.1:" + server.getAddress().getPort()));
            var cluster = c.cluster();
            cluster =
                    new ResolvedClusterConfig(
                            cluster.id(),
                            cluster.environmentId(),
                            cluster.clusterCode(),
                            cluster.clusterName(),
                            cluster.clusterType(),
                            cluster.version(),
                            cluster.deploymentMode(),
                            cluster.physicalClusterId(),
                            true,
                            "ACTIVE",
                            1,
                            cluster.connectionConfig(),
                            Map.of("basicAuthUsername", "probe", "basicAuthPassword", "secret"));
            c = new SubmissionContext(c.job(), c.attempt(), cluster, c.options(), TOKEN);
            Path jar = dir.resolve("runtime.jar");
            Files.writeString(jar, "jar-content");
            var rest = new FlinkRestOperations(new FlinkEndpointResolver(true), mapper);
            var s = new SessionRestFlinkJobSubmitter(rest, args, files, mapper, jar.toString());
            s.setAttemptFiles(volume());
            var result = s.submit(c);
            assertEquals(JOB_ID, result.flinkJobId());
            assertEquals("SUBMITTING", result.status());
            assertFalse(s.isExperimental());
            assertEquals(1, uploads.get());
            assertEquals(
                    "Basic " + Base64.getEncoder().encodeToString("probe:secret".getBytes()),
                    auth.get());
            var list =
                    mapper.convertValue(
                            payload.get().get("programArgsList"),
                            new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
            assertFalse(list.contains("--attempt-token"));
            assertFalse(list.contains("--mysql-password"));
            assertFalse(list.contains("--doris-password"));
            assertFalse(list.toString().contains(TOKEN));
            assertFalse(list.toString().contains("/home/bdp-local"));
            assertTrue(
                    list.containsAll(
                            List.of(
                                    "--attempt-id",
                                    "--job-id",
                                    "--job-name",
                                    "--parallelism",
                                    "--platform-callback-url",
                                    "--poll-interval-ms",
                                    "--checkpoint-interval-ms")));
            String path = list.get(list.indexOf("--attempt-token-file") + 1);
            assertEquals("/mnt/runtime/attempt-2.token", path);
            Path share = dir.resolve("share");
            assertEquals(0, remoteRead(path, share));
            assertEquals(2, remoteRead(path, Files.createDirectories(dir.resolve("unmounted"))));
            var restarted = volume();
            restarted.sweep(id -> false);
            assertEquals(0, remoteRead(path, share));
            restarted.sweep(id -> id == 2L);
            assertEquals(2, remoteRead(path, share));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void restCancelAcceptanceRequiresTerminalStatus() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicBoolean canceled = new AtomicBoolean(false);
        server.createContext(
                "/jobs/" + JOB_ID,
                e -> {
                    byte[] body =
                            ("PATCH".equals(e.getRequestMethod())
                                            ? "{}"
                                            : "{\"state\":\""
                                                    + (canceled.get() ? "CANCELED" : "CANCELLING")
                                                    + "\"}")
                                    .getBytes();
                    e.sendResponseHeaders(200, body.length);
                    e.getResponseBody().write(body);
                    e.close();
                });
        server.start();
        try {
            var c =
                    context(
                            "SESSION_REST",
                            Map.of("restUrl", "http://127.0.0.1:" + server.getAddress().getPort()));
            c.attempt().setFlinkJobId(JOB_ID);
            var rest = new FlinkRestOperations(new FlinkEndpointResolver(true), mapper);
            assertFalse(rest.cancel(c));
            canceled.set(true);
            assertTrue(rest.cancel(c));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void missingJarAndInsecureCallbackAreDefinitive() {
        try (var files = new KeytabMaterializer(dir)) {
            var s =
                    new SessionRestFlinkJobSubmitter(
                            mock(FlinkRestOperations.class),
                            args,
                            files,
                            mapper,
                            dir.resolve("missing.jar").toString());
            assertFalse(
                    assertThrows(
                                    SubmissionFailure.class,
                                    () -> s.submit(context("SESSION_REST", Map.of())))
                            .isAmbiguous());
            var c = context("SESSION_REST", Map.of());
            var insecure =
                    new SubmissionContext(
                            c.job(),
                            c.attempt(),
                            c.cluster(),
                            Map.of("platformCallbackUrl", "http://platform.example"),
                            TOKEN);
            assertEquals(
                    "INSECURE_CALLBACK_URL",
                    assertThrows(BdpException.class, () -> s.submit(insecure)).getErrorCode());
        }
    }

    @Test
    void postRunTimeoutIsAmbiguousAndCancelAcceptanceIsNotConfirmation() throws Exception {
        var rest = mock(FlinkRestOperations.class);
        Path jar = dir.resolve("runtime.jar");
        Files.writeString(jar, "jar");
        HttpResponse<String> uploaded = mock(HttpResponse.class);
        when(uploaded.statusCode()).thenReturn(200);
        when(uploaded.body()).thenReturn("{\"filename\":\"runtime.jar\"}");
        when(rest.send(any(), eq("/jars/upload"), anyString(), any(), anyString()))
                .thenReturn(uploaded);
        when(rest.send(any(), eq("/jars/runtime.jar/run"), anyString(), any(), anyString()))
                .thenThrow(new HttpTimeoutException("sent"));
        try (var files = new KeytabMaterializer(dir.resolve("secrets"))) {
            var s = new SessionRestFlinkJobSubmitter(rest, args, files, mapper, jar.toString());
            s.setAttemptFiles(volume());
            assertTrue(
                    assertThrows(
                                    SubmissionFailure.class,
                                    () -> s.submit(context("SESSION_REST", Map.of())))
                            .isAmbiguous());
            assertEquals(0, remoteRead("/mnt/runtime/attempt-2.token", dir.resolve("share")));
        }
    }

    @Test
    void missingShareStopsBeforeJarUpload() throws Exception {
        var rest = mock(FlinkRestOperations.class);
        var jar = Files.writeString(dir.resolve("job.jar"), "jar");
        try (var files = new KeytabMaterializer(dir)) {
            var submitter =
                    new SessionRestFlinkJobSubmitter(rest, args, files, mapper, jar.toString());
            submitter.setAttemptFiles(
                    new AttemptFiles(dir.toAbsolutePath().toString(), "/mnt/runtime"));
            assertFalse(
                    assertThrows(
                                    SubmissionFailure.class,
                                    () -> submitter.submit(context("SESSION_REST", Map.of())))
                            .isAmbiguous());
            verifyNoInteractions(rest);
        }
    }

    @Test
    void yarnDiscoversValidatedTrackingUrlAndConfirmsFixedIdOnly() throws Exception {
        var runner = mock(CliProcessRunner.class);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> id = new AtomicReference<>("00000000000000000000000000000000");
        server.createContext(
                "/proxy/application_123_1/jobs/" + JOB_ID,
                exchange -> {
                    byte[] body =
                            ("{\"jid\":\"" + id.get() + "\",\"state\":\"RUNNING\"}")
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        try (var files = new KeytabMaterializer(dir)) {
            var rest = new FlinkRestOperations(new FlinkEndpointResolver(true), mapper);
            var submitter = new YarnApplicationFlinkJobSubmitter(runner, rest, args, files);
            var c = context(submitter.supportedMode(), Map.of());
            c.attempt().setExternalAppId("application_123_1");
            String url =
                    "http://127.0.0.1:"
                            + server.getAddress().getPort()
                            + "/proxy/application_123_1";
            when(runner.run(
                            eq(List.of("yarn", "application", "-status", "application_123_1")),
                            anyMap(),
                            isNull(),
                            any()))
                    .thenReturn(
                            new CliProcessRunner.Result(
                                    0,
                                    "Application-Id : application_123_1\nApplication-Name : bdp-"
                                            + JOB_ID
                                            + "\nTracking-URL : "
                                            + url
                                            + "/"));
            assertNull(submitter.observe(c).flinkJobId());
            id.set(JOB_ID);
            assertEquals(
                    new SubmissionResult(JOB_ID, "application_123_1", url, "RUNNING"),
                    submitter.observe(c));
            assertThrows(
                    SubmissionFailure.class,
                    () ->
                            ApplicationFlinkJobSubmitter.safeEndpoint(
                                    "https://user:password@example.org/"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void kubernetesDiscoveryUsesAttemptNamespaceAndValidatedCorrelation() throws Exception {
        var rest = mock(FlinkRestOperations.class);
        var submitter =
                new KubernetesApplicationFlinkJobSubmitter(
                        mock(CliProcessRunner.class), rest, args, mapper);
        var c = context(submitter.supportedMode(), Map.of("tlsEnabled", true));
        when(rest.confirmedStatus(any())).thenReturn("RUNNING");
        assertEquals(
                new SubmissionResult(
                        JOB_ID,
                        "bdp-runtime-2",
                        "https://bdp-runtime-2-rest.analytics.svc:8081",
                        "RUNNING"),
                submitter.observe(c));
        c.attempt().setExternalAppId("wrong-app");
        assertThrows(SubmissionFailure.class, () -> submitter.observe(c));
    }
}
