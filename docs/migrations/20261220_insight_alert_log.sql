-- 第二阶段：AI 主动经营分析 · 预警推送去重表。
-- 同一事件键（日期/批次/类型/对象）只推送一次，保证调度重跑或手动重生成不会重复打扰。
CREATE TABLE IF NOT EXISTS insight_alert_log (
  dedupe_key VARCHAR(191) PRIMARY KEY,
  created_time BIGINT NOT NULL
);