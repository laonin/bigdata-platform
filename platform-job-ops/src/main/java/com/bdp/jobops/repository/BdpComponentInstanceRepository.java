package com.bdp.jobops.repository;

import com.bdp.jobops.entity.BdpComponentInstanceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BdpComponentInstanceRepository extends JpaRepository<BdpComponentInstanceEntity, Long> {
    Optional<BdpComponentInstanceEntity> findByInstanceCode(String instanceCode);
    boolean existsByInstanceCode(String instanceCode);
}
