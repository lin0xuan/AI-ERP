# 启航电商 ERP · 离线数仓 + 实时链路

基于 ERP 业务库（161 张 OLTP 表）构建的四层离线数仓（T+1），外加一条 binlog → Kafka → Flink 的实时链路（秒级）。
含造数、抽取、建模、指标、质量、调度、实时计算与数据服务。

## 架构

```
erp_src（MySQL 业务库，161 张表）
   │  增量抽取（回刷窗口 3 天，写批次与水位）
   ▼
ODS  15 表  贴源落地：只做类型规整 + _biz_date / _batch_id / _extract_time
   ▼  清洗、拉平、维度对齐、SCD2
DWD  14 表  7 事实 + 7 维（dim_goods 为 SCD2）
   ▼  日 × 维度 打宽
DWS   8 表  销售/SKU/类目/省份/库存/履约/采购/利润
   ▼  指标加工（环比、7 日移动平均、30 日滚动周转）
ADS   6 表  GMV 看板、库存周转、履约 SLA、供应商评分、店铺利润、品类贡献
   ▼
DQ  23 条规则（唯一性/非空/枚举/参照/业务/波动/对账/及时性/完整性）+ 日评分
   ▼
数据服务（零依赖 HTTP API + 看板）
   ▲
调度：Airflow DAG（每日 02:00）→ HTTP → run_batch.py（依赖、重试、空日容忍）

【实时分支】erp_src binlog → 采集器 → Kafka(erp.cdc.orders_v2)
   → Flink 10s 窗口 → rt.rt_sales_10s / rt.rt_status_10s / rt.rt_order_cdc
   → 同一看板的实时面板（端到端延迟 1~2 秒）
```

## 规模

| 项 | 数值 |
| --- | --- |
| 业务表 / 数仓表 | 161 / 48（ODS 17、DWD 14、DWS 8、ADS 6、DQ 3） |
| 数据窗口 | 2025-11-30 ~ 2026-11-30（366 天） |
| 订单 / 明细 | 150,000 / 227,367 |
| 库存流水 | 173,453（含期初结转，逐单可追溯） |
| 发货单 / 结算单 | 115,722 / 90,323 |
| 数仓总行数 | 约 202 万行 |
| 全量构建耗时 | 约 29 秒（抽取 11.5s + DWD 9.7s + DWS 5.1s + ADS 2.3s） |
| 质量 | 23 条规则，基线 100 分；故障注入后可降到 93.98 并定位到规则 |
| 实时链路 | Kafka 4.1 + Flink 1.20（3 个常驻作业），端到端延迟 1.1~1.5 秒 |

## 业务指标（2026-11-30 分区）

| 指标 | 值 |
| --- | --- |
| 当日 GMV | 422,265 元（731 单，客单价 577 元） |
| 7 日移动平均 GMV | 451,764 元 |
| 累计 GMV（有效订单） | 7,526 万元 |
| 订单利润率 | 35.24%（服饰占比高） |
| 库存周转天数 | 40.0 天（279 个在售 SKU） |
| 24h / 48h 发货率 | 53.68% / 87.90% |
| 供应商平均评分 | 54.2（最高 84.0，最低 23.3） |

## 快速开始

```bash
# 1. 启动 MySQL（端口 3307），导入 docs/qihang-erp.sql 到 erp_src
# 2. 造数（固定种子，可复现）
python etl/gen_source_data.py --orders 150000 --days 366 --end 2026-11-30 --reset

# 3. 初始化数仓并全量回刷
python etl/run_batch.py init

# 4. 日常 T+1
python etl/run_batch.py daily --date 2026-11-30

# 5. 质量校验 / 故障演练
python etl/run_batch.py dq --date 2026-11-30
python dq/chaos_test.py --date 2026-11-30

# 6. 启动看板
python api/server.py --port 8770   # http://127.0.0.1:8770/
```

## 目录

| 路径 | 说明 |
| --- | --- |
| `etl/gen_source_data.py` | 业务数据仿真：季节/星期/时段分布、状态机、补货策略、供应商履约 |
| `etl/run_batch.py` | 调度入口：init / full / daily / backfill / dq / status，含重试与批次记录 |
| `sql/` | 建表与各层加工 SQL（抽取、维度、事实、汇总、指标） |
| `dq/rules.json` | 23 条质量规则定义 |
| `dq/chaos_test.py` | 脏数据注入演练 |
| `api/server.py` | 零依赖数据服务（8 个接口） |
| `rt/` | 实时链路：binlog 采集器、Flink SQL 作业、窗口/明细落库、作业提交助手 |
| `spark/` | Spark 离线加工验证：JDBC 读 DWD 重算 ADS，与 MySQL 版逐日比对 |
| `scheduler/` | Airflow 调度：DAG 代码 + compose，HTTP 调数仓批次接口 |
| `docs/` | 模型与口径、运行手册、造数报告、验收报告 |

## 技术选型说明

- **存储用 MySQL 而不是 Hive/Spark**：数据量约 200 万行，MySQL 单机加索引足够；本项目重点是**建模、口径、质量与调度**，而不是引擎压测。
  **已用 Spark 3.5.3 验证**：`spark/verify_ads_gmv.py` 用 Spark 通过 JDBC 读 DWD 重算日 GMV 与品类 GMV，与 MySQL 版数仓逐日比对，367 个日期、134,929 单、7,796 万元 GMV **完全一致（最大偏差 0.00 元）**，证明分层加工逻辑可直接平移 Spark SQL。
- **加工用 SQL（ELT）而不是 Python**：可被调度器、BI、DBA 直接复用与审计，也方便按天重跑。
- **服务用标准库 `http.server`**：不引入 FastAPI/Flask 依赖，保证任何机器 `python api/server.py` 就能起。
- **造数必须自洽**：订单金额恒等、库存流水不为负、结算利润可对账——否则质量规则只能造假通过。
- **实时用「自研采集器 + Kafka + Flink」而不是 Flink CDC**：本机 MySQL 8.4 移除了 `SHOW MASTER STATUS`，Flink CDC（含 3.7）连不上；改用 python-mysql-replication 读 binlog 后，下游仍是标准 Kafka + Flink。详见 `rt/README.md`。
- **实时与离线并存而不是二选一**：实时链路只做秒级窗口与明细落库，指标口径与离线 ADS 对齐；T+1 仍是报表与对账的权威口径。

## 与 ERP 项目的关系

ERP 主体（Spring Boot + Vue）为开源项目 `qihang-erp-open`；AI 助手模块与本文档所在的 `warehouse/` 数仓为本人开发。
数仓直接读取 ERP 业务表，不改动业务代码，属于旁路建设。
