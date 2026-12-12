-- Job 1：MySQL binlog -> Kafka（Flink CDC 作为流式 ODS，Kafka 做可回放缓冲）
SET 'parallelism.default' = '1';
SET 'execution.checkpointing.interval' = '10s';

CREATE TABLE cdc_sales_order (
  id            BIGINT,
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
  PRIMARY KEY (id) NOT ENFORCED
) WITH (
  'connector'     = 'mysql-cdc',
  'hostname'      = '127.0.0.1',
  'port'          = '3307',
  'username'      = 'root',
  'password'      = '',
  'database-name' = 'erp_src',
  'table-name'    = 'erp_sales_order',
  'scan.startup.mode'   = 'latest-offset',
  'server-id'     = '5401-5404',
  'server-time-zone' = 'Asia/Shanghai'
);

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
  PRIMARY KEY (order_id) NOT ENFORCED
) WITH (
  'connector' = 'kafka',
  'topic' = 'erp.cdc.sales_order',
  'properties.bootstrap.servers' = '127.0.0.1:9092',
  'format' = 'debezium-json',
  'debezium-json.schema-include' = 'false'
);

INSERT INTO kafka_sales_order
SELECT id, order_num, shop_id, merchant_id, order_status, refund_status,
       goods_amount, post_fee, amount, payment, order_time, province, city
FROM cdc_sales_order;
