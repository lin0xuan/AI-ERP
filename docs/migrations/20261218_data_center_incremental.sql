-- 数据中台增量同步升级：为已有库补齐分区键、同步模式与水位表。可重复执行。
-- 新库由 DataCenterService 启动时 data-center.sql 直接建全量结构；本脚本在表尚未创建时自动跳过 ALTER。
DROP PROCEDURE IF EXISTS dc_add_column_if_missing;
DELIMITER //
CREATE PROCEDURE dc_add_column_if_missing(IN tbl VARCHAR(64), IN col VARCHAR(64), IN ddl TEXT)
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = tbl)
     AND NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = tbl AND column_name = col) THEN
    SET @dc_ddl = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', ddl);
    PREPARE dc_stmt FROM @dc_ddl;
    EXECUTE dc_stmt;
    DEALLOCATE PREPARE dc_stmt;
  END IF;
END//
DELIMITER ;
CALL dc_add_column_if_missing('dc_job', 'mode', "VARCHAR(16) NOT NULL DEFAULT 'FULL'");
CALL dc_add_column_if_missing('dc_job', 'parent_batch_id', 'VARCHAR(36)');
CALL dc_add_column_if_missing('dc_job', 'changed_rows', 'BIGINT NOT NULL DEFAULT 0');
CALL dc_add_column_if_missing('dc_job', 'reused_rows', 'BIGINT NOT NULL DEFAULT 0');
CALL dc_add_column_if_missing('dc_job', 'changed_partitions', 'TEXT');
CALL dc_add_column_if_missing('dc_job', 'snapshot_version', 'INT NOT NULL DEFAULT 1');
CALL dc_add_column_if_missing('dc_fact', 'partition_key', "VARCHAR(80) NOT NULL DEFAULT ''");
CALL dc_add_column_if_missing('dc_fact', 'source_eligible', 'INT NULL');
CALL dc_add_column_if_missing('dc_issue', 'partition_key', "VARCHAR(80) NOT NULL DEFAULT ''");
DROP PROCEDURE IF EXISTS dc_add_column_if_missing;
CREATE TABLE IF NOT EXISTS dc_watermark (
  source_kind VARCHAR(20) PRIMARY KEY,
  last_source_id BIGINT NOT NULL DEFAULT 0,
  last_updated_at BIGINT NOT NULL DEFAULT 0,
  updated_at BIGINT NOT NULL
);
SET @dc_has_index := (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'dc_fact' AND index_name = 'dc_fact_partition');
SET @dc_has_table := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'dc_fact');
SET @dc_idx_sql := IF(@dc_has_table > 0 AND @dc_has_index = 0, 'CREATE INDEX dc_fact_partition ON dc_fact(batch_id, partition_key)', 'SELECT 1');
PREPARE dc_idx_stmt FROM @dc_idx_sql;
EXECUTE dc_idx_stmt;
DEALLOCATE PREPARE dc_idx_stmt;