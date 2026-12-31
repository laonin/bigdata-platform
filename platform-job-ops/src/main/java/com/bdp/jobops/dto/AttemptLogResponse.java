package com.bdp.jobops.dto;

import java.util.List;

/**
 * Attempt-attributed execution log / error excerpt response with provenance metadata
 * and optional cross-segment literal substring match indices (1-based line numbers).
 */
public record AttemptLogResponse(
        Long jobId,
        String jobCode,
        Long attemptId,
        Integer attemptNo,
        String attemptStatus,
        String errorSource,
        String errorMessage,
        int totalLines,
        String query,
        List<Integer> matchedLineNumbers
) {}
