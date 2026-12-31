-- M-09：sys_message 增加外部推送重试计数字段（认领时原子递增，达 5 次进死信 status=4）
-- 幂等：仅当列不存在时 ADD COLUMN；重复执行不报错
SET @need_add_retry_col := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'sys_message' AND column_name = 'notify_retry_count'
);
SET @sql_add_retry_col := IF(@need_add_retry_col = 0,
    'ALTER TABLE sys_message ADD COLUMN notify_retry_count int NOT NULL DEFAULT 0 COMMENT ''外部推送重试次数（首次外发失败后的重试计数，最大5次）'' AFTER notify_status',
    'SELECT 1');
PREPARE stmt_add_retry FROM @sql_add_retry_col;
EXECUTE stmt_add_retry;
DEALLOCATE PREPARE stmt_add_retry;

-- 统一 notify_status 状态注释口径（幂等 DDL）
SET @sql_mod_notify_status := 'ALTER TABLE sys_message MODIFY COLUMN notify_status tinyint DEFAULT 0 COMMENT ''外部通知状态：0未推送/无需外发 1已推送 2失败待重试 3推送中(已认领) 4死信 5无启用外部渠道(仅站内信)''';
PREPARE stmt_mod_notify_status FROM @sql_mod_notify_status;
EXECUTE stmt_mod_notify_status;
DEALLOCATE PREPARE stmt_mod_notify_status;
