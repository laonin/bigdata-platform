package com.bdp.jobops.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity
@Table(name="bdp_service_identity")
public class BdpServiceIdentityEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY)
    private Long id;
    public Long getId() {return id;}
    public void setId(Long id) {this.id=id;}
    @Column(name="environment_id", nullable=false)
    private Long environmentId;
    public Long getEnvironmentId() {return environmentId;}
    public void setEnvironmentId(Long value) {this.environmentId=value;}
    @Column(name="job_id")
    private Long jobId;
    public Long getJobId() {return jobId;}
    public void setJobId(Long value) {this.jobId=value;}
    @Column(name="attempt_id")
    private Long attemptId;
    public Long getAttemptId() {return attemptId;}
    public void setAttemptId(Long value) {this.attemptId=value;}
    @Column(name="token_id", nullable=false, length=64)
    private String tokenId;
    public String getTokenId() {return tokenId;}
    public void setTokenId(String value) {this.tokenId=value;}
    @Column(name="token_hash", nullable=false, length=128)
    private String tokenHash;
    public String getTokenHash() {return tokenHash;}
    public void setTokenHash(String value) {this.tokenHash=value;}
    @Column(name="identity_type", nullable=false, length=32)
    private String identityType;
    public String getIdentityType() {return identityType;}
    public void setIdentityType(String value) {this.identityType=value;}
    @Column(name="status", nullable=false, length=32)
    private String status;
    public String getStatus() {return status;}
    public void setStatus(String value) {this.status=value;}
    @Column(name="issued_at", nullable=false)
    private Instant issuedAt = Instant.now();
    public Instant getIssuedAt() {return issuedAt;}
    public void setIssuedAt(Instant value) {this.issuedAt=value;}
    @Column(name="expires_at")
    private Instant expiresAt;
    public Instant getExpiresAt() {return expiresAt;}
    public void setExpiresAt(Instant value) {this.expiresAt=value;}
    @Column(name="revoked_at")
    private Instant revokedAt;
    public Instant getRevokedAt() {return revokedAt;}
    public void setRevokedAt(Instant value) {this.revokedAt=value;}
    @Column(name="last_used_at")
    private Instant lastUsedAt;
    public Instant getLastUsedAt() {return lastUsedAt;}
    public void setLastUsedAt(Instant value) {this.lastUsedAt=value;}
}
