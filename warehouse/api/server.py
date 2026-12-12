# -*- coding: utf-8 -*-
"""
ADS 数据服务（零依赖 HTTP API）
================================
只读 ADS/DWS/DQ，供看板与外部系统调用。

启动：python api/server.py --port 8770
接口：
  GET /api/health
  GET /api/kpi?date=2026-11-30
  GET /api/trend?days=30
  GET /api/turnover?date=2026-11-30&top=10
  GET /api/sla?date=2026-11-30
  GET /api/suppliers?date=2026-11-30
  GET /api/category?date=2026-11-30
  GET /api/dq?date=2026-11-30
  GET /            看板页面
"""
import json, os, sys, time, argparse
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, '_libs'))
import pymysql

with open(os.path.join(ROOT, 'conf', 'warehouse.json'), encoding='utf-8') as f:
    CONF = json.load(f)

DB = dict(CONF['mysql'])
DB['database'] = 'ads'


def query(sql, args=()):
    c = pymysql.connect(**DB)
    try:
        cur = c.cursor(pymysql.cursors.DictCursor)
        cur.execute(sql, args)
        return cur.fetchall()
    finally:
        c.close()


def dec(rows):
    out = []
    for r in rows:
        d = {}
        for k, v in r.items():
            if isinstance(v, datetime):
                d[k] = v.strftime('%Y-%m-%d %H:%M:%S')
            elif hasattr(v, 'isoformat'):
                d[k] = v.isoformat()
            elif isinstance(v, bytes):
                d[k] = v.decode('utf-8', 'ignore')
            else:
                d[k] = v
        out.append(d)
    return out


def latest_date():
    r = query('SELECT MAX(stat_date) d FROM ads_gmv_day')
    return str(r[0]['d']) if r and r[0]['d'] else datetime.now().strftime('%Y-%m-%d')


ROUTES = {}


def route(path):
    def deco(fn):
        ROUTES[path] = fn
        return fn
    return deco


@route('/api/health')
def health(q):
    return dict(status='ok', server='warehouse-ads-api', time=datetime.now().strftime('%Y-%m-%d %H:%M:%S'),
                latest_date=latest_date())


@route('/api/kpi')
def kpi(q):
    d = (q.get('date') or [latest_date()])[0]
    rows = dec(query("""SELECT stat_date, order_cnt, pay_order_cnt, gmv, aov, discount_amount,
                               refund_amount, ma7_gmv, dod_rate
                        FROM ads_gmv_day WHERE stat_date = %s""", (d,)))
    if not rows:
        return dict(error='no data', date=d)
    cur = rows[0]
    prev = dec(query("""SELECT gmv, order_cnt FROM ads_gmv_day
                        WHERE stat_date < %s ORDER BY stat_date DESC LIMIT 1""", (d,)))
    cur['prev_gmv'] = prev[0]['gmv'] if prev else None
    cur['prev_order_cnt'] = prev[0]['order_cnt'] if prev else None
    return cur


@route('/api/trend')
def trend(q):
    days = int((q.get('days') or ['30'])[0])
    rows = dec(query("""SELECT stat_date, order_cnt, gmv, ma7_gmv FROM ads_gmv_day
                        ORDER BY stat_date DESC LIMIT %s""", (days,)))
    rows.reverse()
    return dict(days=days, points=rows)


@route('/api/turnover')
def turnover(q):
    d = (q.get('date') or [latest_date()])[0]
    top = int((q.get('top') or ['10'])[0])
    rows = dec(query("""SELECT sku_id, goods_name, category_l2, sales_qty_30d, avg_inv_qty,
                               inv_amount, turnover_days, is_slow_move
                        FROM ads_sku_turnover WHERE stat_date = %s
                        ORDER BY inv_amount DESC LIMIT %s""", (d, top)))
    agg = dec(query("""SELECT COUNT(*) sku_cnt, ROUND(AVG(turnover_days),1) avg_turnover_days,
                              ROUND(SUM(inv_amount),2) inv_amount, SUM(is_slow_move) slow_sku_cnt
                       FROM ads_sku_turnover WHERE stat_date = %s""", (d,)))
    return dict(date=d, summary=agg[0] if agg else None, top=rows)


@route('/api/sla')
def sla(q):
    d = (q.get('date') or [latest_date()])[0]
    return dict(date=d, shops=dec(query("""SELECT shop_id, shop_name, ship_cnt, within_24h_rate,
                                                  within_48h_rate, overtime_cnt, avg_ship_hours
                                           FROM ads_fulfill_sla WHERE stat_date = %s ORDER BY ship_cnt DESC""", (d,))))


@route('/api/suppliers')
def suppliers(q):
    d = (q.get('date') or [latest_date()])[0]
    return dict(date=d, suppliers=dec(query("""SELECT supplier_id, supplier_name, po_cnt, po_amount,
                                                      ontime_rate, short_rate, avg_lead_days, score
                                               FROM ads_supplier_score WHERE stat_date = %s ORDER BY score DESC""", (d,))))


@route('/api/category')
def category(q):
    d = (q.get('date') or [latest_date()])[0]
    return dict(date=d, categories=dec(query("""SELECT category_l1, gmv, qty, gmv_share
                                                FROM ads_category_contribution WHERE stat_date = %s
                                                ORDER BY gmv DESC""", (d,))))


@route('/api/realtime')
def realtime(q):
    """实时链路：CDC 明细 + 10 秒窗口，读 rt 库"""
    now_ts = datetime.now()
    try:
        agg = dec(query("""SELECT COUNT(*) AS order_cnt, ROUND(COALESCE(SUM(payment),0),2) AS gmv,
                                  SUM(CASE WHEN order_status = 11 THEN 1 ELSE 0 END) AS cancel_cnt,
                                  MAX(cdc_time) AS last_cdc
                           FROM rt.rt_order_cdc
                           WHERE cdc_time >= DATE_SUB(NOW(3), INTERVAL 5 MINUTE)"""))[0]
        total = dec(query("""SELECT COUNT(*) AS total_events, MAX(cdc_time) AS last_cdc,
                                    MAX(order_id) AS last_order_id
                             FROM rt.rt_order_cdc"""))[0]
        wins = dec(query("""SELECT win_start, SUM(order_cnt) AS order_cnt, ROUND(SUM(gmv),2) AS gmv
                            FROM rt.rt_sales_10s
                            WHERE win_start >= DATE_SUB(NOW(3), INTERVAL 3 MINUTE)
                            GROUP BY win_start ORDER BY win_start DESC LIMIT 18"""))
        mix = dec(query("""SELECT order_status, SUM(order_cnt) AS cnt
                           FROM rt.rt_status_10s
                           WHERE win_start >= DATE_SUB(NOW(3), INTERVAL 5 MINUTE)
                           GROUP BY order_status ORDER BY order_status"""))
        latest = dec(query("""SELECT order_id, order_num, shop_id, payment, order_status, order_time, cdc_time
                              FROM rt.rt_order_cdc ORDER BY cdc_time DESC LIMIT 6"""))
    except Exception as e:
        return dict(available=False, error=str(e),
                    hint='实时表未创建或 Flink 作业未启动')

    last = total.get('last_cdc')
    lag = None
    if last:
        try:
            lag = round((now_ts - datetime.strptime(str(last), '%Y-%m-%d %H:%M:%S')).total_seconds(), 1)
        except Exception:
            lag = None
    return dict(available=True, server_time=now_ts.strftime('%Y-%m-%d %H:%M:%S'),
                lag_seconds=lag, last_cdc=last,
                window_5min=agg, cumulative=total, windows=wins, status_mix=mix, latest=latest)


@route('/api/batch/daily')
def batch_daily(q):
    """供调度平台调用：跑一次 T+1 批次（同步返回结果摘要）"""
    import subprocess
    d = (q.get('date') or [latest_date()])[0]
    t0 = time.time()
    p = subprocess.run([sys.executable, os.path.join(ROOT, 'etl', 'run_batch.py'), 'daily', '--date', d],
                       cwd=ROOT, capture_output=True, text=True, encoding='utf-8', errors='ignore')
    out = (p.stdout or '') + (p.stderr or '')
    tail = [l for l in out.splitlines() if 'SUCCESS' in l or 'FAILED' in l or 'DQ' in l]
    rows = query("""SELECT COALESCE(MAX(row_count),0) AS n FROM ods.etl_batch
                    WHERE biz_date = %s AND task = 'EXTRACT'""", (d,))
    extract_rows = int(rows[0]['n']) if rows else 0
    return dict(date=d, returncode=p.returncode, elapsed=round(time.time() - t0, 2),
                ok=(p.returncode == 0), extract_rows=extract_rows, steps=tail[-12:])


@route('/api/batch/status')
def batch_status(q):
    d = (q.get('date') or [latest_date()])[0]
    rows = dec(query("""SELECT biz_date, layer, task, status, row_count, retry_cnt,
                               ROUND(TIMESTAMPDIFF(SECOND, started_at, finished_at), 1) AS seconds
                        FROM ods.etl_batch WHERE biz_date = %s ORDER BY id""", (d,)))
    return dict(date=d, tasks=rows)


@route('/api/dq')
def dq(q):
    d = (q.get('date') or [latest_date()])[0]
    c = pymysql.connect(**DB)
    try:
        cur = c.cursor(pymysql.cursors.DictCursor)
        cur.execute('SELECT * FROM dq.dq_batch WHERE stat_date = %s', (d,))
        head = cur.fetchone()
        cur.execute("""SELECT rule_id, table_name, check_rows, fail_rows, pass_rate, severity, status, detail
                       FROM dq.dq_result WHERE stat_date = %s ORDER BY status DESC, rule_id""", (d,))
        rows = cur.fetchall()
    finally:
        c.close()
    return dict(date=d, summary=dec([head])[0] if head else None, results=dec(rows))


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, body, ctype='application/json; charset=utf-8'):
        raw = body if isinstance(body, bytes) else str(body).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(raw)))
        self.send_header('Access-Control-Allow-Origin', '*')
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        u = urlparse(self.path)
        if u.path in ('/', '/index.html'):
            p = os.path.join(HERE, 'web', 'index.html')
            if os.path.exists(p):
                with open(p, 'rb') as f:
                    return self._send(200, f.read(), 'text/html; charset=utf-8')
            return self._send(404, 'dashboard not found')
        fn = ROUTES.get(u.path)
        if not fn:
            return self._send(404, json.dumps({'error': 'not found', 'path': u.path}))
        try:
            data = fn(parse_qs(u.query))
            self._send(200, json.dumps(data, ensure_ascii=False, default=str))
        except Exception as e:
            self._send(500, json.dumps({'error': str(e)}, ensure_ascii=False))

    def log_message(self, fmt, *args):
        pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, default=8770)
    ap.add_argument('--host', default='0.0.0.0')
    a = ap.parse_args()
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print('ADS API 已启动: http://%s:%d/' % (a.host, a.port))
    srv.serve_forever()


if __name__ == '__main__':
    main()
