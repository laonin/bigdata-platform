package com.bdp.jobops.repository;
import com.bdp.jobops.entity.BdpServiceIdentityEntity;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.*;
public interface BdpServiceIdentityRepository extends JpaRepository<BdpServiceIdentityEntity,Long> {
    Optional<BdpServiceIdentityEntity> findByTokenHash(String hash);
    @Modifying(flushAutomatically=true, clearAutomatically=true)
    @Query("update BdpServiceIdentityEntity s set s.status='REVOKED', s.revokedAt=:now where s.attemptId=:id and s.status='ACTIVE'")
    int revokeAttempt(@Param("id") Long id, @Param("now") Instant now);
    @Modifying(flushAutomatically=true, clearAutomatically=true)
    @Query("update BdpServiceIdentityEntity s set s.status='REVOKED', s.revokedAt=:now where s.jobId=:id and s.status='ACTIVE'")
    int revokeJob(@Param("id") Long id, @Param("now") Instant now);
    @Modifying(flushAutomatically=true)
    @Query("update BdpServiceIdentityEntity s set s.lastUsedAt=:now where s.id=:id and s.status='ACTIVE' and (s.expiresAt is null or s.expiresAt>:now)")
    int touchActive(@Param("id") Long id, @Param("now") Instant now);
}
