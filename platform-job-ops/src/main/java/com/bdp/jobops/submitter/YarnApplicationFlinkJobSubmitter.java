package com.bdp.jobops.submitter;

import com.bdp.common.security.KeytabMaterializer;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

@Component
public class YarnApplicationFlinkJobSubmitter extends ApplicationFlinkJobSubmitter {
    private final KeytabMaterializer files;

    public YarnApplicationFlinkJobSubmitter(
            CliProcessRunner runner,
            FlinkRestOperations rest,
            RuntimeArguments args,
            KeytabMaterializer files) {
        super(runner, rest, args);
        this.files = files;
    }

    @Override
    public String supportedMode() {
        return "YARN_APPLICATION";
    }

    @Override
    public List<String> buildCommand(SubmissionContext c) {
        var cmd =
                new ArrayList<>(
                        List.of(
                                binary(c),
                                "run-application",
                                "-t",
                                "yarn-application",
                                "-Dyarn.application.name=bdp-" + c.attempt().getCorrelationId(),
                                "-Dyarn.application.queue=" + required(c, "yarnQueue")));
        return complete(c, cmd);
    }

    @Override
    protected String externalId(SubmissionContext c) {
        String id = super.externalId(c);
        if (id != null && !id.matches("application_[0-9]+_[0-9]+"))
            throw new SubmissionFailure(true, "Invalid YARN application ID");
        return id;
    }

    @Override
    public void validateExternalId(SubmissionContext c, String external) {
        if (external.matches("application_[0-9]+_[0-9]+")) {
            try {
                if (applicationReport(c, external) != null) return;
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            }
        }
        throw new com.bdp.common.exception.BdpException(
                "ATTEMPT_IDENTITY_UNCONFIRMED",
                "YARN application does not match this attempt",
                409);
    }

    private Map<String, String> applicationReport(SubmissionContext c, String externalId)
            throws Exception {
        var report =
                runner.run(
                        List.of("yarn", "application", "-status", externalId),
                        environment(c),
                        null,
                        java.time.Duration.ofSeconds(30));
        if (report.exitCode() != 0) return null;
        Map<String, String> fields = new HashMap<>();
        for (String line : report.output().split("\\R")) {
            int colon = line.indexOf(':');
            if (colon > 0)
                fields.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
        }
        if (!externalId.equals(fields.get("Application-Id"))
                || !("bdp-" + c.attempt().getCorrelationId())
                        .equals(fields.get("Application-Name"))) return null;
        return fields;
    }

    @Override
    protected String discoverRestUrl(SubmissionContext c, String externalId) throws Exception {
        var fields = applicationReport(c, externalId);
        if (fields == null) return null;
        // Never forward Basic credentials to a tracking host chosen by an application.
        if (c.cluster().secretConfig().containsKey("basicAuthUsername")) return null;
        return fields.get("Tracking-URL");
    }

    private void verifyTarget(SubmissionContext c) {
        try {
            var rm = java.net.URI.create(required(c, "yarnResourceManagerUrl"));
            var file = Path.of(required(c, "hadoopConfDir"), "yarn-site.xml");
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var properties = factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("property");
            Map<String,String> settings = new HashMap<>();
            for (int i = 0; i < properties.getLength(); i++) {
                var property = (org.w3c.dom.Element) properties.item(i);
                String name = property.getElementsByTagName("name").item(0).getTextContent().trim();
                String value = property.getElementsByTagName("value").item(0).getTextContent().trim();
                if (settings.putIfAbsent(name, value) != null) throw targetMismatch();
            }
            String prefix = "yarn.resourcemanager.";
            boolean secure = "https".equalsIgnoreCase(rm.getScheme());
            String web = settings.get(prefix + (secure ? "webapp.https.address" : "webapp.address"));
            String host = settings.get(prefix + "hostname");
            String rpc = settings.get(prefix + "address");
            // A web endpoint alone cannot bind the RPC client. Reject indirection we cannot prove.
            if (Boolean.parseBoolean(settings.get(prefix + "ha.enabled")) || (host == null && rpc == null))
                throw targetMismatch();
            if (host != null && !host.equalsIgnoreCase(rm.getHost())) throw targetMismatch();
            if (rpc != null && !matchesAddress(rpc, rm.getHost(), 8032)) throw targetMismatch();
            int port = rm.getPort() >= 0 ? rm.getPort() : secure ? 443 : 80;
            if (web == null ? port != (secure ? 8090 : 8088) : !matchesAddress(web, rm.getHost(), port))
                throw targetMismatch();
            if (!rest.matchesYarnIdentity(c)) throw targetMismatch();
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw targetMismatch();
        }
    }

    private static boolean matchesAddress(String address, String host, int port) {
        var uri = java.net.URI.create("http://" + address);
        return host.equalsIgnoreCase(uri.getHost()) && uri.getPort() == port && uri.getRawUserInfo() == null
                && uri.getRawPath().isEmpty() && uri.getRawQuery() == null && uri.getRawFragment() == null;
    }

    @Override
    protected Map<String, String> environment(SubmissionContext c) {
        var env = super.environment(c);
        if (env.containsKey("HADOOP_CONF_DIR")) env.put("YARN_CONF_DIR", env.get("HADOOP_CONF_DIR"));
        return env;
    }

    @Override
    public SubmissionResult submit(SubmissionContext c) throws Exception {
        var cmd = buildCommand(c);
        verifyTarget(c);
        Path dir =
                files.getBaseDirectory()
                        .resolve("yarn-" + c.attempt().getId() + "-" + UUID.randomUUID());
        Path config = dir.resolve("config.yaml");
        String base = "";
        Path original = Path.of(required(c, "flinkHome"), "conf", "config.yaml");
        if (Files.isRegularFile(original)) base = Files.readString(original);
        String yaml =
                base
                        + "\ncontainerized.master.env.BDP_ATTEMPT_TOKEN: \""
                        + c.attemptToken()
                        + "\"\ncontainerized.taskmanager.env.BDP_ATTEMPT_TOKEN: \""
                        + c.attemptToken()
                        + "\"\n";
        // Private directory plus owner-only file, never a -D argument. Flink ships these
        // environment settings to YARN containers.
        try (var protectedFiles = new KeytabMaterializer(dir);
                var lease =
                        protectedFiles.acquire(
                                "config", 1, yaml.getBytes(StandardCharsets.UTF_8), ".yaml")) {
            Files.move(lease.getPath(), config);
            var env = environment(c);
            env.put("FLINK_CONF_DIR", dir.toString());
            try {
                var result = runner.run(cmd, env, null, java.time.Duration.ofMinutes(2));
                var m = Pattern.compile("application_[0-9]+_[0-9]+").matcher(result.output());
                if (!m.find())
                    throw new SubmissionFailure(
                            true, "YARN application identity was not confirmed");
                return new SubmissionResult(
                        jobId(result.output()),
                        m.group(),
                        null,
                        result.exitCode() == 0 ? "SUBMITTING" : "UNKNOWN");
            } finally {
                Files.deleteIfExists(config);
            }
        } finally {
            Files.deleteIfExists(dir);
        }
    }
}
