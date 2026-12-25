package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureAiTurnEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BdpFeatureAiTurnRepository extends JpaRepository<BdpFeatureAiTurnEntity, Long> {

    List<BdpFeatureAiTurnEntity> findBySessionIdOrderByTurnIndexAsc(String sessionId);
}
