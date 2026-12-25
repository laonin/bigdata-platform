package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureLoadAckEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureLoadAckRepository extends JpaRepository<BdpFeatureLoadAckEntity, Long> {
    Optional<BdpFeatureLoadAckEntity> findByFeatureIdAndFeatureVersionAndAttemptIdAndSubtaskIndex(Long featureId, Integer featureVersion, Long attemptId, Integer subtaskIndex);
    List<BdpFeatureLoadAckEntity> findByFeatureIdAndFeatureVersionAndAttemptId(Long featureId, Integer featureVersion, Long attemptId);
}
