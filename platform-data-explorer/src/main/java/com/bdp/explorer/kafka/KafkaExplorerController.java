package com.bdp.explorer.kafka;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.explorer.kafka.KafkaExplorerDtos.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.function.Supplier;

/**
 * Environment-scoped REST endpoints for Kafka UI-style cluster, topic, message, and consumer-group browsing.
 */
@RestController
@RequestMapping("/api/v1/explorer/kafka/{clusterId}")
public class KafkaExplorerController {

    private final KafkaExplorerService service;
    private final EnvironmentContextResolver environmentContextResolver;

    public KafkaExplorerController(KafkaExplorerService service,
                                   EnvironmentContextResolver environmentContextResolver) {
        this.service = service;
        this.environmentContextResolver = environmentContextResolver;
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/overview")
    public ApiResponse<KafkaOverview> overview(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.overview(ctx.environmentId(), clusterId)));
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/topics")
    public ApiResponse<List<TopicSummary>> listTopics(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @RequestParam(defaultValue = "false") boolean includeInternal) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.listTopics(ctx.environmentId(), clusterId, includeInternal)));
    }

    @RequirePermission("explorer:kafka:create")
    @PostMapping("/topics")
    public ApiResponse<TopicSummary> createTopic(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable String clusterId,
            @RequestBody CreateTopicRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(headerEnv, null);
        return withContext(ctx, () -> ApiResponse.ok("Topic created", service.createTopic(ctx.environmentId(), clusterId, request)));
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/topics/{topic}")
    public ApiResponse<TopicDetail> topicDetail(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String topic) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.getTopicDetail(ctx.environmentId(), clusterId, topic)));
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/topics/{topic}/messages")
    public ApiResponse<MessageBrowseResponse> browseMessages(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String topic,
            @RequestParam(defaultValue = "-1") int partition,
            @RequestParam(defaultValue = "LATEST") String seek,
            @RequestParam(required = false) Long offset,
            @RequestParam(required = false) Long timestamp,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String keyword) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(
                service.browseMessages(ctx.environmentId(), clusterId, topic, partition, seek, offset, timestamp, limit, keyword)));
    }

    @RequirePermission("explorer:kafka:produce")
    @PostMapping("/topics/{topic}/messages")
    public ApiResponse<ProduceMessageResponse> produceMessage(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @PathVariable String clusterId,
            @PathVariable String topic,
            @RequestBody ProduceMessageRequest request) {
        EnvironmentContext ctx = environmentContextResolver.resolveForMutation(headerEnv, null);
        return withContext(ctx, () -> ApiResponse.ok("Message produced",
                service.produceMessage(ctx.environmentId(), clusterId, topic, request)));
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/consumer-groups")
    public ApiResponse<List<ConsumerGroupSummary>> listConsumerGroups(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.listConsumerGroups(ctx.environmentId(), clusterId)));
    }

    @RequirePermission("explorer:kafka:view")
    @GetMapping("/consumer-groups/{groupId}")
    public ApiResponse<ConsumerGroupDetail> consumerGroupDetail(
            @RequestHeader(value = EnvironmentContextResolver.HEADER_NAME, required = false) String headerEnv,
            @RequestParam(value = EnvironmentContextResolver.QUERY_PARAM_NAME, required = false) String queryEnv,
            @PathVariable String clusterId,
            @PathVariable String groupId) {
        EnvironmentContext ctx = environmentContextResolver.resolveForRead(headerEnv, queryEnv);
        return withContext(ctx, () -> ApiResponse.ok(service.getConsumerGroupDetail(ctx.environmentId(), clusterId, groupId)));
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
