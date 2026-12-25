package com.bdp.jobops.submitter;

import com.bdp.common.exception.BdpException;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

public abstract class ApplicationFlinkJobSubmitter implements FlinkJobSubmitter {
    protected final CliProcessRunner runner;
    protected final FlinkRestOperations rest;
    protected final RuntimeArguments args;

    protected ApplicationFlinkJobSubmitter(
            CliProcessRunner runner, FlinkRestOperations rest, RuntimeArguments args) {
        this.runner = runner;
        this.rest = rest;
        this.args = args;
    }

    @Override
    public boolean isExperimental() {
        return true;
    }

    @Override
    public void validateCluster(com.bdp.cluster.dto.ResolvedClusterConfig cluster) {
        requireConnectors(cluster.connectionConfig());
    }

    private void requireConnectors(Map<String, Object> config) {
        if (!Boolean.TRUE.equals(config.get("providedConnectorsVerified")))
            throw new BdpException(
                    "FLINK_CONNECTORS_UNVERIFIED",
                    "Confirm provided connector dependencies in the cluster image or lib directory",
                    409);
    }

    protected String required(SubmissionContext c, String key) {
        Object v = c.cluster().connectionConfig().get(key);
        if ("jarUri".equals(key) || "k8sContainerImage".equals(key)) v = c.options().getOrDefault(key, v);
        if (v == null
                || v.toString().isBlank()
                || v.toString().contains("\n")
                || v.toString().contains("\r"))
            throw new BdpException(
                    "FLINK_APPLICATION_CONFIG_REQUIRED",
                    "Application cluster setting required: " + key,
                    400);
        return v.toString();
    }

    protected static BdpException targetMismatch() {
        return new BdpException("PLATFORM_TARGET_MISMATCH",
                "Application CLI target does not match the verified platform. Check the cluster and CLI configuration", 409);
    }

    protected String binary(SubmissionContext c) {
        return Path.of(required(c, "flinkHome"), "bin", "flink").toString();
    }

    protected String jar(SubmissionContext c) {
        String value = required(c, "jarUri");
        URI u;
        try {
            u = URI.create(value);
        } catch (Exception ex) {
            throw new BdpException(
                    "FLINK_INVALID_JAR_URI", "Cluster-accessible jarUri required", 400);
        }
        Set<String> schemes =
                supportedMode().equals("YARN_APPLICATION")
                        ? Set.of("hdfs", "s3", "s3a", "https")
                        : Set.of("local", "hdfs", "s3", "s3a", "https");
        if (u.getScheme() == null
                || !schemes.contains(u.getScheme())
                || u.getUserInfo() != null
                || u.getRawQuery() != null
                || u.getFragment() != null
                || u.getPath() == null
                || !u.getPath().endsWith(".jar"))
            throw new BdpException(
                    "FLINK_INVALID_JAR_URI",
                    "Use a cluster-accessible JAR URI without credentials",
                    400);
        requireConnectors(c.cluster().connectionConfig());
        return value;
    }

    public abstract List<String> buildCommand(SubmissionContext c);

    protected List<String> complete(SubmissionContext c, List<String> command) {
        command.add("-Dpipeline.fixed-job-id=" + c.attempt().getCorrelationId());
        command.add("-c");
        command.add(c.options().getOrDefault("entryClass", "com.bdp.flink.BdpDynamicFeatureJob").toString());
        command.add(jar(c));
        command.addAll(args.build(c));
        return List.copyOf(command);
    }

    protected String jobId(String output) {
        var m = Pattern.compile("(?i)JobID[ :]+([a-f0-9]{32})").matcher(output);
        return m.find() ? m.group(1) : null;
    }

    protected CliProcessRunner.Result execute(List<String> cmd, Map<String, String> env)
            throws Exception {
        var result = runner.run(cmd, env, null, Duration.ofMinutes(2));
        if (result.exitCode() != 0)
            throw new SubmissionFailure(
                    true, "Application CLI failed after start; reconcile remotely");
        return result;
    }

    protected String discoverRestUrl(SubmissionContext c, String externalId) throws Exception {
        return null;
    }

    protected String externalId(SubmissionContext c) {
        return c.attempt().getExternalAppId();
    }

    protected static String safeEndpoint(String raw) {
        try {
            var uri = URI.create(raw);
            if (raw.length() <= 256
                    && Set.of("http", "https").contains(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getFragment() == null
                    && uri.getRawPath().matches("[/A-Za-z0-9._-]*")
                    && !uri.getRawPath().contains("..")) {
                return raw.replaceFirst("/+$", "");
            }
        } catch (RuntimeException ignored) {
        }
        throw new SubmissionFailure(true, "Application REST endpoint could not be validated");
    }

    @Override
    public SubmissionResult observe(SubmissionContext c) throws Exception {
        var a = c.attempt();
        String external = externalId(c);
        String url = a.getResolvedRestUrl();
        if ((url == null || url.isBlank()) && external != null) url = discoverRestUrl(c, external);
        if (url == null || url.isBlank())
            return new SubmissionResult(a.getFlinkJobId(), external, null, "UNKNOWN");
        url = safeEndpoint(url);
        // Work on a detached copy. Never attach a candidate identity until the fixed JobID is
        // observed.
        var probe = new com.bdp.jobops.entity.BdpJobSubmissionAttemptEntity();
        probe.setSubmissionMode(supportedMode());
        probe.setResolvedRestUrl(url);
        probe.setFlinkJobId(a.getFlinkJobId() == null ? a.getCorrelationId() : a.getFlinkJobId());
        var request = new SubmissionContext(c.job(), probe, c.cluster(), c.options(), null);
        String state = rest.confirmedStatus(request);
        if (state == null || "UNKNOWN".equals(state))
            return new SubmissionResult(a.getFlinkJobId(), external, null, "UNKNOWN");
        return new SubmissionResult(probe.getFlinkJobId(), external, url, state);
    }

    @Override
    public String queryStatus(SubmissionContext c) throws Exception {
        return observe(c).status();
    }

    public List<String> buildCancelCommand(SubmissionContext c) {
        var a = new ArrayList<String>();
        a.add(binary(c));
        a.add("cancel");
        if (c.attempt().getFlinkJobId() == null)
            throw new SubmissionFailure(
                    true, "Remote JobID unavailable; reconcile application before cancellation");
        if (supportedMode().equals("YARN_APPLICATION")) {
            a.add("-t");
            a.add("yarn-application");
            if (c.attempt().getExternalAppId() == null)
                throw new SubmissionFailure(true, "YARN application identity unavailable");
            a.add("-Dyarn.application.id=" + c.attempt().getExternalAppId());
        } else {
            a.add("-t");
            a.add("kubernetes-application");
            a.add("-Dkubernetes.cluster-id=" + c.attempt().getExternalAppId());
            a.add("-Dkubernetes.namespace=" + required(c, "k8sNamespace"));
        }
        a.add(c.attempt().getFlinkJobId());
        return a;
    }

    @Override
    public boolean cancel(SubmissionContext c) throws Exception {
        if (c.attempt().getFlinkJobId() == null) {
            var seen = observe(c);
            if (seen.flinkJobId() == null) return false;
            c.attempt().setFlinkJobId(seen.flinkJobId());
            c.attempt().setResolvedRestUrl(seen.resolvedRestUrl());
            c.attempt().setExternalAppId(seen.externalAppId());
        }
        try {
            if (rest.cancel(c)) return true;
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ignored) {
            /* Authenticated CLI fallback. */
        }
        var result =
                runner.run(buildCancelCommand(c), environment(c), null, Duration.ofSeconds(30));
        return result.exitCode() == 0
                && result.output().contains("Cancelled job " + c.attempt().getFlinkJobId());
    }

    protected Map<String, String> environment(SubmissionContext c) {
        Map<String, String> env = new HashMap<>();
        Object h = c.cluster().connectionConfig().get("hadoopConfDir");
        if (h != null) env.put("HADOOP_CONF_DIR", h.toString());
        return env;
    }
}
