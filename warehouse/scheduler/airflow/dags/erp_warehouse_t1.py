# -*- coding: utf-8 -*-
"""
ERP 数仓 T+1 调度 DAG
=====================
由 Airflow 编排离线批次，链路：健康检查 -> 跑 T+1 批次 -> 质量门禁 -> 记录结果

设计要点：
- 不依赖额外 provider，只用标准库 urllib 调数仓 API（容器内可用）
- 通过 host.docker.internal 访问宿主机上的数据服务（127.0.0.1:8770）
- 日期默认取调度区间，也支持手动触发时用 --conf {"date": "2026-12-04"} 覆盖
"""
from datetime import datetime, timedelta

from airflow import DAG
from airflow.operators.python import PythonOperator
from airflow.exceptions import AirflowException
import json
import urllib.request

API = 'http://host.docker.internal:8770'
DQ_THRESHOLD = 95.0


def _get(path, timeout=120):
    with urllib.request.urlopen(API + path, timeout=timeout) as r:
        return json.loads(r.read().decode('utf-8'))


def _target_date(context):
    conf = (context.get('dag_run').conf or {}) if context.get('dag_run') else {}
    return conf.get('date') or context['ds']


def check_api(**context):
    h = _get('/api/health', timeout=20)
    print('API 健康检查: %s' % h)
    if h.get('status') != 'ok':
        raise AirflowException('数据服务不可用: %s' % h)


def run_daily(**context):
    d = _target_date(context)
    r = _get('/api/batch/daily?date=%s' % d, timeout=900)
    print('批次结果: %s' % json.dumps(r, ensure_ascii=False, indent=1))
    if not r.get('ok'):
        raise AirflowException('T+1 批次失败: %s' % r)

    # 源端当天没有数据时（节假日 / 未接入），标记为 skip，而不是让整条 DAG 失败
    empty = int(r.get('extract_rows') or 0) == 0
    context['ti'].xcom_push(key='batch_date', value=d)
    context['ti'].xcom_push(key='empty_day', value=bool(empty))
    if empty:
        print('当天无源数据，跳过后续质量门禁')


def check_dq(**context):
    d = _target_date(context)
    if context['ti'].xcom_pull(key='empty_day', task_ids='run_t1_batch'):
        print('%s 无源数据，跳过质量门禁' % d)
        return
    r = _get('/api/dq?date=%s' % d, timeout=60)
    score = (r.get('summary') or {}).get('score')
    failed = (r.get('summary') or {}).get('failed_rules')
    print('质量分=%s 失败规则=%s' % (score, failed))
    if score is None:
        raise AirflowException('没有质量结果，批次可能未执行')
    if float(score) < DQ_THRESHOLD:
        raise AirflowException('质量分 %.2f 低于阈值 %.2f' % (float(score), DQ_THRESHOLD))


def summarize(**context):
    d = _target_date(context)
    s = _get('/api/batch/status?date=%s' % d, timeout=60)
    steps = ['%s/%s=%s' % (t['layer'], t['task'], t['status']) for t in s.get('tasks', [])]
    print('批次步骤: ' + ', '.join(steps))


default_args = {
    'owner': 'lin-guixuan',
    'retries': 2,
    'retry_delay': timedelta(minutes=1),
}

with DAG(
    dag_id='erp_warehouse_t1',
    description='ERP 离线数仓 T+1 批次：抽取 -> DWD -> DWS -> ADS -> 质量',
    default_args=default_args,
    start_date=datetime(2026, 11, 1),
    schedule='0 2 * * *',
    catchup=False,
    max_active_runs=1,
    tags=['warehouse', 'erp'],
) as dag:
    t_health = PythonOperator(task_id='check_api', python_callable=check_api)
    t_daily = PythonOperator(task_id='run_t1_batch', python_callable=run_daily)
    t_dq = PythonOperator(task_id='check_quality', python_callable=check_dq)
    t_sum = PythonOperator(task_id='summarize', python_callable=summarize)

    t_health >> t_daily >> t_dq >> t_sum
