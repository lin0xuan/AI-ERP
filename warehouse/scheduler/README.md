# 调度平台（Airflow）

把离线批次的 `etl/run_batch.py` 纳入可视化调度，获得 DAG 依赖、失败重试、运行历史与手动回填。

## 为什么是 Airflow 而不是 DolphinScheduler

| 方案 | 结论 |
| --- | --- |
| DolphinScheduler | 面向 Linux 集群（依赖 ZK + PG，Windows 无官方支持）；单机演示要拉 1.5GB 镜像 + 额外中间件 |
| Airflow | 官方容器镜像，`standalone` 一条命令起全栈；DAG 是 Python 代码，可直接进仓库做 Code Review |

两者能力在这个场景下没有本质差别（DAG + 重试 + 历史 + 回填），吹口气能跑起来的才是对的。

## 架构

```
Airflow 容器（apache/airflow:2.9.3，standalone）
   │  PythonOperator + urllib（无额外 provider 依赖）
   ▼  http://host.docker.internal:8770
数仓数据服务 api/server.py
   │  POST /api/batch/daily?date=YYYY-MM-DD
   ▼
etl/run_batch.py daily  →  EXTRACT → DIMS → DWD → DWS → ADS → DQ
   ▼
MySQL（ods/dwd/dws/ads/dq/rt）
```

数仓侧为此新增两个接口：`/api/batch/daily`（跑一次 T+1，返回步骤与抽取行数）和 `/api/batch/status`（批次状态）。

## DAG

```
check_api ──► run_t1_batch ──► check_quality ──► summarize
```

- `check_api`：确认数据服务可用
- `run_t1_batch`：调 API 跑批次；失败自动重试 2 次（间隔 1 分钟）
- `check_quality`：质量分低于 95 判失败；**当天抽取 0 行时跳过**（避免节假日天天报警）
- `summarize`：汇总各层任务状态并打印

调度：`0 2 * * *`（每日 02:00），`max_active_runs=1`，可手动触发并指定日期：
`airflow dags trigger erp_warehouse_t1 --conf '{"date": "2026-12-04"}'`

## 启动

```powershell
# 1. Docker 引擎（Docker Desktop 需先启动）
docker compose -f scheduler/airflow/docker-compose.yaml up -d

# 2. 等 1~2 分钟，取管理员密码
docker logs erp-airflow 2>&1 | findstr "Login with username"

# 3. 打开 UI
start http://127.0.0.1:8090
```

> 端口用 8090，避开本机 8080 上已运行的其他项目容器。

## 验证结果（2026-12-04）

| 项 | 结果 |
| --- | --- |
| DAG 加载 | `erp_warehouse_t1` 正常解析，4 个 PythonOperator |
| 12-04 手动触发的日批次 | **success**，4/4 任务通过，全程 ~15 秒 |
| 12-03（当天无源数据） | 修复前：`check_quality` failed（误判）；修复后：**success**（跳过质量门禁） |
| 失败重试 | `check_quality` 失败后按 retries=2 / delay=1min 重试，符合预期 |
| 与线下脚本一致性 | DAG 调用的是同一个 `run_batch.py`，产出与手工执行完全一致（24 条规则 100 分） |

## 后续可做

1. 换 `LocalExecutor` → `CeleryExecutor`，多机并行跑回填
2. 加 SLA / 超时告警（Airflow SLA + 飞书 webhook）
3. 若要接 DolphinScheduler，复用同一个 `/api/batch/daily` 接口即可（DS 的 HTTP 任务类型）
