-- 20 DWD 层：清洗、拉平、维度对齐、口径统一
-- 命名规范：dim_ 维度 / dwd_ 明细事实

DROP TABLE IF EXISTS dwd.dim_date;
CREATE TABLE dwd.dim_date (
  dt DATE PRIMARY KEY, year INT, quarter INT, month INT, day INT, weekday INT,
  weekday_name VARCHAR(8), week_of_year INT, is_weekend TINYINT, month_name VARCHAR(12),
  is_promo TINYINT COMMENT '1=大促（618/双11/双12）'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日期维';

DROP TABLE IF EXISTS dwd.dim_category;
CREATE TABLE dwd.dim_category (
  category_id BIGINT PRIMARY KEY, category_name VARCHAR(30), parent_id BIGINT,
  category_l1 VARCHAR(30), category_l1_id BIGINT, level TINYINT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='类目维（拉平两级）';

DROP TABLE IF EXISTS dwd.dim_goods;
CREATE TABLE dwd.dim_goods (
  goods_key BIGINT AUTO_INCREMENT PRIMARY KEY,
  goods_id BIGINT NOT NULL, goods_name VARCHAR(60), goods_num VARCHAR(50),
  category_id BIGINT, category_l1 VARCHAR(30), category_l2 VARCHAR(30),
  supplier_id BIGINT, supplier_name VARCHAR(50), ship_type INT, ship_type_name VARCHAR(20),
  pur_price DOUBLE, retail_price DOUBLE, status TINYINT,
  version INT NOT NULL DEFAULT 1, effective_from DATE NOT NULL, effective_to DATE NULL,
  is_current TINYINT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_goods_ver (goods_id, version), KEY idx_current (goods_id, is_current)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商品维 SCD2';

DROP TABLE IF EXISTS dwd.dim_sku;
CREATE TABLE dwd.dim_sku (
  sku_id BIGINT PRIMARY KEY, goods_id BIGINT, sku_code VARCHAR(100), sku_name VARCHAR(100),
  goods_name VARCHAR(60), goods_num VARCHAR(50), category_id BIGINT, category_l1 VARCHAR(30), category_l2 VARCHAR(30),
  supplier_id BIGINT, pur_price DOUBLE, retail_price DOUBLE, ship_type INT, ship_type_name VARCHAR(20)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='SKU 维';

DROP TABLE IF EXISTS dwd.dim_shop;
CREATE TABLE dwd.dim_shop (
  shop_id BIGINT PRIMARY KEY, shop_name VARCHAR(50), shop_type INT, merchant_id BIGINT, status INT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='店铺维';

DROP TABLE IF EXISTS dwd.dim_warehouse;
CREATE TABLE dwd.dim_warehouse (
  warehouse_id BIGINT PRIMARY KEY, warehouse_no VARCHAR(55), warehouse_name VARCHAR(255),
  province VARCHAR(15), city VARCHAR(15)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='仓库维';

DROP TABLE IF EXISTS dwd.dim_supplier;
CREATE TABLE dwd.dim_supplier (
  supplier_id BIGINT PRIMARY KEY, supplier_name VARCHAR(50), supplier_no VARCHAR(18), tax_rate DOUBLE, disable TINYINT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商维';

DROP TABLE IF EXISTS dwd.dwd_sales_order;
CREATE TABLE dwd.dwd_sales_order (
  order_id BIGINT PRIMARY KEY, order_num VARCHAR(50), shop_id BIGINT, shop_name VARCHAR(50),
  merchant_id BIGINT, order_status INT, status_name VARCHAR(16), is_valid TINYINT COMMENT '1=计入销售(非取消/未支付)',
  refund_status INT, is_refund TINYINT,
  goods_amount DOUBLE, post_fee DOUBLE, amount DOUBLE, payment DOUBLE,
  discount_amount DOUBLE COMMENT '商家优惠+平台优惠',
  province VARCHAR(50), city VARCHAR(50), ship_type INT,
  order_date DATE, order_time DATETIME, ship_date DATE, ship_time DATETIME,
  ship_hours DOUBLE COMMENT '下单到发货小时数',
  create_time DATETIME, etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售订单明细事实';
CREATE INDEX idx_so_date ON dwd.dwd_sales_order (order_date);
CREATE INDEX idx_so_shop ON dwd.dwd_sales_order (shop_id, order_date);

DROP TABLE IF EXISTS dwd.dwd_sales_order_item;
CREATE TABLE dwd.dwd_sales_order_item (
  item_id BIGINT PRIMARY KEY, order_id BIGINT, order_num VARCHAR(50), shop_id BIGINT,
  sku_id BIGINT, goods_id BIGINT, category_id BIGINT, category_l1 VARCHAR(30), category_l2 VARCHAR(30),
  order_status INT, is_valid TINYINT, quantity INT, goods_price DOUBLE, item_amount DOUBLE, payment DOUBLE,
  refund_count INT, is_refund TINYINT, order_date DATE, etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售订单商品明细事实';
CREATE INDEX idx_soi_date ON dwd.dwd_sales_order_item (order_date);
CREATE INDEX idx_soi_sku ON dwd.dwd_sales_order_item (sku_id, order_date);

DROP TABLE IF EXISTS dwd.dwd_purchase_order;
CREATE TABLE dwd.dwd_purchase_order (
  po_id BIGINT PRIMARY KEY, po_num VARCHAR(30), supplier_id BIGINT, supplier_name VARCHAR(50),
  warehouse_id BIGINT, warehouse_name VARCHAR(255), status TINYINT, status_name VARCHAR(16),
  order_amount DECIMAL(10,2), ship_amount DECIMAL(6,2),
  order_date DATE, delivery_date DATE, receive_date DATE,
  lead_days INT COMMENT '下单到供应商发货天数', receive_days INT COMMENT '下单到收货天数',
  is_ontime TINYINT COMMENT '是否在 7 天内到货', etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='采购订单事实';
CREATE INDEX idx_po_date ON dwd.dwd_purchase_order (order_date);

DROP TABLE IF EXISTS dwd.dwd_purchase_order_item;
CREATE TABLE dwd.dwd_purchase_order_item (
  id BIGINT PRIMARY KEY, po_id BIGINT, po_num VARCHAR(30), supplier_id BIGINT, warehouse_id BIGINT,
  goods_id BIGINT, sku_id BIGINT, price DECIMAL(8,2), quantity BIGINT, in_qty BIGINT, amount DOUBLE,
  fill_rate DOUBLE COMMENT '入库数量/采购数量', is_short TINYINT, order_date DATE, etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='采购明细事实';
CREATE INDEX idx_poi_date ON dwd.dwd_purchase_order_item (order_date);

DROP TABLE IF EXISTS dwd.dwd_inventory_flow;
CREATE TABLE dwd.dwd_inventory_flow (
  op_id BIGINT PRIMARY KEY, sku_id BIGINT, goods_id BIGINT, warehouse_id BIGINT,
  direction TINYINT COMMENT '1=入库 2=出库', biz_type INT, biz_type_name VARCHAR(20),
  quantity INT, price DOUBLE, amount DOUBLE,
  biz_id BIGINT, biz_num VARCHAR(50), op_date DATE, op_time DATETIME, etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库存流水事实';
CREATE INDEX idx_if_date ON dwd.dwd_inventory_flow (op_date);
CREATE INDEX idx_if_sku ON dwd.dwd_inventory_flow (sku_id, op_date);

DROP TABLE IF EXISTS dwd.dwd_fulfillment;
CREATE TABLE dwd.dwd_fulfillment (
  shipment_id BIGINT PRIMARY KEY, order_id BIGINT, order_num VARCHAR(100), shop_id BIGINT,
  ship_company VARCHAR(20), ship_code VARCHAR(50), ship_fee DECIMAL(6,2), quantity INT,
  order_date DATE, ship_date DATE, ship_hours DOUBLE, is_within_24h TINYINT, is_within_48h TINYINT,
  etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='履约（发货）事实';
CREATE INDEX idx_ff_date ON dwd.dwd_fulfillment (ship_date);

DROP TABLE IF EXISTS dwd.dwd_order_profit;
CREATE TABLE dwd.dwd_order_profit (
  settlement_id BIGINT PRIMARY KEY, settlement_no VARCHAR(32), order_id BIGINT, order_no VARCHAR(64), shop_id BIGINT,
  sales_amount DECIMAL(12,2), purchase_cost DECIMAL(12,2), shipping_fee DECIMAL(12,2),
  platform_fee DECIMAL(12,2), marketing_fee DECIMAL(12,2), other_fee DECIMAL(12,2),
  total_cost DECIMAL(12,2), profit DECIMAL(12,2), profit_rate DECIMAL(5,2),
  settle_date DATE, etl_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单利润事实';
CREATE INDEX idx_op_date ON dwd.dwd_order_profit (settle_date);
