-- 僅跨任務負偏移的 CRON 實例需要額外日曆。舊實例無可靠依據，禁止依目前版本回填。
CREATE TABLE bdp_offline_dependency_version (
    instance_id BIGINT NOT NULL COMMENT '下游週期實例',
    upstream_id BIGINT NOT NULL COMMENT '上游任務',
    version_no INT NOT NULL COMMENT '物化時鎖定的上游排程版本',
    PRIMARY KEY (instance_id, upstream_id)
) COMMENT='跨週期依賴版本，與下游實例同交易寫入';
