package com.bdp.server.security;

import com.bdp.offline.BatchService;
import com.bdp.offline.Tasks;
import jakarta.servlet.http.HttpServletRequest;

/** Retain only numeric facts from successful controller results. No draft, request body or fingerprint. */
final class OfflineAudit {
    private static final String VERSION = "bdp.audit.publishedVersion";
    private static final String PLAN = "bdp.audit.batchSummary";
    private static final String BATCH = "bdp.audit.batchId";
    private static final String RETRY = "bdp.audit.retryBatchId";

    private OfflineAudit() {}

    static void capture(HttpServletRequest request, Object result) {
        if (result instanceof Tasks.Task task && task.publishedNo() > 0) {
            request.setAttribute(VERSION, task.publishedNo());
        } else if (result instanceof BatchService.Preview plan) {
            request.setAttribute(PLAN, summary(plan));
            if (plan.id() != null) request.setAttribute(BATCH, plan.id());
        } else if (result instanceof Long id && id > 0) {
            request.setAttribute(RETRY, id);
        }
    }

    private static String summary(BatchService.Preview plan) {
        StringBuilder text = new StringBuilder(" count=").append(plan.count());
        int shown = 0;
        for (Long id : plan.taskIds()) {
            Integer version = plan.versions().get(id);
            if (version == null) continue;
            String pair = " task=" + id + "@v" + version;
            // Keep complete ID/version pairs. Reserve room for HTTP status and an explicit omission count.
            if (text.length() + pair.length() > 980) break;
            text.append(pair);
            shown++;
        }
        int omitted = plan.taskIds().size() - shown;
        if (omitted > 0) text.append(" omitted=").append(omitted);
        return text.toString();
    }

    static void describe(HttpServletRequest request, String[] parts, BdpAuditLogEntity row) {
        if (!"POST".equals(request.getMethod())) return;
        boolean success = "SUCCESS".equals(row.outcome);
        if ("OFFLINE_TASK".equals(row.resourceType)) {
            if (success && "PUBLISH".equals(row.action) && request.getAttribute(VERSION) instanceof Integer version)
                row.detailMessage += " version=" + version;
            return;
        }
        if (parts.length == 5 || (parts.length == 6 && "preview".equals(parts[5]))) {
            row.action = parts.length == 5 ? "SUBMIT" : "PREVIEW";
            // A preview or rejected submission has no new batch, even if the error points to another batch.
            row.resourceId = success && "SUBMIT".equals(row.action) && request.getAttribute(BATCH) instanceof Long id
                    ? id.toString() : null;
            if (success && request.getAttribute(PLAN) instanceof String summary) row.detailMessage += summary;
        } else if (parts.length == 7) {
            // Keep the addressed batch as the resource, including before controller binding (403).
            row.resourceId = parts[5].matches("[0-9]{1,19}") ? parts[5] : null;
            if (success && "RETRY".equals(row.action) && request.getAttribute(RETRY) instanceof Long retry)
                row.detailMessage += " retryBatch=" + retry;
        }
    }
}
