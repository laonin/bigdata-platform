package com.bdp.feature.knowledge.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.common.api.ApiResponse;
import com.bdp.feature.dto.EnvironmentRequest;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeItem;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeRebuildResponse;
import com.bdp.feature.knowledge.service.FeatureKnowledgeService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Confirmed Feature Knowledge Base REST API (/api/v1/knowledge/features).
 */
@RestController
@RequestMapping("/api/v1/knowledge/features")
public class FeatureKnowledgeController {

    private final FeatureKnowledgeService knowledgeService;

    private final com.bdp.cluster.context.EnvironmentContextResolver environments;

    private final com.bdp.cluster.service.MaintenanceGateService maintenance;

    public FeatureKnowledgeController(FeatureKnowledgeService knowledgeService,
            com.bdp.cluster.context.EnvironmentContextResolver environments,
            com.bdp.cluster.service.MaintenanceGateService maintenance) {
        this.maintenance = maintenance;
        this.environments = environments;
        this.knowledgeService = knowledgeService;
    }

    @RequirePermission("features:knowledge:view")
    @GetMapping
    public ApiResponse<List<FeatureKnowledgeItem>> search(
            @RequestParam(value = "q", required = false) String query,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(knowledgeService.search(query, status, limit));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:knowledge:view")
    @GetMapping("/{featureCode}")
    public ApiResponse<FeatureKnowledgeItem> getByCode(@PathVariable("featureCode") String featureCode, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(knowledgeService.getByCode(featureCode));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    public ApiResponse<FeatureKnowledgeRebuildResponse> rebuild(jakarta.servlet.http.HttpServletRequest environmentRequest) {
        return rebuild(environmentRequest, null);
    }

    @RequirePermission("features:knowledge:rebuild")
    @PostMapping("/rebuild")
    public ApiResponse<FeatureKnowledgeRebuildResponse> rebuild(jakarta.servlet.http.HttpServletRequest environmentRequest,
                                                              @RequestBody(required = false) EnvironmentRequest body) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, environmentRequest.getHeader("X-BDP-Environment"), body);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(knowledgeService.rebuildAll());

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }
}
