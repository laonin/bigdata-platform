package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.dto.flink.*;
import com.bdp.common.exception.BdpException;
import com.bdp.feature.dto.FeatureMetaResponse;
import com.bdp.feature.service.FeatureOnboardingService;
import com.bdp.jobops.service.ComputeJobService;
import com.bdp.jobops.service.ServiceIdentityService.AuthenticatedAttemptIdentity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/internal/flink")
public class InternalFlinkWorkloadController {
    private final ComputeJobService jobs;
    private final FeatureOnboardingService features;

    public InternalFlinkWorkloadController(ComputeJobService jobs, FeatureOnboardingService features) {
        this.jobs = jobs;
        this.features = features;
    }

    private static void check(AuthenticatedAttemptIdentity identity, Long attemptId) {
        if (!identity.attemptId().equals(attemptId))
            throw new BdpException("ATTEMPT_SCOPE_MISMATCH", "Attempt scope mismatch", 403);
    }

    @GetMapping("/attempts/{attemptId}/bootstrap-spec")
    public ApiResponse<FlinkBootstrapSpecDto> bootstrap(@PathVariable Long attemptId,
            @RequestAttribute("bdp.attempt") AuthenticatedAttemptIdentity identity) {
        check(identity, attemptId);
        return ApiResponse.ok(jobs.buildBootstrapSpec(attemptId));
    }

    @GetMapping("/attempts/{attemptId}/metadata-snapshot")
    public ApiResponse<FlinkMetadataSnapshotDto> snapshot(@PathVariable Long attemptId,
            @RequestAttribute("bdp.attempt") AuthenticatedAttemptIdentity identity) {
        check(identity, attemptId);
        return ApiResponse.ok(features.buildMetadataSnapshotForJob(identity.environmentId(), identity.jobId(), attemptId));
    }

    @PostMapping("/acks")
    public ApiResponse<FeatureMetaResponse> ack(@RequestBody FeatureLoadAckRequestDto request,
            @RequestAttribute("bdp.attempt") AuthenticatedAttemptIdentity identity) {
        check(identity, request.getAttemptId());
        return ApiResponse.ok(features.handleLoadAck(request));
    }
}
