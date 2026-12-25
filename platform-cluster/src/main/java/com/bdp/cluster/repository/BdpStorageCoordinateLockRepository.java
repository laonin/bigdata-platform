package com.bdp.cluster.repository;

import com.bdp.cluster.entity.BdpStorageCoordinateLockEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BdpStorageCoordinateLockRepository extends JpaRepository<BdpStorageCoordinateLockEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM BdpStorageCoordinateLockEntity l WHERE l.coordinateKey = :coordinateKey")
    Optional<BdpStorageCoordinateLockEntity> findByCoordinateKeyForUpdate(@Param("coordinateKey") String coordinateKey);

    @Query(value = """
            SELECT o.* FROM bdp_storage_coordinate_lock o WHERE EXISTS
            (SELECT 1 FROM bdp_storage_coordinate_ref r WHERE r.coordinate_key=o.coordinate_key AND r.datasource_id=?1)
            """, nativeQuery = true)
    List<BdpStorageCoordinateLockEntity> findByDatasourceId(Long datasourceId);

    @Query(value = """
            SELECT o.* FROM bdp_storage_coordinate_lock o WHERE EXISTS
            (SELECT 1 FROM bdp_storage_coordinate_ref r WHERE r.coordinate_key=o.coordinate_key AND r.cluster_id=?1)
            """, nativeQuery = true)
    List<BdpStorageCoordinateLockEntity> findByClusterId(Long clusterId);

    void deleteByDatasourceId(Long datasourceId);

    void deleteByDatasourceIdIn(Collection<Long> datasourceIds);

    void deleteByClusterId(Long clusterId);
}
