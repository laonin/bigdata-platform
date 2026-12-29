package com.bdp.explorer.hbase.sql;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.explorer.hbase.sql.HBaseSqlExecutor.SqlQueryRequest;
import com.bdp.explorer.hbase.sql.HBaseSqlExecutor.SqlQueryResponse;
import org.springframework.web.bind.annotation.*;

/**
 * Environment-scoped REST endpoint for read-only HBase SQL execution.
 * <p>
 * Uses {@link EnvironmentContextResolver#resolveForRead(String, String)} because HBase SQL
 * is strictly read-only ({@code SELECT}, {@code SELECT COUNT(*)}, {@code SHOW TABLES}, {@code DESCRIBE}).
 */
@RestController
@RequestMapping("/api/v1/explorer/hbase/{clusterId}")
public class HBaseSqlController {

    private final HBaseSqlExecutor executor;
    private final EnvironmentContextResolver environmentContextResolver;

    public HBaseSqlController(HBaseSqlExecutor executor,
                              EnvironmentContextResolver environmentContextResolver) {
        this.executor = executor;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("explorer:hbase:sql")
    @PostMapping("/sql")
    public ApiResponse<SqlQueryResponse> execute(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @RequestBody SqlQueryRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(executor.execute(ctx.environmentId(), clusterId, request));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }
}
