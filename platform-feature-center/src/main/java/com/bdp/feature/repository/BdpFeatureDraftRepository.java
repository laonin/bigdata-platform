package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureDraftEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BdpFeatureDraftRepository extends JpaRepository<BdpFeatureDraftEntity, String> {

    List<BdpFeatureDraftEntity> findBySessionIdOrderByUpdatedAtDesc(String sessionId);


    long countByEnvironmentIdAndStage(Long environmentId, String stage);
}
