package com.bdp.cluster.repository;

import com.bdp.cluster.entity.BdpEnvironmentEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface BdpEnvironmentRepository extends JpaRepository<BdpEnvironmentEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from BdpEnvironmentEntity e where e.id = ?1")
    Optional<BdpEnvironmentEntity> findByIdForUpdate(Long id);

    Optional<BdpEnvironmentEntity> findByEnvCode(String envCode);

    boolean existsByEnvCode(String envCode);

    List<BdpEnvironmentEntity> findByDefaultEnvTrue();

    Optional<BdpEnvironmentEntity> findFirstByDefaultEnvTrueAndStatusOrderByIdAsc(String status);

    List<BdpEnvironmentEntity> findAllByOrderByIdAsc();
}
