package com.bdp.feature.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.feature.ai.service.AiOwnerIdentityResolver;
import com.bdp.feature.dto.*;
import com.bdp.feature.service.CrossSourceMetadataRetriever;
import com.bdp.feature.service.FeatureInspectionService;
import com.bdp.feature.service.FeatureOnboardingService;
import com.bdp.feature.service.ScriptPreFlightValidator;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * AI Real-Time Feature Center API (/api/v1/features).
 */
@RestController
@RequestMapping("/api/v1/features")
public class FeatureOnboardingController {

    private final FeatureOnboardingService onboardingService;
    private final FeatureInspectionService inspectionService;
    private final CrossSourceMetadataRetriever metadataRetriever;
    private final ScriptPreFlightValidator validator;
    private final AiOwnerIdentityResolver ownerIdentityResolver;

    private final com.bdp.cluster.context.EnvironmentContextResolver environments;

    private final com.bdp.cluster.service.MaintenanceGateService maintenance;

    public FeatureOnboardingController(FeatureOnboardingService onboardingService,
                                       FeatureInspectionService inspectionService,
                                       CrossSourceMetadataRetriever metadataRetriever,
                                       ScriptPreFlightValidator validator,
                                       AiOwnerIdentityResolver ownerIdentityResolver,
            com.bdp.cluster.context.EnvironmentContextResolver environments,
            com.bdp.cluster.service.MaintenanceGateService maintenance) {
        this.maintenance = maintenance;
        this.environments = environments;
        this.onboardingService = onboardingService;
        this.inspectionService = inspectionService;
        this.metadataRetriever = metadataRetriever;
        this.validator = validator;
        this.ownerIdentityResolver = ownerIdentityResolver;
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/metadata-context")
    public ApiResponse<CrossSourceMetadataContext> retrieveMetadataContext(
            @RequestParam(value = "prompt", required = false) String prompt,
            @RequestParam(value = "datasourceId", required = false) Long datasourceId, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(metadataRetriever.retrieve(prompt, datasourceId, List.of()));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:draft")
    @PostMapping("/draft")
    public ApiResponse<FeatureDraftResponse> createDraft(@RequestBody FeatureDraftRequest request, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, environmentRequest.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.createDraft(request));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/draft/{draftId}")
    public ApiResponse<FeatureDraftResponse> getDraft(@PathVariable("draftId") String draftId,
                                                      HttpServletRequest httpRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(httpRequest.getHeader("X-BDP-Environment"), httpRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(httpRequest);
            return ApiResponse.ok(onboardingService.getDraft(draftId, ownerKey));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:draft")
    @PutMapping("/draft/{draftId}")
    public ApiResponse<FeatureDraftResponse> reviseDraft(@PathVariable("draftId") String draftId,
                                                         @RequestBody FeatureDraftUpdateRequest request,
                                                         HttpServletRequest httpRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, httpRequest.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(httpRequest);
            return ApiResponse.ok(onboardingService.reviseDraft(draftId, request, ownerKey));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:confirm")
    @PostMapping("/draft/{draftId}/confirm")
    public ApiResponse<FeatureMetaResponse> confirmDraft(@PathVariable("draftId") String draftId,
                                                         @RequestBody(required = false) FeatureConfirmRequest request,
                                                         HttpServletRequest httpRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, httpRequest.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(httpRequest);
            return ApiResponse.ok(onboardingService.confirmDraft(draftId,
                    request == null ? new FeatureConfirmRequest() : request, ownerKey));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:backfill")
    @PostMapping("/{id}/rebackfill")
    public ApiResponse<FeatureMetaResponse> rebackfill(@PathVariable("id") Long id,
            @RequestBody(required = false) FeatureConfirmRequest request, HttpServletRequest http) {
        var previous = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, http.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.rebackfill(id,
                    request == null ? new FeatureConfirmRequest() : request));
        } finally {
            com.bdp.cluster.context.EnvironmentContextHolder.set(previous);
        }
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/{id}/versions")
    public ApiResponse<List<FeatureVersionSnapshotResponse>> listFeatureVersions(@PathVariable("id") Long id,
            HttpServletRequest http) {
        var previous = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(http.getHeader("X-BDP-Environment"), http.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.listFeatureVersions(id));
        } finally {
            com.bdp.cluster.context.EnvironmentContextHolder.set(previous);
        }
    }

    @RequirePermission("features:feature:backfill")
    @PostMapping("/{id}/rollback")
    public ApiResponse<FeatureMetaResponse> rollbackFeature(@PathVariable("id") Long id,
            @RequestBody(required = false) FeatureRollbackRequest request, HttpServletRequest http) {
        var previous = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, http.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.rollbackFeature(id,
                    request == null ? new FeatureRollbackRequest() : request));
        } finally {
            com.bdp.cluster.context.EnvironmentContextHolder.set(previous);
        }
    }

    @RequirePermission("features:feature:draft")
    @PostMapping("/validate")
    public ApiResponse<ScriptValidationResult> validateScripts(@RequestBody Map<String, String> body, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, environmentRequest.getHeader("X-BDP-Environment"), EnvironmentRequest.fromFields(body));
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(validator.validateDualScripts(body.get("groovyScript"), body.get("pythonScript")));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:ack")
    @PostMapping("/callback/load-ack")
    public ApiResponse<FeatureMetaResponse> callbackLoadAck(@RequestBody FeatureLoadAckRequest request, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, environmentRequest.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.handleLoadAck(request));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:view")
    @GetMapping
    public ApiResponse<List<FeatureMetaResponse>> listFeatures(
            @RequestParam(value = "status", required = false) Integer status, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.listFeatures(status));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/pending")
    public ApiResponse<List<FeatureMetaResponse>> listReadyPendingFeatures(jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.listReadyPendingFeatures());

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/{id}")
    public ApiResponse<FeatureMetaResponse> getFeature(@PathVariable("id") Long id, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(onboardingService.getFeature(id));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:query")
    @PostMapping("/{featureId}/query-value")
    public ApiResponse<FeatureValueQueryResponse> queryFeatureValue(
            @PathVariable("featureId") Long featureId,
            @RequestBody(required = false) FeatureValueQueryRequest request, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(inspectionService.queryLiveValue(featureId,
                    request == null ? new FeatureValueQueryRequest() : request));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:verify")
    @PostMapping("/{featureId}/verify")
    public ApiResponse<FeatureVerifyResponse> verifyFeature(
            @PathVariable("featureId") Long featureId,
            @RequestBody(required = false) FeatureVerifyRequest request, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, environmentRequest.getHeader("X-BDP-Environment"), request);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(inspectionService.verifyFeature(featureId,
                    request == null ? new FeatureVerifyRequest() : request));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @RequirePermission("features:feature:view")
    @GetMapping("/{featureId}/verify-logs")
    public ApiResponse<List<FeatureVerifyResponse>> listVerifyLogs(
            @PathVariable("featureId") Long featureId, jakarta.servlet.http.HttpServletRequest environmentRequest) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(environmentRequest.getHeader("X-BDP-Environment"), environmentRequest.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            return ApiResponse.ok(inspectionService.listVerifyLogs(featureId));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }
}
