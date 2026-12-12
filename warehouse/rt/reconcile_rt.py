# -*- coding: utf-8 -*-
"""
实时链路 vs 离线数仓 对账
=========================
同一天的数据，两条链路各算一遍：
  A 离线：ads.ads_gmv_day（T+1 批次产出）
  B 实时明细：rt.rt_order_cdc（按 order_id upsert 后的最新状态）
  C 实时窗口：rt.rt_sales_10s（10 秒窗口，统计的是"变更脉冲"，跨窗更新的订单会重复计入）

判定：A 与 B 应基本一致（同一批订单的两种算法），偏差 > 5% 视为不通过；
      C 天然高于 B，属于口径差异，仅做展示与解释。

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

    off = q("""SELECT COALESCE(order_cnt,0), COALESCE(gmv,0) FROM ads.ads_gmv_day WHERE stat_date=%s""", (d,))
    if not off:
        print('离线层没有 %s 的数据，先执行 daily --date %s 再对账' % (d, d))
        return 2
    off_cnt, off_gmv = int(off[0]), float(off[1])

    rt = q("""SELECT COUNT(*), COALESCE(SUM(payment),0) FROM rt.rt_order_cdc
              WHERE DATE(order_time)=%s AND order_status NOT IN (0,11,21,29)""", (d,))
    rt_cnt, rt_gmv = int(rt[0]), float(rt[1])

    win = q("""SELECT COALESCE(SUM(order_cnt),0), COALESCE(SUM(gmv),0) FROM rt.rt_sales_10s
               WHERE DATE(win_start)=%s""", (d,))
    win_cnt, win_gmv = int(win[0]), float(win[1])

    def dev(a_, b_):
        base = max(1.0, float(a_))
        return (float(b_) - float(a_)) / base * 100.0

    dev_cnt = dev(off_cnt, rt_cnt)
    dev_gmv = dev(off_gmv, rt_gmv)
    ok = abs(dev_cnt) <= 5.0 and abs(dev_gmv) <= 5.0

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
    lines.append('| 偏差 | 订单数 | GMV | 结论 |')
    lines.append('| --- | ---: | ---: | --- |')
    lines.append('| B vs A | %+.2f%% | %+.2f%% | %s |' % (dev_cnt, dev_gmv, '通过（≤5%）' if ok else '**未通过**'))
    lines.append('| C vs B | %+.2f%% | %+.2f%% | 口径差异：C 含取消单的订单数，B 只算有效订单；GMV 两者应一致 |' % (dev(rt_cnt, win_cnt), dev(rt_gmv, win_gmv)))
    lines.append('')
    if ok:
        lines.append('> 结论：实时明细（B）与离线（A）在订单数与 GMV 上偏差不超过 5%，两条链路对同一批数据算出的结果一致。')
    else:
        lines.append('> 结论：偏差超阈值，需要排查采集器丢数、窗口去重或离线抽取窗口。')

    out = os.path.abspath(a.out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with io.open(out, 'w', encoding='utf-8') as f:
        f.write('\n'.join(lines))

    print('\n'.join(lines))
    print('\n报告已写入 %s' % out)
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
