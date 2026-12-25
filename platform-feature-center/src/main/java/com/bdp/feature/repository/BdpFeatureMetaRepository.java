package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureMetaEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureMetaRepository extends JpaRepository<BdpFeatureMetaEntity, Long> {

    @Query("SELECT f.id FROM BdpFeatureMetaEntity f WHERE f.backfillStatus = 'RUNNING'")
    List<Long> findRunningBackfillIds();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM BdpFeatureMetaEntity f WHERE f.id = :id")
    Optional<BdpFeatureMetaEntity> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM BdpFeatureMetaEntity f WHERE f.environmentId = :env AND f.jobId = :job ORDER BY f.id")
    List<BdpFeatureMetaEntity> lockJobFeatures(@Param("env") Long env, @Param("job") Long job);

    List<BdpFeatureMetaEntity> findByEnvironmentIdOrderByIdAsc(Long environmentId);
    List<BdpFeatureMetaEntity> findByEnvironmentIdAndStatusOrderByIdAsc(Long environmentId, Integer status);
    List<BdpFeatureMetaEntity> findByEnvironmentIdAndJobIdOrderByIdAsc(Long environmentId, Long jobId);
    Optional<BdpFeatureMetaEntity> findByEnvironmentIdAndFeatureCode(Long environmentId, String featureCode);
    boolean existsByEnvironmentIdAndFeatureCode(Long environmentId, String featureCode);
}
