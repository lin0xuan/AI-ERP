# -*- coding: utf-8 -*-
"""
实时流量生成器
==============
持续向业务库 erp_src.erp_sales_order 写入新订单并推进状态，
让 binlog 持续产生 INSERT/UPDATE 事件，用于验证实时链路。

用法：
  python rt/live_orders.py --rate 3 --minutes 0        # 每秒 3 单，一直跑
  python rt/live_orders.py --rate 5 --minutes 2        # 跑 2 分钟
"""
import argparse, os, random, sys, time
from datetime import datetime, timedelta

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))
import pymysql

DB = dict(host='127.0.0.1', port=3307, user='root', password='', database='erp_src', charset='utf8mb4')

PROVINCES = [('广东省', '深圳市', 8), ('广东省', '广州市', 5), ('浙江省', '杭州市', 4), ('上海市', '上海市', 4),
             ('北京市', '北京市', 4), ('江苏省', '苏州市', 3), ('四川省', '成都市', 2), ('湖北省', '武汉市', 2)]
CARRIERS = ['顺丰速运', '中通快递', '圆通速递', '韵达快递', '极兔速递']
NAMES = '赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨'


def now():
    return datetime.now()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--rate', type=float, default=3.0, help='每秒新增订单数')
    ap.add_argument('--minutes', type=float, default=0, help='运行分钟数，0 表示一直跑')
    ap.add_argument('--seed', type=int, default=None)
    a = ap.parse_args()
    rnd = random.Random(a.seed if a.seed is not None else os.getpid())

    conn = pymysql.connect(**DB, autocommit=True)
    cur = conn.cursor()
    cur.execute('SELECT MAX(id) FROM erp_sales_order')
    oid = (cur.fetchone()[0] or 0) + 1
    cur.execute('SELECT id FROM o_shop')
    shops = [r[0] for r in cur.fetchall()] or [1]
    cur.execute('''SELECT k.id, k.goods_id, k.sku_code, k.sku_name, k.retail_price, g.name, g.goods_num
                   FROM o_goods_sku k JOIN o_goods g ON g.id = k.goods_id
                   WHERE g.status = 1 LIMIT 500''')
    skus = cur.fetchall()
    cur.execute('SELECT COALESCE(MAX(id), 0) FROM erp_sales_order_item')
    item_id = cur.fetchone()[0] + 1

    pending = []          # 待推进状态的订单 (id, num, 放入时间, 目标状态)
    t_end = time.time() + a.minutes * 60 if a.minutes else None
    interval = 1.0 / max(0.2, a.rate)
    total = 0

    print('[live] 开始：%s 单/秒，库 %s:%s' % (a.rate, DB['host'], DB['port']), flush=True)
    try:
        while t_end is None or time.time() < t_end:
            n = 1 if a.rate <= 5 else max(1, min(50, int(a.rate / 10)))
            rows = []
            items = []
            for _ in range(n):
                sku = rnd.choice(skus)
                qty = rnd.choice([1, 1, 1, 2, 3])
                price = float(sku[4] or 99)
                amount = round(price * qty, 2)
                shop = rnd.choice(shops)
                prov, city, w = rnd.choices(PROVINCES, weights=[p[2] for p in PROVINCES])[0]
                ts = now()
                num = 'LIVE%s%06d' % (ts.strftime('%y%m%d%H%M%S'), oid % 1000000)
                rows.append(dict(id=oid, num=num, shop=shop, amount=amount,
                                 prov=prov, city=city, ts=ts))
                # 同步写订单明细：否则 DWD 的"订单金额=明细合计"与品类口径都会失真
                items.append(dict(id=item_id, oid=oid, num=num, sku_id=sku[0], goods_id=sku[1],
                                  sku_name=sku[3], goods_name=sku[5], goods_num=sku[6],
                                  price=price, amount=amount, qty=qty, shop=shop, ts=ts))
                item_id += 1
                pending.append((oid, num, ts, rnd.choice(['ship', 'ship', 'ship', 'cancel'])))
                oid += 1
                total += 1
            cur.executemany("""INSERT INTO erp_sales_order
                (id, order_num, shop_id, merchant_id, order_status, refund_status,
                 goods_amount, post_fee, amount, payment, receiver_name, province, city,
                 ship_type, order_time, create_time, update_time, has_gift, customer_type)
                VALUES (%s,%s,%s,1,1,1,%s,0,%s,%s,%s,%s,%s,0,%s,%s,%s,0,0)""",
                [(r['id'], r['num'], r['shop'], r['amount'], r['amount'], r['amount'],
                  rnd.choice(['张伟', '李娜', '王强', '刘洋', '陈静']), r['prov'], r['city'],
                  r['ts'], r['ts'], r['ts']) for r in rows])
            cur.executemany("""INSERT INTO erp_sales_order_item
                (id, order_id, order_num, sub_order_num, goods_id, goods_sku_id, goods_title, goods_num,
                 sku_num, goods_spec, goods_price, item_amount, payment, quantity, refund_count, refund_status,
                 order_status, create_time, shop_id, merchant_id, is_gift, ship_status, owner_merchant_id, has_push_erp)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                [(it['id'], it['oid'], it['num'], 'SUB' + it['num'][-9:], it['goods_id'], it['sku_id'],
                  it['goods_name'], it['goods_num'], it['sku_name'], '', it['price'], it['amount'],
                  it['amount'], it['qty'], 0, 1, 1, it['ts'], it['shop'], 1, 0, 0, 1, 1) for it in items])

            # 推进历史订单状态：待发货 -> 已发货/已完成，或取消
            remain = []
            for (pid, pnum, born, target) in pending:
                age = (now() - born).total_seconds()
                if age < 3:
                    remain.append((pid, pnum, born, target))
                    continue
                if target == 'cancel':
                    cur.execute("""UPDATE erp_sales_order
                                   SET order_status = 11, payment = 0, update_time = %s
                                   WHERE id = %s""", (now(), pid))
                else:
                    st = 3 if age > 12 else 2
                    cur.execute("""UPDATE erp_sales_order
                                   SET order_status = %s,
                                       shipping_time = %s,
                                       shipping_company = %s,
                                       shipping_number = %s,
                                       update_time = %s
                                   WHERE id = %s""",
                                (st, now(), rnd.choice(CARRIERS),
                                 'SF%012d' % rnd.randint(10 ** 11, 10 ** 12 - 1), now(), pid))
            pending = remain
            if total % 20 == 0:
                print('[live] 已写入 %d 单，待推进 %d 单' % (total, len(pending)), flush=True)
            time.sleep(n * interval)
    except KeyboardInterrupt:
        print('\n[live] 手动停止', flush=True)
    finally:
        conn.close()
        print('[live] 共写入 %d 单' % total, flush=True)


if __name__ == '__main__':
    main()
