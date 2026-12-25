package com.bdp.cluster.repository;

import com.bdp.cluster.entity.BdpSystemStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BdpSystemStateRepository extends JpaRepository<BdpSystemStateEntity, String> {
}
