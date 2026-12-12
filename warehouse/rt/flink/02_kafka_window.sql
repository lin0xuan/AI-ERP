-- Job 2：Kafka -> 10 秒窗口（窗口 TVF）-> 按订单去重 -> 聚合 -> MySQL
-- 说明：同一订单在同一窗口内可能有多条变更（下单后几秒内发货/取消），
--       直接 SUM 会重复计数（实测 38,238 单被算成 76,446 条）。
--       这里用 TUMBLE 表值函数取窗口，再用 ROW_NUMBER 取每单最新一条，最后聚合。
SET 'parallelism.default' = '1';
SET 'execution.checkpointing.interval' = '10s';

CREATE TABLE kafka_sales_order (
  order_id      BIGINT,
  order_num     STRING,
  shop_id       BIGINT,
  merchant_id   BIGINT,
  order_status  INT,
  refund_status INT,
  goods_amount  DOUBLE,
  post_fee      DOUBLE,
  amount        DOUBLE,
  payment       DOUBLE,
  order_time    TIMESTAMP(3),
  province      STRING,
  city          STRING,
  op            STRING,
  op_ts         TIMESTAMP(3),
  WATERMARK FOR order_time AS order_time - INTERVAL '3' SECOND
) WITH (
  'connector' = 'kafka',
  'topic' = 'erp.cdc.orders_v2',
  'properties.bootstrap.servers' = '127.0.0.1:9092',
  'properties.group.id' = 'flink-rt-window-v3',
  'scan.startup.mode' = 'latest-offset',
  'format' = 'json',
  'json.timestamp-format.standard' = 'SQL',
  'json.ignore-parse-errors' = 'true'
);

CREATE TABLE rt_sales_10s (
  win_start  TIMESTAMP(3),
  shop_id    BIGINT,
  order_cnt  BIGINT,
  gmv        DOUBLE,
  avg_amount DOUBLE,
  PRIMARY KEY (win_start, shop_id) NOT ENFORCED
) WITH (
  'connector' = 'jdbc',
  'url' = 'jdbc:mysql://127.0.0.1:3307/rt?useSSL=false&serverTimezone=Asia/Shanghai',
  'table-name' = 'rt_sales_10s',
  'username' = 'root',
  'password' = '',
  'sink.buffer-flush.max-rows' = '200',
  'sink.buffer-flush.interval' = '1s'
);

CREATE TABLE rt_status_10s (
  win_start    TIMESTAMP(3),
  order_status INT,
  order_cnt    BIGINT,
  PRIMARY KEY (win_start, order_status) NOT ENFORCED
) WITH (
  'connector' = 'jdbc',
  'url' = 'jdbc:mysql://127.0.0.1:3307/rt?useSSL=false&serverTimezone=Asia/Shanghai',
  'table-name' = 'rt_status_10s',
  'username' = 'root',
  'password' = '',
  'sink.buffer-flush.max-rows' = '200',
  'sink.buffer-flush.interval' = '1s'
);

INSERT INTO rt_sales_10s
SELECT window_start, shop_id,
       COUNT(*) AS order_cnt,
       CAST(SUM(payment) AS DOUBLE) AS gmv,
       CAST(AVG(payment) AS DOUBLE) AS avg_amount
FROM (
  SELECT order_id, shop_id, payment, op_ts, window_start,
         ROW_NUMBER() OVER (PARTITION BY order_id, window_start ORDER BY op_ts DESC) AS rn
  FROM TABLE(TUMBLE(TABLE kafka_sales_order, DESCRIPTOR(order_time), INTERVAL '10' SECOND))
) d
WHERE rn = 1
GROUP BY window_start, shop_id;

INSERT INTO rt_status_10s
SELECT window_start, order_status, COUNT(*) AS order_cnt
FROM (
  SELECT order_id, order_status, op_ts, window_start,
         ROW_NUMBER() OVER (PARTITION BY order_id, window_start ORDER BY op_ts DESC) AS rn
  FROM TABLE(TUMBLE(TABLE kafka_sales_order, DESCRIPTOR(order_time), INTERVAL '10' SECOND))
) d
WHERE rn = 1
GROUP BY window_start, order_status;
