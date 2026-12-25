package com.bdp.jobops.submitter;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;

@Component
public class KubernetesApplicationFlinkJobSubmitter extends ApplicationFlinkJobSubmitter {
    private final ObjectMapper mapper;

    public KubernetesApplicationFlinkJobSubmitter(
            CliProcessRunner runner,
            FlinkRestOperations rest,
            RuntimeArguments args,
            ObjectMapper mapper) {
        super(runner, rest, args);
        this.mapper = mapper;
    }

    @Override
    public String supportedMode() {
        return "KUBERNETES_APPLICATION";
    }

    private String clusterId(SubmissionContext c) {
        String id = required(c, "k8sClusterId") + "-" + c.attempt().getId();
        if (!id.matches("[a-z0-9][a-z0-9-]{0,43}[a-z0-9]"))
            throw new SubmissionFailure(false, "Invalid Kubernetes cluster identifier");
        return id;
    }

    private String secretName(SubmissionContext c) {
        return "bdp-attempt-" + c.attempt().getCorrelationId();
    }

    private String namespace(SubmissionContext c) {
        String ns = required(c, "k8sNamespace");
        if (!ns.matches("[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?"))
            throw new SubmissionFailure(false, "Invalid Kubernetes namespace");
        return ns;
    }

    @Override
    protected String externalId(SubmissionContext c) {
        String id = clusterId(c);
        if (super.externalId(c) != null && !id.equals(super.externalId(c)))
            throw new SubmissionFailure(true, "Kubernetes identity mismatch");
        return id;
    }

    @Override
    protected String discoverRestUrl(SubmissionContext c, String externalId) {
        String protocol =
                Boolean.TRUE.equals(c.cluster().connectionConfig().get("tlsEnabled"))
                        ? "https"
                        : "http";
        return protocol + "://" + externalId + "-rest." + namespace(c) + ".svc:8081";
    }

    private com.bdp.jobops.service.AttemptCleanup cleanup;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCleanup(com.bdp.jobops.service.AttemptCleanup cleanup) {
        this.cleanup = cleanup;
    }

    @Override
    public List<String> buildCommand(SubmissionContext c) {
        var cmd =
                new ArrayList<>(
                        List.of(
                                binary(c),
                                "run-application",
                                "-t",
                                "kubernetes-application",
                                "-Dkubernetes.container.image.ref="
                                        + required(c, "k8sContainerImage"),
                                "-Dkubernetes.cluster-id=" + clusterId(c),
                                "-Dkubernetes.master.url=" + required(c, "k8sApiUrl"),
                                "-Dkubernetes.namespace=" + namespace(c),
                                "-Dkubernetes.service-account=" + required(c, "k8sServiceAccount"),
                                "-Dkubernetes.env.secretKeyRef=env:BDP_ATTEMPT_TOKEN,secret:"
                                        + secretName(c)
                                        + ",key:token"));
        return complete(c, cmd);
    }

    private List<String> kubectl(SubmissionContext c, Path ca, String... operation) {
        var cmd = new ArrayList<String>();
        cmd.add("kubectl");
        Collections.addAll(cmd, operation);
        cmd.add("--server=" + required(c, "k8sApiUrl"));
        cmd.add("--namespace=" + namespace(c));
        cmd.add("--kubeconfig=" + kubeConfig());
        cmd.add("--insecure-skip-tls-verify=false");
        if (ca != null) cmd.add("--certificate-authority=" + ca);
        return cmd;
    }

    private static String kubeConfig() {
        return Objects.requireNonNullElse(System.getenv("KUBECONFIG"),
                Path.of(System.getProperty("user.home"), ".kube", "config").toString());
    }

    private String verifyTarget(SubmissionContext c, Path ca) {
        try {
            var identity = runner.run(kubectl(c, ca, "get", "namespace", namespace(c), "-o",
                    "jsonpath={.metadata.uid}"), Map.of(), null, Duration.ofSeconds(15));
            String uid = identity.output().trim();
            if (identity.exitCode() != 0 || !uid.matches("[a-zA-Z0-9-]{1,100}")
                    || !("k8s-namespace-" + uid).equals(c.cluster().physicalClusterId())) throw targetMismatch();
            // Flink reads kubeconfig directly. Check the stored server without a --server override.
            var config = runner.run(List.of("kubectl", "config", "view", "--minify", "--kubeconfig=" + kubeConfig(),
                    "-o", "jsonpath={.current-context}{'|'}{.clusters[0].cluster.server}"),
                    Map.of(), null, Duration.ofSeconds(15));
            String[] fields = config.output().trim().split("[|]", -1);
            if (config.exitCode() != 0 || fields.length != 2 || fields[0].isBlank()
                    || !fields[1].replaceFirst("/+$", "").equals(required(c, "k8sApiUrl").replaceFirst("/+$", "")))
                throw targetMismatch();
            return fields[0];
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw targetMismatch();
        }
    }

    @Override
    public SubmissionResult submit(SubmissionContext c) throws Exception {
        var command = new ArrayList<>(buildCommand(c));
        Path ca = null;
        try {
            if (c.cluster().secretConfig().get("truststorePem") instanceof String pem && !pem.isBlank()) {
                ca = Files.createTempFile("bdp-k8s-ca-", ".pem");
                Files.writeString(ca, pem);
            }
            String context = verifyTarget(c, ca);
            command.add(4, "-Dkubernetes.context=" + context);
            command.add(4, "-Dkubernetes.config.file=" + kubeConfig());
            var env = environment(c);
            env.put("KUBERNETES_MASTER", required(c, "k8sApiUrl"));
            env.put("KUBECONFIG", kubeConfig());
            if (ca != null) env.put("KUBERNETES_CA_CERTIFICATE_FILE", ca.toString());
            return deploy(c, command, env, ca);
        } finally {
            if (ca != null) Files.deleteIfExists(ca);
        }
    }

    private SubmissionResult deploy(SubmissionContext c, List<String> command, Map<String,String> env, Path ca)
            throws Exception {
        String manifest =
                mapper.writeValueAsString(
                        Map.of(
                                "apiVersion",
                                "v1",
                                "kind",
                                "Secret",
                                "metadata",
                                Map.of("name", secretName(c), "namespace", namespace(c)),
                                "type",
                                "Opaque",
                                "stringData",
                                Map.of("token", c.attemptToken())));
        if (cleanup != null) cleanup.register(c.attempt().getCorrelationId(), namespace(c), c.cluster().physicalClusterId());
        try {
            var created =
                    runner.run(
                            kubectl(c, ca, "create", "-f", "-"),
                            Map.of(),
                            manifest,
                            Duration.ofSeconds(30));
            if (created.exitCode() != 0)
                throw new SubmissionFailure(
                        false, "Kubernetes attempt Secret creation failed before Flink execution");
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new SubmissionFailure(
                    false, "Kubernetes attempt Secret was not confirmed; Flink was not started");
        }
        CliProcessRunner.Result result;
        try {
            result = execute(command, env);
        } catch (SubmissionFailure ex) {
            if (!ex.isAmbiguous()) throw ex;
            return new SubmissionResult(null, clusterId(c), null, "UNKNOWN");
        }
        // The successful CLI deployment must identify the cluster requested by this attempt.
        String id = clusterId(c);
        if (!result.output().contains(id)) return new SubmissionResult(null, id, null, "UNKNOWN");
        return new SubmissionResult(jobId(result.output()), id, null, "SUBMITTING");
    }
}
