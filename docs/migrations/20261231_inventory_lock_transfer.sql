-- M-7.5 库存锁定与跨门店调拨正式建表迁移（幂等，可重复执行）
-- 状态口径：
--   o_goods_inventory_lock.status: 1-锁定中, 2-已释放（出库完成/手动释放）, 3-已取消（取消调拨/超时自动释放）
--   o_goods_inventory_transfer.status: 1-待审批, 2-已批准待出库, 3-已驳回, 4-已出库待入库, 5-已完成, 6-已取消

CREATE TABLE IF NOT EXISTS `o_goods_inventory_lock` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `lock_no` varchar(64) NOT NULL COMMENT '锁定单号',
  `source_type` int NOT NULL COMMENT '来源类型：1-调拨审批锁定, 2-临时锁定',
  `source_id` bigint NOT NULL COMMENT '来源单据ID',
  `batch_id` bigint NOT NULL COMMENT '商品批次ID',
  `lock_quantity` int NOT NULL DEFAULT 0 COMMENT '锁定数量',
  `status` int NOT NULL DEFAULT 1 COMMENT '状态：1-锁定中, 2-已释放, 3-已取消/过期释放',
  `expire_time` datetime NULL DEFAULT NULL COMMENT '过期时间（临时锁默认30分钟）',
  `created_time` datetime NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_time` datetime NULL DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_lock_no` (`lock_no`),
  INDEX `idx_batch_status` (`batch_id`, `status`) USING BTREE,
  INDEX `idx_source` (`source_type`, `source_id`) USING BTREE,
  INDEX `idx_status_expire` (`status`, `expire_time`) USING BTREE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '库存锁定表' ROW_FORMAT = DYNAMIC;

CREATE TABLE IF NOT EXISTS `o_goods_inventory_transfer` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `apply_no` varchar(64) NOT NULL COMMENT '申请单号',
  `from_shop_id` bigint NULL DEFAULT NULL COMMENT '申请方门店ID（调入方）',
  `to_shop_id` bigint NULL DEFAULT NULL COMMENT '目标门店ID（调出方）',
  `batch_id` bigint NOT NULL COMMENT '申请调拨的批次ID',
  `sku_id` bigint NOT NULL COMMENT 'SKU ID',
  `apply_quantity` int NOT NULL DEFAULT 0 COMMENT '申请数量',
  `status` int NOT NULL DEFAULT 1 COMMENT '状态：1-待审批, 2-已批准待出库, 3-已驳回, 4-已出库待入库, 5-已完成, 6-已取消',
  `expected_time` datetime NULL DEFAULT NULL COMMENT '期望完成时间',
  `reason` varchar(500) NULL DEFAULT NULL COMMENT '申请理由',
  `approval_remark` varchar(500) NULL DEFAULT NULL COMMENT '审批备注',
  `approved_by` varchar(64) NULL DEFAULT NULL COMMENT '审批人',
  `approved_time` datetime NULL DEFAULT NULL COMMENT '审批时间',
  `outbound_time` datetime NULL DEFAULT NULL COMMENT '调出方出库时间',
  `inbound_time` datetime NULL DEFAULT NULL COMMENT '调入方入库时间',
  `outbound_id` bigint NULL DEFAULT NULL COMMENT '出库单ID',
  `inbound_id` bigint NULL DEFAULT NULL COMMENT '入库单ID',
  `created_by` varchar(64) NULL DEFAULT NULL COMMENT '创建人',
  `created_time` datetime NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_time` datetime NULL DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_apply_no` (`apply_no`),
  INDEX `idx_from_shop_status` (`from_shop_id`, `status`) USING BTREE,
  INDEX `idx_to_shop_status` (`to_shop_id`, `status`) USING BTREE,
  INDEX `idx_sku_status` (`sku_id`, `status`) USING BTREE,
  INDEX `idx_batch_id` (`batch_id`) USING BTREE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '跨门店库存调拨申请表' ROW_FORMAT = DYNAMIC;
