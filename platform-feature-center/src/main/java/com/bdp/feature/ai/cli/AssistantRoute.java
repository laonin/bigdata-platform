package com.bdp.feature.ai.cli;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Policy-checked dispatcher that routes requests strictly to either the native Ollama port
 * or the controlled local CLI port with zero silent fallback and zero retries.
 */
public final class AssistantRoute {
    public static final int MAX_PROMPT_BYTES = 32 * 1024;
    public static final int MAX_OUTPUT_BYTES = 64 * 1024;

    public interface Port {
        String generate(String provider, String entry, String prompt) throws Exception;
    }

    public record Outcome(boolean ok, String provider, String candidate, String code) {}

    private final Port nativePort;
    private final Port cliPort;

    public AssistantRoute(Port nativePort, Port cliPort) {
        this.nativePort = Objects.requireNonNull(nativePort, "nativePort");
        this.cliPort = Objects.requireNonNull(cliPort, "cliPort");
    }

    public Outcome dispatch(LocalProviderPolicy.Context ctx, String requested, String prompt) {
        if (ctx == null) {
            return deny("INVALID_CONTEXT");
        }
        LocalProviderPolicy.Decision decision = LocalProviderPolicy.select(ctx, requested);
        if (decision == null || !decision.allowed()) {
            return deny("POLICY_DENIED");
        }
        if (Thread.currentThread().isInterrupted()) {
            return deny("INTERRUPTED");
        }
        if (prompt == null || prompt.isBlank()) {
            return deny("PROMPT_EMPTY");
        }
        if (utf8Length(prompt) > MAX_PROMPT_BYTES) {
            return deny("PROMPT_TOO_LARGE");
        }
        String provider = decision.provider();
        Port port = routePort(provider);
        if (port == null) {
            return deny("UNSUPPORTED_PROVIDER");
        }
        String output;
        try {
            output = port.generate(provider, ctx.entry(), prompt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return deny("INTERRUPTED");
        } catch (LocalCliTransport.TransportException e) {
            return deny(mapTransportCode(e.errorCode()));
        } catch (Exception e) {
            return deny(Thread.currentThread().isInterrupted() ? "INTERRUPTED" : "PROVIDER_ERROR");
        }
        if (output == null || output.isBlank()) {
            return deny("OUTPUT_EMPTY");
        }
        if (utf8Length(output) > MAX_OUTPUT_BYTES) {
            return deny("OUTPUT_TOO_LARGE");
        }
        return new Outcome(true, provider, output, "OK");
    }

    private static String mapTransportCode(LocalCliTransport.ErrorCode code) {
        if (code == null) {
            return "PROVIDER_ERROR";
        }
        return switch (code) {
            case BUSY -> "CLI_BUSY";
            case TIMEOUT -> "CLI_TIMEOUT";
            case INTERRUPTED -> "INTERRUPTED";
            case INVALID_OUTPUT, OUTPUT_TOO_LARGE -> "CLI_INVALID_OUTPUT";
            case NON_ZERO_EXIT, IO_ERROR -> "PROVIDER_ERROR";
        };
    }

    private Port routePort(String provider) {
        if (LocalProviderPolicy.PROVIDER_OLLAMA.equals(provider)) {
            return nativePort;
        }
        if (LocalProviderPolicy.isCliProvider(provider)) {
            return cliPort;
        }
        return null;
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static Outcome deny(String code) {
        return new Outcome(false, "", "", code);
    }
}
