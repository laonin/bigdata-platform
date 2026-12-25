package com.bdp.jobops.submitter;

public interface FlinkJobSubmitter {
    String supportedMode();

    default void validateCluster(com.bdp.cluster.dto.ResolvedClusterConfig cluster) {}

    default void validateExternalId(SubmissionContext c, String external) {}

    boolean isExperimental();

    SubmissionResult submit(SubmissionContext context) throws Exception;

    String queryStatus(SubmissionContext context) throws Exception;

    default SubmissionResult observe(SubmissionContext c) throws Exception {
        String state = queryStatus(c);
        var attempt = c.attempt();
        String id = attempt.getFlinkJobId();
        if (id == null
                && "SESSION_REST".equals(supportedMode())
                && java.util.Set.of("RUNNING", "FINISHED", "CANCELED", "FAILED").contains(state)) {
            id = attempt.getCorrelationId();
        }
        return new SubmissionResult(
                id, attempt.getExternalAppId(), attempt.getResolvedRestUrl(), state);
    }

    boolean cancel(SubmissionContext context) throws Exception;
}
