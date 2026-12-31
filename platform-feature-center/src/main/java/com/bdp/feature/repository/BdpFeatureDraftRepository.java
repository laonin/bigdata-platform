package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureDraftEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.List;

public interface BdpFeatureDraftRepository extends JpaRepository<BdpFeatureDraftEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from BdpFeatureDraftEntity d where d.draftId = :id")
    Optional<BdpFeatureDraftEntity> findByIdForUpdate(@Param("id") String id);

    List<BdpFeatureDraftEntity> findBySessionIdOrderByUpdatedAtDesc(String sessionId);

    List<BdpFeatureDraftEntity> findByEnvironmentIdAndStageAndSessionIdOrderByRevisionDesc(
            Long environmentId, String stage, String sessionId);

    long countByEnvironmentIdAndStage(Long environmentId, String stage);
}
