package com.bdp.server.security;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "bdp_audit_log")
public class BdpAuditLogEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    String requestId;
    String environmentCode;
    String actorUsername;
    String actorRole;
    String action;
    String resourceType;
    String resourceId;
    String outcome;
    @Column(columnDefinition = "TEXT")
    String changedFieldsJson;
    String clientIp;
    String detailMessage;
    Instant createdAt = Instant.now();
}
