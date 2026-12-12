-- 00 数据库与公共表
CREATE DATABASE IF NOT EXISTS ods DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS dwd DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS dws DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ads DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS dq  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

-- 批次表：每次调度的每个任务一行
CREATE TABLE IF NOT EXISTS ods.etl_batch (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY,
  biz_date    DATE         NOT NULL COMMENT '业务日期',
  layer       VARCHAR(10)  NOT NULL COMMENT 'ods/dwd/dws/ads/dq',
  task        VARCHAR(60)  NOT NULL COMMENT '任务名',
  status      VARCHAR(12)  NOT NULL COMMENT 'RUNNING/SUCCESS/FAILED',
  row_count   BIGINT       NOT NULL DEFAULT 0,
  retry_cnt   INT          NOT NULL DEFAULT 0,
  started_at  DATETIME     NOT NULL,
  finished_at DATETIME     NULL,
  error_msg   VARCHAR(500) NULL,
  UNIQUE KEY uk_batch (biz_date, task),
  KEY idx_batch_date (biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ETL 批次状态';

-- 水位线：增量抽取用
CREATE TABLE IF NOT EXISTS ods.etl_watermark (
  task       VARCHAR(60) PRIMARY KEY,
  watermark_value DATETIME NOT NULL,
  updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='增量抽取水位线';
