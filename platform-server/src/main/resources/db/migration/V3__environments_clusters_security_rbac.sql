-- ============================================================================
-- Big Data Platform (BDP) Metadata Schema V3
-- Feature: Multi-Environment & Multi-Cluster Registry, Physical Storage
--          Coordinate Locks, Attempt State Machine, Service Identities & RBAC
-- Target Database: Dual-compatible with MySQL 8.x / 9.x AND H2 (MODE=MySQL)
-- Safety Guarantees:
--   - Standard ANSI/MySQL DDL & DML (no stored procedures, PREPARE/EXECUTE,
--     MySQL-only UPDATE...JOIN, or ADD COLUMN IF NOT EXISTS)
--   - Lossless 1:1 LEGACY_MIGRATED attempt mapping per distinct remote
--     Flink JobID from bdp_feature_load_ack.job_id UNION bdp_compute_job.flink_job_id
--   - Preserves bdp_component_instance completely untouched (read-only)
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. Core Multi-Environment, Multi-Cluster, Security & Attempt Tables
-- ----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS bdp_environment (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    env_code    VARCHAR(64)  NOT NULL COMMENT 'Unique environment code, e.g. default, dev, staging, prod',
    env_name    VARCHAR(128) NOT NULL COMMENT 'Human-readable environment name',
    description VARCHAR(512) NULL     COMMENT 'Environment description',
    is_default  TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '1 if default environment, else 0',
    status      VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE | DISABLED',
    opt_version BIGINT       NOT NULL DEFAULT 0 COMMENT 'Optimistic locking version',
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_env_code (env_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO bdp_environment (env_code, env_name, description, is_default, status, opt_version)
SELECT 'default', 'Default Environment', 'Default platform environment seeded by V3 migration', 1, 'ACTIVE', 0
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM bdp_environment WHERE env_code = 'default');

CREATE TABLE IF NOT EXISTS bdp_cluster (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    environment_id      BIGINT       NOT NULL COMMENT 'Owning bdp_environment.id',
    cluster_code        VARCHAR(64)  NOT NULL COMMENT 'Globally unique cluster code',
    cluster_name        VARCHAR(128) NOT NULL COMMENT 'Human-readable cluster name',
    cluster_type        VARCHAR(32)  NOT NULL COMMENT 'Open uppercase plugin typeCode, e.g. KAFKA, HBASE, FLINK, DORIS',
    version             VARCHAR(32)  NULL     COMMENT 'Component version',
    deployment_mode     VARCHAR(64)  NULL     COMMENT 'Deployment mode, e.g. SESSION_REST, YARN_APPLICATION, K8S_APPLICATION',
    connection_config   TEXT         NOT NULL COMMENT 'Non-secret JSON connection configuration',
    secret_config       TEXT         NULL     COMMENT 'AES-256-GCM encrypted secret JSON envelope',
    physical_cluster_id VARCHAR(256) NULL     COMMENT 'Verified remote physical cluster identifier',
    is_default          TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '1 if default cluster for (environment_id, cluster_type)',
    default_slot        INT GENERATED ALWAYS AS (CASE WHEN is_default = 1 THEN 1 ELSE NULL END),
    status              VARCHAR(32)  NOT NULL DEFAULT 'PENDING_VERIFICATION' COMMENT 'PENDING_VERIFICATION | ACTIVE | DISABLED | FENCED_COLLISION',
    config_version      INT          NOT NULL DEFAULT 1 COMMENT 'Incremented only on connection/secret config updates',
    opt_version         BIGINT       NOT NULL DEFAULT 0 COMMENT 'Optimistic locking version',
    health_status       VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN' COMMENT 'UP | DEGRADED | DOWN | UNKNOWN',
    last_health_json    TEXT         NULL     COMMENT 'Latest health probe snapshot JSON',
    last_checked_at     TIMESTAMP    NULL     COMMENT 'Latest health probe timestamp',
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_cluster_default (environment_id, cluster_type, default_slot),
    UNIQUE KEY uk_bdp_cluster_code (cluster_code),
    KEY idx_bdp_cluster_env_type (environment_id, cluster_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_storage_coordinate_lock (
    coordinate_key VARCHAR(640) NOT NULL COMMENT 'Canonical physical coordinate key (physical_cluster_id + namespace/db + table/topic)',
    environment_id BIGINT       NOT NULL COMMENT 'Owning bdp_environment.id',
    cluster_id     BIGINT       NOT NULL COMMENT 'Verified bdp_cluster.id',
    datasource_id  BIGINT       NOT NULL COMMENT 'Representative reference (0 for Explorer)',
    created_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (coordinate_key),
    KEY idx_bdp_coord_ds (datasource_id),
    KEY idx_bdp_coord_cluster (cluster_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS bdp_storage_coordinate_ref (
    coordinate_key VARCHAR(640) NOT NULL,
    cluster_id     BIGINT NOT NULL,
    datasource_id  BIGINT NOT NULL COMMENT '0 denotes a direct Explorer reservation',
    PRIMARY KEY (coordinate_key, cluster_id, datasource_id),
    KEY idx_coord_ref_cluster (cluster_id),
    KEY idx_coord_ref_ds (datasource_id),
    CONSTRAINT fk_coord_ref_owner FOREIGN KEY (coordinate_key)
        REFERENCES bdp_storage_coordinate_lock (coordinate_key) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS bdp_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    username      VARCHAR(64)  NOT NULL COMMENT 'Unique login username',
    display_name  VARCHAR(128) NOT NULL COMMENT 'Display name',
    password_hash VARCHAR(255) NOT NULL COMMENT 'Encoded password hash',
    role          VARCHAR(32)  NOT NULL COMMENT 'VIEWER | OPERATOR | ADMIN',
    status        VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE | DISABLED',
    session_epoch BIGINT       NOT NULL DEFAULT 1 COMMENT 'Incremented on disable or role change for immediate session revocation',
    last_login_at TIMESTAMP    NULL     COMMENT 'Last successful login timestamp',
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_audit_log (
    id                  BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    request_id          VARCHAR(64)   NOT NULL COMMENT 'Correlation request ID',
    environment_code    VARCHAR(64)   NULL     COMMENT 'Target environment code if applicable',
    actor_username      VARCHAR(64)   NOT NULL COMMENT 'Authenticated actor username or service principal',
    actor_role          VARCHAR(32)   NULL     COMMENT 'Actor role at execution time',
    action              VARCHAR(64)   NOT NULL COMMENT 'Audited operation code',
    resource_type       VARCHAR(64)   NOT NULL COMMENT 'Target resource type',
    resource_id         VARCHAR(128)  NULL     COMMENT 'Target resource identifier',
    outcome             VARCHAR(32)   NOT NULL COMMENT 'SUCCESS | DENIED | FAILED',
    changed_fields_json TEXT          NULL     COMMENT 'Redacted JSON list of changed field names (zero secret values)',
    client_ip           VARCHAR(64)   NULL     COMMENT 'Client IP address',
    detail_message      VARCHAR(1024) NULL     COMMENT 'Sanitized diagnostic summary',
    created_at          TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_bdp_audit_time (created_at),
    KEY idx_bdp_audit_env_res (environment_code, resource_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_job_submission_attempt (
    id                         BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    environment_id             BIGINT       NOT NULL COMMENT 'Owning bdp_environment.id',
    job_id                     BIGINT       NULL     COMMENT 'Owning bdp_compute_job.id (nullable for unmapped historical legacy ACKs)',
    cluster_id                 BIGINT       NULL     COMMENT 'Target Flink bdp_cluster.id',
    attempt_no                 INT          NOT NULL DEFAULT 1 COMMENT 'Monotonic attempt sequence per job',
    submission_mode            VARCHAR(64)  NOT NULL COMMENT 'SESSION_REST | YARN_APPLICATION | K8S_APPLICATION | LEGACY_MIGRATED',
    idempotency_key            VARCHAR(144) /*!40101 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin */ NOT NULL COMMENT 'Unique submission idempotency key',
    correlation_id             VARCHAR(144) NOT NULL COMMENT 'Remote submission correlation ID',
    flink_job_id               VARCHAR(128) /*!40101 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin */ NULL     COMMENT 'Remote Flink JobID',
    external_app_id            VARCHAR(128) NULL     COMMENT 'External YARN applicationId or K8s deployment name',
    resolved_rest_url          VARCHAR(256) NULL     COMMENT 'Resolved Flink REST endpoint URL for this attempt',
    parallelism                INT          NOT NULL DEFAULT 2 COMMENT 'Configured parallelism for ACK aggregation',
    status                     VARCHAR(32)  NOT NULL COMMENT 'SUBMITTING | REPLAYING | WARMING_UP | RUNNING | ONLINE | CANCEL_REQUESTED | CANCELED | FAILED | UNKNOWN | LEGACY_MIGRATED',
    source_bindings_json       TEXT         NULL,
    highest_checkpoint_id      BIGINT       NULL,
    end_offsets_json           TEXT         NULL     COMMENT 'Kafka partition endOffsetsAtLaunch snapshot JSON',
    offline_watermark_ms       BIGINT       NULL,
    max_window_lookback_ms     BIGINT       NULL,
    replay_start_timestamp_ms  BIGINT       NULL,
    cutover_ts                 BIGINT       NULL     COMMENT 'Anchored cutover timestamp T_cutover in epoch ms',
    max_out_of_orderness_ms    BIGINT       NULL     COMMENT 'Kafka record timestamp skew buffer L_skew in ms',
    catchup_completed          TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '1 once all partitions reach endOffsetsAtLaunch',
    post_catchup_checkpoint_id BIGINT       NULL     COMMENT 'First completed checkpoint ID after catchup_completed=1',
    error_message              TEXT         NULL     COMMENT 'Last submission or runtime error summary',
    submitted_by               VARCHAR(64)  NULL     COMMENT 'Actor username who initiated submission',
    started_at                 TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ended_at                   TIMESTAMP    NULL     COMMENT 'Terminal timestamp when attempt ended',
    updated_at                 TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_attempt_idemp (idempotency_key),
    KEY idx_bdp_attempt_job_status (job_id, status),
    KEY idx_bdp_attempt_flink_job (flink_job_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_service_identity (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    token_id       VARCHAR(64)  NOT NULL COMMENT 'Public token identifier',
    token_hash     VARCHAR(128) NOT NULL COMMENT 'SHA-256 hex digest of secret attempt token',
    identity_type  VARCHAR(32)  NOT NULL DEFAULT 'FLINK_ATTEMPT' COMMENT 'FLINK_ATTEMPT | BACKFILL_WORKER',
    environment_id BIGINT       NOT NULL COMMENT 'Scoped bdp_environment.id',
    job_id         BIGINT       NULL     COMMENT 'Scoped bdp_compute_job.id',
    attempt_id     BIGINT       NULL     COMMENT 'Scoped bdp_job_submission_attempt.id',
    status         VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE | REVOKED | EXPIRED',
    issued_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at     TIMESTAMP    NULL     COMMENT 'Optional token expiration timestamp',
    revoked_at     TIMESTAMP    NULL     COMMENT 'Revocation timestamp',
    last_used_at   TIMESTAMP    NULL     COMMENT 'Last authenticated callback timestamp',
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_svc_token_id (token_id),
    UNIQUE KEY uk_bdp_svc_token_hash (token_hash),
    KEY idx_bdp_svc_attempt (attempt_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_system_state (
    state_key   VARCHAR(64)  NOT NULL COMMENT 'System state key, e.g. UPGRADE_MAINTENANCE_GATE',
    state_value VARCHAR(256) NOT NULL COMMENT 'System state value',
    detail_json TEXT         NULL     COMMENT 'Diagnostic JSON payload',
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (state_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO bdp_system_state (state_key, state_value) VALUES ('UPGRADE_MAINTENANCE_GATE', 'LOCKED');

-- ----------------------------------------------------------------------------
-- 2. Environment Isolation & Multi-Cluster Extensions on 6 Business Tables
-- ----------------------------------------------------------------------------

-- 2.1 bdp_datasource
ALTER TABLE bdp_datasource ADD COLUMN environment_id BIGINT NULL;
ALTER TABLE bdp_datasource ADD COLUMN cluster_id BIGINT NULL;
ALTER TABLE bdp_datasource ADD COLUMN secret_config TEXT NULL;
ALTER TABLE bdp_datasource ADD COLUMN table_name VARCHAR(257) NULL;
ALTER TABLE bdp_datasource ADD COLUMN physical_verified TINYINT(1) NOT NULL DEFAULT 0;

UPDATE bdp_datasource
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

ALTER TABLE bdp_datasource MODIFY COLUMN environment_id BIGINT NOT NULL;
ALTER TABLE bdp_datasource DROP INDEX uk_bdp_datasource_code;
ALTER TABLE bdp_datasource ADD CONSTRAINT uk_bdp_env_datasource_code UNIQUE (environment_id, datasource_code);
CREATE INDEX idx_bdp_datasource_env_cluster ON bdp_datasource (environment_id, cluster_id);

-- 2.2 bdp_compute_job
ALTER TABLE bdp_compute_job ADD COLUMN environment_id BIGINT NULL;
ALTER TABLE bdp_compute_job ADD COLUMN flink_cluster_id BIGINT NULL;
ALTER TABLE bdp_compute_job ADD COLUMN active_attempt_id BIGINT NULL;

UPDATE bdp_compute_job
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

ALTER TABLE bdp_compute_job MODIFY COLUMN environment_id BIGINT NOT NULL;
ALTER TABLE bdp_compute_job MODIFY COLUMN flink_rest_url VARCHAR(256) NULL;
ALTER TABLE bdp_compute_job DROP INDEX uk_bdp_compute_job_code;
ALTER TABLE bdp_compute_job ADD CONSTRAINT uk_bdp_env_compute_job_code UNIQUE (environment_id, job_code);
CREATE INDEX idx_bdp_compute_job_env_status ON bdp_compute_job (environment_id, status);

-- 2.3 bdp_feature_meta
ALTER TABLE bdp_feature_meta MODIFY COLUMN target_table VARCHAR(257) NOT NULL;
ALTER TABLE bdp_feature_knowledge MODIFY COLUMN target_table VARCHAR(257) NOT NULL;
ALTER TABLE bdp_feature_ai_session MODIFY COLUMN default_target_table VARCHAR(257) NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN baseline_proof_json TEXT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN load_attempt_id BIGINT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN load_feature_version INT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN checkpoint_floor BIGINT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN activated_after_bootstrap BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bdp_feature_meta ADD COLUMN ready_checkpoint_id BIGINT NULL;

ALTER TABLE bdp_feature_verify_log ADD COLUMN attempt_id BIGINT NULL;
ALTER TABLE bdp_feature_verify_log ADD COLUMN feature_version INT NULL;
ALTER TABLE bdp_feature_verify_log ADD COLUMN checkpoint_id BIGINT NULL;
ALTER TABLE bdp_feature_verify_log ADD COLUMN verification_mode VARCHAR(32) NOT NULL DEFAULT 'DIAGNOSTIC';
ALTER TABLE bdp_feature_verify_log ADD COLUMN as_of_ts BIGINT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN environment_id BIGINT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN sink_datasource_id BIGINT NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN template_digest VARCHAR(128) NULL;
ALTER TABLE bdp_feature_meta ADD COLUMN script_origin VARCHAR(32) NOT NULL DEFAULT 'COMPILER_TEMPLATE';
ALTER TABLE bdp_feature_meta ADD COLUMN lifecycle_stage VARCHAR(32) NOT NULL DEFAULT 'PENDING_LOAD';
ALTER TABLE bdp_feature_meta ADD COLUMN late_dropped_events BIGINT NOT NULL DEFAULT 0;

UPDATE bdp_feature_meta
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

-- A v1 ONLINE flag has no v2 attempt/checkpoint evidence.
UPDATE bdp_feature_meta SET status = 0 WHERE status = 1;
UPDATE bdp_feature_knowledge SET feature_status = 0 WHERE feature_status = 1;
UPDATE bdp_feature_meta
SET lifecycle_stage = CASE status
    WHEN 2 THEN 'FAILED'
    WHEN 3 THEN 'DISABLED'
    ELSE 'PENDING_LOAD'
END;

ALTER TABLE bdp_feature_meta MODIFY COLUMN environment_id BIGINT NOT NULL;
ALTER TABLE bdp_feature_meta DROP INDEX uk_bdp_feature_code;
ALTER TABLE bdp_feature_meta ADD CONSTRAINT uk_bdp_env_feature_code UNIQUE (environment_id, feature_code);
CREATE INDEX idx_bdp_feature_env_sink ON bdp_feature_meta (environment_id, sink_datasource_id);

-- 2.4 bdp_feature_draft
ALTER TABLE bdp_feature_draft ADD COLUMN environment_id BIGINT NULL;
ALTER TABLE bdp_feature_draft ADD COLUMN sink_datasource_id BIGINT NULL;
ALTER TABLE bdp_feature_draft ADD COLUMN template_digest VARCHAR(128) NULL;
ALTER TABLE bdp_feature_draft ADD COLUMN script_origin VARCHAR(32) NOT NULL DEFAULT 'COMPILER_TEMPLATE';

UPDATE bdp_feature_draft
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

ALTER TABLE bdp_feature_draft MODIFY COLUMN environment_id BIGINT NOT NULL;
CREATE INDEX idx_bdp_draft_env_stage ON bdp_feature_draft (environment_id, stage);

-- 2.5 bdp_feature_ai_session
ALTER TABLE bdp_feature_ai_session ADD COLUMN environment_id BIGINT NULL;
ALTER TABLE bdp_feature_ai_session ADD COLUMN default_sink_datasource_id BIGINT NULL;
ALTER TABLE bdp_feature_ai_session ADD COLUMN claimed_user_id BIGINT NULL;

UPDATE bdp_feature_ai_session
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

ALTER TABLE bdp_feature_ai_session MODIFY COLUMN environment_id BIGINT NOT NULL;
CREATE INDEX idx_bdp_ai_sess_env_user ON bdp_feature_ai_session (environment_id, claimed_user_id);

-- 2.6 bdp_feature_knowledge
ALTER TABLE bdp_feature_knowledge ADD COLUMN environment_id BIGINT NULL;

UPDATE bdp_feature_knowledge
SET environment_id = (SELECT id FROM bdp_environment WHERE env_code = 'default')
WHERE environment_id IS NULL;

ALTER TABLE bdp_feature_knowledge MODIFY COLUMN environment_id BIGINT NOT NULL;
ALTER TABLE bdp_feature_knowledge DROP INDEX uk_bdp_fk_feature_code;
ALTER TABLE bdp_feature_knowledge ADD CONSTRAINT uk_bdp_env_fk_feature_code UNIQUE (environment_id, feature_code);

-- ----------------------------------------------------------------------------
-- 3. R1 Lossless 1:1 Legacy Remote Flink JobID -> Attempt Migration on ACKs
-- ----------------------------------------------------------------------------

ALTER TABLE bdp_feature_load_ack ADD COLUMN attempt_id BIGINT NULL;

-- Legacy tables may inherit a different database collation. Remote IDs must compare byte-for-byte.
ALTER TABLE bdp_compute_job MODIFY COLUMN flink_job_id VARCHAR(128) /*!40101 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin */ NULL;
ALTER TABLE bdp_feature_load_ack MODIFY COLUMN job_id VARCHAR(128) /*!40101 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin */ NOT NULL;

INSERT INTO bdp_job_submission_attempt (
    environment_id,
    job_id,
    cluster_id,
    attempt_no,
    submission_mode,
    idempotency_key,
    correlation_id,
    flink_job_id,
    resolved_rest_url,
    parallelism,
    status,
    catchup_completed
)
SELECT
    (SELECT e.id FROM bdp_environment e WHERE e.env_code = 'default'),
    (SELECT MIN(cj.id) FROM bdp_compute_job cj WHERE cj.flink_job_id = src.remote_jid),
    NULL,
    1,
    'LEGACY_MIGRATED',
    CONCAT('legacy-migrated-', src.remote_jid),
    CONCAT('legacy-', src.remote_jid),
    src.remote_jid,
    (SELECT MIN(cj2.flink_rest_url) FROM bdp_compute_job cj2 WHERE cj2.flink_job_id = src.remote_jid),
    COALESCE(
        (SELECT MAX(cj3.parallelism) FROM bdp_compute_job cj3 WHERE cj3.flink_job_id = src.remote_jid),
        (SELECT MAX(ack2.total_subtasks) FROM bdp_feature_load_ack ack2 WHERE ack2.job_id = src.remote_jid),
        2
    ),
    'LEGACY_MIGRATED',
    1
FROM (
    SELECT DISTINCT ack.job_id AS remote_jid
    FROM bdp_feature_load_ack ack
    WHERE ack.job_id IS NOT NULL
    UNION
    SELECT DISTINCT cj.flink_job_id AS remote_jid
    FROM bdp_compute_job cj
    WHERE cj.flink_job_id IS NOT NULL AND TRIM(cj.flink_job_id) <> ''
) src
WHERE NOT EXISTS (
    SELECT 1
    FROM bdp_job_submission_attempt existing
    WHERE existing.idempotency_key = CONCAT('legacy-migrated-', src.remote_jid)
);

UPDATE bdp_feature_load_ack
SET attempt_id = (
    SELECT a.id
    FROM bdp_job_submission_attempt a
    WHERE a.idempotency_key = CONCAT('legacy-migrated-', bdp_feature_load_ack.job_id)
)
WHERE attempt_id IS NULL;

UPDATE bdp_compute_job
SET active_attempt_id = (
    SELECT a.id
    FROM bdp_job_submission_attempt a
    WHERE a.idempotency_key = CONCAT('legacy-migrated-', bdp_compute_job.flink_job_id)
)
WHERE flink_job_id IS NOT NULL
  AND TRIM(flink_job_id) <> ''
  AND active_attempt_id IS NULL;

ALTER TABLE bdp_feature_load_ack MODIFY COLUMN attempt_id BIGINT NOT NULL;
ALTER TABLE bdp_feature_load_ack MODIFY COLUMN job_id VARCHAR(128) /*!40101 CHARACTER SET utf8mb4 COLLATE utf8mb4_bin */ NULL;
ALTER TABLE bdp_feature_load_ack DROP INDEX uk_bdp_feature_ack_idemp;
ALTER TABLE bdp_feature_load_ack ADD CONSTRAINT uk_bdp_feature_ack_attempt UNIQUE (feature_id, feature_version, attempt_id, subtask_index);
CREATE INDEX idx_bdp_feature_ack_attempt_id ON bdp_feature_load_ack (attempt_id);
