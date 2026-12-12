-- 40 ADS 层：面向报表/看板的宽表指标
DROP TABLE IF EXISTS ads.ads_gmv_day;
CREATE TABLE ads.ads_gmv_day (
  stat_date DATE PRIMARY KEY, order_cnt INT, pay_order_cnt INT, gmv DOUBLE, aov DOUBLE,
  discount_amount DOUBLE, refund_amount DOUBLE, ma7_gmv DOUBLE, dod_rate DOUBLE COMMENT '环比',
  updated_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日 GMV 看板';

DROP TABLE IF EXISTS ads.ads_sku_turnover;
CREATE TABLE ads.ads_sku_turnover (
  stat_date DATE NOT NULL, sku_id BIGINT NOT NULL, goods_name VARCHAR(60), category_l2 VARCHAR(30),
  sales_qty_30d INT, avg_inv_qty DOUBLE, inv_amount DOUBLE,
  turnover_days DOUBLE COMMENT '库存周转天数=平均库存/日均销量',
  is_slow_move TINYINT COMMENT '1=滞销(30天动销<=1)',
  updated_at DATETIME,
  PRIMARY KEY (stat_date, sku_id), KEY idx_turn_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='SKU 库存周转';

DROP TABLE IF EXISTS ads.ads_fulfill_sla;
CREATE TABLE ads.ads_fulfill_sla (
  stat_date DATE NOT NULL, shop_id BIGINT NOT NULL, shop_name VARCHAR(50),
  ship_cnt INT, within_24h_rate DOUBLE, within_48h_rate DOUBLE, overtime_cnt INT,
  avg_ship_hours DOUBLE, updated_at DATETIME,
  PRIMARY KEY (stat_date, shop_id), KEY idx_sla_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='履约 SLA';

DROP TABLE IF EXISTS ads.ads_supplier_score;
CREATE TABLE ads.ads_supplier_score (
  stat_date DATE NOT NULL, supplier_id BIGINT NOT NULL, supplier_name VARCHAR(50),
  po_cnt INT, po_amount DOUBLE, ontime_rate DOUBLE, short_rate DOUBLE, avg_lead_days DOUBLE,
  score DOUBLE COMMENT '综合评分=准时率*60+到货率*40',
  updated_at DATETIME,
  PRIMARY KEY (stat_date, supplier_id), KEY idx_sup_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='供应商评分';

DROP TABLE IF EXISTS ads.ads_shop_profit;
CREATE TABLE ads.ads_shop_profit (
  stat_date DATE NOT NULL, shop_id BIGINT NOT NULL,
  sales_amount DOUBLE, total_cost DOUBLE, profit DOUBLE, profit_rate DOUBLE,
  ma7_profit DOUBLE, updated_at DATETIME,
  PRIMARY KEY (stat_date, shop_id), KEY idx_pf_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='店铺利润';

DROP TABLE IF EXISTS ads.ads_category_contribution;
CREATE TABLE ads.ads_category_contribution (
  stat_date DATE NOT NULL, category_l1 VARCHAR(30) NOT NULL,
  gmv DOUBLE, qty INT, gmv_share DOUBLE, updated_at DATETIME,
  PRIMARY KEY (stat_date, category_l1), KEY idx_catc_date (stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品类贡献度';
