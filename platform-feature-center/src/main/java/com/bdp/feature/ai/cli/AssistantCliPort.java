package com.bdp.feature.ai.cli;

import java.util.Objects;
import java.util.Set;

/**
 * Adapts {@link LocalCliTransport} + {@link LocalCliReply} to {@link AssistantRoute.Port}
 * with strict input validation and sanitized exception hygiene.
 */
public final class AssistantCliPort implements AssistantRoute.Port {
    private static final Set<String> ENTRIES = Set.of("feature", "sql");
    private static final String ERR_INVALID = "CLI request rejected";
    private static final String ERR_EXEC = "CLI execution failed";
    private static final String ERR_REPLY = "CLI reply rejected";
    private static final String ERR_INTERRUPTED = "CLI execution interrupted";

    public interface Runner {
        LocalCliTransport.Result execute(String provider, String prompt) throws Exception;
    }

    private final Runner runner;

    public AssistantCliPort(LocalCliTransport instance) {
        this(instance, null);
    }

    public AssistantCliPort(LocalCliTransport instance, String requestedModel) {
        LocalCliTransport transport = Objects.requireNonNull(instance, "transport");
        String normalizedModel = (requestedModel == null || requestedModel.isBlank()) ? null : requestedModel.trim();
        if (normalizedModel != null && !LocalCliBinaryDiscovery.isValidCliModelToken(normalizedModel)) {
            throw new IllegalArgumentException(ERR_INVALID);
        }
        this.runner = (provider, prompt) -> transport.execute(provider, prompt, normalizedModel);
    }

    private AssistantCliPort(Runner runner) {
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    public static AssistantCliPort of(Runner runner) {
        return new AssistantCliPort(runner);
    }

    @Override
    public String generate(String provider, String entry, String prompt) throws Exception {
        if (entry == null || !ENTRIES.contains(entry)) {
            throw new IllegalArgumentException(ERR_INVALID);
        }
        String cliKey = LocalProviderPolicy.cliKey(provider);
        if (cliKey == null) {
            throw new IllegalArgumentException(ERR_INVALID);
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException(ERR_INVALID);
        }
        LocalCliTransport.Result result;
        try {
            result = runner.execute(cliKey, prompt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedException(ERR_INTERRUPTED);
        } catch (LocalCliTransport.TransportException e) {
            throw new LocalCliTransport.TransportException(e.errorCode(), ERR_EXEC);
        } catch (Exception e) {
            throw new IllegalStateException(ERR_EXEC);
        }
        if (result == null) {
            throw new IllegalStateException(ERR_EXEC);
        }
        LocalCliReply.Reply reply;
        try {
            reply = LocalCliReply.parse(cliKey, result.exit(), result.timeout(), result.stdout());
        } catch (Exception e) {
            throw new IllegalStateException(ERR_REPLY);
        }
        if (reply == null || !reply.ok() || reply.text() == null || reply.text().isBlank()) {
            if (reply != null && "TIMEOUT".equals(reply.reason())) {
                throw new LocalCliTransport.TransportException(LocalCliTransport.ErrorCode.TIMEOUT, ERR_EXEC);
            }
            if (reply != null && ("OUTPUT_TOO_LARGE".equals(reply.reason())
                    || "INVALID_JSON".equals(reply.reason())
                    || "TRAILING_JSON".equals(reply.reason())
                    || "DUPLICATE_KEY".equals(reply.reason())
                    || "EMPTY_OUTPUT".equals(reply.reason())
                    || "EMPTY_RESPONSE".equals(reply.reason()))) {
                throw new LocalCliTransport.TransportException(LocalCliTransport.ErrorCode.INVALID_OUTPUT, ERR_REPLY);
            }
            throw new IllegalStateException(ERR_REPLY);
        }
        return reply.text();
    }
}
