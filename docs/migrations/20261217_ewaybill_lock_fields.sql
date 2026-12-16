-- 电子面单取号锁独立字段：用于并发取号的锁归属校验与超时接管（不再复用 update_by / update_time）
ALTER TABLE `o_order`
  ADD COLUMN `waybill_lock_token` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL DEFAULT NULL COMMENT '电子面单取号锁标识' AFTER `waybill_status`,
  ADD COLUMN `waybill_lock_time` datetime NULL DEFAULT NULL COMMENT '电子面单取号锁占用时间' AFTER `waybill_lock_token`;