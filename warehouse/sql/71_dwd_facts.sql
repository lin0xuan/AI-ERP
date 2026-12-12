-- 71 DWD 事实构建（窗口内先删后插，支持重跑与补数）
-- 变量：@win_start、@win_end、@now

DELETE FROM dwd.dwd_sales_order WHERE order_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_sales_order
SELECT o.id, o.order_num, o.shop_id, s.name, o.merchant_id, o.order_status,
       CASE o.order_status WHEN 0 THEN '新订单' WHEN 1 THEN '待发货' WHEN 2 THEN '已发货'
            WHEN 3 THEN '已完成' WHEN 11 THEN '已取消' WHEN 12 THEN '退款中' WHEN 21 THEN '待付款'
            WHEN 101 THEN '部分发货' ELSE '其他' END,
       CASE WHEN o.order_status IN (11, 21, 0, 29) THEN 0 ELSE 1 END,
       o.refund_status,
       CASE WHEN o.refund_status IN (3, 4) THEN 1 ELSE 0 END,
       o.goods_amount, o.post_fee, o.amount, o.payment,
       ROUND(o.seller_discount + o.platform_discount, 2),
       o.province, o.city, o.ship_type,
       DATE(o.order_time), o.order_time, DATE(o.shipping_time), o.shipping_time,
       CASE WHEN o.shipping_time IS NULL THEN NULL
            ELSE ROUND(TIMESTAMPDIFF(MINUTE, o.order_time, o.shipping_time) / 60.0, 2) END,
       o.create_time, @now
FROM ods.ods_sales_order o
LEFT JOIN ods.ods_shop s ON s.id = o.shop_id
WHERE o._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_sales_order_item WHERE order_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_sales_order_item
SELECT i.id, i.order_id, i.order_num, i.shop_id, i.goods_sku_id, i.goods_id,
       k.category_id, k.category_l1, k.category_l2,
       i.order_status,
       CASE WHEN i.order_status IN (11, 21, 0, 29) THEN 0 ELSE 1 END,
       i.quantity, i.goods_price, i.item_amount, i.payment, i.refund_count,
       CASE WHEN i.refund_count > 0 OR i.refund_status IN (3, 4) THEN 1 ELSE 0 END,
       DATE(i.create_time), @now
FROM ods.ods_sales_order_item i
LEFT JOIN dwd.dim_sku k ON k.sku_id = i.goods_sku_id
WHERE i._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_purchase_order WHERE order_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_purchase_order
SELECT p.id, p.order_num, p.supplier_id, s.supplier_name, p.warehouse_id, w.warehouse_name,
       p.status,
       CASE p.status WHEN 0 THEN '待审核' WHEN 1 THEN '已审核' WHEN 101 THEN '供应商已确认'
            WHEN 102 THEN '供应商已发货' WHEN 2 THEN '已收货' WHEN 3 THEN '已入库'
            WHEN 99 THEN '已取消' ELSE '其他' END,
       p.order_amount, p.ship_amount, p.order_date, DATE(p.supplier_delivery_time),
       DATE(p.received_time),
       CASE WHEN p.supplier_delivery_time IS NULL THEN NULL
            ELSE DATEDIFF(p.supplier_delivery_time, p.order_date) END,
       CASE WHEN p.received_time IS NULL THEN NULL ELSE DATEDIFF(p.received_time, p.order_date) END,
       CASE WHEN p.received_time IS NULL THEN 0
            WHEN DATEDIFF(p.received_time, p.order_date) <= 7 THEN 1 ELSE 0 END,
       @now
FROM ods.ods_purchase_order p
LEFT JOIN dwd.dim_supplier s ON s.supplier_id = p.supplier_id
LEFT JOIN dwd.dim_warehouse w ON w.warehouse_id = p.warehouse_id
WHERE p._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_purchase_order_item WHERE order_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_purchase_order_item
SELECT pi.id, pi.order_id, pi.order_num, p.supplier_id, p.warehouse_id, pi.goods_id,
       k.id, pi.price, pi.quantity, pi.inQty, pi.amount,
       CASE WHEN pi.quantity > 0 THEN ROUND(pi.inQty / pi.quantity, 4) ELSE 0 END,
       CASE WHEN pi.inQty < pi.quantity THEN 1 ELSE 0 END,
       pi._biz_date, @now
FROM ods.ods_purchase_order_item pi
LEFT JOIN ods.ods_purchase_order p ON p.id = pi.order_id
LEFT JOIN ods.ods_goods_sku k ON k.sku_code = pi.spec_num
WHERE pi._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_inventory_flow WHERE op_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_inventory_flow
SELECT op.id, op.sku_id, op.goods_id, op.warehouse_id,
       CASE WHEN op.type = 2 THEN 2 ELSE 1 END,
       op.biz_type,
       CASE op.biz_type WHEN 10 THEN '采购入库' WHEN 20 THEN '采购退货' WHEN 30 THEN '退货入库'
            WHEN 40 THEN '订单出库' ELSE '其他' END,
       op.quantity, op.price, ROUND(op.quantity * op.price, 2),
       op.biz_id, op.biz_num, DATE(op.create_time), op.create_time, @now
FROM ods.ods_inventory_operation op
WHERE op._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_fulfillment WHERE ship_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_fulfillment
SELECT sh.id, sh.order_id, sh.order_num, sh.shop_id, sh.ship_company, sh.ship_code,
       sh.ship_fee, COALESCE(q.qty, 0),
       DATE(o.order_time), DATE(sh.ship_time),
       ROUND(TIMESTAMPDIFF(MINUTE, o.order_time, sh.ship_time) / 60.0, 2),
       CASE WHEN TIMESTAMPDIFF(HOUR, o.order_time, sh.ship_time) <= 24 THEN 1 ELSE 0 END,
       CASE WHEN TIMESTAMPDIFF(HOUR, o.order_time, sh.ship_time) <= 48 THEN 1 ELSE 0 END,
       @now
FROM ods.ods_shipment sh
LEFT JOIN ods.ods_sales_order o ON o.id = sh.order_id
LEFT JOIN (SELECT shipment_id, SUM(quantity) qty FROM ods.ods_shipment_item GROUP BY shipment_id) q
       ON q.shipment_id = sh.id
WHERE sh._biz_date BETWEEN @win_start AND @win_end;

DELETE FROM dwd.dwd_order_profit WHERE settle_date BETWEEN @win_start AND @win_end;
INSERT INTO dwd.dwd_order_profit
SELECT f.id, f.settlement_no, f.order_id, f.order_no, f.shop_id,
       f.sales_amount, f.purchase_cost, f.shipping_fee, f.platform_fee, f.marketing_fee,
       f.other_fee, f.total_cost, f.profit, f.profit_rate, DATE(f.create_time), @now
FROM ods.ods_settlement f
WHERE f._biz_date BETWEEN @win_start AND @win_end;
