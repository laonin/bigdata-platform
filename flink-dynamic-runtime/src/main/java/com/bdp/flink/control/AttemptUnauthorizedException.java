package com.bdp.flink.control;

/**
 * Thrown when the platform control plane returns HTTP {@code 401} or {@code 403} for an
 * {@code attemptToken} (for example, after job cancellation or cluster fencing revocation).
 * <p>
 * Must trigger immediate external resource shutdown and fatal job termination without grace retention.
 */
@org.apache.flink.runtime.throwable.ThrowableAnnotation(
        org.apache.flink.runtime.throwable.ThrowableType.NonRecoverableError)
public class AttemptUnauthorizedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int httpStatus;
    private final Long attemptId;

    public AttemptUnauthorizedException(int httpStatus, String message) {
        this(httpStatus, null, message);
    }

    public AttemptUnauthorizedException(int httpStatus, Long attemptId, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.attemptId = attemptId;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public Long getAttemptId() {
        return attemptId;
    }
}
