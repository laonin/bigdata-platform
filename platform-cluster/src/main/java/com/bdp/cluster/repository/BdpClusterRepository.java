package com.bdp.cluster.repository;

import com.bdp.cluster.entity.BdpClusterEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BdpClusterRepository extends JpaRepository<BdpClusterEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM BdpClusterEntity c WHERE c.id = :id")
    Optional<BdpClusterEntity> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM BdpClusterEntity c WHERE c.clusterCode = :clusterCode")
    Optional<BdpClusterEntity> findByClusterCodeForUpdate(@Param("clusterCode") String clusterCode);

    Optional<BdpClusterEntity> findByClusterCode(String clusterCode);

    boolean existsByClusterCode(String clusterCode);

    List<BdpClusterEntity> findByEnvironmentIdOrderByIdAsc(Long environmentId);

    List<BdpClusterEntity> findByEnvironmentIdAndClusterTypeOrderByIdAsc(Long environmentId, String clusterType);

    List<BdpClusterEntity> findByEnvironmentIdAndClusterTypeAndDefaultClusterTrue(Long environmentId, String clusterType);

    Optional<BdpClusterEntity> findFirstByEnvironmentIdAndClusterTypeAndDefaultClusterTrueOrderByIdAsc(
            Long environmentId,
            String clusterType
    );

    long countByEnvironmentId(Long environmentId);

    List<BdpClusterEntity> findAllByOrderByIdAsc();
}
