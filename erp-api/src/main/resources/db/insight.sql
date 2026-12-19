-- 第二阶段：AI 主动经营分析（与 docs/migrations/20261220~20261221 三个迁移脚本保持一致）。
-- 启动时由 InsightStore 幂等执行；同时供 H2 单测自动建表。
CREATE TABLE IF NOT EXISTS insight_brief (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 brief_date VARCHAR(10) NOT NULL,
 shop_code VARCHAR(100) NOT NULL DEFAULT '',
 batch_id VARCHAR(36) NOT NULL,
 status VARCHAR(16) NOT NULL,
 data_json TEXT NOT NULL,
 narrative TEXT,
 advice_mode VARCHAR(20) NOT NULL DEFAULT 'rule-template',
 model VARCHAR(120),
 elapsed_ms BIGINT NOT NULL DEFAULT 0,
 fallback_reason VARCHAR(300),
 created_time BIGINT NOT NULL,
 updated_time BIGINT NOT NULL,
 CONSTRAINT uk_insight_brief UNIQUE (brief_date, shop_code, batch_id)
);
CREATE TABLE IF NOT EXISTS insight_alert_log (
 dedupe_key VARCHAR(191) PRIMARY KEY,
 created_time BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS insight_decision (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 suggestion_key VARCHAR(64) NOT NULL,
 source_type VARCHAR(30) NOT NULL,
 title VARCHAR(200) NOT NULL,
 detail TEXT,
 target_type VARCHAR(20) NOT NULL DEFAULT 'GLOBAL',
 target_key VARCHAR(125) NOT NULL DEFAULT '',
 suggested_action VARCHAR(400) NOT NULL,
 baseline_json TEXT,
 after_json TEXT,
 effect_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 effect_conclusion VARCHAR(500),
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
 created_date VARCHAR(10) NOT NULL,
 created_time BIGINT NOT NULL,
 decided_by BIGINT,
 decided_time BIGINT,
 note VARCHAR(500),
 review_date VARCHAR(10),
 reviewed_time BIGINT,
 updated_time BIGINT NOT NULL,
 CONSTRAINT uk_insight_decision_key UNIQUE (suggestion_key)
);