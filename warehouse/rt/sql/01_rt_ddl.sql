-- 实时层：rt（Realtime）库，与离线 ADS 并行，互不干扰
CREATE DATABASE IF NOT EXISTS rt DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

-- 1) CDC 明细：每条 binlog 变更一行（Flink 实时写入）
DROP TABLE IF EXISTS rt.rt_order_cdc;
CREATE TABLE rt.rt_order_cdc (
  order_id     BIGINT PRIMARY KEY,
  order_num    VARCHAR(64),
  shop_id      BIGINT,
  merchant_id  BIGINT,
  order_status INT,
  refund_status INT,
  goods_amount DOUBLE,
  post_fee     DOUBLE,
  amount       DOUBLE,
  payment      DOUBLE,
  order_time   DATETIME(3),
  province     VARCHAR(50),
  city         VARCHAR(50),
  cdc_time     DATETIME(3),
  KEY idx_cdc_time (cdc_time),
  KEY idx_order_time (order_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单 CDC 明细（实时）';

-- 2) 10 秒窗口销售聚合（Flink 窗口结果）
DROP TABLE IF EXISTS rt.rt_sales_10s;
CREATE TABLE rt.rt_sales_10s (
  win_start  DATETIME(3) NOT NULL,
  shop_id    BIGINT NOT NULL,
  order_cnt  BIGINT,
  gmv        DOUBLE,
  avg_amount DOUBLE,
  PRIMARY KEY (win_start, shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='10 秒窗口销售';

-- 3) 取消/支付事件计数（演示状态机实时变化）
DROP TABLE IF EXISTS rt.rt_status_10s;
CREATE TABLE rt.rt_status_10s (
  win_start  DATETIME(3) NOT NULL,
  order_status INT NOT NULL,
  order_cnt  BIGINT,
  PRIMARY KEY (win_start, order_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='10 秒窗口状态分布';
