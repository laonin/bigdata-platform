package com.bdp.explorer.doris;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.explorer.doris.DorisExplorerService.DorisDatabaseInfo;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryRequest;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryResponse;
import com.bdp.explorer.doris.DorisExplorerService.DorisTableSchemaResponse;
import com.bdp.explorer.doris.DorisExplorerService.DorisTableSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Environment-scoped REST endpoints for multi-cluster Doris database/table browsing and read-only SQL execution.
 */
@RestController
@RequestMapping("/api/v1/explorer/doris/{clusterId}")
public class DorisExplorerController {

    private final DorisExplorerService service;
    private final EnvironmentContextResolver environmentContextResolver;

    public DorisExplorerController(DorisExplorerService service,
                                   EnvironmentContextResolver environmentContextResolver) {
        this.service = service;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("explorer:doris:view")
    @GetMapping("/databases")
    public ApiResponse<List<DorisDatabaseInfo>> listDatabases(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @RequestParam(value = "includeSystem", defaultValue = "false") boolean includeSystem) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(service.listDatabases(ctx.environmentId(), clusterId, includeSystem));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }

    @RequirePermission("explorer:doris:view")
    @GetMapping("/databases/{database}/tables")
    public ApiResponse<List<DorisTableSummary>> listTables(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String database) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(service.listTables(ctx.environmentId(), clusterId, database));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }

    @RequirePermission("explorer:doris:view")
    @GetMapping("/databases/{database}/tables/{table}/schema")
    public ApiResponse<DorisTableSchemaResponse> describeTable(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String database,
            @PathVariable String table) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(service.describeTable(ctx.environmentId(), clusterId, database, table));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }

    @RequirePermission("explorer:doris:sql")
    @PostMapping("/sql")
    public ApiResponse<DorisSqlQueryResponse> executeSql(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @RequestBody DorisSqlQueryRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(service.executeSql(ctx.environmentId(), clusterId, request));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }
}
