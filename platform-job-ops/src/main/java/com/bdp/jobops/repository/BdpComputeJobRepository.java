package com.bdp.jobops.repository;
import com.bdp.jobops.entity.BdpComputeJobEntity;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface BdpComputeJobRepository extends JpaRepository<BdpComputeJobEntity, Long> {
    List<BdpComputeJobEntity> findByEnvironmentIdOrderByIdAsc(Long environmentId);
    Optional<BdpComputeJobEntity> findByEnvironmentIdAndJobCode(Long environmentId, String jobCode);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from BdpComputeJobEntity j where j.id = :id")
    Optional<BdpComputeJobEntity> findByIdForUpdate(@Param("id") Long id);
}
