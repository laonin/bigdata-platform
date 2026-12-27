-- ============================================================================
-- Big Data Platform (BDP) Metadata Schema V4
-- Feature: Per-Turn AI Provider Attribution & Runtime Config Revision Traceability
-- Target Database: MySQL 8.x / 9.x (InnoDB, utf8mb4) & H2 MODE=MySQL
-- ============================================================================

ALTER TABLE bdp_feature_ai_turn
    ADD COLUMN provider_id VARCHAR(32) NOT NULL DEFAULT 'ollama';

ALTER TABLE bdp_feature_ai_turn
    ADD COLUMN config_opt_version BIGINT NULL;

UPDATE bdp_feature_ai_turn
   SET provider_id = CASE
       WHEN model_name = 'knowledge-base' THEN 'knowledge-base'
       ELSE COALESCE(
           (SELECT s.provider_id
              FROM bdp_feature_ai_session s
             WHERE s.session_id = bdp_feature_ai_turn.session_id),
           'ollama'
       )
   END;
