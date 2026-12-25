package com.bdp.jobops.submitter;

import com.bdp.cluster.connectivity.FlinkEndpointResolver;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import java.net.http.*;
import java.util.*;

@Component
public class FlinkRestOperations {
    private final FlinkEndpointResolver resolver;
    private final ObjectMapper mapper;

    public FlinkRestOperations(FlinkEndpointResolver resolver, ObjectMapper mapper) {
        this.resolver = resolver;
        this.mapper = mapper;
    }

    public FlinkEndpointResolver.ResolvedFlinkEndpoint endpoint(SubmissionContext c) {
        Map<String, Object> conn = new LinkedHashMap<>(c.cluster().connectionConfig());
        conn.put("deploymentMode", c.attempt().getSubmissionMode());
        if (!FlinkEndpointResolver.MODE_SESSION_REST.equals(c.attempt().getSubmissionMode())) conn.remove("restUrl");
        if (c.attempt().getResolvedRestUrl() != null)
            conn.put("restUrl", c.attempt().getResolvedRestUrl());
        return resolver.resolve(
                c.cluster().clusterCode(),
                c.cluster().configVersion(),
                conn,
                c.cluster().secretConfig());
    }

    boolean matchesYarnIdentity(SubmissionContext c) throws Exception {
        var config = c.cluster().connectionConfig();
        var uri = resolver.platformProbeUri(endpoint(c), config);
        if (uri == null) return false;
        var request = HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(10))
                .header("Accept", "application/json").GET().build();
        var response = resolver.buildHttpClient(config, c.cluster().secretConfig())
                .send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) return false;
        var info = mapper.readTree(response.body()).path("clusterInfo");
        String id = info.path("id").asText("");
        return id.matches("[1-9][0-9]{0,18}") && ("yarn-" + id).equals(c.cluster().physicalClusterId())
                && "STARTED".equals(info.path("state").asText()) && !"STANDBY".equals(info.path("haState").asText());
    }

    public HttpResponse<String> send(
            SubmissionContext c,
            String path,
            String method,
            HttpRequest.BodyPublisher body,
            String contentType)
            throws Exception {
        var b =
                resolver.newRequestBuilder(endpoint(c), c.cluster().secretConfig(), path)
                        .method(method, body);
        if (contentType != null) b.header("Content-Type", contentType);
        return resolver.buildHttpClient(c.cluster().connectionConfig(), c.cluster().secretConfig())
                .send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    public String status(SubmissionContext c) throws Exception {
        var r = send(c, "/jobs/" + jobId(c), "GET", HttpRequest.BodyPublishers.noBody(), null);
        if (r.statusCode() != 200) return "UNKNOWN";
        return mapper.readTree(r.body()).path("state").asText("UNKNOWN");
    }

    public String confirmedStatus(SubmissionContext c) throws Exception {
        String id = jobId(c);
        var response = send(c, "/jobs/" + id, "GET", HttpRequest.BodyPublishers.noBody(), null);
        if (response.statusCode() != 200) return "UNKNOWN";
        var body = mapper.readTree(response.body());
        if (!id.equalsIgnoreCase(body.path("jid").asText())) return "UNKNOWN";
        return body.path("state").asText("UNKNOWN");
    }

    public boolean cancel(SubmissionContext c) throws Exception {
        var r =
                send(
                        c,
                        "/jobs/" + jobId(c) + "?mode=cancel",
                        "PATCH",
                        HttpRequest.BodyPublishers.noBody(),
                        null);
        return r.statusCode() >= 200 && r.statusCode() < 300 && "CANCELED".equals(status(c));
    }

    private String jobId(SubmissionContext c) {
        String id =
                c.attempt().getFlinkJobId() == null
                        ? c.attempt().getCorrelationId()
                        : c.attempt().getFlinkJobId();
        if (!id.matches("[a-fA-F0-9]{32}"))
            throw new IllegalArgumentException("Invalid remote JobID");
        return id;
    }
}
