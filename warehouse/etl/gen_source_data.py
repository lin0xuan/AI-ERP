# -*- coding: utf-8 -*-
"""
ERP 业务数据仿真生成器（造数）
================================
为离线数仓提供一批"业务自洽、分布真实"的 OLTP 数据。

自洽约束（生成后由数据质量规则校验）：
  1. 订单金额 = 商品金额 + 运费 - 商家优惠 - 平台优惠
  2. 订单商品金额 = 明细金额之和
  3. 实付金额：待付款 / 已取消为 0，其余等于应付金额
  4. 发货时间 >= 下单时间
  5. 库存流水按时间累计不出现负库存（补货策略驱动的采购入库先于出库）
  6. 结算单仅对已完成订单生成，利润 = 销售额 - 总成本

用法：
  python etl/gen_source_data.py --orders 3000 --reset --out ../docs/数据生成报告.md
  python etl/gen_source_data.py --orders 150000 --reset
"""
import argparse, math, os, random, sys, time
from collections import defaultdict
from datetime import datetime, timedelta

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '_libs'))
import pymysql

DB = dict(host='127.0.0.1', port=3307, user='root', password='', database='erp_src', charset='utf8mb4')

MERCHANT = dict(id=1, login_name='qihang_admin', nick_name='启航主商户',
                name='启航电商（深圳）有限公司', number='M20250001')

SHOPS = [
    dict(id=1, name='启航天猫旗舰店', type=1, weight=34),
    dict(id=2, name='启航京东自营店', type=2, weight=26),
    dict(id=3, name='启航抖音小店', type=3, weight=22),
    dict(id=4, name='启航拼多多店', type=4, weight=13),
    dict(id=5, name='启航自营商城', type=5, weight=5),
]

WAREHOUSES = [
    dict(id=1, no='WH-SZ-01', name='深圳华南仓', province='广东省', city='深圳市', county='宝安区', contacts='陈建国'),
    dict(id=2, no='WH-GZ-02', name='广州白云仓', province='广东省', city='广州市', county='白云区', contacts='李雪梅'),
    dict(id=3, no='WH-HZ-03', name='杭州华东仓', province='浙江省', city='杭州市', county='余杭区', contacts='王振宇'),
    dict(id=4, no='WH-TJ-04', name='天津华北仓', province='天津市', city='天津市', county='武清区', contacts='赵鹏'),
]

SUPPLIERS = [
    dict(id=1, name='广州锦程服饰有限公司', number='S0001', rate=13.0, lead=(3, 6), weight=3),
    dict(id=2, name='杭州云织供应链有限公司', number='S0002', rate=13.0, lead=(4, 8), weight=3),
    dict(id=3, name='深圳数码优选科技有限公司', number='S0003', rate=13.0, lead=(2, 5), weight=2),
    dict(id=4, name='东莞美居百货有限公司', number='S0004', rate=13.0, lead=(5, 9), weight=2),
    dict(id=5, name='苏州零壹智能科技有限公司', number='S0005', rate=13.0, lead=(6, 12), weight=1),
    dict(id=6, name='佛山安踏鞋业有限公司', number='S0006', rate=13.0, lead=(4, 7), weight=2),
    dict(id=7, name='义乌小商品直供有限公司', number='S0007', rate=9.0, lead=(7, 14), weight=1),
    dict(id=8, name='宁波优选家居有限公司', number='S0008', rate=13.0, lead=(5, 10), weight=1),
]

CATEGORIES = [
    ('服饰鞋包', ['女装', '男装', '鞋靴', '箱包']),
    ('数码电器', ['手机配件', '电脑外设', '智能穿戴']),
    ('家居生活', ['厨房用品', '家纺床品', '收纳整理']),
    ('食品百货', ['零食饮料', '日用百货']),
]

CAT_PRICE = {'服饰鞋包': (79, 699), '数码电器': (49, 1299), '家居生活': (39, 599), '食品百货': (19, 199)}

PROVINCES = [
    ('广东省', '深圳市', ['南山区', '宝安区', '龙岗区', '福田区'], 22),
    ('广东省', '广州市', ['天河区', '白云区', '番禺区'], 13),
    ('江苏省', '苏州市', ['姑苏区', '吴中区'], 7),
    ('浙江省', '杭州市', ['西湖区', '余杭区', '滨江区'], 10),
    ('上海市', '上海市', ['浦东新区', '闵行区', '徐汇区'], 11),
    ('北京市', '北京市', ['朝阳区', '海淀区', '丰台区'], 10),
    ('四川省', '成都市', ['武侯区', '成华区'], 6),
    ('湖北省', '武汉市', ['洪山区', '江汉区'], 5),
    ('山东省', '青岛市', ['市南区', '崂山区'], 5),
    ('福建省', '厦门市', ['思明区', '湖里区'], 4),
    ('湖南省', '长沙市', ['岳麓区', '雨花区'], 4),
    ('陕西省', '西安市', ['雁塔区', '未央区'], 3),
]

SURNAMES = '赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜'
GIVEN = ['伟', '芳', '娜', '敏', '静', '强', '磊', '洋', '勇', '艳', '杰', '娟', '涛', '明', '超', '秀英', '霞', '平', '刚', '桂英']

CARRIERS = [('顺丰速运', 'SF'), ('中通快递', 'ZTO'), ('圆通速递', 'YTO'), ('韵达快递', 'YUNDA'),
            ('申通快递', 'STO'), ('极兔速递', 'HTKY'), ('EMS', 'EMS')]

MONTH_SEASON = {1: 1.05, 2: 0.62, 3: 0.95, 4: 0.98, 5: 1.02, 6: 1.78, 7: 1.00,
                8: 0.98, 9: 1.06, 10: 1.12, 11: 2.35, 12: 1.45}
WEEKDAY_FACTOR = {0: 1.02, 1: 0.96, 2: 0.95, 3: 0.97, 4: 1.05, 5: 1.16, 6: 1.14}
HOUR_W = {0: 1, 1: 1, 2: 1, 3: 1, 4: 1, 5: 1, 6: 3, 7: 6, 8: 16, 9: 20, 10: 24, 11: 22,
          12: 26, 13: 22, 14: 20, 15: 22, 16: 20, 17: 18, 18: 22, 19: 30, 20: 38,
          21: 42, 22: 34, 23: 18}

STATUS_MIX = [(3, 0.60), (2, 0.14), (1, 0.08), (101, 0.03), (11, 0.07), (21, 0.05), (12, 0.02), (0, 0.01)]

GOODS_TPL = {
    '女装': ['针织开衫', '醋酸半身裙', '小香风外套', '真丝衬衫', '直筒牛仔裤', '法式连衣裙'],
    '男装': ['休闲夹克', '纯棉圆领T恤', '商务西装裤', '连帽卫衣', '工装外套'],
    '鞋靴': ['厚底老爹鞋', '真皮乐福鞋', '高帮帆布鞋', '减震跑鞋', '短筒马丁靴'],
    '箱包': ['通勤托特包', '双肩电脑包', '链条斜挎包', '登机拉杆箱'],
    '手机配件': ['氮化镓快充头', '磁吸充电宝', 'Type-C 数据线', '手机支架', '钢化膜套装'],
    '电脑外设': ['无线机械键盘', '人体工学鼠标', '便携显示器', '扩展坞', '静音风扇'],
    '智能穿戴': ['运动手环', '智能手表', '无线蓝牙耳机', '儿童电话手表'],
    '厨房用品': ['不粘炒锅', '多功能电煮锅', '保温杯', '刀具五件套', '硅胶铲勺套装'],
    '家纺床品': ['水洗棉四件套', '乳胶枕', '夏凉被', '床笠单件'],
    '收纳整理': ['折叠收纳箱', '衣柜挂衣架', '桌面收纳盒', '真空压缩袋'],
    '零食饮料': ['每日坚果礼盒', '冻干咖啡', '手撕面包', '气泡水整箱'],
    '日用百货': ['抽纸整箱', '洗衣凝珠', '洗手液补充装', '垃圾袋加厚'],
}
COLORS = ['黑色', '白色', '杏色', '雾霾蓝', '藏青', '卡其', '焦糖色', '浅灰']
SIZES = ['S', 'M', 'L', 'XL']

GEN_TABLES = ['erp_sales_order_item', 'erp_sales_order', 'erp_shipment_item', 'erp_shipment',
              'erp_purchase_order_item', 'erp_purchase_order', 'o_goods_inventory_operation',
              'o_goods_inventory', 'erp_warehouse_goods_stock', 'fms_order_settlement',
              'o_goods_sku', 'o_goods', 'o_goods_category', 'erp_supplier', 'o_shop',
              'erp_warehouse', 'erp_merchant']


def log(msg):
    print('[gen] ' + msg, flush=True)


def money(x):
    return float('%.2f' % x)


def rand_name(rnd):
    return rnd.choice(SURNAMES) + rnd.choice(GIVEN)


def dt_str(d):
    return d.strftime('%Y-%m-%d %H:%M:%S')


def ts_ms(d):
    return int(d.timestamp() * 1000)


class Db:
    def __init__(self):
        self.conn = pymysql.connect(**DB, autocommit=False)
        self.cur = self.conn.cursor()
        self.total = 0

    def exec(self, sql, args=None):
        self.cur.execute(sql, args or ())

    def query(self, sql, args=None):
        self.cur.execute(sql, args or ())
        return self.cur.fetchall()

    def insert(self, table, cols, rows, batch=2000):
        if not rows:
            return
        ph = '(' + ','.join(['%s'] * len(cols)) + ')'
        sql = 'INSERT INTO %s (%s) VALUES %s' % (table, ','.join(cols), ph)
        for i in range(0, len(rows), batch):
            self.cur.executemany(sql, rows[i:i + batch])
        self.total += len(rows)

    def commit(self):
        self.conn.commit()

    def close(self):
        self.cur.close()
        self.conn.close()


def weighted_pick(rnd, items, key='weight'):
    total = sum(i[key] for i in items)
    r = rnd.random() * total
    acc = 0.0
    for i in items:
        acc += i[key]
        if r <= acc:
            return i
    return items[-1]


def status_pick(rnd):
    r = rnd.random()
    acc = 0.0
    for st, p in STATUS_MIX:
        acc += p
        if r <= acc:
            return st
    return 3


def reset(db):
    log('清空已有仿真数据 ...')
    for t in GEN_TABLES:
        db.exec('DELETE FROM ' + t)
    db.commit()


def gen_dims(db, rnd, n_goods):
    log('生成维度：商户 / 店铺 / 仓库 / 供应商 / 类目 / 商品 / SKU')
    db.insert('erp_merchant', ['id', 'login_name', 'nick_name', 'name', 'number', 'status', 'del_flag', 'create_time'],
              [(MERCHANT['id'], MERCHANT['login_name'], MERCHANT['nick_name'], MERCHANT['name'],
                MERCHANT['number'], '0', '0', '2025-11-20 09:00:00')])

    db.insert('o_shop', ['id', 'name', 'type', 'region_id', 'merchant_id', 'url', 'sort', 'status', 'create_time', 'shop_group_id', 'api_status'],
              [(s['id'], s['name'], s['type'], 1, MERCHANT['id'], '', s['id'], 1, '2025-11-20 09:10:00', 0, 1) for s in SHOPS])

    db.insert('erp_warehouse', ['id', 'warehouse_type', 'warehouse_no', 'warehouse_name', 'type', 'status',
                                'province', 'city', 'county', 'address', 'contacts', 'phone',
                                'merchant_id', 'warehouse_source', 'create_time'],
              [(w['id'], 'LOCAL', w['no'], w['name'], '1', '1', w['province'], w['city'], w['county'],
                w['name'] + '一号库', w['contacts'], '1380000%04d' % w['id'], MERCHANT['id'], 0,
                '2025-11-20 09:20:00') for w in WAREHOUSES])

    db.insert('erp_supplier', ['id', 'name', 'number', 'tax_rate', 'period_money', 'disable', 'is_delete',
                               'link_man', 'contact', 'province', 'city', 'county', 'address',
                               'purchaser_name', 'create_time'],
              [(s['id'], s['name'], s['number'], s['rate'], 0, 0, 0, rand_name(rnd), '1390000%04d' % s['id'],
                '广东省', '广州市', '白云区', '产业园 %d 号' % (100 + s['id']), '林贵炫',
                '2025-11-20 09:30:00') for s in SUPPLIERS])

    cats = []
    for pi, (pname, subs) in enumerate(CATEGORIES):
        p_id = 1000 + pi
        cats.append((p_id, 'C%04d' % p_id, pname, 0, '0,', pi, MERCHANT['id'], '2025-11-20 10:00:00'))
        for si, sname in enumerate(subs):
            cid = 2000 + pi * 100 + si
            cats.append((cid, 'C%04d' % cid, sname, p_id, '0,%d,' % p_id, si, MERCHANT['id'], '2025-11-20 10:00:00'))
    db.insert('o_goods_category', ['id', 'number', 'name', 'parent_id', 'path', 'sort', 'merchant_id', 'create_time'], cats)

    leaf = [c for c in cats if c[3] != 0]
    parent_of = {c[0]: c[2] for c in cats if c[3] == 0}
    leaf_parent = {c[0]: parent_of[c[3]] for c in leaf}

    goods, skus = [], []
    gid, sid = 1, 1
    for _ in range(n_goods):
        cat = rnd.choice(leaf)
        cname = cat[2]
        base = rnd.choice(GOODS_TPL[cname])
        name = '%s%s%d' % (rnd.choice(['轻奢', '经典', '简约', '明星同款', '2026新品']), base, rnd.randint(1, 99))
        lo, hi = CAT_PRICE[leaf_parent[cat[0]]]
        retail = money(rnd.uniform(lo, hi))
        pur = money(retail * rnd.uniform(0.38, 0.62))
        sup = weighted_pick(rnd, SUPPLIERS)
        ship_type = 20 if rnd.random() < 0.12 else 10
        goods.append((gid, name, 'G%05d' % gid, '件', cat[0], 1, 0, pur, retail, pur, sup['id'],
                      ship_type, MERCHANT['id'], dt_str(datetime(2025, 11, 21, 10, 0) + timedelta(minutes=gid)),
                      max(3, int(rnd.uniform(5, 20))), max(50, int(rnd.uniform(200, 800)))))
        for _k in range(rnd.choice([1, 2, 3, 3, 4])):
            if leaf_parent[cat[0]] == '服饰鞋包':
                spec = '%s/%s' % (rnd.choice(COLORS), rnd.choice(SIZES))
            else:
                spec = rnd.choice(['标准款', '升级款', '礼盒装'])
            skus.append(dict(id=sid, goods_id=gid, goods_name=name, goods_num='G%05d' % gid,
                             sku_code='SKU%06d' % sid, sku_name=spec, spec=spec,
                             pur=pur, retail=retail, supplier=sup, ship_type=ship_type,
                             cat=cat[2], parent=leaf_parent[cat[0]]))
            sid += 1
        gid += 1

    db.insert('o_goods', ['id', 'name', 'goods_num', 'unit_name', 'category_id', 'status', 'disable',
                          'pur_price', 'retail_price', 'unit_cost', 'supplier_id', 'ship_type',
                          'merchant_id', 'create_time', 'low_qty', 'high_qty'], goods)
    db.insert('o_goods_sku', ['id', 'goods_id', 'goods_name', 'goods_num', 'sku_code', 'sku_name',
                              'pur_price', 'retail_price', 'unit_cost', 'status', 'merchant_id', 'ship_type'],
              [(s['id'], s['goods_id'], s['goods_name'], s['goods_num'], s['sku_code'], s['sku_name'],
                s['pur'], s['retail'], s['pur'], 1, MERCHANT['id'], s['ship_type']) for s in skus])
    return dict(skus=skus, goods={g[0]: g for g in goods}, leaf_parent=leaf_parent)


ORDER_COLS = ['id', 'order_num', 'shop_id', 'merchant_id', 'order_status', 'refund_status',
              'goods_amount', 'post_fee', 'amount', 'payment', 'seller_discount', 'platform_discount',
              'receiver_name', 'receiver_mobile', 'province', 'city', 'town', 'address',
              'order_time', 'ship_type', 'shipping_time', 'shipping_number', 'shipping_company',
              'create_time', 'update_time', 'has_gift', 'customer_type']

ITEM_COLS = ['id', 'order_id', 'order_num', 'sub_order_num', 'goods_id', 'goods_sku_id',
             'goods_title', 'goods_num', 'sku_num', 'goods_spec', 'goods_price', 'item_amount',
             'payment', 'quantity', 'refund_count', 'refund_status', 'order_status',
             'create_time', 'shop_id', 'merchant_id', 'is_gift', 'ship_status',
             'owner_merchant_id', 'has_push_erp']


def pick_hour(rnd):
    tot = sum(HOUR_W.values())
    r = rnd.random() * tot
    acc = 0
    for h in range(24):
        acc += HOUR_W[h]
        if r <= acc:
            return h
    return 20


def gen_orders(db, rnd, dims, days, counts, args, stats):
    skus = dims['skus']
    sku_by_id = {s['id']: s for s in skus}
    sku_ids = [s['id'] for s in skus]

    pop = [1.0 / ((i + 1) ** 0.85) * rnd.uniform(0.6, 1.4) for i in range(len(skus))]
    rnd.shuffle(pop)
    cum, acc = [], 0.0
    for p in pop:
        acc += p
        cum.append(acc)
    total = acc

    def pick_sku():
        r = rnd.random() * total
        lo, hi = 0, len(cum) - 1
        while lo < hi:
            mid = (lo + hi) // 2
            if cum[mid] < r:
                lo = mid + 1
            else:
                hi = mid
        return sku_ids[lo]

    sku_wh = {s['id']: rnd.choices([1, 2, 3, 4], weights=[45, 20, 22, 13])[0] for s in skus}

    order_rows, item_rows = [], []
    outbound = defaultdict(int)
    refunds = []
    oid, iid = 1, 1
    day_stat = []

    for di, d in enumerate(days):
        day_gmv = 0.0
        for _ in range(counts[di]):
            otime = datetime(d.year, d.month, d.day, pick_hour(rnd), rnd.randint(0, 59), rnd.randint(0, 59))
            shop = weighted_pick(rnd, SHOPS)
            status = status_pick(rnd)
            paid = status not in (21, 11, 0)
            used, chosen = set(), []
            for _k in range(rnd.choices([1, 2, 3], weights=[60, 28, 12])[0]):
                sk = pick_sku()
                t = 0
                while sk in used and t < 6:
                    sk = pick_sku(); t += 1
                used.add(sk)
                chosen.append(sk)
            lines, goods_amount = [], 0.0
            for sk_id in chosen:
                sk = sku_by_id[sk_id]
                q = rnd.choices([1, 2, 3], weights=[88, 9, 3])[0]
                price = money(sk['retail'] * rnd.uniform(0.86, 1.0))
                amt = money(price * q)
                goods_amount += amt
                lines.append((sk, q, price, amt))
            goods_amount = money(goods_amount)
            post_fee = 0.0 if goods_amount >= 99 or rnd.random() < 0.6 else money(rnd.uniform(6, 15))
            seller_disc = money(goods_amount * rnd.uniform(0.02, 0.12)) if rnd.random() < 0.35 else 0.0
            plat_disc = money(goods_amount * rnd.uniform(0.01, 0.08)) if rnd.random() < 0.30 else 0.0
            amount = money(max(0.01, goods_amount + post_fee - seller_disc - plat_disc))
            payment = amount if paid else 0.0

            r = rnd.random() * sum(p[3] for p in PROVINCES)
            a = 0.0
            for p in PROVINCES:
                a += p[3]
                if r <= a:
                    prov, city, towns = p[0], p[1], p[2]
                    break
            town = rnd.choice(towns)
            order_num = 'SO%s%06d' % (otime.strftime('%y%m%d'), oid % 1000000)

            refund_status = 1
            if status in (3, 2, 101) and rnd.random() < 0.035:
                refund_status = rnd.choices([2, 3, 4], weights=[30, 30, 40])[0]

            ship_type = 20 if (any(l[0]['ship_type'] == 20 for l in lines) and rnd.random() < 0.5) else 0
            shipping_time = ship_no = ship_company = None
            if status in (2, 3, 101):
                lag = rnd.choices([0, 1, 2], weights=[55, 35, 10])[0]
                shipping_time = otime + timedelta(hours=rnd.randint(2, 20) + lag * 24)
                ship_company, code = rnd.choice(CARRIERS)
                ship_no = '%s%012d' % (code, rnd.randint(10 ** 11, 10 ** 12 - 1))

            order_rows.append((oid, order_num, shop['id'], MERCHANT['id'], status, refund_status,
                               goods_amount, post_fee, amount, payment, seller_disc, plat_disc,
                               rand_name(rnd), '1%010d' % rnd.randint(0, 9999999999), prov, city, town,
                               '%s 新建路 %d 号' % (town, rnd.randint(1, 300)),
                               dt_str(otime), ship_type,
                               dt_str(shipping_time) if shipping_time else None,
                               ship_no, ship_company, dt_str(otime),
                               dt_str(shipping_time or otime), 0, 0))
            day_gmv += payment

            for sk, q, price, amt in lines:
                ratio = 1.0 - (seller_disc + plat_disc) / goods_amount if goods_amount else 1.0
                pay_amt = money(amt * ratio)
                refund_cnt = q if (refund_status == 4 and rnd.random() < 0.6) else 0
                item_rows.append((iid, oid, order_num, 'SUB%s%05d' % (otime.strftime('%y%m%d'), iid % 100000),
                                  sk['goods_id'], sk['id'], sk['goods_name'], sk['goods_num'], sk['sku_code'],
                                  sk['spec'], price, amt, pay_amt, q, refund_cnt,
                                  refund_status if refund_cnt else 1, status,
                                  dt_str(otime), shop['id'], MERCHANT['id'], 0,
                                  2 if status in (3, 101) else (1 if status == 2 else 0), MERCHANT['id'], 1))
                iid += 1
                if status not in (11, 21, 0) and ship_type == 0:
                    outbound[(sk['id'], otime.date())] += q
                if refund_cnt and status not in (11, 21, 0):
                    refunds.append((sk['id'], otime.date() + timedelta(days=rnd.randint(3, 15)), refund_cnt, oid, iid - 1))
            oid += 1

        day_stat.append((d, counts[di], money(day_gmv)))
        if len(order_rows) >= 20000:
            db.insert('erp_sales_order', ORDER_COLS, order_rows); order_rows = []
            db.insert('erp_sales_order_item', ITEM_COLS, item_rows); item_rows = []
        if di % 60 == 0:
            log('  进度 %d/%d 天，累计订单 %d' % (di + 1, len(days), oid - 1))

    db.insert('erp_sales_order', ORDER_COLS, order_rows)
    db.insert('erp_sales_order_item', ITEM_COLS, item_rows)
    db.commit()
    stats['n_orders'] = oid - 1
    stats['n_items'] = iid - 1
    stats['sku_wh'] = sku_wh
    log('订单 %d / 明细 %d' % (oid - 1, iid - 1))
    return outbound, refunds, sku_wh, day_stat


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
    arrived_cnt = 0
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
        # 期初库存结转：让流水能够完整还原库存曲线
        op_rows.append((op_id, sk['goods_id'], sk['goods_num'], sid, sk['sku_code'],
                        batch_id, 'B%08d' % batch_id, 1, sid, cur_stock, 0, sk['pur'],
                        11, 0, 'OPENING', 0, 1, wh, 0,
                        dt_str(datetime(days[0].year, days[0].month, days[0].day, 0, 0, 0)), '期初库存结转'))
        op_id += 1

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
                    arrived_cnt += 1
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
    stats['po_ontime_rate'] = (100.0 * ontime / arrived_cnt) if arrived_cnt else 100.0
    log('采购单 %d / 采购明细 %d / 库存流水 %d（含期初结转）' % (po_id - 1, poi_id - 1, op_id - 1))
    if total_out:
        log('缺货率 %.2f%%，采购准时率 %.2f%%' % (100.0 * total_shortage / total_out, stats['po_ontime_rate']))


PO_COLS = ['id', 'supplier_id', 'order_num', 'order_date', 'order_time', 'order_amount', 'ship_amount',
           'status', 'audit_time', 'supplier_confirm_time', 'supplier_delivery_time', 'received_time',
           'stock_in_time', 'create_time', 'merchant_id', 'warehouse_id', 'warehouse_type',
           'warehouse_name', 'shop_id', 'purchase_type', 'create_by']

POI_COLS = ['id', 'order_id', 'order_num', 'trans_type', 'amount', 'order_date', 'goods_id', 'goods_num',
            'goods_name', 'spec_id', 'spec_num', 'price', 'quantity', 'inQty', 'inventory_mode',
            'merchant_id', 'shop_id', 'status']

OP_COLS = ['id', 'goods_id', 'goods_num', 'sku_id', 'sku_code', 'batch_id', 'batch_num', 'type',
           'inventory_detail_id', 'quantity', 'locked_quantity', 'price', 'biz_type', 'biz_id',
           'biz_num', 'biz_item_id', 'status', 'warehouse_id', 'position_id', 'create_time', 'remark']

INV_COLS = ['id', 'goods_id', 'goods_num', 'sku_id', 'sku_code', 'goods_name', 'sku_name',
            'quantity', 'locked_quantity', 'available_quantity', 'warehouse_id', 'merchant_id',
            'shop_id', 'stock_status', 'is_delete', 'create_time', 'update_time']

STOCK_COLS = ['id', 'goods_no', 'goods_name', 'warehouse_no', 'warehouse_name', 'stock_status',
              'stock_type', 'total_num', 'usable_num', 'erp_goods_id', 'erp_goods_sku_id',
              'warehouse_id', 'warehouse_type', 'merchant_id', 'goods_id', 'shop_id',
              'create_time', 'update_time']


def gen_shipment(db, rnd, stats):
    log('生成发货单与发货明细')
    rows = db.query("""select id, order_num, shop_id, merchant_id, order_time, shipping_time,
                              shipping_number, shipping_company, ship_type, order_status
                       from erp_sales_order where order_status in (2,3,101) order by id""")
    ship, ship_item = [], []
    sh_id, shi_id = 1, 1
    item_by_order = {}
    cur = db.conn.cursor()
    cur.execute("select order_id, id, goods_id, goods_sku_id, goods_title, goods_num, goods_spec, sku_num, quantity from erp_sales_order_item")
    for r in cur.fetchall():
        item_by_order.setdefault(r[0], []).append(r)

    for (oid, onum, shop_id, mid, otime, stime, snum, scomp, ship_type, ostatus) in rows:
        if not stime:
            continue
        code = {'顺丰速运': 'SF', '中通快递': 'ZTO', '圆通速递': 'YTO', '韵达快递': 'YUNDA',
                '申通快递': 'STO', '极兔速递': 'HTKY', 'EMS': 'EMS'}.get(scomp, 'SF')
        ship.append((sh_id, shop_id, 1, oid, onum, otime, 0, 0, '', 1, scomp, code, snum,
                     money(rnd.uniform(3.5, 12)), stime, '系统', 2 if ostatus == 3 else 1, stime))
        for it in item_by_order.get(oid, []):
            ship_item.append((shi_id, sh_id, 0, 0, shop_id, oid, onum, otime, it[1], it[2], it[3],
                              it[4], it[5], it[6], it[7], it[8], 2, stime))
            shi_id += 1
        sh_id += 1
        if len(ship) >= 10000:
            db.insert('erp_shipment', SHIP_COLS, ship); ship = []
            db.insert('erp_shipment_item', SHIPI_COLS, ship_item); ship_item = []
    db.insert('erp_shipment', SHIP_COLS, ship)
    db.insert('erp_shipment_item', SHIPI_COLS, ship_item)
    db.commit()
    stats['n_shipments'] = sh_id - 1
    stats['n_shipment_items'] = shi_id - 1
    log('发货单 %d / 明细 %d' % (sh_id - 1, shi_id - 1))


SHIP_COLS = ['id', 'shop_id', 'shop_type', 'order_id', 'order_num', 'order_time', 'shipper', 'supplier_id', 'supplier',
             'ship_type', 'ship_company', 'ship_company_code', 'ship_code', 'ship_fee', 'ship_time',
             'ship_operator', 'ship_status', 'create_time']

SHIPI_COLS = ['id', 'shipment_id', 'shipper', 'shop_type', 'shop_id', 'order_id', 'order_num',
              'order_time', 'order_item_id', 'erp_goods_id', 'erp_sku_id', 'goods_title', 'goods_num',
              'goods_spec', 'sku_num', 'quantity', 'stock_status', 'create_time']


def gen_settlement(db, rnd, stats):
    log('生成订单结算单（利润核算）')
    cur = db.conn.cursor()
    cur.execute("""select o.id, o.order_num, o.shop_id, o.merchant_id, o.payment, o.post_fee, o.order_time,
                          coalesce(sum(i.payment),0),
                          coalesce(sum(i.quantity * coalesce(k.pur_price, i.goods_price * 0.55)),0)
                   from erp_sales_order o
                   join erp_sales_order_item i on i.order_id = o.id
                   left join o_goods_sku k on k.id = i.goods_sku_id
                   where o.order_status = 3
                   group by o.id, o.order_num, o.shop_id, o.merchant_id, o.payment, o.post_fee, o.order_time""")
    rows = []
    sid = 1
    for (oid, onum, shop_id, mid, payment, post_fee, otime, item_pay, cost_est) in cur.fetchall():
        sales = money(payment)
        cost = money(cost_est)
        ship_fee = money(post_fee if post_fee and post_fee > 0 else rnd.uniform(4, 9))
        plat_fee = money(sales * 0.08)
        mkt_fee = money(sales * 0.04) if rnd.random() < 0.35 else 0.0
        other = money(rnd.uniform(0.5, 2.5))
        total_cost = money(cost + ship_fee + plat_fee + mkt_fee + other)
        profit = money(sales - total_cost)
        rate = round(profit / sales * 100, 2) if sales else 0.0
        rows.append((sid, 'JS%s%06d' % (otime.strftime('%y%m%d'), sid % 1000000), mid, shop_id,
                     oid, onum, sales, cost, ship_fee, plat_fee, mkt_fee, other, total_cost,
                     profit, rate, 1, 1, 'system', otime))
        sid += 1
        if len(rows) >= 10000:
            db.insert('fms_order_settlement', SET_COLS, rows); rows = []
    db.insert('fms_order_settlement', SET_COLS, rows)
    db.commit()
    stats['n_settlement'] = sid - 1
    log('结算单 %d' % (sid - 1))


SET_COLS = ['id', 'settlement_no', 'merchant_id', 'shop_id', 'order_id', 'order_no', 'sales_amount',
            'purchase_cost', 'shipping_fee', 'platform_fee', 'marketing_fee', 'other_fee',
            'total_cost', 'profit', 'profit_rate', 'version', 'status', 'create_by', 'create_time']


def write_report(db, stats, args, days, day_stat):
    log('汇总统计并输出报告')
    cur = db.conn.cursor()
    lines = []
    lines.append('# ERP 仿真数据生成报告')
    lines.append('')
    lines.append('生成时间：%s' % datetime.now().strftime('%Y-%m-%d %H:%M:%S'))
    lines.append('')
    lines.append('## 运行参数')
    lines.append('')
    lines.append('| 参数 | 值 |')
    lines.append('| --- | --- |')
    lines.append('| 数据窗口 | %s ~ %s（%d 天） |' % (days[0], days[-1], len(days)))
    lines.append('| 目标订单量 | %d |' % args.orders)
    lines.append('| 商品数 / SKU 数 | %d / %d |' % (stats.get('n_goods', 0), len(stats.get('sku_wh', {}))))
    lines.append('| 随机种子 | %d（同种子结果可复现） |' % args.seed)
    lines.append('')
    lines.append('## 各表行数')
    lines.append('')
    lines.append('| 表 | 行数 |')
    lines.append('| --- | ---: |')
    tables = ['erp_sales_order', 'erp_sales_order_item', 'erp_shipment', 'erp_shipment_item',
              'erp_purchase_order', 'erp_purchase_order_item', 'o_goods_inventory_operation',
              'o_goods_inventory', 'erp_warehouse_goods_stock', 'fms_order_settlement',
              'o_goods', 'o_goods_sku', 'erp_supplier', 'o_shop', 'erp_warehouse']
    for t in tables:
        cur.execute('select count(*) from ' + t)
        lines.append('| %s | %s |' % (t, format(cur.fetchone()[0], ',')))
    lines.append('')
    cur.execute("""select count(*), round(sum(payment),2), round(avg(payment),2)
                   from erp_sales_order where order_status = 3""")
    c, gmv, aov = cur.fetchone()
    lines.append('## 业务规模')
    lines.append('')
    lines.append('| 指标 | 值 |')
    lines.append('| --- | ---: |')
    lines.append('| 已完成订单数 | %s |' % format(c, ','))
    lines.append('| 已完成订单 GMV | %s 元 |' % format(gmv or 0, ','))
    lines.append('| 客单价 | %s 元 |' % (aov or 0))
    lines.append('| 出库件数 | %s |' % format(stats.get('outbound_total', 0), ','))
    lines.append('| 缺货件数 / 缺货率 | %s / %.2f%% |' % (format(stats.get('shortage_total', 0), ','),
                    100.0 * stats.get('shortage_total', 0) / max(1, stats.get('outbound_total', 1))))
    lines.append('| 采购准时率 | %.2f%% |' % stats.get('po_ontime_rate', 0.0))
    lines.append('| 采购单 / 库存流水 | %s / %s |' % (format(stats.get('n_purchase', 0), ','),
                    format(stats.get('n_inv_ops', 0), ',')))
    lines.append('')
    lines.append('## 订单状态分布')
    lines.append('')
    lines.append('| 状态 | 含义 | 订单数 |')
    lines.append('| ---: | --- | ---: |')
    meaning = {0: '新订单', 1: '待发货', 2: '已发货', 3: '已完成', 11: '已取消', 12: '退款中', 21: '待付款', 101: '部分发货'}
    cur.execute('select order_status, count(*) from erp_sales_order group by order_status order by order_status')
    for st, n in cur.fetchall():
        lines.append('| %s | %s | %s |' % (st, meaning.get(st, ''), format(n, ',')))
    lines.append('')
    lines.append('## 月度趋势')
    lines.append('')
    lines.append('| 月份 | 订单数 | GMV（元） |')
    lines.append('| --- | ---: | ---: |')
    cur.execute("""select date_format(order_time, '%Y-%m') ym, count(*), round(sum(payment),2)
                   from erp_sales_order group by ym order by ym""")
    for ym, n, g in cur.fetchall():
        lines.append('| %s | %s | %s |' % (ym, format(n, ','), format(g or 0, ',')))
    lines.append('')
    lines.append('## 数据特征说明')
    lines.append('')
    lines.append('- 订单量按「月度季节系数 × 星期系数 × 年内增长」分配，双 11 约为日常 2.35 倍，春节为 0.62 倍')
    lines.append('- 下单时刻按真实电商作息加权，20:00-23:00 为高峰')
    lines.append('- SKU 销量服从长尾分布（Zipf 近似）：少量爆款贡献主要销量')
    lines.append('- 订单状态按 已完成 60% / 已发货 14% / 待发货 8% / 部分发货 3% / 已取消 7% / 待付款 5% / 退款中 2% / 新订单 1% 分布')
    lines.append('- 库存按「再订货点 + 安全库存」补货策略驱动，采购提前期按供应商区分（2~14 天），并模拟 16% 的到货延迟与 4% 的供应商短装')
    lines.append('- 12% 的商品为供应商代发，不占用仓库存')
    lines.append('')
    path = os.path.abspath(args.out)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines))
    log('报告已写入 ' + path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--orders', type=int, default=150000)
    ap.add_argument('--days', type=int, default=366)
    ap.add_argument('--end', default='2026-11-30')
    ap.add_argument('--seed', type=int, default=20261130)
    ap.add_argument('--goods', type=int, default=150)
    ap.add_argument('--reset', action='store_true')
    ap.add_argument('--out', default=os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'docs', '数据生成报告.md'))
    args = ap.parse_args()

    rnd = random.Random(args.seed)
    t0 = time.time()
    db = Db()
    if args.reset:
        reset(db)

    dims = gen_dims(db, rnd, args.goods)
    db.commit()
    log('商品 %d / SKU %d' % (args.goods, len(dims['skus'])))

    end_d = datetime.strptime(args.end, '%Y-%m-%d').date()
    days = [end_d - timedelta(days=args.days - 1 - i) for i in range(args.days)]

    weights = []
    for i, d in enumerate(days):
        g = 1.0 + 0.30 * (i / float(max(1, len(days) - 1)))
        weights.append(MONTH_SEASON.get(d.month, 1.0) * WEEKDAY_FACTOR[d.weekday()] * g * rnd.uniform(0.92, 1.08))
    s = sum(weights)
    counts = [max(1, int(round(args.orders * w / s))) for w in weights]
    diff = args.orders - sum(counts)
    i = 0
    while diff != 0:
        j = i % len(counts)
        if diff > 0:
            counts[j] += 1; diff -= 1
        elif counts[j] > 1:
            counts[j] -= 1; diff += 1
        i += 1

    stats = dict(n_goods=args.goods)
    outbound, refunds, sku_wh, day_stat = gen_orders(db, rnd, dims, days, counts, args, stats)
    gen_supply(db, rnd, dims, days, outbound, refunds, sku_wh, stats)
    gen_shipment(db, rnd, stats)
    gen_settlement(db, rnd, stats)
    write_report(db, stats, args, days, day_stat)
    db.close()
    log('全部完成，用时 %.1fs' % (time.time() - t0))


if __name__ == '__main__':
    main()
