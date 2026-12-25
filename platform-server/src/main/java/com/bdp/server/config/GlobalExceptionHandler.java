package com.bdp.server.config;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import com.bdp.server.security.AuditFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.UUID;
import java.util.regex.Pattern;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final TextNode REDACTED = TextNode.valueOf("***REDACTED***");
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i)password|passwd|secret|token|keytab|authorization|credential|(?:private|master|api)[-_. ]?key");
    private static final Pattern UNSAFE_TEXT = Pattern.compile(
            "(?is)jdbc:|://|password|passwd|secret|bearer\\s|bdp_att_|v1:|token[\"']?\\s*[:=]|keytab|authorization"
                    + "|(?:private|master|api)[-_. ]?key|java\\.|\\bselect\\b.*\\bfrom\\b");
    private final ObjectMapper mapper;

    public GlobalExceptionHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    // Work on the serialized shape so DTOs, maps and nested collections follow the same policy.
    private static JsonNode redact(JsonNode value) {
        if (value instanceof ObjectNode object) {
            object.fields().forEachRemaining(field -> field.setValue(
                    SENSITIVE_KEY.matcher(field.getKey()).find() ? REDACTED : redact(field.getValue())));
        } else if (value instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i, redact(array.get(i)));
        } else if (value.isTextual() && UNSAFE_TEXT.matcher(value.textValue()).find()) {
            return REDACTED;
        }
        return value;
    }

    @ExceptionHandler(BdpException.class)
    public ResponseEntity<ApiResponse<Object>> handleBdpException(BdpException ex) {
        int status = ex.getHttpStatus();
        if (status < 400 || status > 599) status = 400;
        String message = ex.getMessage();
        if (status >= 500 || message == null || UNSAFE_TEXT.matcher(message).find())
            message = "Request rejected (" + ex.getErrorCode() + ")";
        Object details = status >= 500 || ex.getDetails() == null ? null : redact(mapper.valueToTree(ex.getDetails()));
        return ResponseEntity.status(status).body(ApiResponse.fail(ex.getErrorCode(), message, details));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Object>> denied() {
        return ResponseEntity.status(403).body(ApiResponse.fail("FORBIDDEN", "Forbidden"));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponse<Object>> unauthorized() {
        return ResponseEntity.status(401).body(ApiResponse.fail("UNAUTHORIZED", "Unauthorized"));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Object>> handleIllegalArgument() {
        return ResponseEntity.badRequest().body(ApiResponse.fail("INVALID_ARGUMENT", "Invalid request"));
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<Object> handleNoResourceFound(
            org.springframework.web.servlet.resource.NoResourceFoundException ex) {
        if ("favicon.ico".equals(ex.getResourcePath())) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.status(404).body(ApiResponse.fail("NOT_FOUND", "Resource not found"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnexpected(Exception ex) {
        HttpServletRequest req = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest() : null;
        String id = req != null && req.getAttribute(AuditFilter.REQUEST_ID) instanceof String value
                ? value : UUID.randomUUID().toString();
        // Exception messages and nested causes may contain connection strings or raw request data.
        LOG.error("Internal server error requestId={} type={} stack={}", id, ex.getClass().getName(), ex.getStackTrace());
        return ResponseEntity.internalServerError()
                .body(ApiResponse.fail("INTERNAL_ERROR", "Internal server error (requestId=" + id + ")"));
    }
}
