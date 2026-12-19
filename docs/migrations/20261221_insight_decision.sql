-- 第二阶段：AI 主动经营分析 · 决策建议与效果回看表。
-- suggestion_key 幂等唯一键：同一快照、同一来源、同一对象的建议不会重复入库。
CREATE TABLE IF NOT EXISTS insight_decision (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  suggestion_key VARCHAR(64) NOT NULL,
  source_type VARCHAR(30) NOT NULL COMMENT 'NET_SALES_DROP / REFUND_RATE_HIGH / NET_SALES_NEGATIVE / STOCK_SHORTAGE / STOCK_OVERSTOCK',
  title VARCHAR(200) NOT NULL,
  detail TEXT,
  target_type VARCHAR(20) NOT NULL DEFAULT 'GLOBAL' COMMENT 'GLOBAL / SKU',
  target_key VARCHAR(125) NOT NULL DEFAULT '',
  suggested_action VARCHAR(400) NOT NULL,
  baseline_json TEXT COMMENT '建议生成时的基线快照与指标',
  after_json TEXT COMMENT '效果回看时最新快照的结果',
  effect_status VARCHAR(24) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / IMPROVED / NO_CHANGE / WORSENED / INSUFFICIENT_DATA',
  effect_conclusion VARCHAR(500),
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / ADOPTED / REJECTED / EXPIRED',
  created_date VARCHAR(10) NOT NULL,
  created_time BIGINT NOT NULL,
  decided_by BIGINT,
  decided_time BIGINT,
  note VARCHAR(500),
  review_date VARCHAR(10) COMMENT '计划回看日期',
  reviewed_time BIGINT,
  updated_time BIGINT NOT NULL,
  CONSTRAINT uk_insight_decision_key UNIQUE (suggestion_key)
);