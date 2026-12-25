package com.bdp.common.exception;

/**
 * Platform-level domain exception with structured error code and HTTP status hint.
 */
public class BdpException extends RuntimeException {
    private final String errorCode;
    private final int httpStatus;
    private final Object details;

    public BdpException(String errorCode, String message) {
        this(errorCode, message, 400, null);
    }

    public BdpException(String errorCode, String message, int httpStatus) {
        this(errorCode, message, httpStatus, null);
    }

    public BdpException(String errorCode, String message, int httpStatus, Object details) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
        this.details = details;
    }

    public BdpException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.httpStatus = 500;
        this.details = null;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public Object getDetails() {
        return details;
    }
}
