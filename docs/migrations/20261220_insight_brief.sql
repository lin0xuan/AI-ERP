-- 第二阶段：AI 主动经营分析 · 每日经营简报表（与 erp-api/src/main/resources/db/insight.sql 保持一致）。
-- 同一日期、店铺、快照批次只保留一份简报；重复执行安全。
CREATE TABLE IF NOT EXISTS insight_brief (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  brief_date VARCHAR(10) NOT NULL COMMENT '简报日期（北京时间支付日）',
  shop_code VARCHAR(100) NOT NULL DEFAULT '' COMMENT '统一店铺编码，空串表示全域',
  batch_id VARCHAR(36) NOT NULL COMMENT '数据中台快照批次',
  status VARCHAR(16) NOT NULL COMMENT 'SUCCESS / FALLBACK',
  data_json TEXT NOT NULL COMMENT '确定性计算结果（指标、对比、归因、补货、决策）',
  narrative TEXT COMMENT 'AI 叙事或规则模板文本',
  advice_mode VARCHAR(20) NOT NULL DEFAULT 'rule-template' COMMENT 'ai / rule-template',
  model VARCHAR(120) COMMENT '生成叙事时使用的模型',
  elapsed_ms BIGINT NOT NULL DEFAULT 0,
  fallback_reason VARCHAR(300) COMMENT '降级为规则模板的原因',
  created_time BIGINT NOT NULL,
  updated_time BIGINT NOT NULL,
  CONSTRAINT uk_insight_brief UNIQUE (brief_date, shop_code, batch_id)
);