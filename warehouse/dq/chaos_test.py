# -*- coding: utf-8 -*-
"""
数据质量故障演练
================
在源端与贴源层注入脏数据，跑一次 T+1，验证质量规则能拦住；随后恢复并复跑。

注入项：
  A1 订单金额 +100           -> ODS_003 金额恒等式
  A2 发货时间早于下单时间     -> ODS_005 时间顺序
  A3 订单明细数量改为 0       -> ODS_006 数量为正
  B1 贴源层重复写入同一订单号 -> ODS_001 唯一性（源表有唯一索引，重复只会出现在贴源层）

用法：python dq/chaos_test.py --date 2026-11-30
"""
import argparse, json, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))
import pymysql

with open(os.path.join(ROOT, 'conf', 'warehouse.json'), encoding='utf-8') as f:
    CONF = json.load(f)

SRC = dict(CONF['source']); SRC['autocommit'] = True
ODS = dict(CONF['mysql']); ODS['autocommit'] = True
PY = sys.executable


def q(cfg, sql, args=()):
    c = pymysql.connect(**cfg)
    try:
        cur = c.cursor()
        cur.execute(sql, args)
        return cur.fetchall()
    except Exception:
        c.rollback()
        raise
    finally:
        c.close()


def run(cmd, quiet=True):
    print('\n$ ' + ' '.join(cmd), flush=True)
    p = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, encoding='utf-8', errors='ignore')
    out = (p.stdout or '') + (p.stderr or '')
    for line in out.splitlines():
        if ('DQ 完成' in line) or ('FAILED' in line) or ('====' in line):
            print('  ' + line)
    if p.returncode != 0 and not quiet:
        print(out)
    return out


def dq_score(date):
    r = q(ODS, 'SELECT score, passed_rules, failed_rules FROM dq.dq_batch WHERE stat_date=%s', (date,))
    return r[0] if r else (None, None, None)


def failed_rules(date):
    return q(ODS, """SELECT rule_id, detail, fail_rows FROM dq.dq_result
                     WHERE stat_date=%s AND status='FAIL' ORDER BY rule_id""", (date,))


def show(title, date):
    print('\n' + title)
    s = dq_score(date)
    print('  质量分 %.2f（通过 %s / 失败 %s）' % (s[0] or 0, s[1], s[2]))
    rows = failed_rules(date)
    for r in rows:
        print('  [FAIL] %-8s %-22s 失败行=%s' % (r[0], r[1], r[2]))
    if not rows:
        print('  无失败规则')
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', default='2026-11-30')
    a = ap.parse_args()
    d = a.date

    print('=== 0. 基线 ===')
    show('  基线状态：', d)

    order = q(ODS, """SELECT id, order_num, amount, order_time FROM erp_src.erp_sales_order
                      WHERE DATE(order_time)=%s AND order_status=3 AND shipping_time IS NOT NULL
                      ORDER BY id LIMIT 1""", (d,))[0]
    oid, onum, amount, otime = order
    item = q(ODS, """SELECT id, quantity FROM erp_src.erp_sales_order_item
                     WHERE order_id=%s ORDER BY id LIMIT 1""", (oid,))[0]
    item_id, item_qty = item
    print('\n选中订单 id=%s（%s），订单明细 id=%s' % (oid, onum, item_id))

    # 备份原值，保证 finally 一定能还原
    q(ODS, """CREATE TABLE IF NOT EXISTS erp_src.chaos_backup (
                order_id BIGINT PRIMARY KEY, amount DOUBLE, shipping_time DATETIME,
                item_id BIGINT, item_qty INT)""")
    q(ODS, """REPLACE INTO erp_src.chaos_backup
              SELECT %s, o.amount, o.shipping_time, %s, %s
              FROM erp_src.erp_sales_order o WHERE o.id=%s""", (oid, item_id, item_qty, oid))

    try:
        print('\n=== 1. 注入脏数据 ===')
        q(ODS, "UPDATE erp_src.erp_sales_order SET amount = amount + 100 WHERE id=%s", (oid,))
        print('  A1 订单金额 +100')
        q(ODS, "UPDATE erp_src.erp_sales_order SET shipping_time = DATE_SUB(order_time, INTERVAL 2 HOUR) WHERE id=%s", (oid,))
        print('  A2 发货时间提前到下单前 2 小时')
        q(ODS, "UPDATE erp_src.erp_sales_order_item SET quantity = 0 WHERE id=%s", (item_id,))
        print('  A3 明细数量改为 0')

        run([PY, 'etl/run_batch.py', 'daily', '--date', d])
        bad_a = show('=== 2. 注入后（源端）===', d)

        print('\n=== 3. 恢复源端 ===')
        q(ODS, """UPDATE erp_src.erp_sales_order o JOIN erp_src.chaos_backup b ON b.order_id=o.id
                  SET o.amount=b.amount, o.shipping_time=b.shipping_time WHERE o.id=%s""", (oid,))
        q(ODS, """UPDATE erp_src.erp_sales_order_item i JOIN erp_src.chaos_backup b ON b.item_id=i.id
                  SET i.quantity=b.item_qty WHERE i.id=%s""", (item_id,))
        run([PY, 'etl/run_batch.py', 'daily', '--date', d])
        show('=== 4. 恢复后 ===', d)

        # B1：贴源层重复推送（源表有唯一索引，重复写在 ODS 侧模拟）
        print('\n=== 5. 贴源层注入重复订单号 ===')
        max_id = q(ODS, 'SELECT MAX(id) + 1 FROM ods.ods_sales_order')[0][0]
        q(ODS, """INSERT INTO ods.ods_sales_order
                  (id, order_num, shop_id, merchant_id, order_status, refund_status, goods_amount, post_fee,
                   amount, payment, seller_discount, platform_discount, province, city, town,
                   order_time, ship_type, create_time, update_time, _biz_date, _batch_id, _extract_time)
                  SELECT %s, order_num, shop_id, merchant_id, order_status, refund_status, goods_amount, post_fee,
                         amount, payment, seller_discount, platform_discount, province, city, town,
                         order_time, ship_type, create_time, update_time, _biz_date, _batch_id, NOW()
                  FROM ods.ods_sales_order WHERE id=%s""", (max_id, oid))
        run([PY, 'etl/run_batch.py', 'dq', '--date', d])
        show('=== 6. 重复数据检验 ===', d)
        q(ODS, 'DELETE FROM ods.ods_sales_order WHERE id=%s', (max_id,))
        run([PY, 'etl/run_batch.py', 'dq', '--date', d])
        show('=== 7. 清理后 ===', d)
    finally:
        # 兜底还原
        q(ODS, """UPDATE erp_src.erp_sales_order o JOIN erp_src.chaos_backup b ON b.order_id=o.id
                  SET o.amount=b.amount, o.shipping_time=b.shipping_time WHERE o.id=%s""", (oid,))
        q(ODS, """UPDATE erp_src.erp_sales_order_item i JOIN erp_src.chaos_backup b ON b.item_id=i.id
                  SET i.quantity=b.item_qty WHERE i.id=%s""", (item_id,))
        q(ODS, 'DROP TABLE IF EXISTS erp_src.chaos_backup')
        print('\n[兜底] 源端数据已还原')


if __name__ == '__main__':
    main()
