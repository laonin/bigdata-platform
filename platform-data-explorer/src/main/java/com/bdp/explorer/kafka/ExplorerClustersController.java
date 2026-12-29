package com.bdp.explorer.kafka;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.explorer.cluster.DorisClusterInfo;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.HBaseClusterInfo;
import com.bdp.explorer.cluster.KafkaClusterInfo;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Environment-scoped shared cluster discovery endpoint for the Data Explorer UI.
 */
@RestController
@RequestMapping("/api/v1/explorer")
public class ExplorerClustersController {

    public record ClustersResponse(
            List<KafkaClusterInfo> kafka,
            List<HBaseClusterInfo> hbase,
            List<DorisClusterInfo> doris
    ) {
        public ClustersResponse(List<KafkaClusterInfo> kafka, List<HBaseClusterInfo> hbase) {
            this(kafka, hbase, List.of());
        }
    }

    private final ExplorerClusterRegistry registry;
    private final EnvironmentContextResolver environmentContextResolver;

    public ExplorerClustersController(ExplorerClusterRegistry registry,
                                      EnvironmentContextResolver environmentContextResolver) {
        this.registry = registry;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("admin:cluster:view")
    @GetMapping("/clusters")
    public ApiResponse<ClustersResponse> clusters(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        EnvironmentContext prev = EnvironmentContextHolder.get();
        EnvironmentContextHolder.set(ctx);
        try {
            return ApiResponse.ok(new ClustersResponse(
                    registry.listKafka(ctx.environmentId()),
                    registry.listHBase(ctx.environmentId()),
                    registry.listDoris(ctx.environmentId())
            ));
        } finally {
            EnvironmentContextHolder.set(prev);
        }
    }
}
