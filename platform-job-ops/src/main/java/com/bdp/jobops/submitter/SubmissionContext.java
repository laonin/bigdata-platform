package com.bdp.jobops.submitter;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.jobops.entity.*;
import java.util.Map;
public record SubmissionContext(BdpComputeJobEntity job, BdpJobSubmissionAttemptEntity attempt,
        ResolvedClusterConfig cluster, Map<String,Object> options, String attemptToken) {
    @Override public String toString() {return "SubmissionContext[attemptId="+attempt.getId()+", token=REDACTED]";}
}
