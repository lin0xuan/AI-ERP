-- 收紧订单/店铺子单 refund_status 为 NOT NULL DEFAULT 1（仅清洗 NULL -> 1，不改动已有 2/3/4 状态）
-- 幂等：仅当列仍允许 NULL 或默认值不为 1 时执行数据回填与 ALTER（PREPARE 单语句执行）
SET @col_need_fix := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'o_order_item' AND column_name = 'refund_status'
      AND (is_nullable = 'YES' OR column_default IS NULL OR column_default <> '1')
);
SET @sql_upd := IF(@col_need_fix > 0,
    'UPDATE o_order_item SET refund_status = 1 WHERE refund_status IS NULL',
    'SELECT 1');
PREPARE stmt_upd FROM @sql_upd;
EXECUTE stmt_upd;
DEALLOCATE PREPARE stmt_upd;

SET @sql_alt := IF(@col_need_fix > 0,
    'ALTER TABLE o_order_item MODIFY COLUMN refund_status int NOT NULL DEFAULT 1 COMMENT ''售后状态 1：无售后或售后关闭，2：售后处理中，3：退款中，4：退款成功''',
    'SELECT 1');
PREPARE stmt_alt FROM @sql_alt;
EXECUTE stmt_alt;
DEALLOCATE PREPARE stmt_alt;

SET @col_need_fix := (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'oms_shop_order_item' AND column_name = 'refund_status'
      AND (is_nullable = 'YES' OR column_default IS NULL OR column_default <> '1')
);
SET @sql_upd := IF(@col_need_fix > 0,
    'UPDATE oms_shop_order_item SET refund_status = 1 WHERE refund_status IS NULL',
    'SELECT 1');
PREPARE stmt_upd FROM @sql_upd;
EXECUTE stmt_upd;
DEALLOCATE PREPARE stmt_upd;

SET @sql_alt := IF(@col_need_fix > 0,
    'ALTER TABLE oms_shop_order_item MODIFY COLUMN refund_status int NOT NULL DEFAULT 1 COMMENT ''售后状态 1：无售后或售后关闭，2：售后处理中，3：退款中，4：退款成功''',
    'SELECT 1');
PREPARE stmt_alt FROM @sql_alt;
EXECUTE stmt_alt;
DEALLOCATE PREPARE stmt_alt;
