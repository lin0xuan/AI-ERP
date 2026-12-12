-- 50 DQ 层：数据质量规则与结果
DROP TABLE IF EXISTS dq.dq_rule;
CREATE TABLE dq.dq_rule (
  rule_id VARCHAR(40) PRIMARY KEY,
  layer VARCHAR(10) NOT NULL,
  rule_name VARCHAR(80) NOT NULL,
  rule_type VARCHAR(20) NOT NULL COMMENT '唯一性/非空/枚举/参照完整性/波动/对账',
  table_name VARCHAR(80) NOT NULL,
  severity VARCHAR(10) NOT NULL COMMENT 'high/mid/low',
  weight INT NOT NULL DEFAULT 10,
  check_sql TEXT NOT NULL COMMENT '返回 check_rows 与 fail_rows',
  description VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量规则';

DROP TABLE IF EXISTS dq.dq_result;
CREATE TABLE dq.dq_result (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  stat_date DATE NOT NULL, rule_id VARCHAR(40) NOT NULL,
  table_name VARCHAR(80), check_rows BIGINT, fail_rows BIGINT, pass_rate DOUBLE,
  severity VARCHAR(10), status VARCHAR(10) COMMENT 'PASS/FAIL',
  detail VARCHAR(500), created_at DATETIME,
  UNIQUE KEY uk_result (stat_date, rule_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量明细';

DROP TABLE IF EXISTS dq.dq_batch;
CREATE TABLE dq.dq_batch (
  stat_date DATE PRIMARY KEY,
  total_rules INT, passed_rules INT, failed_rules INT,
  check_rows BIGINT, fail_rows BIGINT, score DOUBLE, created_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='质量总评分';
