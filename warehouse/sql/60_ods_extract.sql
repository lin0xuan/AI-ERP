-- 60 ODS 抽取：维度全量刷新 + 事实按回刷窗口增量
-- 变量：@win_start、@win_end、@batch_id、@now

-- ---------- 维度（全量 REPLACE，维表体量小） ----------
REPLACE INTO ods.ods_merchant
SELECT id, login_name, name, number, status, @batch_id, @now FROM erp_src.erp_merchant;

REPLACE INTO ods.ods_shop
SELECT id, name, type, merchant_id, status, @batch_id, @now FROM erp_src.o_shop;

REPLACE INTO ods.ods_warehouse
SELECT id, warehouse_no, warehouse_name, type, province, city, merchant_id, @batch_id, @now
FROM erp_src.erp_warehouse;

REPLACE INTO ods.ods_supplier
SELECT id, name, number, tax_rate, link_man, province, city, disable, @batch_id, @now
FROM erp_src.erp_supplier;

REPLACE INTO ods.ods_goods_category
SELECT id, number, name, parent_id, path, @batch_id, @now FROM erp_src.o_goods_category;

REPLACE INTO ods.ods_goods
SELECT id, name, goods_num, category_id, status, pur_price, retail_price, unit_cost, supplier_id,
       ship_type, merchant_id, low_qty, high_qty, create_time, @batch_id, @now
FROM erp_src.o_goods;

REPLACE INTO ods.ods_goods_sku
SELECT id, goods_id, goods_num, sku_code, sku_name, pur_price, retail_price, unit_cost, status,
       merchant_id, ship_type, @batch_id, @now
FROM erp_src.o_goods_sku;

-- ---------- 事实（窗口内先删后插，保证可重跑） ----------
DELETE FROM ods.ods_sales_order WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_sales_order
SELECT o.id, o.order_num, o.shop_id, o.merchant_id, o.order_status, o.refund_status,
       o.goods_amount, o.post_fee, o.amount, o.payment, o.seller_discount, o.platform_discount,
       o.province, o.city, o.town, o.order_time, o.ship_type, o.shipping_time,
       o.shipping_number, o.shipping_company, o.create_time, o.update_time,
       DATE(o.order_time), @batch_id, @now
FROM erp_src.erp_sales_order o
WHERE DATE(o.order_time) BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_sales_order_item WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_sales_order_item
SELECT i.id, i.order_id, i.order_num, i.goods_id, i.goods_sku_id, i.goods_num, i.sku_num,
       i.goods_title, i.goods_spec, i.goods_price, i.item_amount, i.payment, i.quantity,
       i.refund_count, i.refund_status, i.order_status, i.shop_id, i.merchant_id, i.create_time,
       DATE(i.create_time), @batch_id, @now
FROM erp_src.erp_sales_order_item i
WHERE DATE(i.create_time) BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_purchase_order WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_purchase_order
SELECT p.id, p.supplier_id, p.order_num, p.order_date, FROM_UNIXTIME(p.order_time/1000),
       p.order_amount, p.ship_amount, p.status, p.supplier_delivery_time, p.received_time,
       p.stock_in_time, p.merchant_id, p.warehouse_id,
       p.order_date, @batch_id, @now
FROM erp_src.erp_purchase_order p
WHERE p.order_date BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_purchase_order_item WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_purchase_order_item
SELECT pi.id, pi.order_id, pi.order_num, pi.goods_id, pi.goods_num, pi.spec_num, pi.price,
       pi.quantity, pi.inQty, pi.amount, pi.order_date, @batch_id, @now
FROM erp_src.erp_purchase_order_item pi
WHERE pi.order_date BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_inventory_operation WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_inventory_operation
SELECT op.id, op.goods_id, op.sku_id, op.sku_code, op.batch_num, op.type, op.quantity, op.price,
       op.biz_type, op.biz_id, op.biz_num, op.status, op.warehouse_id, op.create_time,
       DATE(op.create_time), @batch_id, @now
FROM erp_src.o_goods_inventory_operation op
WHERE DATE(op.create_time) BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_shipment WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_shipment
SELECT s.id, s.shop_id, s.order_id, s.order_num, s.order_time, s.ship_company, s.ship_company_code,
       s.ship_code, s.ship_fee, s.ship_time, s.ship_status,
       DATE(s.ship_time), @batch_id, @now
FROM erp_src.erp_shipment s
WHERE DATE(s.ship_time) BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_shipment_item WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_shipment_item
SELECT si.id, si.shipment_id, si.order_id, si.order_num, si.order_item_id, si.erp_goods_id,
       si.erp_sku_id, si.quantity, si.create_time, DATE(si.create_time), @batch_id, @now
FROM erp_src.erp_shipment_item si
WHERE DATE(si.create_time) BETWEEN @win_start AND @win_end;

DELETE FROM ods.ods_settlement WHERE _biz_date BETWEEN @win_start AND @win_end;
INSERT INTO ods.ods_settlement
SELECT f.id, f.settlement_no, f.merchant_id, f.shop_id, f.order_id, f.order_no,
       f.sales_amount, f.purchase_cost, f.shipping_fee, f.platform_fee, f.marketing_fee,
       f.other_fee, f.total_cost, f.profit, f.profit_rate, f.status, f.create_time,
       DATE(f.create_time), @batch_id, @now
FROM erp_src.fms_order_settlement f
WHERE DATE(f.create_time) BETWEEN @win_start AND @win_end;
