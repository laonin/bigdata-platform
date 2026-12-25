package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureAiSessionEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureAiSessionRepository extends JpaRepository<BdpFeatureAiSessionEntity, String> {



    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM BdpFeatureAiSessionEntity s WHERE s.sessionId = :sessionId")
    Optional<BdpFeatureAiSessionEntity> findByIdForUpdate(@Param("sessionId") String sessionId);

    List<BdpFeatureAiSessionEntity> findByEnvironmentIdAndOwnerKeyOrderByLastMessageAtDesc(Long environmentId, String ownerKey);
    List<BdpFeatureAiSessionEntity> findByEnvironmentIdAndClaimedUserIdIsNull(Long environmentId);
}
