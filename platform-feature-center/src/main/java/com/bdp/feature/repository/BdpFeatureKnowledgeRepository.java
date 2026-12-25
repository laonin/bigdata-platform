package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureKnowledgeEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureKnowledgeRepository extends JpaRepository<BdpFeatureKnowledgeEntity, Long> {




    List<BdpFeatureKnowledgeEntity> findByEnvironmentIdOrderByFeatureIdAsc(Long environmentId);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureCodeIgnoreCase(Long environmentId, String featureCode);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureId(Long environmentId, Long featureId);
}
