-- ============================================================================
-- Big Data Platform (BDP) Metadata Schema V1
-- Target Database: MySQL 8.x / 9.x (also compatible with H2 MODE=MySQL)
-- Shared platform assets use `bdp_` prefix; feature domain uses `bdp_feature_`
-- ============================================================================

CREATE TABLE IF NOT EXISTS bdp_component_instance (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
    instance_code     VARCHAR(64)  NOT NULL COMMENT 'Unique component instance code, e.g. kafka-wsl-local',
    component_type    VARCHAR(32)  NOT NULL COMMENT 'KAFKA | HBASE | FLINK | DORIS',
    display_name      VARCHAR(128) NOT NULL COMMENT 'Human-readable instance name',
    version           VARCHAR(32)           COMMENT 'Component version, e.g. 4.4.0, 3.0.1, 2.3.1, 4.2.0',
    endpoint_config   TEXT         NOT NULL COMMENT 'JSON endpoint configuration (host, ports, urls, auth)',
    status            VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN' COMMENT 'UP | DEGRADED | DOWN | UNKNOWN',
    last_health_json  TEXT                  COMMENT 'Latest health probe & metrics snapshot JSON',
    last_checked_at   TIMESTAMP    NULL     COMMENT 'Last probe timestamp',
    created_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_component_code (instance_code),
    KEY idx_bdp_component_type (component_type)
);

CREATE TABLE IF NOT EXISTS bdp_datasource (
    id                    BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Unique datasource_id',
    datasource_code       VARCHAR(64)  NOT NULL COMMENT 'Unique logical code, e.g. kafka_fin_ledger, dim_fx_rate',
    datasource_name       VARCHAR(128) NOT NULL COMMENT 'Display name',
    datasource_type       VARCHAR(32)  NOT NULL COMMENT 'KAFKA | DORIS | HBASE_LOOKUP | HBASE_SINK | DORIS_SINK',
    event_format          VARCHAR(32)           COMMENT 'CANAL_JSON | FLAT_JSON (for KAFKA)',
    discriminator_field   VARCHAR(64)           COMMENT 'Table router field for FLAT_JSON, e.g. table_name',
    connection_config     TEXT         NOT NULL COMMENT 'JSON connection config (brokers, zk, doris host/port, table)',
    schema_metadata       TEXT                  COMMENT 'JSON table/field schema or HBase RowKey/CF/qualifier schema',
    candidate_dimensions  TEXT                  COMMENT 'JSON array of combinable candidate dimension fields',
    storage_binding_json  TEXT                  COMMENT 'Optional JSON binding to offline/target Doris or HBase storage',
    version               INT          NOT NULL DEFAULT 1 COMMENT 'Monotonic version incremented on updates for Flink hot-reload',
    status                VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE | DISABLED',
    created_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_datasource_code (datasource_code),
    KEY idx_bdp_datasource_type_ver (datasource_type, version)
);

CREATE TABLE IF NOT EXISTS bdp_compute_job (
    id                    BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Platform job record ID',
    job_code              VARCHAR(64)  NOT NULL COMMENT 'Unique platform job code',
    job_name              VARCHAR(128) NOT NULL COMMENT 'Human-readable job name',
    engine_type           VARCHAR(32)  NOT NULL DEFAULT 'FLINK' COMMENT 'Compute engine type',
    flink_job_id          VARCHAR(128)          COMMENT 'Remote Flink JobID returned by Flink REST API',
    flink_rest_url        VARCHAR(256) NOT NULL COMMENT 'Flink REST endpoint URL',
    datasource_ids_json   TEXT         NOT NULL COMMENT 'JSON array of bound datasource_id entries (1..N)',
    sink_ids_json         TEXT                  COMMENT 'JSON array of bound sink datasource_id entries',
    parallelism           INT          NOT NULL DEFAULT 2 COMMENT 'Configured job parallelism',
    job_config_json       TEXT                  COMMENT 'Additional Flink job parameters (jarId, entryClass, pollIntervalMs)',
    status                VARCHAR(32)  NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED | RUNNING | FAILED | CANCELED | FINISHED',
    error_message         TEXT                  COMMENT 'Last error diagnostic if submission or runtime failed',
    created_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_compute_job_code (job_code),
    KEY idx_bdp_compute_job_status (status)
);

CREATE TABLE IF NOT EXISTS bdp_feature_meta (
    id                      BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Feature metadata ID',
    feature_code            VARCHAR(64)  NOT NULL COMMENT 'Unique feature code, e.g. user_currency_usd_withdraw_sum',
    feature_name            VARCHAR(128) NOT NULL COMMENT 'Human-readable feature name',
    version                 INT          NOT NULL DEFAULT 1 COMMENT 'Feature script version',
    datasource_id           BIGINT       NOT NULL COMMENT 'Bound source Kafka datasource_id',
    job_id                  BIGINT                COMMENT 'Optional bound compute job ID',
    source_table            VARCHAR(128) NOT NULL COMMENT 'Logical table name matched by EventFormatParser',
    dimensions_json         TEXT         NOT NULL COMMENT 'JSON array of active dimension fields, e.g. ["user_id","currency"]',
    lookup_datasource_ids   TEXT                  COMMENT 'JSON array of referenced HBASE_LOOKUP datasource_ids',
    metric_type             VARCHAR(32)  NOT NULL COMMENT 'SUM | COUNT | MIN | MAX | VARIANCE | STDDEV | YOY | MOM | DOD',
    window_type             VARCHAR(32)  NOT NULL COMMENT 'LIFETIME | ROLLING | TUMBLING | PERIOD_COMPARE',
    window_size_seconds     BIGINT                COMMENT 'Window size in seconds for rolling/tumbling/compare windows',
    cutoff_ts               BIGINT                COMMENT 'Unified cutoff timestamp T0 in epoch milliseconds',
    storage_type            VARCHAR(32)  NOT NULL DEFAULT 'DORIS' COMMENT 'HBASE | DORIS',
    target_table            VARCHAR(128) NOT NULL COMMENT 'Target HBase or Doris table name',
    core_logic_summary      TEXT         NOT NULL COMMENT 'JSON structured Core Logic Review Sheet confirmed by user',
    groovy_script           TEXT         NOT NULL COMMENT 'Standardized 4-stage Groovy script',
    python_script           TEXT                  COMMENT 'Standardized 3-stage Doris offline Python backfill script',
    status                  INT          NOT NULL DEFAULT 0 COMMENT '0=PENDING_LOAD, 1=ONLINE, 2=FAILED, 3=DISABLED',
    backfill_status         VARCHAR(32)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE | PENDING | RUNNING | READY | FAILED',
    backfill_message        TEXT                  COMMENT 'Diagnostic or summary from offline backfill runner',
    error_message           TEXT                  COMMENT 'Last compilation or runtime circuit-breaker error',
    created_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_feature_code (feature_code),
    KEY idx_bdp_feature_status_bf (status, backfill_status),
    KEY idx_bdp_feature_ds (datasource_id)
);

CREATE TABLE IF NOT EXISTS bdp_feature_load_ack (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'ACK record ID',
    feature_id        BIGINT       NOT NULL COMMENT 'FK to bdp_feature_meta.id',
    feature_version   INT          NOT NULL COMMENT 'Feature version activated',
    job_id            VARCHAR(128) NOT NULL COMMENT 'Flink JobID reporting ACK',
    subtask_index     INT          NOT NULL COMMENT 'Flink subtask index (0..total_subtasks-1)',
    total_subtasks    INT          NOT NULL COMMENT 'Total parallelism subtasks expected',
    ack_status        VARCHAR(32)  NOT NULL COMMENT 'SUCCESS | FAILED',
    message           TEXT                  COMMENT 'Optional detail or error stack summary',
    reported_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bdp_feature_ack_idemp (feature_id, feature_version, job_id, subtask_index),
    KEY idx_bdp_feature_ack_lookup (feature_id, feature_version)
);

CREATE TABLE IF NOT EXISTS bdp_feature_verify_log (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Verification log ID',
    feature_id          BIGINT       NOT NULL COMMENT 'FK to bdp_feature_meta.id',
    feature_code        VARCHAR(64)  NOT NULL COMMENT 'Feature code verified',
    storage_type        VARCHAR(32)  NOT NULL COMMENT 'HBASE | DORIS',
    tolerance           DECIMAL(20,8) NOT NULL DEFAULT 0.00010000 COMMENT 'Allowed numeric tolerance',
    sample_count        INT          NOT NULL DEFAULT 0 COMMENT 'Number of sampled composite keys',
    mismatch_count      INT          NOT NULL DEFAULT 0 COMMENT 'Number of mismatched keys exceeding tolerance',
    verify_status       VARCHAR(32)  NOT NULL COMMENT 'PASSED | FAILED',
    details_json        TEXT         NOT NULL COMMENT 'JSON array of per-key comparison results',
    verified_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_bdp_verify_feature (feature_id, verified_at)
);
