package com.bdp.server.security;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.util.List;
import java.util.Optional;

public interface BdpUserRepository extends JpaRepository<BdpUserEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<BdpUserEntity> findByUsername(String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from BdpUserEntity u where u.id = :id or (u.role = 'ADMIN' and u.status = 'ACTIVE') order by u.id")
    List<BdpUserEntity> lockTargetAndAdministrators(Long id);

    @Query("select u.id as id, u.username as username, u.displayName as displayName, u.role as role, u.status as status "
            + "from BdpUserEntity u where u.id = :id and u.sessionEpoch = :epoch and u.role = :role and u.status = 'ACTIVE'")
    Optional<SessionUser> activeSession(Long id, long epoch, String role);

    interface SessionUser {
        Long getId();
        String getUsername();
        String getDisplayName();
        String getRole();
        String getStatus();
    }

    boolean existsByUsername(String username);
}
