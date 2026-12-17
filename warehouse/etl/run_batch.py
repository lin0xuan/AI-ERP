# -*- coding: utf-8 -*-
"""
离线数仓调度入口
================
任务依赖：EXTRACT(ODS) -> DWD_FACTS -> DIM_GOODS_SCD -> DWS -> ADS -> DQ

用法：
  python etl/run_batch.py init                           # 建库建表 + 维表 + 全量回刷
  python etl/run_batch.py full                           # 全量重跑（不建表）
  python etl/run_batch.py daily --date 2026-11-30        # T+1 增量（含 3 天回刷窗口）
  python etl/run_batch.py backfill --from 2026-11-01 --to 2026-11-30
  python etl/run_batch.py dq --date 2026-11-30
  python etl/run_batch.py status
"""
import argparse, json, os, sys, time, traceback
from datetime import datetime, timedelta, date

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))
sys.path.insert(0, ROOT)
import pymysql
from dq import alert as dq_alert

CONF_PATH = os.path.join(ROOT, 'conf', 'warehouse.json')
with open(CONF_PATH, encoding='utf-8') as f:
    CONF = json.load(f)

SQL_DIR = os.path.join(ROOT, 'sql')
RULES_PATH = os.path.join(ROOT, 'dq', 'rules.json')
LOOKBACK = CONF.get('lookback_days', 2)


def log(msg):
    print('[wh] %s' % msg, flush=True)


def _to_date(value):
    if isinstance(value, datetime):
        return value.date()
    if isinstance(value, date):
        return value
    return datetime.strptime(str(value)[:10], '%Y-%m-%d').date()


def window_variables(win_start, win_end):
    """回刷窗口变量：日期边界 + 供 update_time 比较用的左闭右开时间边界"""
    ws = _to_date(win_start)
    we = _to_date(win_end)
    return dict(
        win_start=ws.strftime('%Y-%m-%d'),
        win_end=we.strftime('%Y-%m-%d'),
        win_start_dt=ws.strftime('%Y-%m-%d 00:00:00'),
        win_end_next=(we + timedelta(days=1)).strftime('%Y-%m-%d 00:00:00'),
    )


def conn(with_db=True):
    cfg = dict(CONF['mysql'])
    cfg['autocommit'] = False
    if not with_db:
        cfg.pop('database', None)
    c = pymysql.connect(**cfg)
    c.cursor().execute("SET NAMES utf8mb4")
    return c


def split_sql(text):
    lines = []
    for line in text.splitlines():
        s = line.strip()
        if s.startswith('--') or s == '':
            continue
        lines.append(line)
    body = '\n'.join(lines)
    return [x.strip() for x in body.split(';') if x.strip()]


def run_sql_file(cur, path, variables):
    with open(path, encoding='utf-8') as f:
        text = f.read()
    for k, v in variables.items():
        cur.execute('SET @%s = %%s' % k, (v,))
    for stmt in split_sql(text):
        cur.execute(stmt)


def count_rows(cur, table, col, start, end):
    cur.execute('SELECT COUNT(*) FROM %s WHERE %s BETWEEN %%s AND %%s' % (table, col), (start, end))
    return cur.fetchone()[0]


TASKS = {
    'EXTRACT': dict(layer='ods', sql=['60_ods_extract.sql'],
                    count=('ods.ods_sales_order', '_biz_date')),
    'DIMS': dict(layer='dwd', sql=['70_dwd_dims.sql'], count=None),
    'DWD_FACTS': dict(layer='dwd', sql=['71_dwd_facts.sql'],
                      count=('dwd.dwd_sales_order', 'order_date')),
    'DIM_GOODS_SCD': dict(layer='dwd', sql=['75_dim_goods_scd.sql'], count=None),
    'DWS': dict(layer='dws', sql=['80_dws_build.sql'],
                count=('dws.dws_sales_day_shop', 'stat_date')),
    'ADS': dict(layer='ads', sql=['90_ads_build.sql'],
                count=('ads.ads_gmv_day', 'stat_date')),
}


def record_batch(c, biz_date, layer, task, status, row_count=0, retry=0, err=None, started=None):
    cur = c.cursor()
    cur.execute("""INSERT INTO ods.etl_batch (biz_date, layer, task, status, row_count, retry_cnt, started_at, finished_at, error_msg)
                   VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)
                   ON DUPLICATE KEY UPDATE status=VALUES(status), row_count=VALUES(row_count),
                     retry_cnt=VALUES(retry_cnt), finished_at=VALUES(finished_at), error_msg=VALUES(error_msg)""",
                (biz_date, layer, task, status, row_count, retry, started or datetime.now(),
                 datetime.now() if status != 'RUNNING' else None, err))
    c.commit()


def run_task(biz_date, task, win_start, win_end, batch_id, retries=2):
    spec = TASKS[task]
    for attempt in range(retries + 1):
        c = conn()
        try:
            cur = c.cursor()
            record_batch(c, biz_date, spec['layer'], task, 'RUNNING', retry=attempt)
            t0 = time.time()
            variables = window_variables(win_start, win_end)
            variables.update(biz_date=_to_date(biz_date).strftime('%Y-%m-%d'),
                             batch_id=batch_id,
                             now=datetime.now().strftime('%Y-%m-%d %H:%M:%S'))
            for f in spec['sql']:
                run_sql_file(cur, os.path.join(SQL_DIR, f), variables)
            c.commit()
            rows = 0
            if spec['count']:
                rows = count_rows(cur, spec['count'][0], spec['count'][1], win_start, win_end)
            record_batch(c, biz_date, spec['layer'], task, 'SUCCESS', rows, attempt)
            log('%-14s SUCCESS  %6d 行  %.2fs  [%s ~ %s]' % (task, rows, time.time() - t0, win_start, win_end))
            c.close()
            return rows
        except Exception as e:
            c.rollback()
            record_batch(c, biz_date, spec['layer'], task, 'FAILED', 0, attempt, str(e)[:480])
            c.close()
            if attempt >= retries:
                log('%-14s FAILED  %s' % (task, e))
                raise
            log('%-14s 第 %d 次失败，重试：%s' % (task, attempt + 1, e))
            time.sleep(1)


def ensure_ddl(c):
    cur = c.cursor()
    for f in ['00_databases.sql', '10_ods_ddl.sql', '20_dwd_ddl.sql',
              '30_dws_ddl.sql', '40_ads_ddl.sql', '50_dq_ddl.sql']:
        log('执行 DDL ' + f)
        run_sql_file(cur, os.path.join(SQL_DIR, f), {})
    c.commit()


def build_dims(c, biz_date):
    cur = c.cursor()
    log('重建维表')
    run_sql_file(cur, os.path.join(SQL_DIR, '70_dwd_dims.sql'), {})
    cur.execute('SET @biz_date = %s', (biz_date,))
    run_sql_file(cur, os.path.join(SQL_DIR, '75_dim_goods_scd.sql'), dict(biz_date=biz_date))
    c.commit()


def run_dq(biz_date):
    with open(RULES_PATH, encoding='utf-8') as f:
        rules = json.load(f)['rules']
    c = conn()
    cur = c.cursor()
    cur.execute('DELETE FROM dq.dq_result WHERE stat_date = %s', (biz_date,))
    cur.execute('DELETE FROM dq.dq_batch WHERE stat_date = %s', (biz_date,))
    passed = failed = 0
    total_check = total_fail = 0
    weight_sum = weight_ok = 0.0
    details = []
    for r in rules:
        try:
            cur.execute('SET @biz_date = %s', (biz_date,))
            cur.execute(r['sql'])
            row = cur.fetchone()
            check_rows = int(row[0] or 0)
            fail_rows = int(row[1] or 0)
        except Exception as e:
            check_rows, fail_rows = 0, 1
            log('规则执行异常 %s: %s' % (r['id'], e))
        fail_rows = min(fail_rows, check_rows) if check_rows else fail_rows
        rate = 1.0 if check_rows == 0 else (check_rows - fail_rows) / float(check_rows)
        status = 'PASS' if fail_rows == 0 else 'FAIL'
        if status == 'PASS':
            passed += 1
        else:
            failed += 1
        total_check += check_rows
        total_fail += fail_rows
        weight_sum += r['weight']
        weight_ok += r['weight'] * rate
        details.append((r, check_rows, fail_rows, rate, status))
        cur.execute("""INSERT INTO dq.dq_result (stat_date, rule_id, table_name, check_rows, fail_rows, pass_rate, severity, status, detail, created_at)
                       VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,NOW())
                       ON DUPLICATE KEY UPDATE check_rows=VALUES(check_rows), fail_rows=VALUES(fail_rows),
                         pass_rate=VALUES(pass_rate), status=VALUES(status)""",
                    (biz_date, r['id'], r['table'], check_rows, fail_rows, round(rate * 100, 4),
                     r['severity'], status, r['name']))
    # 评分 = 行级加权通过率 - 命中规则的严重度扣分（单行脏数据也能被扣出来）
    base_score = 100.0 * weight_ok / weight_sum if weight_sum else 0.0
    penalty = 0.0
    for r, check_rows, fail_rows, rate, status in details:
        if status == 'FAIL':
            penalty += {'high': 2.0, 'mid': 1.0, 'low': 0.5}.get(r['severity'], 1.0)
    score = round(max(0.0, base_score - penalty), 2)
    cur.execute("""INSERT INTO dq.dq_batch (stat_date, total_rules, passed_rules, failed_rules, check_rows, fail_rows, score, created_at)
                   VALUES (%s,%s,%s,%s,%s,%s,%s,NOW())
                   ON DUPLICATE KEY UPDATE total_rules=VALUES(total_rules), passed_rules=VALUES(passed_rules),
                     failed_rules=VALUES(failed_rules), check_rows=VALUES(check_rows), fail_rows=VALUES(fail_rows), score=VALUES(score)""",
                (biz_date, len(rules), passed, failed, total_check, total_fail, score))
    record_batch(c, biz_date, 'dq', 'DQ', 'SUCCESS', len(rules))
    c.commit()
    c.close()
    log('DQ 完成：%d 条规则，通过 %d，失败 %d，质量分 %.2f' % (len(rules), passed, failed, score))
    result = dict(date=str(biz_date), total=len(rules), passed=passed, failed=failed,
                  check_rows=total_check, fail_rows=total_fail, score=score,
                  failed_rules=[d[0]['id'] + ' ' + d[0]['name'] for d in details if d[4] == 'FAIL'])
    # 质量门禁失败 -> 告警通道（飞书/钉钉/企微 Webhook，见 dq/alert.py；未配置渠道时只写日志）
    if failed > 0:
        try:
            dq_alert.notify_dq_failure(result)
        except Exception as e:
            log('DQ 告警推送异常: %s' % e)
    return result


def process_date(d, win_start, win_end, batch_id, do_dq=True):
    log('==== 处理业务日期 %s（窗口 %s ~ %s）====' % (d, win_start, win_end))
    for t in ['EXTRACT', 'DIMS', 'DWD_FACTS', 'DIM_GOODS_SCD', 'DWS', 'ADS']:
        run_task(d, t, win_start, win_end, batch_id)
    refresh_affected_history(d, win_start, win_end, batch_id)
    if do_dq:
        return run_dq(d)


# 历史分区变更探测：业务日期在回刷窗口之外、但 update_time 落在窗口内的行
# 第三项为 True 表示该来源的变更会影响累计库存快照链（需要把 DWS/ADS 重算到最大业务日期）
AFFECTED_QUERIES = [
    ('sales_order', 1, False, """
        SELECT DISTINCT DATE(order_time) FROM erp_src.erp_sales_order
        WHERE update_time >= %s AND update_time < %s"""),
    ('sales_order_item', 2, False, """
        SELECT DISTINCT DATE(i.create_time) FROM erp_src.erp_sales_order_item i
        WHERE i.update_time >= %s AND i.update_time < %s
        UNION
        SELECT DISTINCT DATE(i.create_time) FROM erp_src.erp_sales_order_item i
        JOIN erp_src.erp_sales_order o ON o.id = i.order_id
        WHERE o.update_time >= %s AND o.update_time < %s"""),
    ('purchase_order', 1, False, """
        SELECT DISTINCT order_date FROM erp_src.erp_purchase_order
        WHERE update_time >= %s AND update_time < %s"""),
    ('purchase_order_item', 1, False, """
        SELECT DISTINCT pi.order_date FROM erp_src.erp_purchase_order_item pi
        JOIN erp_src.erp_purchase_order p ON p.id = pi.order_id
        WHERE p.update_time >= %s AND p.update_time < %s"""),
    ('inventory_operation', 1, True, """
        SELECT DISTINCT DATE(create_time) FROM erp_src.o_goods_inventory_operation
        WHERE update_time >= %s AND update_time < %s"""),
    ('shipment', 1, False, """
        SELECT DISTINCT DATE(ship_time) FROM erp_src.erp_shipment
        WHERE update_time >= %s AND update_time < %s"""),
    ('shipment_item', 1, False, """
        SELECT DISTINCT DATE(create_time) FROM erp_src.erp_shipment_item
        WHERE update_time >= %s AND update_time < %s"""),
    ('settlement', 1, False, """
        SELECT DISTINCT DATE(create_time) FROM erp_src.fms_order_settlement
        WHERE update_time >= %s AND update_time < %s"""),
]

# ADS 滚动窗口指标（7 日/30 日）最多引用前 29 天的 DWS 数据
ADS_ROLLING_LOOKBACK_DAYS = 29


def collect_affected_changes(win_start, win_end):
    """找出窗口外因 update_time 变化而需要回刷的历史业务日期。

    返回 (affected, stock_affected)：
    - affected：全部受影响的历史业务日期（升序）
    - stock_affected：其中由库存流水变化引起、需要重算后续累计库存链的日期（升序）
    """
    ws = _to_date(win_start)
    we = _to_date(win_end)
    min_date = _to_date(CONF['min_date'])
    max_date = _to_date(CONF['max_date'])
    ws_dt = ws.strftime('%Y-%m-%d 00:00:00')
    we_next = (we + timedelta(days=1)).strftime('%Y-%m-%d 00:00:00')
    affected = set()
    stock_affected = set()
    c = conn(with_db=False)
    try:
        cur = c.cursor()
        for name, repeats, stock_chain, sql in AFFECTED_QUERIES:
            try:
                cur.execute(sql, (ws_dt, we_next) * repeats)
                rows = cur.fetchall()
            except Exception as e:
                # 探测失败不能静默忽略，否则批次显示成功但历史分区没有刷新
                raise RuntimeError('探测 %s 历史变更失败，批次终止：%s' % (name, e)) from e
            for (value,) in rows:
                if value is None:
                    continue
                day = _to_date(value)
                if (day < ws or day > we) and min_date <= day <= max_date:
                    affected.add(day)
                    if stock_chain:
                        stock_affected.add(day)
    finally:
        c.close()
    return sorted(affected), sorted(stock_affected)


def collect_affected_dates(win_start, win_end):
    """兼容旧调用：只返回全部受影响的历史业务日期"""
    affected, _ = collect_affected_changes(win_start, win_end)
    return affected


def refresh_affected_history(biz_date, win_start, win_end, batch_id):
    """重算窗口外受影响日期的 DWD/DWS/ADS；探测或重算失败必须让批次失败"""
    try:
        affected, stock_affected = collect_affected_changes(win_start, win_end)
    except Exception as e:
        c = conn()
        try:
            record_batch(c, biz_date, 'dws', 'HISTORY_PROBE', 'FAILED', 0, 0, str(e)[:480])
        finally:
            c.close()
        raise
    c = conn()
    try:
        record_batch(c, biz_date, 'dws', 'HISTORY_PROBE', 'SUCCESS', len(affected))
    finally:
        c.close()
    if not affected:
        return []
    max_date = _to_date(CONF['max_date'])
    log('检测到窗口外历史数据变化，回刷受影响分区：%s%s' % (
        ', '.join(str(x) for x in affected),
        ('（其中库存流水变化：%s）' % ', '.join(str(x) for x in stock_affected)) if stock_affected else ''))
    for day in affected:
        run_task(day, 'DWD_FACTS', day, day, batch_id)

    # 计算顺序统一为：全部受影响 DWD -> 全部受影响 DWS -> 合并区间统一重算 ADS。
    # 不能先算库存段的 DWS/ADS 再补普通事实的 DWS，否则库存段的 ADS 滚动指标
    # 可能读到尚未刷新的早期普通事实 DWS。
    stock_from = stock_affected[0] if stock_affected else None
    # 普通事实只影响当日 DWS；库存流水变化会影响其后所有日期的累计库存快照，
    # 因此从最早库存受影响日一次重算 DWS 到最大业务日期。
    normal_days = [d for d in affected if stock_from is None or d < stock_from]
    for day in normal_days:
        run_task(day, 'DWS', day, day, batch_id)
    if stock_from is not None:
        run_task(stock_from, 'DWS', stock_from, max_date, batch_id)

    # ADS 受影响区间：普通事实影响其后 29 天滚动指标，库存事实影响库存周转直到最大业务日期；
    # 合并重叠/相邻区间后统一重算，兼顾正确性与回刷效率。
    ads_ranges = [(d, min(d + timedelta(days=ADS_ROLLING_LOOKBACK_DAYS), max_date)) for d in affected]
    if stock_from is not None:
        ads_ranges.append((stock_from, max_date))
    for start, end in merge_date_ranges(ads_ranges):
        run_task(start, 'ADS', start, end, batch_id)
    return affected


def merge_date_ranges(ranges):
    """合并闭区间 [start, end] 列表，按开始日期升序返回不重叠的区间"""
    ordered = sorted((s, e) for s, e in ranges if s <= e)
    merged = []
    for start, end in ordered:
        if merged and start <= merged[-1][1] + timedelta(days=1):
            if end > merged[-1][1]:
                merged[-1] = (merged[-1][0], end)
        else:
            merged.append((start, end))
    return merged


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('cmd', choices=['init', 'full', 'daily', 'backfill', 'dq', 'status'])
    ap.add_argument('--date')
    ap.add_argument('--from', dest='start_date')
    ap.add_argument('--to', dest='end_date')
    args = ap.parse_args()

    if args.cmd == 'status':
        c = conn(); cur = c.cursor()
        cur.execute("""SELECT biz_date, layer, task, status, row_count, ROUND(TIMESTAMPDIFF(SECOND, started_at, finished_at),1)
                       FROM ods.etl_batch ORDER BY biz_date DESC, id DESC LIMIT 20""")
        for r in cur.fetchall():
            print(r)
        cur.execute("SELECT stat_date, total_rules, passed_rules, failed_rules, score FROM dq.dq_batch ORDER BY stat_date DESC LIMIT 10")
        print('--- DQ ---')
        for r in cur.fetchall():
            print(r)
        c.close(); return

    if args.cmd == 'init':
        c = conn(with_db=False); ensure_ddl(c); c.close()
        process_date(CONF['min_date'], CONF['min_date'], CONF['max_date'], 1)
        run_dq(CONF['max_date'])
        return

    if args.cmd == 'full':
        process_date(CONF['min_date'], CONF['min_date'], CONF['max_date'], 1)
        run_dq(CONF['max_date'])
        return

    if args.cmd == 'dq':
        assert args.date, 'dq 需要 --date'
        r = run_dq(args.date)
        print(json.dumps(r, ensure_ascii=False, indent=2))
        return

    if args.cmd == 'daily':
        assert args.date, 'daily 需要 --date'
        d = datetime.strptime(args.date, '%Y-%m-%d').date()
        ws = d - timedelta(days=LOOKBACK)
        process_date(d, ws, d, int(time.time()) % 100000)
        return

    if args.cmd == 'backfill':
        s = datetime.strptime(args.start_date, '%Y-%m-%d').date()
        e = datetime.strptime(args.end_date, '%Y-%m-%d').date()
        cur_d = s
        ok = 0
        while cur_d <= e:
            ws = cur_d - timedelta(days=LOOKBACK)
            process_date(cur_d, ws, cur_d, int(time.time()) % 100000)
            ok += 1
            cur_d += timedelta(days=1)
        log('补数完成：%d 天' % ok)
        return


if __name__ == '__main__':
    try:
        main()
    except Exception as ex:
        # 任务重试后仍失败：推一条调度告警后保持非零退出码，交给调度平台判定
        try:
            dq_alert.notify_task_failure(' '.join(sys.argv[1:]), ex)
        except Exception as alert_ex:
            log('调度告警推送异常: %s' % alert_ex)
        raise
