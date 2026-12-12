# -*- coding: utf-8 -*-
"""
binlog 采集器：MySQL -> Kafka
=============================
为什么不用 Flink CDC：MySQL 8.4 移除了 SHOW MASTER STATUS（改名 SHOW BINARY LOG STATUS），
Flink CDC 3.3/3.7 的 Debezium 内核仍用旧语法，连不上。改为自研采集器：
用 python-mysql-replication 读 ROW 格式 binlog，转 JSON 写 Kafka，下游 Flink 照常消费。

用法：
  python rt/binlog_to_kafka.py --topic erp.cdc.sales_order --table erp_sales_order
"""
import argparse, json, os, sys, time, traceback
from datetime import datetime
from decimal import Decimal

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, 'rt', '_libs'))
sys.path.insert(0, os.path.join(ROOT, '_libs'))

import pymysql
from pymysqlreplication import BinLogStreamReader
from pymysqlreplication.row_event import WriteRowsEvent, UpdateRowsEvent, DeleteRowsEvent
from kafka import KafkaProducer

MYSQL = dict(host='127.0.0.1', port=3307, user='root', passwd='', db='erp_src')
BROKERS = ['127.0.0.1:9092']

# 只投递经过白名单的字段，和下游 Flink 表的列顺序无关（按名映射）
COLUMNS = ['id', 'order_num', 'shop_id', 'merchant_id', 'order_status', 'refund_status',
           'goods_amount', 'post_fee', 'amount', 'payment', 'order_time', 'province', 'city']


def log(msg):
    print('[cdc] ' + msg, flush=True)


def current_position():
    c = pymysql.connect(host=MYSQL['host'], port=MYSQL['port'], user=MYSQL['user'],
                        password=MYSQL['passwd'], database=MYSQL['db'], charset='utf8mb4')
    try:
        cur = c.cursor()
        try:
            cur.execute('SHOW BINARY LOG STATUS')      # MySQL 8.4+
        except Exception:
            cur.execute('SHOW MASTER STATUS')          # 8.0 及以下
        row = cur.fetchone()
        return row[0], int(row[1])
    finally:
        c.close()


def conv(v):
    if isinstance(v, datetime):
        return v.strftime('%Y-%m-%d %H:%M:%S')
    if isinstance(v, Decimal):
        return float(v)
    if isinstance(v, (bytes, bytearray)):
        return v.decode('utf-8', 'ignore')
    return v


def to_record(values, op):
    """列名齐全才算有效记录：起点在事务中间时表映射可能缺失，此时 keys 是 UNKNOWN_COLn，直接丢弃。"""
    if 'id' not in values or 'order_num' not in values or 'order_time' not in values:
        return None
    rec = {}
    for col in COLUMNS:
        if col in values:
            rec[col] = conv(values[col])
    rec['order_id'] = rec.pop('id', None)
    rec['op'] = op
    rec['op_ts'] = datetime.now().strftime('%Y-%m-%d %H:%M:%S')
    return rec


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--topic', default='erp.cdc.orders_v2')
    ap.add_argument('--table', default='erp_sales_order')
    ap.add_argument('--server-id', type=int, default=5411)
    a = ap.parse_args()

    producer = KafkaProducer(
        bootstrap_servers=BROKERS,
        value_serializer=lambda v: json.dumps(v, ensure_ascii=False).encode('utf-8'),
        linger_ms=50,
        acks=1,
    )

    while True:
        try:
            log_file, log_pos = current_position()
            log('起点 %s:%s，订阅表 %s，topic %s' % (log_file, log_pos, a.table, a.topic))
            stream = BinLogStreamReader(
                connection_settings=MYSQL,
                server_id=a.server_id,
                log_file=log_file,
                log_pos=log_pos,
                resume_stream=True,
                blocking=True,
                only_tables=[a.table],
                only_events=[WriteRowsEvent, UpdateRowsEvent, DeleteRowsEvent],
                slave_heartbeat=10,
            )
            n = 0
            for ev in stream:
                if isinstance(ev, WriteRowsEvent):
                    for row in ev.rows:
                        rec = to_record(row['values'], 'c')
                        if rec:
                            producer.send(a.topic, rec)
                            n += 1
                elif isinstance(ev, UpdateRowsEvent):
                    for row in ev.rows:
                        rec = to_record(row['after_values'], 'u')
                        if rec:
                            producer.send(a.topic, rec)
                            n += 1
                elif isinstance(ev, DeleteRowsEvent):
                    for row in ev.rows:
                        rec = to_record(row['values'], 'd')
                        if rec:
                            producer.send(a.topic, rec)
                            n += 1
                if n and n % 50 == 0:
                    log('已投递 %d 条变更' % n)
            stream.close()
        except KeyboardInterrupt:
            log('停止')
            break
        except Exception as e:
            log('异常，3 秒后重连：%s' % e)
            traceback.print_exc()
            time.sleep(3)


if __name__ == '__main__':
    main()
