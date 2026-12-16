# -*- coding: utf-8 -*-
"""
实时链路 vs 离线数仓 对账
=========================
同一天的数据，两条链路各算一遍：
  A 离线：ads.ads_gmv_day + dwd.dwd_sales_order（T+1 批次产出）
  B 实时明细：rt.rt_order_cdc（按 order_id upsert 后的最新状态）
  C 实时窗口：rt.rt_sales_10s（10 秒窗口，统计的是"变更脉冲"，跨窗更新的订单会重复计入）

校验项：
  1. 汇总口径：订单数 / GMV / 退款金额（偏差 > 5% 视为不通过）
  2. 明细口径：订单级支付金额、订单状态、退款状态不一致数，以及两侧订单差集
  3. C 与 B 天然存在口径差异（C 含取消单的订单数），仅做展示与解释

用法：
  python rt/reconcile_rt.py --date 2026-12-04
  python rt/reconcile_rt.py --date 2026-12-04 --run-offline   # 先跑一次离线 daily 再对账
"""
import argparse, io, os, subprocess, sys
from datetime import datetime

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))
import pymysql

DB = dict(host='127.0.0.1', port=3307, user='root', password='', database='ods', charset='utf8mb4')
VALID_STATUS = "NOT IN (0,11,21,29)"


def q(sql, args=()):
    c = pymysql.connect(**DB)
    try:
        cur = c.cursor()
        cur.execute(sql, args)
        return cur.fetchone()
    finally:
        c.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', default=datetime.now().strftime('%Y-%m-%d'))
    ap.add_argument('--run-offline', action='store_true')
    ap.add_argument('--out', default=os.path.join(ROOT, 'docs', '实时对账报告.md'))
    a = ap.parse_args()
    d = a.date

    if a.run_offline:
        print('[reconcile] 先跑离线批次 %s' % d)
        p = subprocess.run([sys.executable, os.path.join(ROOT, 'etl', 'run_batch.py'), 'daily', '--date', d],
                           cwd=ROOT, capture_output=True, text=True, encoding='utf-8', errors='ignore')
        for line in (p.stdout or '').splitlines()[-6:]:
            print('  ' + line)

    off = q("""SELECT COALESCE(order_cnt,0), COALESCE(gmv,0), COALESCE(refund_amount,0)
               FROM ads.ads_gmv_day WHERE stat_date=%s""", (d,))
    if not off:
        print('离线层没有 %s 的数据，先执行 daily --date %s 再对账' % (d, d))
        return 2
    off_cnt, off_gmv, off_refund = int(off[0]), float(off[1]), float(off[2])

    rt = q("""SELECT COUNT(*), COALESCE(SUM(payment),0),
                     COALESCE(SUM(CASE WHEN refund_status IN (3,4) THEN payment ELSE 0 END),0)
              FROM rt.rt_order_cdc
              WHERE DATE(order_time)=%s AND order_status %s""" % ('%s', VALID_STATUS), (d,))
    rt_cnt, rt_gmv, rt_refund = int(rt[0]), float(rt[1]), float(rt[2])

    win = q("""SELECT COALESCE(SUM(order_cnt),0), COALESCE(SUM(gmv),0) FROM rt.rt_sales_10s
               WHERE DATE(win_start)=%s""", (d,))
    win_cnt, win_gmv = int(win[0]), float(win[1])

    # 明细级一致性：同一批有效订单在离线 DWD 与实时明细中的字段差异
    rt_only = int(q("""SELECT COUNT(*) FROM rt.rt_order_cdc r
                       LEFT JOIN dwd.dwd_sales_order o ON o.order_id = r.order_id AND o.order_date = %s
                       WHERE DATE(r.order_time) = %s AND r.order_status %s AND o.order_id IS NULL""" % ('%s', '%s', VALID_STATUS),
                      (d, d))[0])
    off_only = int(q("""SELECT COUNT(*) FROM dwd.dwd_sales_order o
                        LEFT JOIN rt.rt_order_cdc r ON r.order_id = o.order_id
                        WHERE o.order_date = %s AND o.is_valid = 1 AND r.order_id IS NULL""", (d,))[0])
    pay_diff = q("""SELECT COUNT(*), COALESCE(SUM(ABS(o.payment - r.payment)), 0)
                    FROM dwd.dwd_sales_order o
                    JOIN rt.rt_order_cdc r ON r.order_id = o.order_id
                    WHERE o.order_date = %s AND o.is_valid = 1 AND DATE(r.order_time) = %s
                      AND ABS(COALESCE(o.payment, 0) - COALESCE(r.payment, 0)) > 0.005""", (d, d))
    pay_diff_cnt, pay_diff_amt = int(pay_diff[0]), float(pay_diff[1])
    status_diff = int(q("""SELECT COUNT(*) FROM dwd.dwd_sales_order o
                           JOIN rt.rt_order_cdc r ON r.order_id = o.order_id
                           WHERE o.order_date = %s AND o.is_valid = 1 AND DATE(r.order_time) = %s
                             AND (COALESCE(o.order_status, -1) <> COALESCE(r.order_status, -1)
                                  OR COALESCE(o.refund_status, -1) <> COALESCE(r.refund_status, -1))""", (d, d))[0])

    def dev(a_, b_):
        base = max(1.0, float(a_))
        return (float(b_) - float(a_)) / base * 100.0

    dev_cnt = dev(off_cnt, rt_cnt)
    dev_gmv = dev(off_gmv, rt_gmv)
    dev_refund = dev(off_refund, rt_refund)
    summary_ok = abs(dev_cnt) <= 5.0 and abs(dev_gmv) <= 5.0 and abs(dev_refund) <= 5.0
    detail_ok = rt_only == 0 and off_only == 0 and pay_diff_cnt == 0 and status_diff == 0
    ok = summary_ok and detail_ok

    lines = []
    lines.append('# 实时链路 vs 离线数仓 对账报告')
    lines.append('')
    lines.append('对账日期：%s　生成时间：%s' % (d, datetime.now().strftime('%Y-%m-%d %H:%M:%S')))
    lines.append('')
    lines.append('| 口径 | 订单数 | GMV（元） | 说明 |')
    lines.append('| --- | ---: | ---: | --- |')
    lines.append('| A 离线 ADS（T+1） | %s | %s | ads.ads_gmv_day，权威口径 |' % (format(off_cnt, ','), format(round(off_gmv, 2), ',')))
    lines.append('| B 实时明细（按单 upsert） | %s | %s | rt.rt_order_cdc，只保留每单最新状态 |' % (format(rt_cnt, ','), format(round(rt_gmv, 2), ',')))
    lines.append('| C 实时窗口（10s 累计） | %s | %s | rt.rt_sales_10s，按窗口内每单最新状态计数，含取消单 |' % (format(win_cnt, ','), format(round(win_gmv, 2), ',')))
    lines.append('')
    lines.append('## 一、汇总口径偏差')
    lines.append('')
    lines.append('| 对账项 | 离线 | 实时 | 偏差 | 结论 |')
    lines.append('| --- | ---: | ---: | ---: | --- |')
    lines.append('| 订单数 | %s | %s | %+.2f%% | %s |' % (
        format(off_cnt, ','), format(rt_cnt, ','), dev_cnt, '通过' if abs(dev_cnt) <= 5.0 else '**未通过**'))
    lines.append('| GMV（元） | %s | %s | %+.2f%% | %s |' % (
        format(round(off_gmv, 2), ','), format(round(rt_gmv, 2), ','), dev_gmv, '通过' if abs(dev_gmv) <= 5.0 else '**未通过**'))
    lines.append('| 退款金额（元） | %s | %s | %+.2f%% | %s |' % (
        format(round(off_refund, 2), ','), format(round(rt_refund, 2), ','), dev_refund, '通过' if abs(dev_refund) <= 5.0 else '**未通过**'))
    lines.append('| C vs B 订单数 | %s | %s | %+.2f%% | 口径差异：C 含取消单 |' % (
        format(rt_cnt, ','), format(win_cnt, ','), dev(rt_cnt, win_cnt)))
    lines.append('| C vs B GMV | %s | %s | %+.2f%% | 两者应一致 |' % (
        format(round(rt_gmv, 2), ','), format(round(win_gmv, 2), ','), dev(rt_gmv, win_gmv)))
    lines.append('')
    lines.append('## 二、订单级明细一致性')
    lines.append('')
    lines.append('| 检查项 | 差异数 | 说明 | 结论 |')
    lines.append('| --- | ---: | --- | --- |')
    lines.append('| 仅实时存在、离线缺失 | %d | rt 有效订单在 dwd 中找不到 | %s |' % (rt_only, '通过' if rt_only == 0 else '**未通过**'))
    lines.append('| 仅离线存在、实时缺失 | %d | dwd 有效订单不在 rt 明细中（实时未覆盖或丢数） | %s |' % (off_only, '通过' if off_only == 0 else '**未通过**'))
    lines.append('| 支付金额不一致 | %d | 差异金额合计 %.2f 元 | %s |' % (pay_diff_cnt, pay_diff_amt, '通过' if pay_diff_cnt == 0 else '**未通过**'))
    lines.append('| 订单/退款状态不一致 | %d | 同一订单两侧状态不同 | %s |' % (status_diff, '通过' if status_diff == 0 else '**未通过**'))
    lines.append('')
    if ok:
        lines.append('> 结论：实时明细（B）与离线（A）在订单数、GMV、退款金额上偏差不超过 5%，且订单级支付金额与状态完全一致。')
    else:
        lines.append('> 结论：存在对账差异，需要排查采集器丢数、窗口去重、离线抽取窗口或迟到变更回刷。')

    out = os.path.abspath(a.out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with io.open(out, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines))

    print('\n'.join(lines))
    print('\n报告已写入 %s' % out)
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
