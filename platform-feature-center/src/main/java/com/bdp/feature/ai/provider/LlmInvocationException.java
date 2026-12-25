package com.bdp.feature.ai.provider;

import com.bdp.common.exception.BdpException;

/**
 * Typed exception raised when local LLM invocation fails (offline, timeout, missing model, invalid output,
 * non-loopback configuration, or disabled provider). Never silently replaced by template output.
 */
public class LlmInvocationException extends BdpException {

    public LlmInvocationException(String code, String message, int httpStatus) {
        super(code, message, httpStatus);
    }

    public LlmInvocationException(String code, String message, int httpStatus, Object details) {
        super(code, message, httpStatus, details);
    }
}
