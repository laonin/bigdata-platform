package com.bdp.cluster.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterProbeResponse;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.dto.ClusterTestConnectionRequest;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.service.ClusterService;
import com.bdp.common.api.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Multi-environment cluster registry REST API ({@code /api/v1/clusters}).
 */
@RestController
@RequestMapping("/api/v1/clusters")
public class ClusterController {

    private final ClusterService clusterService;
    private final EnvironmentContextResolver environmentContextResolver;

    public ClusterController(ClusterService clusterService,
                             EnvironmentContextResolver environmentContextResolver) {
        this.clusterService = clusterService;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("admin:cluster:view")
    @GetMapping
    public ApiResponse<List<ClusterResponse>> list(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @RequestParam(value = "clusterType", required = false) String clusterType) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return ApiResponse.ok(clusterService.listClusters(ctx.environmentId(), clusterType));
    }

    @RequirePermission("admin:cluster:view")
    @GetMapping("/{id}")
    public ApiResponse<ClusterResponse> getById(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable("id") Long id) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return ApiResponse.ok(clusterService.getCluster(ctx.environmentId(), id));
    }

    @RequirePermission("admin:cluster:manage")
    @PostMapping
    public ApiResponse<ClusterResponse> create(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestBody ClusterRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return ApiResponse.ok(clusterService.createCluster(ctx.environmentId(), request));
    }

    @RequirePermission("admin:cluster:manage")
    @PutMapping("/{id}")
    public ApiResponse<ClusterResponse> update(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable("id") Long id,
            @RequestBody ClusterRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return ApiResponse.ok(clusterService.updateCluster(ctx.environmentId(), id, request));
    }

    @RequirePermission("admin:cluster:manage")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable("id") Long id) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(headerEnv, null);
        clusterService.deleteCluster(ctx.environmentId(), id);
        return ApiResponse.ok("deleted", null);
    }

    @RequirePermission("admin:cluster:test")
    @PostMapping("/test-connection")
    public ApiResponse<ClusterProbeResponse> testAdHocConnection(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestBody ClusterTestConnectionRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return ApiResponse.ok(clusterService.testAdHocConnection(ctx.environmentId(), request));
    }

    @RequirePermission("admin:cluster:test")
    @PostMapping("/{id}/test-connection")
    public ApiResponse<ClusterProbeResponse> testPersistedClusterConnection(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable("id") Long id,
            @RequestParam(value = "activate", defaultValue = "true") boolean activate,
            @RequestParam(value = "healthOnly", defaultValue = "false") boolean healthOnly) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(headerEnv, null);
        BdpClusterEntity current = clusterService.requireClusterEntity(id);
        environmentContextResolver.requireSameEnvironment(
                ctx.environmentId(), current.getEnvironmentId(), "CLUSTER", id);

        if (healthOnly || BdpClusterEntity.STATUS_ACTIVE.equals(current.getStatus())) {
            return ApiResponse.ok(clusterService.probeHealthOnly(ctx.environmentId(), id));
        }
        return ApiResponse.ok(clusterService.verifyCluster(ctx.environmentId(), id, activate));
    }
}
