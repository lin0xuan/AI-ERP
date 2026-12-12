-- Job 3：Kafka -> MySQL 明细落库（实时 ODS/DWD 明细，支持按单追溯）
SET 'parallelism.default' = '1';
SET 'execution.checkpointing.interval' = '10s';

CREATE TABLE kafka_orders_detail (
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
  op_ts         TIMESTAMP(3)
) WITH (
  'connector' = 'kafka',
  'topic' = 'erp.cdc.orders_v2',
  'properties.bootstrap.servers' = '127.0.0.1:9092',
  'properties.group.id' = 'flink-rt-detail',
  'scan.startup.mode' = 'latest-offset',
  'format' = 'json',
  'json.timestamp-format.standard' = 'SQL',
  'json.ignore-parse-errors' = 'true'
);

CREATE TABLE rt_order_cdc (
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
  cdc_time      TIMESTAMP(3),
  PRIMARY KEY (order_id) NOT ENFORCED
) WITH (
  'connector' = 'jdbc',
  'url' = 'jdbc:mysql://127.0.0.1:3307/rt?useSSL=false&serverTimezone=Asia/Shanghai',
  'table-name' = 'rt_order_cdc',
  'username' = 'root',
  'password' = '',
  'sink.buffer-flush.max-rows' = '200',
  'sink.buffer-flush.interval' = '1s'
);

INSERT INTO rt_order_cdc
SELECT order_id, order_num, shop_id, merchant_id, order_status, refund_status,
       goods_amount, post_fee, amount, payment, order_time, province, city, op_ts
FROM kafka_orders_detail
WHERE order_id IS NOT NULL;
