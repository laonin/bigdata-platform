CREATE TABLE bdp_offline_task_folder (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主鍵',
    environment_id BIGINT NOT NULL COMMENT '環境',
    parent_id BIGINT NOT NULL COMMENT '父目錄，根為零',
    name VARCHAR(128) NOT NULL COMMENT '目錄名',
    UNIQUE(environment_id,parent_id,name)
) COMMENT='多層任務目錄';

CREATE TABLE bdp_offline_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '任務主鍵',
    environment_id BIGINT NOT NULL COMMENT '環境',
    code VARCHAR(64) NOT NULL COMMENT '環境內永久代碼',
    revision BIGINT NOT NULL COMMENT '樂觀鎖版本',
    draft MEDIUMTEXT NOT NULL COMMENT '草稿定義與目錄，不含連線機密',
    published_no INT NOT NULL COMMENT '現行發佈版號，零代表未發佈',
    state VARCHAR(16) NOT NULL COMMENT 'DRAFT、ACTIVE、PAUSED、DELETED',
    next_fire BIGINT NULL COMMENT '下次排定時間，UTC毫秒',
    UNIQUE(environment_id,code),
    KEY ix_task_due(state,next_fire)
) COMMENT='環境內任務與可變草稿';

CREATE TABLE bdp_offline_task_version (
    task_id BIGINT NOT NULL COMMENT '任務',
    version_no INT NOT NULL COMMENT '發佈版號',
    snapshot MEDIUMTEXT NOT NULL COMMENT '完整定義與依賴',
    digest VARCHAR(64) NOT NULL COMMENT '快照SHA256',
    publisher VARCHAR(64) NOT NULL COMMENT '發佈者',
    published_at BIGINT NOT NULL COMMENT '發佈時間，UTC毫秒',
    PRIMARY KEY(task_id,version_no)
) COMMENT='不可變版本，任務及版號唯一';

CREATE TABLE bdp_offline_task_dependency (
    task_id BIGINT NOT NULL COMMENT '下游',
    version_no INT NOT NULL COMMENT '零為草稿',
    upstream_id BIGINT NOT NULL COMMENT '上游',
    cycle_offset INT NOT NULL COMMENT '相對週期，零為當期，負數為歷史',
    decision VARCHAR(24) NOT NULL COMMENT 'AUTO_CONFIRMED、AUTO_SUGGESTED、MANUAL_PINNED、MANUAL_EXCLUDED',
    PRIMARY KEY(task_id,version_no,upstream_id,cycle_offset),
    KEY ix_dependency_reverse(upstream_id,task_id)
) COMMENT='按上游反查消費者及保留人工排除';

CREATE TABLE bdp_offline_task_lineage (
    task_id BIGINT NOT NULL COMMENT '任務',
    version_no INT NOT NULL COMMENT '版本',
    direction VARCHAR(8) NOT NULL COMMENT 'INPUT、OUTPUT',
    fqn_hash VARCHAR(64) NOT NULL COMMENT '分段實體座標SHA256',
    fqn MEDIUMTEXT NOT NULL COMMENT '原始座標供碰撞複核',
    PRIMARY KEY(task_id,version_no,direction,fqn_hash),
    KEY ix_lineage_hash(fqn_hash,direction)
) COMMENT='按實體表雜湊反查發佈生產者';

CREATE TABLE bdp_offline_backfill_batch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '批次',
    environment_id BIGINT NOT NULL COMMENT '所屬環境',
    plan MEDIUMTEXT NOT NULL COMMENT '版本化任務範圍與日期策略',
    max_parallel INT NOT NULL COMMENT '並行上限',
    cursor_no INT NOT NULL COMMENT '下一個待產生序號',
    state VARCHAR(16) NOT NULL COMMENT 'ACTIVE、PAUSED、CANCELLED、DONE',
    created_at BIGINT NOT NULL COMMENT '提交時間，UTC毫秒',
    KEY ix_batch_env(environment_id,state,id)
) COMMENT='補算計畫及分段游標';

CREATE TABLE bdp_offline_task_instance (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '實例',
    task_id BIGINT NOT NULL COMMENT '任務',
    version_no INT NOT NULL COMMENT '正式版號，試跑為零',
    trial MEDIUMTEXT NULL COMMENT '僅試跑使用的獨立快照',
    slot VARCHAR(64) NOT NULL COMMENT 'CRON或獨立試跑、重跑、補算識別',
    batch_id BIGINT NULL COMMENT '所屬補算批次',
    biz_time BIGINT NOT NULL COMMENT '邏輯業務時間，UTC毫秒',
    priority INT NOT NULL COMMENT '派發優先級',
    state VARCHAR(24) NOT NULL COMMENT 'WAITING_DEPENDENCY、QUEUED、DISPATCHED、RUNNING、SUCCESS、FAILED、KILLED、SKIPPED、RETRY_WAIT、CANCEL_REQUESTED、TIMEOUT、LOST',
    attempt_no INT NOT NULL COMMENT '當前嘗試世代',
    ready_at BIGINT NOT NULL COMMENT '最早可派發時間，UTC毫秒',
    created_at BIGINT NOT NULL COMMENT '物化時間，UTC毫秒',
    updated_at BIGINT NOT NULL COMMENT '狀態時間，UTC毫秒',
    reason VARCHAR(256) NULL COMMENT '脫敏原因',
    UNIQUE(task_id,slot,biz_time),
    KEY ix_instance_queue(state,ready_at,priority),
    KEY ix_instance_batch(batch_id,state,id)
) COMMENT='唯一週期槽，批次明細直接引用實例';

CREATE TABLE bdp_offline_task_attempt (
    dispatch_id VARCHAR(64) NOT NULL COMMENT '冪等派發識別',
    instance_id BIGINT NOT NULL COMMENT '實例',
    attempt_no INT NOT NULL COMMENT '單調遞增嘗試編號',
    worker_id VARCHAR(128) NOT NULL COMMENT '執行節點',
    started_at BIGINT NOT NULL COMMENT '派發時間，UTC毫秒',
    heartbeat BIGINT NOT NULL COMMENT '最後聯絡時間，UTC毫秒',
    finished_at BIGINT NULL COMMENT '結束時間，UTC毫秒',
    summary VARCHAR(1024) NULL COMMENT '脫敏結果或失敗原因',
    PRIMARY KEY(dispatch_id),
    UNIQUE(instance_id,attempt_no)
) COMMENT='每次派發保留獨立歷史';

CREATE TABLE bdp_offline_task_log (
    dispatch_id VARCHAR(64) NOT NULL COMMENT '派發識別',
    seq BIGINT NOT NULL COMMENT '片段序號',
    message VARCHAR(4096) NOT NULL COMMENT '受限脫敏片段',
    PRIMARY KEY(dispatch_id,seq)
) COMMENT='以派發碼與片段序號去重並分頁';

CREATE TABLE bdp_scheduler_leader_lock (
    id INT NOT NULL COMMENT '分區',
    holder VARCHAR(64) NOT NULL COMMENT '持有人',
    epoch BIGINT NOT NULL COMMENT '接管遞增的圍欄世代',
    expires_at TIMESTAMP(3) NOT NULL COMMENT '到期時間，UTC毫秒精度',
    PRIMARY KEY(id)
) COMMENT='以資料庫時間判斷租約與世代';

CREATE TABLE bdp_scheduler_worker (
    worker_id VARCHAR(128) NOT NULL COMMENT '固定節點代碼',
    heartbeat BIGINT NOT NULL COMMENT '最後成功探測，UTC毫秒',
    capacity INT NOT NULL COMMENT '同時執行上限',
    PRIMARY KEY(worker_id)
) COMMENT='執行節點最近心跳';
INSERT INTO bdp_scheduler_leader_lock VALUES(1,'-',0,'2000-01-01 00:00:00');
