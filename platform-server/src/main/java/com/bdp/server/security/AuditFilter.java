package com.bdp.server.security;

import com.bdp.jobops.service.ServiceIdentityService.AuthenticatedAttemptIdentity;
import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.util.*;

@Component
@Order(SecurityProperties.DEFAULT_FILTER_ORDER - 1)
public class AuditFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID = "bdp.requestId";
    static final String USER_DISABLED = "bdp.audit.userDisabled";
    private final ObjectMapper mapper;
    private final AuditLogService audit;
    private final boolean enabled;

    public AuditFilter(ObjectMapper mapper, AuditLogService audit, @Value("${bdp.security.enabled:true}") boolean enabled) {
        this.mapper = mapper;
        this.audit = audit;
        this.enabled = enabled;
    }

    private static String identifier(Object value) {
        if (value == null) return null;
        String id = value.toString();
        return id.matches("[A-Za-z0-9._@+-]{1,64}") && !id.startsWith("bdp_att_") ? id : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = identifier(req.getHeader("X-Request-Id"));
        if (id == null) id = UUID.randomUUID().toString();
        req.setAttribute(REQUEST_ID, id);
        res.setHeader("X-Request-Id", id);
        String path = req.getRequestURI().substring(req.getContextPath().length());
        boolean write = Set.of("POST", "PUT", "DELETE", "PATCH").contains(req.getMethod());
        var cached = new ContentCachingRequestWrapper(req, 256 * 1024);
        boolean completed = false;
        try {
            chain.doFilter(cached, res);
            completed = true;
        } finally {
            boolean denied = res.getStatus() == 403;
            boolean query = path.matches("/api/v1/(features/[^/]+/query-value|explorer/hbase/[^/]+/sql)");
            if (denied || (write && !query && path.startsWith("/api/"))) {
                var row = new BdpAuditLogEntity();
                row.requestId = id;
                row.outcome = denied ? "DENIED" : !completed || res.getStatus() >= 400
                        || req.getAttribute("bdp.audit.failed") != null ? "FAILED" : "SUCCESS";
                row.detailMessage = completed ? "HTTP " + res.getStatus() : "Request failed";
                if ("SUCCESS".equals(row.outcome) && req.getAttribute("bdp.policy.diff") instanceof String diff) {
                    row.detailMessage = diff.substring(0, Math.min(1024, diff.length()));
                }
                row.clientIp = req.getRemoteAddr();
                row.environmentCode = identifier(req.getAttribute("bdp.audit.environment"));
                if (row.environmentCode == null && !path.startsWith("/api/v1/internal/") && !path.startsWith("/api/v1/auth/"))
                    row.environmentCode = identifier(req.getHeader("X-BDP-Environment"));
                actor(req, row);
                operation(path, req, row);
                row.changedFieldsJson = fieldNames(cached);
                audit.record(row);
            }
        }
    }

    private void actor(HttpServletRequest req, BdpAuditLogEntity row) {
        if (req.getAttribute("bdp.attempt") instanceof AuthenticatedAttemptIdentity attempt) {
            row.actorUsername = "attempt-" + attempt.attemptId();
            row.actorRole = "FLINK_ATTEMPT";
        } else if (req.getAttribute(SessionEpochValidationFilter.ACTOR) instanceof UserService.AuthUser user) {
            row.actorUsername = user.username();
            row.actorRole = user.role();
        } else if (!enabled && !req.getRequestURI().contains("/internal/")) {
            row.actorUsername = UserService.DEV.username();
            row.actorRole = UserService.DEV.role();
        } else {
            row.actorUsername = Objects.requireNonNullElse(identifier(req.getAttribute("bdp.login.username")), "anonymous");
        }
    }

    private static void operation(String path, HttpServletRequest req, BdpAuditLogEntity row) {
        String[] parts = path.split("/");
        String group = parts.length > 3 ? parts[3] : "";
        row.resourceType = switch (group) {
            case "auth" -> "AUTH";
            case "rbac" -> "RBAC";
            case "offline-tasks" -> parts.length > 4 && "batches".equals(parts[4]) ? "OFFLINE_BATCH" : "OFFLINE_TASK";
            case "environments" -> "ENVIRONMENT";
            case "clusters" -> "CLUSTER";
            case "ops" -> "COMPONENT";
            case "datasources" -> "DATASOURCE";
            case "jobs" -> "COMPUTE_JOB";
            case "features" -> "FEATURE";
            case "ai" -> parts.length > 4 && "config".equals(parts[4]) ? "AI_CONFIG" : "AI_SESSION";
            case "users" -> "USER";
            case "audit-logs" -> "AUDIT_LOG";
            case "internal" -> "FLINK_ATTEMPT";
            case "knowledge" -> "KNOWLEDGE";
            case "explorer" -> "EXPLORER";
            default -> "API";
        };
        String last = parts.length == 0 ? "" : parts[parts.length - 1];
        if ("AUTH".equals(row.resourceType) && req.getAttribute(SessionEpochValidationFilter.ACTOR) instanceof UserService.AuthUser user)
            req.setAttribute("bdp.audit.id", user.id());
        row.action = switch (last) {
            case "login", "logout", "probe", "sync", "cancel", "reconcile", "confirm", "rebackfill", "rollback",
                    "verify", "test-connection", "claim", "archive-unclaimed", "rebuild", "acks", "turns",
                    "publish", "pause", "resume", "kill", "retry", "testrun", "editor-runs", "editor-query", "script-assistant", "reset", "validate", "test" -> last.toUpperCase(Locale.ROOT).replace('-', '_');
            case "topics" -> "CREATE_TOPIC";
            case "messages" -> "PRODUCE_MESSAGE";
            case "jobs" -> "POST".equals(req.getMethod()) ? "LAUNCH" : req.getMethod();
            default -> switch (req.getMethod()) {
                case "POST" -> "CREATE";
                case "PUT", "PATCH" -> "UPDATE";
                default -> req.getMethod();
            };
        };
        row.resourceId = identifier(req.getAttribute("bdp.audit.id"));
        if ("USER".equals(row.resourceType) && "UPDATE".equals(row.action) && Boolean.TRUE.equals(req.getAttribute(USER_DISABLED)))
            row.action = "DISABLE";
        if (req.getAttribute("bdp.attempt") instanceof AuthenticatedAttemptIdentity attempt)
            row.resourceId = attempt.attemptId().toString();
        else if (req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> vars) {
            for (String key : List.of("id", "draftId", "featureId", "sessionId", "instanceCode", "topic", "clusterId")) {
                if (vars.containsKey(key)) { row.resourceId = identifier(vars.get(key)); break; }
            }
        } else if (parts.length > 4 && parts[4].matches("[0-9]+")) row.resourceId = identifier(parts[4]);
        if ("OFFLINE_TASK".equals(row.resourceType) || "OFFLINE_BATCH".equals(row.resourceType))
            OfflineAudit.describe(req, parts, row);
    }

    // Intersect actual JSON keys with the declared DTO. Never serialize values, nested keys or unknown properties.
    private String fieldNames(ContentCachingRequestWrapper request) {
        if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod method))
            return "[]";
        var declared = new HashSet<String>();
        for (var param : method.getMethodParameters()) {
            if (param.hasParameterAnnotation(RequestBody.class))
                mapper.getDeserializationConfig().introspect(mapper.constructType(param.getParameterType()))
                        .findProperties().forEach(p -> declared.add(p.getName()));
        }
        var fields = new TreeSet<String>();
        try (var parser = mapper.getFactory().createParser(request.getContentAsByteArray())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return "[]";
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String key = parser.currentName();
                if (declared.contains(key)) fields.add(key);
                parser.nextToken();
                parser.skipChildren();
            }
        } catch (IOException ignored) {
            // Malformed or truncated input: keep only recognized field names.
        }
        return fields.isEmpty() ? "[]" : "[\"" + String.join("\",\"", fields) + "\"]";
    }
}
