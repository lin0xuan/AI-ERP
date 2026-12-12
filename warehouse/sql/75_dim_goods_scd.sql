-- 75 dim_goods SCD2 同步：当前快照与生效版本比对，有变化则关链并开新版本
-- 变量：@biz_date
DROP TEMPORARY TABLE IF EXISTS tmp_goods_changed;
CREATE TEMPORARY TABLE tmp_goods_changed AS
SELECT g.id AS goods_id, g.name, g.goods_num, g.category_id, c.category_l1, c.category_name AS category_l2,
       g.supplier_id, s.name AS supplier_name, g.ship_type,
       CASE WHEN g.ship_type = 20 THEN '供应商代发' ELSE '仓库发货' END AS ship_type_name,
       g.pur_price, g.retail_price, g.status
FROM ods.ods_goods g
LEFT JOIN dwd.dim_category c ON c.category_id = g.category_id
LEFT JOIN ods.ods_supplier s ON s.id = g.supplier_id;

-- 1) 关闭发生变化的当前版本
UPDATE dwd.dim_goods d
JOIN tmp_goods_changed t ON t.goods_id = d.goods_id
SET d.is_current = 0, d.effective_to = DATE_SUB(@biz_date, INTERVAL 1 DAY)
WHERE d.is_current = 1
  AND (NOT (d.goods_name <=> t.name) OR NOT (d.category_id <=> t.category_id)
       OR NOT (d.pur_price <=> t.pur_price) OR NOT (d.retail_price <=> t.retail_price)
       OR NOT (d.status <=> t.status) OR NOT (d.supplier_id <=> t.supplier_id)
       OR NOT (d.ship_type <=> t.ship_type));

-- 2) 为「无当前版本」的商品开新版本（含首次进入与刚被关链的）
INSERT INTO dwd.dim_goods (goods_id, goods_name, goods_num, category_id, category_l1, category_l2,
                           supplier_id, supplier_name, ship_type, ship_type_name, pur_price, retail_price,
                           status, version, effective_from, effective_to, is_current)
SELECT t.goods_id, t.name, t.goods_num, t.category_id, t.category_l1, t.category_l2,
       t.supplier_id, t.supplier_name, t.ship_type, t.ship_type_name, t.pur_price, t.retail_price,
       t.status,
       COALESCE((SELECT MAX(d2.version) FROM dwd.dim_goods d2 WHERE d2.goods_id = t.goods_id), 0) + 1,
       @biz_date, NULL, 1
FROM tmp_goods_changed t
WHERE NOT EXISTS (SELECT 1 FROM dwd.dim_goods d WHERE d.goods_id = t.goods_id AND d.is_current = 1);

DROP TEMPORARY TABLE IF EXISTS tmp_goods_changed;
