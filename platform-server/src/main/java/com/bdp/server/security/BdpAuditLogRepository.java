package com.bdp.server.security;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface BdpAuditLogRepository extends JpaRepository<BdpAuditLogEntity, Long>,
        JpaSpecificationExecutor<BdpAuditLogEntity> {}
