-- 90 ADS 构建（窗口内重算，含 7 日移动平均与 30 日滚动指标）
-- 变量：@win_start、@win_end、@now

-- 日 GMV 看板
DELETE FROM ads.ads_gmv_day WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_gmv_day
WITH d AS (
  SELECT o.order_date AS stat_date, COUNT(*) AS order_cnt,
         SUM(CASE WHEN o.payment > 0 THEN 1 ELSE 0 END) AS pay_order_cnt,
         SUM(o.payment) AS gmv, SUM(o.discount_amount) AS disc,
         SUM(CASE WHEN o.refund_status IN (3, 4) THEN o.payment ELSE 0 END) AS refund_amt
  FROM dwd.dwd_sales_order o
  WHERE o.is_valid = 1 AND o.order_date BETWEEN @win_start AND @win_end
  GROUP BY o.order_date
),
hist AS (
  SELECT o.order_date AS stat_date, SUM(o.payment) AS gmv
  FROM dwd.dwd_sales_order o
  WHERE o.is_valid = 1 AND o.order_date BETWEEN DATE_SUB(@win_start, INTERVAL 8 DAY) AND @win_end
  GROUP BY o.order_date
),
ma AS (
  SELECT stat_date,
         AVG(gmv) OVER (ORDER BY stat_date RANGE BETWEEN INTERVAL 6 DAY PRECEDING AND CURRENT ROW) AS ma7
  FROM hist
),
dod AS (
  SELECT stat_date,
         (gmv - LAG(gmv) OVER (ORDER BY stat_date)) / NULLIF(LAG(gmv) OVER (ORDER BY stat_date), 0) * 100 AS rate
  FROM hist
)
SELECT d.stat_date, d.order_cnt, d.pay_order_cnt, ROUND(d.gmv, 2),
       ROUND(d.gmv / NULLIF(d.order_cnt, 0), 2),
       ROUND(d.disc, 2), ROUND(d.refund_amt, 2),
       ROUND(ma.ma7, 2), ROUND(dod.rate, 2), @now
FROM d
LEFT JOIN ma ON ma.stat_date = d.stat_date
LEFT JOIN dod ON dod.stat_date = d.stat_date;

-- SKU 库存周转（30 日滚动）
DELETE FROM ads.ads_sku_turnover WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_sku_turnover
WITH s AS (
  SELECT s.stat_date, s.sku_id, SUM(s.quantity) AS qty30
  FROM dws.dws_sales_day_sku s
  WHERE s.stat_date BETWEEN DATE_SUB(@win_start, INTERVAL 29 DAY) AND @win_end
  GROUP BY s.stat_date, s.sku_id
),
inv AS (
  SELECT i.stat_date, i.sku_id, AVG(i.close_qty) AS avg_inv
  FROM dws.dws_inv_day_sku i
  WHERE i.stat_date BETWEEN DATE_SUB(@win_start, INTERVAL 29 DAY) AND @win_end
  GROUP BY i.stat_date, i.sku_id
),
roll_s AS (
  SELECT stat_date, sku_id,
         SUM(qty30) OVER (PARTITION BY sku_id ORDER BY stat_date
                          RANGE BETWEEN INTERVAL 29 DAY PRECEDING AND CURRENT ROW) AS qty_30d
  FROM s
),
roll_i AS (
  SELECT stat_date, sku_id,
         AVG(avg_inv) OVER (PARTITION BY sku_id ORDER BY stat_date
                            RANGE BETWEEN INTERVAL 29 DAY PRECEDING AND CURRENT ROW) AS avg_inv_30d
  FROM inv
)
SELECT rs.stat_date, rs.sku_id, k.goods_name, k.category_l2,
       COALESCE(rs.qty_30d, 0),
       ROUND(COALESCE(ri.avg_inv_30d, 0), 2),
       ROUND(COALESCE(ri.avg_inv_30d, 0) * COALESCE(k.pur_price, 0), 2),
       CASE WHEN COALESCE(rs.qty_30d, 0) = 0 THEN NULL
            ELSE ROUND(COALESCE(ri.avg_inv_30d, 0) / (rs.qty_30d / 30.0), 2) END,
       CASE WHEN COALESCE(rs.qty_30d, 0) <= 1 THEN 1 ELSE 0 END,
       @now
FROM roll_s rs
LEFT JOIN roll_i ri ON ri.stat_date = rs.stat_date AND ri.sku_id = rs.sku_id
LEFT JOIN dwd.dim_sku k ON k.sku_id = rs.sku_id
WHERE rs.stat_date BETWEEN @win_start AND @win_end;

-- 履约 SLA
DELETE FROM ads.ads_fulfill_sla WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_fulfill_sla
SELECT f.stat_date, f.shop_id, MAX(m.shop_name),
       SUM(f.ship_cnt),
       ROUND(SUM(f.within_24h_cnt) / NULLIF(SUM(f.ship_cnt), 0) * 100, 2),
       ROUND(SUM(f.within_48h_cnt) / NULLIF(SUM(f.ship_cnt), 0) * 100, 2),
       SUM(f.overtime_cnt),
       ROUND(AVG(f.avg_ship_hours), 2), @now
FROM dws.dws_fulfill_day f
LEFT JOIN dwd.dim_shop m ON m.shop_id = f.shop_id
WHERE f.stat_date BETWEEN @win_start AND @win_end
GROUP BY f.stat_date, f.shop_id;

-- 供应商评分（30 日滚动）
DELETE FROM ads.ads_supplier_score WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_supplier_score
WITH po AS (
  SELECT order_date AS stat_date, supplier_id, MAX(supplier_name) AS supplier_name,
         COUNT(*) AS po_cnt, SUM(order_amount) AS po_amount,
         SUM(is_ontime) AS ontime_cnt,
         SUM(COALESCE(lead_days, 0)) AS lead_sum,
         SUM(CASE WHEN lead_days IS NULL THEN 0 ELSE 1 END) AS lead_cnt
  FROM dwd.dwd_purchase_order
  WHERE order_date BETWEEN DATE_SUB(@win_start, INTERVAL 29 DAY) AND @win_end
  GROUP BY order_date, supplier_id
),
sh AS (
  SELECT order_date AS stat_date, supplier_id, SUM(is_short) AS short_cnt
  FROM dwd.dwd_purchase_order_item
  WHERE order_date BETWEEN DATE_SUB(@win_start, INTERVAL 29 DAY) AND @win_end
  GROUP BY order_date, supplier_id
),
joined AS (
  SELECT p.stat_date, p.supplier_id, p.supplier_name, p.po_cnt, p.po_amount, p.ontime_cnt,
         p.lead_sum, p.lead_cnt, COALESCE(s.short_cnt, 0) AS short_cnt
  FROM po p
  LEFT JOIN sh s ON s.stat_date = p.stat_date AND s.supplier_id = p.supplier_id
),
roll AS (
  SELECT stat_date, supplier_id, supplier_name,
         SUM(po_cnt) OVER w AS po_cnt,
         SUM(po_amount) OVER w AS po_amount,
         SUM(ontime_cnt) OVER w AS ontime_cnt,
         SUM(short_cnt) OVER w AS short_cnt,
         SUM(lead_sum) OVER w AS lead_sum,
         SUM(lead_cnt) OVER w AS lead_cnt
  FROM joined
  WINDOW w AS (PARTITION BY supplier_id ORDER BY stat_date
               RANGE BETWEEN INTERVAL 29 DAY PRECEDING AND CURRENT ROW)
),
lead_avg AS (
  SELECT supplier_id, MAX(lead_cnt) AS lead_cnt, MAX(lead_sum) AS lead_sum FROM roll GROUP BY supplier_id
)
SELECT r.stat_date, r.supplier_id, r.supplier_name, r.po_cnt, ROUND(r.po_amount, 2),
       ROUND(r.ontime_cnt / NULLIF(r.po_cnt, 0) * 100, 2),
       ROUND(r.short_cnt / NULLIF(r.po_cnt, 0) * 100, 2),
       ROUND(r.lead_sum / NULLIF(r.lead_cnt, 0), 2),
       ROUND(r.ontime_cnt / NULLIF(r.po_cnt, 0) * 60 + (1 - r.short_cnt / NULLIF(r.po_cnt, 0)) * 40, 2),
       @now
FROM roll r
WHERE r.stat_date BETWEEN @win_start AND @win_end;

-- 店铺利润
DELETE FROM ads.ads_shop_profit WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_shop_profit
WITH pf AS (
  SELECT stat_date, shop_id, SUM(sales_amount) sales_amount, SUM(total_cost) total_cost,
         SUM(profit) profit
  FROM dws.dws_profit_day_shop
  WHERE stat_date BETWEEN DATE_SUB(@win_start, INTERVAL 6 DAY) AND @win_end
  GROUP BY stat_date, shop_id
)
SELECT stat_date, shop_id, ROUND(sales_amount, 2), ROUND(total_cost, 2), ROUND(profit, 2),
       ROUND(profit / NULLIF(sales_amount, 0) * 100, 2),
       ROUND(AVG(profit) OVER (PARTITION BY shop_id ORDER BY stat_date
                               RANGE BETWEEN INTERVAL 6 DAY PRECEDING AND CURRENT ROW), 2),
       @now
FROM pf
WHERE stat_date BETWEEN @win_start AND @win_end;

-- 品类贡献度
DELETE FROM ads.ads_category_contribution WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO ads.ads_category_contribution
WITH c AS (
  SELECT stat_date, category_l1, SUM(gmv) gmv, SUM(quantity) qty
  FROM dws.dws_sales_day_category
  WHERE stat_date BETWEEN @win_start AND @win_end
  GROUP BY stat_date, category_l1
),
t AS (
  SELECT stat_date, SUM(gmv) total FROM c GROUP BY stat_date
)
SELECT c.stat_date, c.category_l1, ROUND(c.gmv, 2), c.qty,
       ROUND(c.gmv / NULLIF(t.total, 0) * 100, 2), @now
FROM c JOIN t ON t.stat_date = c.stat_date;
