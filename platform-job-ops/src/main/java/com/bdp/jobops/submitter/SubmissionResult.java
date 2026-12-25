package com.bdp.jobops.submitter;
/** RUNNING is only returned after the remote job has been observed running. */
public record SubmissionResult(String flinkJobId,String externalAppId,String resolvedRestUrl,String status) {}
