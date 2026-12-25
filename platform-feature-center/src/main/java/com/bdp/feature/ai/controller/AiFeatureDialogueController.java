package com.bdp.feature.ai.controller;

import com.bdp.feature.dto.EnvironmentRequest;
import com.bdp.common.api.ApiResponse;
import com.bdp.feature.ai.dto.*;
import com.bdp.feature.ai.service.AiFeatureDialogueService;
import com.bdp.feature.ai.service.AiOwnerIdentityResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Persistent Multi-Turn Local AI Feature Dialogue REST API (/api/v1/ai/*) with server-enforced owner isolation.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiFeatureDialogueController {

    private final AiFeatureDialogueService dialogueService;
    private final AiOwnerIdentityResolver ownerIdentityResolver;

    private final com.bdp.cluster.context.EnvironmentContextResolver environments;

    private final com.bdp.cluster.service.MaintenanceGateService maintenance;

    public AiFeatureDialogueController(AiFeatureDialogueService dialogueService,
                                       AiOwnerIdentityResolver ownerIdentityResolver,
            com.bdp.cluster.context.EnvironmentContextResolver environments,
            com.bdp.cluster.service.MaintenanceGateService maintenance) {
        this.maintenance = maintenance;
        this.environments = environments;
        this.dialogueService = dialogueService;
        this.ownerIdentityResolver = ownerIdentityResolver;
    }

    @GetMapping("/status")
    public ApiResponse<AiStatusResponse> status(HttpServletRequest request, HttpServletResponse response) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(request.getHeader("X-BDP-Environment"), request.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            ownerIdentityResolver.resolveOrIssueOwner(request, response);
            return ApiResponse.ok(dialogueService.getStatus());

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @GetMapping("/sessions")
    public ApiResponse<List<AiSessionSummary>> listSessions(HttpServletRequest request, HttpServletResponse response) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(request.getHeader("X-BDP-Environment"), request.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveOrIssueOwner(request, response);
            return ApiResponse.ok(dialogueService.listSessions(ownerKey));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @PostMapping("/sessions")
    public ApiResponse<AiSessionResponse> createSession(
            @RequestBody(required = false) AiSessionCreateRequest body,
            HttpServletRequest request,
            HttpServletResponse response) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, request.getHeader("X-BDP-Environment"), body);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveOrIssueOwner(request, response);
            return ApiResponse.ok(dialogueService.createSession(ownerKey, body));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @GetMapping("/sessions/{sessionId}")
    public ApiResponse<AiSessionResponse> getSession(
            @PathVariable("sessionId") String sessionId,
            HttpServletRequest request) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = environments.resolveForRead(request.getHeader("X-BDP-Environment"), request.getParameter("environment"));
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(request);
            return ApiResponse.ok(dialogueService.getSession(ownerKey, sessionId));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    @PostMapping("/sessions/{sessionId}/turns")
    public ApiResponse<AiDialogueTurnResponse> sendTurn(
            @PathVariable("sessionId") String sessionId,
            @RequestBody AiDialogueTurnRequest body,
            HttpServletRequest request) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, request.getHeader("X-BDP-Environment"), body);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(request);
            return ApiResponse.ok(dialogueService.sendTurn(ownerKey, sessionId, body));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }

    public ApiResponse<AiSessionResponse> resetSession(String sessionId, HttpServletRequest request) {
        return resetSession(sessionId, request, null);
    }

    @PostMapping("/sessions/{sessionId}/reset")
    public ApiResponse<AiSessionResponse> resetSession(
            @PathVariable("sessionId") String sessionId,
            HttpServletRequest request, @RequestBody(required = false) EnvironmentRequest body) {
        var previousEnvironment = com.bdp.cluster.context.EnvironmentContextHolder.get();
        var context = EnvironmentRequest.mutation(environments, request.getHeader("X-BDP-Environment"), body);
        maintenance.assertReadyForMutation();
        com.bdp.cluster.context.EnvironmentContextHolder.set(context);
        try {
            String ownerKey = ownerIdentityResolver.resolveExistingOwnerOrNull(request);
            return ApiResponse.ok(dialogueService.resetSession(ownerKey, sessionId));

        } finally { com.bdp.cluster.context.EnvironmentContextHolder.set(previousEnvironment); }
    }
}
