-- 订单列表普通分页复合索引：/order/list 稳定排序 ORDER BY order_time DESC, id DESC 使用 (order_time, id)。
-- 没有该索引时修复排序 Bug（BUG-072）后 MySQL 会对百万行做 filesort，随机 OFFSET 页约 4 秒；
-- 该索引使 ORDER BY order_time DESC, id DESC 可直接反向索引扫描，消除 filesort。
-- 可重复执行；表不存在时跳过（CI 在空库上执行迁移时不影响后续初始化）。
SET @has_table := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'o_order');
SET @has_index := (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'o_order' AND index_name = 'idx_order_time_id');
SET @ddl := IF(@has_table > 0 AND @has_index = 0,
    'CREATE INDEX idx_order_time_id ON o_order (order_time, id)',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;