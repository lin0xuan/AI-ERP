-- AI 延迟观测字段：首 token、总耗时、工具耗时、模型耗时、工具调用数与缓存命中。可重复执行。
DROP PROCEDURE IF EXISTS trace_add_column_if_missing;
DELIMITER //
CREATE PROCEDURE trace_add_column_if_missing(IN col VARCHAR(64), IN ddl TEXT)
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'ai_trace_run')
     AND NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'ai_trace_run' AND column_name = col) THEN
    SET @trace_ddl = CONCAT('ALTER TABLE ai_trace_run ADD COLUMN `', col, '` ', ddl);
    PREPARE trace_stmt FROM @trace_ddl;
    EXECUTE trace_stmt;
    DEALLOCATE PREPARE trace_stmt;
  END IF;
END//
DELIMITER ;
CALL trace_add_column_if_missing('total_ms', 'BIGINT');
CALL trace_add_column_if_missing('first_token_ms', 'BIGINT');
CALL trace_add_column_if_missing('tool_ms', 'BIGINT');
CALL trace_add_column_if_missing('model_ms', 'BIGINT');
CALL trace_add_column_if_missing('tool_calls', 'INT');
CALL trace_add_column_if_missing('cache_hits', 'INT');
DROP PROCEDURE IF EXISTS trace_add_column_if_missing;