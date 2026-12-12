def gen_supply(db, rnd, dims, days, outbound, refunds, sku_wh, stats):
    """补货策略驱动采购 + 逐单出库流水，保证库存不为负，并模拟供应商延迟/短装。"""
    log('模拟补货与库存流水（再订货点 + 安全库存 + 供应商履约）')

    cur = db.conn.cursor()
    cur.execute("""select date(o.order_time), i.goods_sku_id, i.quantity, o.id, o.order_num
                   from erp_sales_order_item i join erp_sales_order o on o.id = i.order_id
                   where o.order_status not in (11,21,0) and o.ship_type = 0
                   order by o.order_time""")
    out_map = defaultdict(list)
    for d, sku, q, oid, onum in cur.fetchall():
        out_map[(sku, d)].append((oid, onum, q))

    refund_by_sku = defaultdict(lambda: defaultdict(int))
    for sku, d, q, _oid, _iid in refunds:
        refund_by_sku[sku][d] += q

    po_rows, poi_rows, op_rows = [], [], []
    stock = {}
    po_id, poi_id, op_id, batch_id = 1, 1, 1, 1
    total_shortage = 0
    total_out = 0
    ontime = 0
    total_po = 0

    for sk in dims['skus']:
        sid = sk['id']
        if sk['ship_type'] == 20:
            continue
        wh = sku_wh[sid]
        per_day = defaultdict(int)
        for (sk2, d), lst in out_map.items():
            if sk2 == sid:
                per_day[d] = sum(x[2] for x in lst)
        total_qty = sum(per_day.values())
        if total_qty == 0:
            continue
        avg_daily = max(1.0, total_qty / float(len(days)))
        lead_lo, lead_hi = sk['supplier']['lead']
        lead_avg = (lead_lo + lead_hi) / 2.0
        safety = int(math.ceil(avg_daily * 3))
        rop = int(math.ceil(avg_daily * lead_avg + safety))
        qty_order = max(10, int(math.ceil(avg_daily * 30)))
        cur_stock = int(math.ceil(avg_daily * 14)) + safety
        arrivals = defaultdict(int)

        for d in days:
            cur_stock += arrivals.pop(d, 0)
            todays = out_map.get((sid, d), [])
            for (oid, onum, q) in todays:
                total_out += q
                take = min(q, cur_stock)
                if take < q:
                    total_shortage += q - take
                if take <= 0:
                    continue
                cur_stock -= take
                op_rows.append((op_id, sk['goods_id'], sk['goods_num'], sid, sk['sku_code'],
                                batch_id, 'B%08d' % batch_id, 2, sid, take, 0, sk['pur'],
                                40, oid, onum, 0, 1, wh, 0,
                                dt_str(datetime(d.year, d.month, d.day, 18, 0, 0)), '订单出库'))
                op_id += 1
            back = refund_by_sku[sid].get(d, 0)
            if back:
                cur_stock += back
                op_rows.append((op_id, sk['goods_id'], sk['goods_num'], sid, sk['sku_code'],
                                batch_id, 'B%08d' % batch_id, 1, sid, back, 0, sk['pur'],
                                30, 0, 'REFUND', 0, 1, wh, 0,
                                dt_str(datetime(d.year, d.month, d.day, 15, 0, 0)), '售后退货入库'))
                op_id += 1
            if cur_stock <= rop:
                total_po += 1
                lead = rnd.randint(lead_lo, lead_hi)
                delay = rnd.choices([0, 1, 2, 3], weights=[84, 9, 5, 2])[0]
                arrive = d + timedelta(days=lead + delay)
                created = datetime(d.year, d.month, d.day, rnd.randint(9, 18), rnd.randint(0, 59), 0)
                po_num = 'PO%s%05d' % (created.strftime('%y%m%d'), po_id % 100000)
                arrived = arrive <= days[-1]
                canceled = arrived and rnd.random() < 0.01
                recv_qty = 0
                if arrived and not canceled:
                    recv_qty = qty_order if rnd.random() > 0.04 else int(qty_order * rnd.uniform(0.8, 0.95))
                    if delay == 0:
                        ontime += 1
                status = 99 if canceled else (3 if arrived else 102)
                supp = sk['supplier']
                po_rows.append((po_id, supp['id'], po_num, d.strftime('%Y-%m-%d'), ts_ms(created),
                                money(qty_order * sk['pur']), 0.0, status,
                                ts_ms(created + timedelta(hours=2)),
                                dt_str(created + timedelta(hours=6)),
                                dt_str(created + timedelta(days=lead)) if arrived else None,
                                dt_str(arrive) if arrived and not canceled else None,
                                dt_str(arrive) if arrived and not canceled else None,
                                dt_str(created), MERCHANT['id'], wh, 'LOCAL',
                                [w['name'] for w in WAREHOUSES if w['id'] == wh][0], 0, 1, '林贵炫'))
                poi_rows.append((poi_id, po_id, po_num, '150501', money(qty_order * sk['pur']),
                                 d.strftime('%Y-%m-%d'), sk['goods_id'], sk['goods_num'], sk['goods_name'],
                                 sid, sk['sku_code'], sk['pur'], qty_order, recv_qty,
                                 0, MERCHANT['id'], 0, 1))
                poi_id += 1
                if recv_qty > 0:
                    arrivals[arrive] += recv_qty
                    op_rows.append((op_id, sk['goods_id'], sk['goods_num'], sid, sk['sku_code'],
                                    batch_id, 'B%08d' % batch_id, 1, sid, recv_qty, 0, sk['pur'],
                                    10, po_id, po_num, poi_id - 1, 1, wh, 0,
                                    dt_str(arrive), '采购入库'))
                    op_id += 1
                po_id += 1
            stock[sid] = cur_stock
            batch_id += 1
            if len(op_rows) >= 20000:
                db.insert('o_goods_inventory_operation', OP_COLS, op_rows); op_rows = []
            if len(po_rows) >= 5000:
                db.insert('erp_purchase_order', PO_COLS, po_rows); po_rows = []
                db.insert('erp_purchase_order_item', POI_COLS, poi_rows); poi_rows = []

    db.insert('erp_purchase_order', PO_COLS, po_rows)
    db.insert('erp_purchase_order_item', POI_COLS, poi_rows)
    db.insert('o_goods_inventory_operation', OP_COLS, op_rows)
    db.commit()

    inv_rows, stock_rows = [], []
    inv_id, st_id = 1, 1
    for sk in dims['skus']:
        sid = sk['id']
        if sk['ship_type'] == 20:
            continue
        wh = sku_wh[sid]
        qty = stock.get(sid, 0)
        inv_rows.append((inv_id, sk['goods_id'], sk['goods_num'], sid, sk['sku_code'], sk['goods_name'],
                         sk['spec'], qty, 0, qty, wh, MERCHANT['id'], 0, 1, 0,
                         dt_str(days[-1]), dt_str(days[-1])))
        wno = [w['no'] for w in WAREHOUSES if w['id'] == wh][0]
        wname = [w['name'] for w in WAREHOUSES if w['id'] == wh][0]
        stock_rows.append((st_id, sk['goods_num'], sk['goods_name'], wno, wname, 1, 1, qty, qty,
                           sk['goods_id'], sid, wh, 'LOCAL', MERCHANT['id'], 0, 0,
                           dt_str(days[-1]), dt_str(days[-1])))
        inv_id += 1
        st_id += 1
    db.insert('o_goods_inventory', INV_COLS, inv_rows)
    db.insert('erp_warehouse_goods_stock', STOCK_COLS, stock_rows)
    db.commit()

    stats['n_purchase'] = po_id - 1
    stats['n_purchase_items'] = poi_id - 1
    stats['n_inv_ops'] = op_id - 1
    stats['outbound_total'] = total_out
    stats['shortage_total'] = total_shortage
    stats['po_ontime_rate'] = (100.0 * ontime / total_po) if total_po else 100.0
    log('采购单 %d / 采购明细 %d / 库存流水 %d' % (po_id - 1, poi_id - 1, op_id - 1))
    if total_out:
        log('缺货率 %.2f%%，采购准时率 %.2f%%' % (100.0 * total_shortage / total_out, stats['po_ontime_rate']))
