-- ============================================================================
-- Big Data Platform (BDP) Metadata Schema V2
-- Feature: Persistent AI Dialogue History & Confirmed Feature Knowledge Base
-- Target Database: MySQL 8.x / 9.x (InnoDB, utf8mb4, H2 MODE=MySQL compatible)
-- Safety Guarantees:
--   - Re-entrant CREATE TABLE IF NOT EXISTS only
--   - NO DROP, NO ALTER, NO mutation of existing V1 tables or data
--   - NO secrets, connection strings, credentials, or raw transaction rows stored
-- ============================================================================

CREATE TABLE IF NOT EXISTS bdp_feature_ai_session (
    session_id             VARCHAR(64)  NOT NULL COMMENT 'Unique AI dialogue session ID',
    owner_key              VARCHAR(128) NOT NULL COMMENT 'Server-validated owner identity key (hashed HttpOnly cookie or trusted local proxy user)',
    title                  VARCHAR(160) NOT NULL COMMENT 'Conversation title derived from first user turn',
    status                 VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE | ARCHIVED',
    provider_id            VARCHAR(32)  NOT NULL DEFAULT 'ollama' COMMENT 'LLM provider ID',
    model_name             VARCHAR(64)  NOT NULL DEFAULT 'qwen3.5:4b' COMMENT 'Configured local LLM model name',
    skill_id               VARCHAR(64)  NOT NULL DEFAULT 'bdp-feature-dev' COMMENT 'Versioned skill ID',
    skill_version          VARCHAR(64)  NOT NULL DEFAULT 'bdp-feature-dev@1.1.0' COMMENT 'Versioned skill identifier',
    default_datasource_id  BIGINT       NULL     COMMENT 'Preferred Kafka datasource ID',
    default_job_id         BIGINT       NULL     COMMENT 'Preferred compute job ID',
    default_storage_type   VARCHAR(32)  NULL     COMMENT 'Preferred target storage engine (HBASE | DORIS)',
    default_target_table   VARCHAR(128) NULL     COMMENT 'Preferred target storage table name',
    default_locale         VARCHAR(16)  NULL     COMMENT 'Preferred UI locale (zh-TW | zh-CN | ja | en)',
    current_intent_json    TEXT         NULL     COMMENT 'Latest server-validated StructuredFeatureIntent JSON (no secrets/raw metadata)',
    current_draft_id       VARCHAR(64)  NULL     COMMENT 'Active unconfirmed/latest draft ID linked to this session',
    turn_count             INT          NOT NULL DEFAULT 0 COMMENT 'Total persisted turns in this session',
    opt_version            BIGINT       NOT NULL DEFAULT 0 COMMENT 'Optimistic locking version for concurrent updates',
    last_message_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Timestamp of latest turn or creation',
    created_at             TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (session_id),
    KEY idx_bdp_ai_sess_owner_time (owner_key, last_message_at),
    KEY idx_bdp_ai_sess_owner_status (owner_key, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_feature_ai_turn (
    id                             BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    session_id                     VARCHAR(64)  NOT NULL COMMENT 'Parent bdp_feature_ai_session.session_id',
    turn_index                     INT          NOT NULL COMMENT '1-based monotonic turn sequence within session',
    user_message                   TEXT         NOT NULL COMMENT 'User input text',
    status                         VARCHAR(32)  NOT NULL COMMENT 'READY_FOR_DRAFT | NEEDS_CLARIFICATION | REJECTED | KNOWLEDGE_ANSWER',
    assistant_reply                TEXT         NOT NULL COMMENT 'Sanitized plain-text assistant response',
    clarification_questions_json   TEXT         NULL     COMMENT 'JSON array of clarification questions',
    unsupported_constraints_json   TEXT         NULL     COMMENT 'JSON array of UnsupportedConstraint objects',
    validation_issues_json         TEXT         NULL     COMMENT 'JSON array of server validation issue messages',
    structured_intent_json         TEXT         NULL     COMMENT 'Validated StructuredFeatureIntent JSON snapshot for this turn',
    draft_id                       VARCHAR(64)  NULL     COMMENT 'Draft ID produced in this turn if READY_FOR_DRAFT',
    model_name                     VARCHAR(64)  NOT NULL COMMENT 'Local model name used for this turn',
    skill_version                  VARCHAR(64)  NOT NULL COMMENT 'Skill version used for this turn',
    latency_ms                     BIGINT       NOT NULL DEFAULT 0 COMMENT 'Turn inference/processing latency in milliseconds',
    created_at                     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_ai_turn_seq (session_id, turn_index),
    KEY idx_bdp_ai_turn_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_feature_draft (
    draft_id                    VARCHAR(64)  NOT NULL COMMENT 'Unique feature draft ID',
    owner_key                   VARCHAR(128) NULL     COMMENT 'Owner identity key for AI-authored drafts',
    session_id                  VARCHAR(64)  NULL     COMMENT 'Optional parent AI dialogue session ID',
    stage                       VARCHAR(32)  NOT NULL DEFAULT 'DRAFT_REVIEW' COMMENT 'DRAFT_REVIEW | CONFIRMED | DISCARDED',
    revision                    INT          NOT NULL DEFAULT 1 COMMENT 'Monotonic draft revision counter',
    datasource_id               BIGINT       NOT NULL COMMENT 'Source Kafka datasource ID',
    job_id                      BIGINT       NULL     COMMENT 'Optional target compute job ID',
    lookup_datasource_ids_json  TEXT         NULL     COMMENT 'JSON array of referenced HBASE_LOOKUP datasource IDs',
    request_snapshot_json       TEXT         NOT NULL COMMENT 'Sanitized FeatureDraftRequest snapshot JSON (no credentials)',
    core_logic_summary_json     TEXT         NOT NULL COMMENT 'CoreLogicSummary JSON for human review gate',
    groovy_script               TEXT         NOT NULL COMMENT 'Compiled/edited 4-stage Groovy script',
    python_script               TEXT         NULL     COMMENT 'Compiled/edited 3-stage Python script',
    validation_result_json      TEXT         NOT NULL COMMENT 'Latest ScriptValidationResult JSON',
    opt_version                 BIGINT       NOT NULL DEFAULT 0 COMMENT 'Optimistic locking version for concurrent updates',
    created_at                  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (draft_id),
    KEY idx_bdp_draft_owner_stage (owner_key, stage),
    KEY idx_bdp_draft_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS bdp_feature_knowledge (
    id                      BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Knowledge entry primary key',
    feature_id              BIGINT       NOT NULL COMMENT 'Confirmed bdp_feature_meta.id',
    feature_code            VARCHAR(64)  NOT NULL COMMENT 'Confirmed feature_code',
    feature_name            VARCHAR(128) NOT NULL COMMENT 'Confirmed feature_name',
    feature_version         INT          NOT NULL DEFAULT 1 COMMENT 'Confirmed feature version',
    feature_status          INT          NOT NULL DEFAULT 0 COMMENT '0=PENDING_LOAD, 1=ONLINE, 2=FAILED, 3=DISABLED',
    backfill_status         VARCHAR(32)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE | PENDING | RUNNING | READY | FAILED',
    source_datasource_code  VARCHAR(64)  NOT NULL COMMENT 'Approved source Kafka datasource code (no connection credentials)',
    source_table            VARCHAR(128) NOT NULL COMMENT 'Logical source table name',
    dimensions_json         TEXT         NOT NULL COMMENT 'JSON array of grouping dimensions',
    hbase_lookups_json      TEXT         NULL     COMMENT 'JSON array of HBase lookup summaries (table/qualifier only)',
    metric_type             VARCHAR(32)  NOT NULL COMMENT 'SUM | COUNT | MIN | MAX | VARIANCE | STDDEV | DOD | MOM | YOY',
    accumulator_type        VARCHAR(32)  NULL     COMMENT 'Accumulator plugin type',
    window_type             VARCHAR(32)  NOT NULL COMMENT 'LIFETIME | ROLLING | TUMBLING | PERIOD_COMPARE',
    window_size_seconds     BIGINT       NULL     COMMENT 'Window duration in seconds',
    window_description      VARCHAR(255) NULL     COMMENT 'Human-readable window and bucket alignment description',
    formula_description     TEXT         NULL     COMMENT 'Human-readable metric calculation formula',
    filter_conditions_json  TEXT         NULL     COMMENT 'JSON array of active filter conditions',
    cutoff_strategy         TEXT         NULL     COMMENT 'Offline backfill / streaming cutoff strategy description',
    storage_type            VARCHAR(32)  NOT NULL COMMENT 'HBASE | DORIS',
    target_table            VARCHAR(128) NOT NULL COMMENT 'Target feature storage table name',
    summary_text            TEXT         NOT NULL COMMENT 'Concise plain-text knowledge summary (zero credentials or raw scripts)',
    search_tokens           TEXT         NOT NULL COMMENT 'Normalized lowercase search text for fast keyword retrieval',
    feature_created_at      TIMESTAMP    NULL     COMMENT 'Original confirmed feature created_at timestamp',
    feature_updated_at      TIMESTAMP    NULL     COMMENT 'Original confirmed feature updated_at timestamp',
    synced_at               TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Last idempotent sync timestamp',
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_fk_feature_id (feature_id),
    UNIQUE KEY uk_bdp_fk_feature_code (feature_code),
    KEY idx_bdp_fk_status_code (feature_status, feature_code),
    KEY idx_bdp_fk_source (source_datasource_code, source_table)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
