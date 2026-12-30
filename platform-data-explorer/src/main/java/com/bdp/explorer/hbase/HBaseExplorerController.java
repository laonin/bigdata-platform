package com.bdp.explorer.hbase;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.explorer.hbase.HBaseExplorerDtos.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.function.Supplier;

/**
 * Environment-scoped REST endpoints for HBase namespace, table schema/region, and paginated row browsing.
 */
@RestController
@RequestMapping("/api/v1/explorer/hbase/{clusterId}")
public class HBaseExplorerController {

    private final HBaseExplorerService service;
    private final EnvironmentContextResolver environmentContextResolver;

    public HBaseExplorerController(HBaseExplorerService service,
                                   EnvironmentContextResolver environmentContextResolver) {
        this.service = service;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("explorer:hbase:view")
    @GetMapping("/namespaces")
    public ApiResponse<List<NamespaceInfo>> listNamespaces(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.listNamespaces(ctx.environmentId(), clusterId)));
    }

    @RequirePermission("explorer:hbase:view")
    @GetMapping("/tables")
    public ApiResponse<List<TableSummary>> listTables(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @RequestParam(required = false) String namespace) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.listTables(ctx.environmentId(), clusterId, namespace)));
    }

    @RequirePermission("explorer:hbase:view")
    @GetMapping("/tables/{table}")
    public ApiResponse<TableDetail> tableDetail(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String table) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.getTableDetail(ctx.environmentId(), clusterId, table)));
    }

    @RequirePermission("explorer:hbase:view")
    @GetMapping("/tables/{table}/rows")
    public ApiResponse<RowPageResponse> browseRows(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String table,
            @RequestParam(required = false) String startRow,
            @RequestParam(required = false) String prefix,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(
                service.browseRows(ctx.environmentId(), clusterId, table, startRow, prefix, limit, cursor)));
    }

    private static <T> T withContext(EnvironmentContext ctx, Supplier<T> action) {
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return action.get();
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }
}
