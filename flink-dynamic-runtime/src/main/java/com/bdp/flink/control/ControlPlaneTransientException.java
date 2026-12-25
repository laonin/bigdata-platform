package com.bdp.flink.control;

/**
 * Thrown when the platform control plane experiences a transient outage ({@code 5xx}, {@code 408},
 * {@code 429}, connection refusal, or socket timeout). Eligible for bounded stale-cache retention
 * up to {@code maxMetadataStaleSeconds} once an initial snapshot has been loaded.
 */
public class ControlPlaneTransientException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final Integer httpStatus;

    public ControlPlaneTransientException(Integer httpStatus, String message) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public ControlPlaneTransientException(Integer httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }
}
