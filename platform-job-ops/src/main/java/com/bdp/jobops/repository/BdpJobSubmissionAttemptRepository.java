package com.bdp.jobops.repository;

import com.bdp.jobops.entity.BdpJobSubmissionAttemptEntity;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.*;

public interface BdpJobSubmissionAttemptRepository
        extends JpaRepository<BdpJobSubmissionAttemptEntity, Long> {
    boolean existsByJobIdAndStatusIn(Long jobId, Collection<String> statuses);

    long countByJobId(Long jobId);

    @Query("select a.jobId from BdpJobSubmissionAttemptEntity a where a.id=:id")
    Optional<Long> findJobId(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from BdpJobSubmissionAttemptEntity a where a.id=:id")
    Optional<BdpJobSubmissionAttemptEntity> findByIdForUpdate(@Param("id") Long id);
}
