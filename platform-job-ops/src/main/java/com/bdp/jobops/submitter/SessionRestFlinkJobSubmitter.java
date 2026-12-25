package com.bdp.jobops.submitter;

import com.bdp.common.security.KeytabMaterializer;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

@Component
public class SessionRestFlinkJobSubmitter implements FlinkJobSubmitter {
    private final FlinkRestOperations rest;
    private final RuntimeArguments args;
    private AttemptFiles shared = new AttemptFiles("", "");

    @org.springframework.beans.factory.annotation.Autowired
    public void setAttemptFiles(AttemptFiles shared) {
        this.shared = shared;
    }

    private final ObjectMapper mapper;
    private final String jarPath;

    public SessionRestFlinkJobSubmitter(
            FlinkRestOperations rest,
            RuntimeArguments args,
            KeytabMaterializer files,
            ObjectMapper mapper,
            @Value(
                            "${bdp.runtime.jar-path:flink-dynamic-runtime/target/flink-dynamic-runtime-1.0.0-SNAPSHOT.jar}")
                    String jarPath) {
        this.rest = rest;
        this.args = args;
        this.mapper = mapper;
        this.jarPath = jarPath;
    }

    @Override
    public String supportedMode() {
        return "SESSION_REST";
    }

    @Override
    public boolean isExperimental() {
        return false;
    }

    @Override
    public void validateCluster(com.bdp.cluster.dto.ResolvedClusterConfig cluster) {
        try {
            shared.requireMount();
        } catch (SubmissionFailure ex) {
            throw new com.bdp.common.exception.BdpException(
                    "FLINK_SHARED_VOLUME_REQUIRED",
                    "Configure the protected Flink credential volume",
                    409);
        }
    }

    @Override
    public SubmissionResult submit(SubmissionContext c) throws Exception {
        List<String> programArgs = args.build(c);
        String selected = c.options().getOrDefault("jarPath", jarPath).toString();
        Path jar;
        try {
            // Session REST uploads bytes from the control plane. Remote URIs belong to application mode.
            jar = c.options().containsKey("jarUri")
                    ? Path.of(java.net.URI.create(c.options().get("jarUri").toString())) : Path.of(selected);
            if (!jar.isAbsolute() && !Files.isRegularFile(jar)) jar = Path.of("..").resolve(jar).normalize();
        } catch (IllegalArgumentException | FileSystemNotFoundException invalid) {
            throw new SubmissionFailure(false, "Session REST requires a local runtime JAR");
        }
        if (!Files.isRegularFile(jar))
            throw new SubmissionFailure(false, "Configured runtime JAR is unavailable");
        shared.requireMount();
        rest.endpoint(c);
        String jarId;
        try {
            String boundary = "bdp" + UUID.randomUUID().toString().replace("-", "");
            var data = new ByteArrayOutputStream();
            data.write(
                    ("--"
                                    + boundary
                                    + "\r\n"
                                    + "Content-Disposition: form-data; name=\"jarfile\";"
                                    + " filename=\"runtime.jar\"\r\n"
                                    + "Content-Type: application/x-java-archive\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
            Files.copy(jar, data);
            data.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            var response =
                    rest.send(
                            c,
                            "/jars/upload",
                            "POST",
                            HttpRequest.BodyPublishers.ofByteArray(data.toByteArray()),
                            "multipart/form-data; boundary=" + boundary);
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new SubmissionFailure(false, "Runtime JAR upload rejected");
            String filename = mapper.readTree(response.body()).path("filename").asText();
            jarId =
                    filename.substring(
                            Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
            if (!jarId.matches("[A-Za-z0-9._-]+"))
                throw new SubmissionFailure(false, "Invalid uploaded JAR identifier");
        } catch (SubmissionFailure ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SubmissionFailure(false, "Runtime JAR upload failed before execution");
        }
        programArgs.add("--attempt-token-file");
        programArgs.add(shared.token(c.attempt().getId(), c.attemptToken()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("entryClass", c.options().getOrDefault("entryClass", "com.bdp.flink.BdpDynamicFeatureJob"));
        body.put("parallelism", c.attempt().getParallelism());
        body.put("jobId", c.attempt().getCorrelationId());
        body.put("programArgsList", programArgs);
        String payload = mapper.writeValueAsString(body);
        try {
            var response =
                    rest.send(
                            c,
                            "/jars/" + jarId + "/run",
                            "POST",
                            HttpRequest.BodyPublishers.ofString(payload),
                            "application/json");
            if (response.statusCode() >= 400 && response.statusCode() < 500)
                throw new SubmissionFailure(false, "Flink rejected submission before execution");
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new SubmissionFailure(true, "Flink submission outcome is unknown");
            String jobId = mapper.readTree(response.body()).path("jobid").asText();
            if (!jobId.matches("[a-fA-F0-9]{32}"))
                throw new SubmissionFailure(true, "Flink response did not confirm a JobID");
            return new SubmissionResult(jobId, null, rest.endpoint(c).restUrl(), "SUBMITTING");
        } catch (SubmissionFailure ex) {
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new SubmissionFailure(true, "Flink submission response was not confirmed");
        }
    }

    @Override
    public String queryStatus(SubmissionContext c) throws Exception {
        return rest.status(c);
    }

    @Override
    public boolean cancel(SubmissionContext c) throws Exception {
        return rest.cancel(c);
    }
}
