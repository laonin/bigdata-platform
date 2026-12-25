-- Execute in each offline source database. Set replication_num for the deployment.
-- Only the ETL publisher may write. Grant the runtime and preflight accounts SELECT.
CREATE TABLE IF NOT EXISTS bdp_etl_watermark (
    source_table VARCHAR(255) NOT NULL,
    complete_through_ms BIGINT NOT NULL
) ENGINE=OLAP
UNIQUE KEY(source_table)
DISTRIBUTED BY HASH(source_table) BUCKETS 1
PROPERTIES ("replication_num" = "1", "enable_unique_key_merge_on_write" = "true");

-- Prepared upsert by a single serialized publisher after ALL partitions commit.
-- Bind the unqualified source table and a proven inclusive epoch-ms frontier.
-- INSERT INTO bdp_etl_watermark (source_table, complete_through_ms) VALUES (?, ?);
