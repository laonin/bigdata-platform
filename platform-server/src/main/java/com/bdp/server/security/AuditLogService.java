package com.bdp.server.security;

import com.bdp.common.security.RequirePermission;

import com.bdp.common.api.ApiResponse;
import jakarta.persistence.criteria.Predicate;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
public class AuditLogService {
    public record AuditLogItem(Long id, String requestId, String environmentCode, String actorUsername,
            String actorRole, String action, String resourceType, String resourceId, String outcome,
            String changedFieldsJson, String clientIp, String detailMessage, Instant createdAt) {
        AuditLogItem(BdpAuditLogEntity e) {
            this(e.id, e.requestId, e.environmentCode, e.actorUsername, e.actorRole, e.action, e.resourceType,
                    e.resourceId, e.outcome, e.changedFieldsJson, e.clientIp, e.detailMessage, e.createdAt);
        }
    }
    private final BdpAuditLogRepository logs;
    public AuditLogService(BdpAuditLogRepository logs) { this.logs = logs; }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(BdpAuditLogEntity row) { logs.save(row); }

    @RequirePermission("admin:audit:view")
    @GetMapping("/api/v1/audit-logs")
    public ApiResponse<List<AuditLogItem>> search(@RequestParam(required = false) String environmentCode,
            @RequestParam(required = false) String resourceType, @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String actorUsername, @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "100") int limit, HttpServletResponse response) {
        var page = PageRequest.of(0, Math.max(1, Math.min(1000, limit)), Sort.by("id").descending());
        var result = logs.findAll((root, query, cb) -> {
            List<Predicate> filters = new ArrayList<>();
            if (environmentCode != null) filters.add(cb.equal(root.get("environmentCode"), environmentCode));
            if (resourceType != null) filters.add(cb.equal(root.get("resourceType"), resourceType));
            if (outcome != null) filters.add(cb.equal(root.get("outcome"), outcome));
            if (actorUsername != null) filters.add(cb.equal(root.get("actorUsername"), actorUsername));
            if (keyword != null && !keyword.isBlank()) {
                String term = keyword.trim().toLowerCase(Locale.ROOT);
                filters.add(cb.or(List.of("requestId", "environmentCode", "actorUsername", "actorRole", "action",
                        "resourceType", "resourceId", "outcome", "detailMessage", "changedFieldsJson").stream()
                        .map(field -> cb.gt(cb.locate(cb.lower(root.get(field)), term), 0)).toArray(Predicate[]::new)));
            }
            return cb.and(filters.toArray(Predicate[]::new));
        }, page);
        response.setHeader("X-Total-Count", Long.toString(result.getTotalElements()));
        return ApiResponse.ok(result.stream().map(AuditLogItem::new).toList());
    }
}
