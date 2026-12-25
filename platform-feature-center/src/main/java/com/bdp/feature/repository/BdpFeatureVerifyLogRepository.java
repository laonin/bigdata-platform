package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureVerifyLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BdpFeatureVerifyLogRepository extends JpaRepository<BdpFeatureVerifyLogEntity, Long> {
    List<BdpFeatureVerifyLogEntity> findByFeatureIdOrderByVerifiedAtDesc(Long featureId);
}
