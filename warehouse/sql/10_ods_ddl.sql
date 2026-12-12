-- 10 ODS 层：贴源落地，只做类型规整与批次标记，不做业务加工
DROP TABLE IF EXISTS ods.ods_merchant;
CREATE TABLE ods.ods_merchant (
  id BIGINT PRIMARY KEY, login_name VARCHAR(60), name VARCHAR(255), number VARCHAR(30),
  status CHAR(1), _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户';

DROP TABLE IF EXISTS ods.ods_shop;
CREATE TABLE ods.ods_shop (
  id BIGINT PRIMARY KEY, name VARCHAR(50), type INT, merchant_id BIGINT, status INT,
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='店铺';

DROP TABLE IF EXISTS ods.ods_warehouse;
CREATE TABLE ods.ods_warehouse (
  id BIGINT PRIMARY KEY, warehouse_no VARCHAR(55), warehouse_name VARCHAR(255), type VARCHAR(15),
  province VARCHAR(15), city VARCHAR(15), merchant_id BIGINT,
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='仓库';

DROP TABLE IF EXISTS ods.ods_supplier;
CREATE TABLE ods.ods_supplier (
  id BIGINT PRIMARY KEY, name VARCHAR(50), number VARCHAR(18), tax_rate DOUBLE,
  link_man VARCHAR(10), province VARCHAR(20), city VARCHAR(20), disable TINYINT,
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商';

DROP TABLE IF EXISTS ods.ods_goods_category;
CREATE TABLE ods.ods_goods_category (
  id BIGINT PRIMARY KEY, number VARCHAR(30), name VARCHAR(20), parent_id BIGINT, path VARCHAR(60),
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商品类目';

DROP TABLE IF EXISTS ods.ods_goods;
CREATE TABLE ods.ods_goods (
  id BIGINT PRIMARY KEY, name VARCHAR(60), goods_num VARCHAR(50), category_id BIGINT, status TINYINT,
  pur_price DOUBLE, retail_price DOUBLE, unit_cost DOUBLE, supplier_id BIGINT, ship_type INT,
  merchant_id BIGINT, low_qty INT, high_qty INT, create_time DATETIME,
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商品 SPU';

DROP TABLE IF EXISTS ods.ods_goods_sku;
CREATE TABLE ods.ods_goods_sku (
  id BIGINT PRIMARY KEY, goods_id BIGINT, goods_num VARCHAR(255), sku_code VARCHAR(100), sku_name VARCHAR(100),
  pur_price DOUBLE, retail_price DOUBLE, unit_cost DOUBLE, status TINYINT, merchant_id BIGINT, ship_type INT,
  _batch_id BIGINT, _extract_time DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商品 SKU';

DROP TABLE IF EXISTS ods.ods_sales_order;
CREATE TABLE ods.ods_sales_order (
  id BIGINT PRIMARY KEY, order_num VARCHAR(50), shop_id BIGINT, merchant_id BIGINT,
  order_status INT, refund_status INT,
  goods_amount DOUBLE, post_fee DOUBLE, amount DOUBLE, payment DOUBLE,
  seller_discount DOUBLE, platform_discount DOUBLE,
  province VARCHAR(50), city VARCHAR(50), town VARCHAR(50),
  order_time DATETIME, ship_type INT, shipping_time DATETIME,
  shipping_number VARCHAR(50), shipping_company VARCHAR(100),
  create_time DATETIME, update_time DATETIME,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date), KEY idx_order_time (order_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售订单 ODS';

DROP TABLE IF EXISTS ods.ods_sales_order_item;
CREATE TABLE ods.ods_sales_order_item (
  id BIGINT PRIMARY KEY, order_id BIGINT, order_num VARCHAR(100),
  goods_id BIGINT, goods_sku_id BIGINT, goods_num VARCHAR(35), sku_num VARCHAR(100),
  goods_title VARCHAR(100), goods_spec VARCHAR(500),
  goods_price DOUBLE, item_amount DOUBLE, payment DOUBLE, quantity INT,
  refund_count INT, refund_status INT, order_status INT,
  shop_id BIGINT, merchant_id BIGINT, create_time DATETIME,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date), KEY idx_order (order_id), KEY idx_sku (goods_sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='销售订单明细 ODS';

DROP TABLE IF EXISTS ods.ods_purchase_order;
CREATE TABLE ods.ods_purchase_order (
  id BIGINT PRIMARY KEY, supplier_id BIGINT, order_num VARCHAR(30), order_date DATE, order_time DATETIME,
  order_amount DECIMAL(10,2), ship_amount DECIMAL(6,2), status TINYINT,
  supplier_delivery_time DATETIME, received_time DATETIME, stock_in_time DATETIME,
  merchant_id BIGINT, warehouse_id BIGINT,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='采购订单 ODS';

DROP TABLE IF EXISTS ods.ods_purchase_order_item;
CREATE TABLE ods.ods_purchase_order_item (
  id BIGINT PRIMARY KEY, order_id BIGINT, order_num VARCHAR(30), goods_id BIGINT, goods_num VARCHAR(20),
  spec_num VARCHAR(55), price DECIMAL(8,2), quantity BIGINT, inQty BIGINT, amount DOUBLE,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date), KEY idx_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='采购订单明细 ODS';

DROP TABLE IF EXISTS ods.ods_inventory_operation;
CREATE TABLE ods.ods_inventory_operation (
  id BIGINT PRIMARY KEY, goods_id BIGINT, sku_id BIGINT, sku_code VARCHAR(25), batch_num VARCHAR(25),
  type INT, quantity INT, price DOUBLE, biz_type INT, biz_id BIGINT, biz_num VARCHAR(50),
  status INT, warehouse_id BIGINT, create_time DATETIME,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date), KEY idx_sku (sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库存流水 ODS';

DROP TABLE IF EXISTS ods.ods_shipment;
CREATE TABLE ods.ods_shipment (
  id BIGINT PRIMARY KEY, shop_id BIGINT, order_id BIGINT, order_num VARCHAR(100), order_time DATETIME,
  ship_company VARCHAR(20), ship_company_code VARCHAR(20), ship_code VARCHAR(50),
  ship_fee DECIMAL(6,2), ship_time DATETIME, ship_status INT,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='发货单 ODS';

DROP TABLE IF EXISTS ods.ods_shipment_item;
CREATE TABLE ods.ods_shipment_item (
  id BIGINT PRIMARY KEY, shipment_id BIGINT, order_id BIGINT, order_num VARCHAR(100),
  order_item_id BIGINT, erp_goods_id BIGINT, erp_sku_id BIGINT, quantity INT, create_time DATETIME,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='发货明细 ODS';

DROP TABLE IF EXISTS ods.ods_settlement;
CREATE TABLE ods.ods_settlement (
  id BIGINT PRIMARY KEY, settlement_no VARCHAR(32), merchant_id BIGINT, shop_id BIGINT,
  order_id BIGINT, order_no VARCHAR(64),
  sales_amount DECIMAL(12,2), purchase_cost DECIMAL(12,2), shipping_fee DECIMAL(12,2),
  platform_fee DECIMAL(12,2), marketing_fee DECIMAL(12,2), other_fee DECIMAL(12,2),
  total_cost DECIMAL(12,2), profit DECIMAL(12,2), profit_rate DECIMAL(5,2), status INT, create_time DATETIME,
  _biz_date DATE, _batch_id BIGINT, _extract_time DATETIME,
  KEY idx_biz_date (_biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单结算 ODS';
