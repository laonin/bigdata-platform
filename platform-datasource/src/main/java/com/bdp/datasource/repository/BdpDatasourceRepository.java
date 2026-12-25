package com.bdp.datasource.repository;

import com.bdp.datasource.entity.BdpDatasourceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BdpDatasourceRepository extends JpaRepository<BdpDatasourceEntity, Long> {

    List<BdpDatasourceEntity> findByEnvironmentIdOrderByIdAsc(Long envId);

    List<BdpDatasourceEntity> findByEnvironmentIdAndDatasourceTypeOrderByIdAsc(Long envId, String type);

    Optional<BdpDatasourceEntity> findByEnvironmentIdAndDatasourceCode(Long envId, String code);

    boolean existsByEnvironmentIdAndDatasourceCode(Long envId, String code);

    Optional<BdpDatasourceEntity> findByIdAndEnvironmentId(Long id, Long envId);

    List<BdpDatasourceEntity> findByClusterId(Long clusterId);

    Optional<BdpDatasourceEntity> findFirstByDatasourceCodeOrderByIdAsc(String datasourceCode);

    List<BdpDatasourceEntity> findByDatasourceTypeOrderByIdAsc(String datasourceType);

    List<BdpDatasourceEntity> findByStatusOrderByIdAsc(String status);
}
