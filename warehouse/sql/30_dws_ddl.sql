-- 30 DWS 层：轻度汇总，按 日 × 维度 打宽，供 ADS 复用
DROP TABLE IF EXISTS dws.dws_sales_day_sku;
CREATE TABLE dws.dws_sales_day_sku (
  stat_date DATE NOT NULL, sku_id BIGINT NOT NULL, goods_id BIGINT,
  category_id BIGINT, category_l1 VARCHAR(30), category_l2 VARCHAR(30), shop_id BIGINT,
  order_cnt INT, item_cnt INT, quantity INT, gmv DOUBLE, refund_qty INT, refund_amount DOUBLE,
  PRIMARY KEY (stat_date, sku_id, shop_id),
  KEY idx_dws_sku_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×SKU×店铺 销售汇总';

DROP TABLE IF EXISTS dws.dws_sales_day_shop;
CREATE TABLE dws.dws_sales_day_shop (
  stat_date DATE NOT NULL, shop_id BIGINT NOT NULL, shop_name VARCHAR(50),
  order_cnt INT, pay_order_cnt INT, goods_amount DOUBLE, gmv DOUBLE, aov DOUBLE,
  item_qty INT, refund_order_cnt INT,
  PRIMARY KEY (stat_date, shop_id), KEY idx_dws_shop_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×店铺 销售汇总';

DROP TABLE IF EXISTS dws.dws_sales_day_category;
CREATE TABLE dws.dws_sales_day_category (
  stat_date DATE NOT NULL, category_l1 VARCHAR(30) NOT NULL, category_l2 VARCHAR(30) NOT NULL,
  item_cnt INT, quantity INT, gmv DOUBLE,
  PRIMARY KEY (stat_date, category_l1, category_l2), KEY idx_dws_cat_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×类目 销售汇总';

DROP TABLE IF EXISTS dws.dws_sales_day_region;
CREATE TABLE dws.dws_sales_day_region (
  stat_date DATE NOT NULL, province VARCHAR(50) NOT NULL,
  order_cnt INT, gmv DOUBLE,
  PRIMARY KEY (stat_date, province), KEY idx_dws_region_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×省份 销售汇总';

DROP TABLE IF EXISTS dws.dws_inv_day_sku;
CREATE TABLE dws.dws_inv_day_sku (
  stat_date DATE NOT NULL, sku_id BIGINT NOT NULL, warehouse_id BIGINT NOT NULL,
  open_qty INT, in_qty INT, out_qty INT, close_qty INT, in_amount DOUBLE, out_amount DOUBLE,
  PRIMARY KEY (stat_date, sku_id, warehouse_id), KEY idx_dws_inv_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×SKU×仓 库存快照';

DROP TABLE IF EXISTS dws.dws_fulfill_day;
CREATE TABLE dws.dws_fulfill_day (
  stat_date DATE NOT NULL, shop_id BIGINT NOT NULL,
  ship_cnt INT, qty INT, avg_ship_hours DOUBLE,
  within_24h_cnt INT, within_48h_cnt INT, overtime_cnt INT,
  PRIMARY KEY (stat_date, shop_id), KEY idx_dws_ff_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×店铺 履约汇总';

DROP TABLE IF EXISTS dws.dws_purchase_day_supplier;
CREATE TABLE dws.dws_purchase_day_supplier (
  stat_date DATE NOT NULL, supplier_id BIGINT NOT NULL, supplier_name VARCHAR(50),
  po_cnt INT, po_amount DOUBLE, in_qty BIGINT, ontime_cnt INT, short_cnt INT,
  PRIMARY KEY (stat_date, supplier_id), KEY idx_dws_po_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×供应商 采购汇总';

DROP TABLE IF EXISTS dws.dws_profit_day_shop;
CREATE TABLE dws.dws_profit_day_shop (
  stat_date DATE NOT NULL, shop_id BIGINT NOT NULL,
  order_cnt INT, sales_amount DOUBLE, total_cost DOUBLE, profit DOUBLE, profit_rate DOUBLE,
  PRIMARY KEY (stat_date, shop_id), KEY idx_dws_pf_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日×店铺 利润汇总';
