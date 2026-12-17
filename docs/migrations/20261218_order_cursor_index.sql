-- 订单列表游标分页复合索引：ORDER BY create_time DESC, id DESC 与 (create_time, id) 键集比较共享同一索引。
-- 可重复执行；表不存在时跳过（CI 在空库上执行迁移时不影响后续初始化）。
SET @has_table := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'o_order');
SET @has_index := (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'o_order' AND index_name = 'idx_order_cursor_create_id');
SET @ddl := IF(@has_table > 0 AND @has_index = 0,
    'CREATE INDEX idx_order_cursor_create_id ON o_order (create_time, id)',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;