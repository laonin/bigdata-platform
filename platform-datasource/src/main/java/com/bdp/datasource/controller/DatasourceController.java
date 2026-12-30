package com.bdp.datasource.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceConnectivityChecker;
import com.bdp.datasource.service.DatasourceService;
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
import java.util.function.Supplier;

/**
 * Multi-environment shared platform data source & metadata asset API ({@code /api/v1/datasources}).
 */
@RestController
@RequestMapping("/api/v1/datasources")
public class DatasourceController {

    private final DatasourceService datasourceService;
    private final EnvironmentContextResolver environmentContextResolver;

    public DatasourceController(DatasourceService datasourceService,
                                EnvironmentContextResolver environmentContextResolver) {
        this.datasourceService = datasourceService;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("datasources:datasource:create")
    @PostMapping
    public ApiResponse<DatasourceResponse> create(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestBody(required = false) DatasourceRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return withContext(ctx, () -> ApiResponse.ok(datasourceService.create(ctx.environmentId(), request)));
    }

    @RequirePermission("datasources:datasource:view")
    @GetMapping
    public ApiResponse<List<DatasourceResponse>> list(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @RequestParam(value = "type", required = false) DatasourceType type) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(datasourceService.listCatalog(ctx.environmentId(), type)));
    }

    @RequirePermission("datasources:datasource:view")
    @GetMapping("/{id}")
    public ApiResponse<DatasourceResponse> getById(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable("id") Long id) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(datasourceService.getById(ctx.environmentId(), id)));
    }

    @RequirePermission("datasources:datasource:edit")
    @PutMapping("/{id}")
    public ApiResponse<DatasourceResponse> update(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable("id") Long id,
            @RequestBody(required = false) DatasourceRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return withContext(ctx, () -> ApiResponse.ok(datasourceService.update(ctx.environmentId(), id, request)));
    }

    @RequirePermission("datasources:datasource:delete")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable("id") Long id) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(headerEnv, null);
        return withContext(ctx, () -> {
            datasourceService.delete(ctx.environmentId(), id);
            return ApiResponse.ok("deleted", null);
        });
    }

    @RequirePermission("datasources:datasource:test")
    @PostMapping("/test-connection")
    public ApiResponse<DatasourceConnectivityChecker.ConnectivityCheckResult> testConnection(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestBody(required = false) DatasourceRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(
                headerEnv, request == null ? null : request.getEnvironmentCode());
        return withContext(ctx, () -> ApiResponse.ok(datasourceService.testConnection(ctx.environmentId(), request)));
    }

    private static <T> T withContext(EnvironmentContext ctx, Supplier<T> action) {
        EnvironmentContext previous = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return action.get();
        } finally {
            EnvironmentContextHolder.set(previous);
        }
    }
}
