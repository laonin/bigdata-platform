package com.bdp.server.security;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "bdp_user")
public class BdpUserEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    String username;
    String displayName;
    String passwordHash;
    String role;
    String status;
    long sessionEpoch = 1;
    Instant lastLoginAt;
    Instant createdAt = Instant.now();
    Instant updatedAt = createdAt;
}
