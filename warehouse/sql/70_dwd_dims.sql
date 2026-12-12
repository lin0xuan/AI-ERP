-- 70 DWD 维度构建（全量重建，幂等）
SET SESSION cte_max_recursion_depth = 10000;
TRUNCATE TABLE dwd.dim_category;
INSERT INTO dwd.dim_category (category_id, category_name, parent_id, category_l1, category_l1_id, level)
SELECT c.id, c.name, c.parent_id,
       COALESCE(p.name, c.name) AS category_l1,
       COALESCE(p.id, c.id) AS category_l1_id,
       CASE WHEN c.parent_id = 0 THEN 1 ELSE 2 END
FROM ods.ods_goods_category c
LEFT JOIN ods.ods_goods_category p ON p.id = c.parent_id;

TRUNCATE TABLE dwd.dim_shop;
INSERT INTO dwd.dim_shop
SELECT s.id, s.name, s.type, s.merchant_id, s.status FROM ods.ods_shop s;

TRUNCATE TABLE dwd.dim_warehouse;
INSERT INTO dwd.dim_warehouse
SELECT w.id, w.warehouse_no, w.warehouse_name, w.province, w.city FROM ods.ods_warehouse w;

TRUNCATE TABLE dwd.dim_supplier;
INSERT INTO dwd.dim_supplier
SELECT s.id, s.name, s.number, s.tax_rate, s.disable FROM ods.ods_supplier s;

TRUNCATE TABLE dwd.dim_sku;
INSERT INTO dwd.dim_sku
SELECT k.id, k.goods_id, k.sku_code, k.sku_name, g.name, k.goods_num,
       g.category_id, c.category_l1, c.category_name,
       g.supplier_id, k.pur_price, k.retail_price, k.ship_type,
       CASE WHEN k.ship_type = 20 THEN '供应商代发' ELSE '仓库发货' END
FROM ods.ods_goods_sku k
JOIN ods.ods_goods g ON g.id = k.goods_id
LEFT JOIN dwd.dim_category c ON c.category_id = g.category_id;

TRUNCATE TABLE dwd.dim_date;
INSERT INTO dwd.dim_date (dt, year, quarter, month, day, weekday, weekday_name, week_of_year,
                          is_weekend, month_name, is_promo)
WITH RECURSIVE seq AS (
  SELECT DATE('2024-01-01') AS d
  UNION ALL
  SELECT DATE_ADD(d, INTERVAL 1 DAY) FROM seq WHERE d < '2027-12-31'
)
SELECT d, YEAR(d), QUARTER(d), MONTH(d), DAY(d), WEEKDAY(d),
       ELT(WEEKDAY(d) + 1, '周一', '周二', '周三', '周四', '周五', '周六', '周日'),
       WEEK(d, 3),
       CASE WHEN WEEKDAY(d) >= 5 THEN 1 ELSE 0 END,
       CONCAT(MONTH(d), '月'),
       CASE WHEN (MONTH(d) = 6 AND DAY(d) = 18) OR (MONTH(d) = 11 AND DAY(d) = 11)
                 OR (MONTH(d) = 12 AND DAY(d) = 12) THEN 1 ELSE 0 END
FROM seq;
