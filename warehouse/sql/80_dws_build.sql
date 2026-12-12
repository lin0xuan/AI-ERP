-- 80 DWS 构建（窗口内先删后插）
-- 变量：@win_start、@win_end

DELETE FROM dws.dws_sales_day_sku WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_sales_day_sku
SELECT i.order_date, i.sku_id, MAX(i.goods_id), MAX(i.category_id), MAX(i.category_l1), MAX(i.category_l2),
       i.shop_id, COUNT(DISTINCT i.order_id), COUNT(*), SUM(i.quantity),
       ROUND(SUM(i.payment), 2),
       SUM(CASE WHEN i.is_refund = 1 THEN i.quantity ELSE 0 END),
       ROUND(SUM(CASE WHEN i.is_refund = 1 THEN i.payment ELSE 0 END), 2)
FROM dwd.dwd_sales_order_item i
WHERE i.is_valid = 1 AND i.order_date BETWEEN @win_start AND @win_end
GROUP BY i.order_date, i.sku_id, i.shop_id;

DELETE FROM dws.dws_sales_day_shop WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_sales_day_shop
SELECT o.order_date, o.shop_id, MAX(o.shop_name),
       COUNT(*),
       SUM(CASE WHEN o.payment > 0 THEN 1 ELSE 0 END),
       ROUND(SUM(o.goods_amount), 2), ROUND(SUM(o.payment), 2),
       ROUND(SUM(o.payment) / COUNT(*), 2),
       COALESCE(SUM(it.qty), 0),
       SUM(CASE WHEN o.refund_status IN (3, 4) THEN 1 ELSE 0 END)
FROM dwd.dwd_sales_order o
LEFT JOIN (SELECT order_id, SUM(quantity) qty FROM dwd.dwd_sales_order_item WHERE is_valid = 1 GROUP BY order_id) it
       ON it.order_id = o.order_id
WHERE o.is_valid = 1 AND o.order_date BETWEEN @win_start AND @win_end
GROUP BY o.order_date, o.shop_id;

DELETE FROM dws.dws_sales_day_category WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_sales_day_category
SELECT i.order_date, COALESCE(i.category_l1, '未知'), COALESCE(i.category_l2, '未知'),
       COUNT(*), SUM(i.quantity), ROUND(SUM(i.payment), 2)
FROM dwd.dwd_sales_order_item i
WHERE i.is_valid = 1 AND i.order_date BETWEEN @win_start AND @win_end
GROUP BY i.order_date, COALESCE(i.category_l1, '未知'), COALESCE(i.category_l2, '未知');

DELETE FROM dws.dws_sales_day_region WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_sales_day_region
SELECT o.order_date, COALESCE(o.province, '未知'), COUNT(*), ROUND(SUM(o.payment), 2)
FROM dwd.dwd_sales_order o
WHERE o.is_valid = 1 AND o.order_date BETWEEN @win_start AND @win_end
GROUP BY o.order_date, COALESCE(o.province, '未知');

DELETE FROM dws.dws_fulfill_day WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_fulfill_day
SELECT f.ship_date, f.shop_id, COUNT(*), SUM(f.quantity),
       ROUND(AVG(f.ship_hours), 2), SUM(f.is_within_24h), SUM(f.is_within_48h),
       SUM(CASE WHEN f.ship_hours > 48 THEN 1 ELSE 0 END)
FROM dwd.dwd_fulfillment f
WHERE f.ship_date BETWEEN @win_start AND @win_end
GROUP BY f.ship_date, f.shop_id;

DELETE FROM dws.dws_purchase_day_supplier WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_purchase_day_supplier
SELECT p.order_date, p.supplier_id, MAX(p.supplier_name), COUNT(*), ROUND(SUM(p.order_amount), 2),
       COALESCE(SUM(i.in_qty), 0), SUM(p.is_ontime),
       COALESCE(SUM(i.is_short), 0)
FROM dwd.dwd_purchase_order p
LEFT JOIN dwd.dwd_purchase_order_item i ON i.po_id = p.po_id
WHERE p.order_date BETWEEN @win_start AND @win_end
GROUP BY p.order_date, p.supplier_id;

DELETE FROM dws.dws_profit_day_shop WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_profit_day_shop
SELECT f.settle_date, f.shop_id, COUNT(*), ROUND(SUM(f.sales_amount), 2),
       ROUND(SUM(f.total_cost), 2), ROUND(SUM(f.profit), 2),
       ROUND(SUM(f.profit) / NULLIF(SUM(f.sales_amount), 0) * 100, 2)
FROM dwd.dwd_order_profit f
WHERE f.settle_date BETWEEN @win_start AND @win_end
GROUP BY f.settle_date, f.shop_id;

-- 库存快照：期末 = 期初 + 当日入库 - 当日出库；期初取窗口首日前累计
DELETE FROM dws.dws_inv_day_sku WHERE stat_date BETWEEN @win_start AND @win_end;
INSERT INTO dws.dws_inv_day_sku
WITH base AS (
  SELECT sku_id, warehouse_id, SUM(CASE WHEN direction = 1 THEN quantity ELSE -quantity END) AS base_qty
  FROM dwd.dwd_inventory_flow
  WHERE op_date < @win_start
  GROUP BY sku_id, warehouse_id
),
flow AS (
  SELECT sku_id, warehouse_id, op_date,
         SUM(CASE WHEN direction = 1 THEN quantity ELSE 0 END) AS in_qty,
         SUM(CASE WHEN direction = 2 THEN quantity ELSE 0 END) AS out_qty,
         SUM(CASE WHEN direction = 1 THEN amount ELSE 0 END) AS in_amt,
         SUM(CASE WHEN direction = 2 THEN amount ELSE 0 END) AS out_amt
  FROM dwd.dwd_inventory_flow
  WHERE op_date BETWEEN @win_start AND @win_end
  GROUP BY sku_id, warehouse_id, op_date
),
pairs AS (
  -- 窗口内无流水的 SKU 也要补快照，否则增量重算会把它们的库存行删掉（与全量结果漂移）
  SELECT sku_id, warehouse_id FROM dws.dws_inv_day_sku WHERE stat_date = DATE_SUB(@win_start, INTERVAL 1 DAY)
  UNION
  SELECT DISTINCT sku_id, warehouse_id FROM flow
),
dts AS (
  SELECT dt FROM dwd.dim_date WHERE dt BETWEEN @win_start AND @win_end
),
grid AS (
  SELECT p.sku_id, p.warehouse_id, d.dt AS stat_date FROM pairs p CROSS JOIN dts d
),
cal AS (
  SELECT g.sku_id, g.warehouse_id, g.stat_date,
         COALESCE(b.base_qty, 0)
         + COALESCE(SUM(COALESCE(f.in_qty, 0) - COALESCE(f.out_qty, 0)) OVER (
             PARTITION BY g.sku_id, g.warehouse_id ORDER BY g.stat_date
             ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW), 0) AS close_qty,
         COALESCE(f.in_qty, 0) AS in_qty, COALESCE(f.out_qty, 0) AS out_qty,
         COALESCE(f.in_amt, 0) AS in_amt, COALESCE(f.out_amt, 0) AS out_amt
  FROM grid g
  LEFT JOIN flow f ON f.sku_id = g.sku_id AND f.warehouse_id = g.warehouse_id AND f.op_date = g.stat_date
  LEFT JOIN base b ON b.sku_id = g.sku_id AND b.warehouse_id = g.warehouse_id
)
SELECT stat_date, sku_id, warehouse_id,
       close_qty - in_qty + out_qty, in_qty, out_qty, close_qty,
       ROUND(in_amt, 2), ROUND(out_amt, 2)
FROM cal;
