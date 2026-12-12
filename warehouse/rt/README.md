# 实时链路（RT）

MySQL binlog → 采集器 → Kafka → Flink 10s 窗口 → MySQL 实时表 → 看板

## 为什么不用 Flink CDC

本机 MySQL 是 **8.4.11**，该版本已经**移除** `SHOW MASTER STATUS`（改为 `SHOW BINARY LOG STATUS`）。
Flink CDC 3.3.0 与 3.7.0-1.20 的 Debezium 内核仍在用旧语法，直接抛：

```
Cannot read the binlog filename and position via 'SHOW MASTER STATUS'.
Caused by: SQLSyntaxErrorException: ... near 'MASTER STATUS'
```

所以改为**自研采集器**：用 python-mysql-replication 直接读 ROW 格式 binlog，
按 `BINLOG_ROW_METADATA=FULL` 取列名，转 JSON 写 Kafka。下游 Flink 用标准 Kafka connector，不依赖 CDC connector。

> 踩到的一个坑：MySQL 8.4 默认 `binlog_row_metadata=MINIMAL`，binlog 里不带列名，
> 采集器只能拿到 UNKNOWN_COL0/N。必须执行 `SET GLOBAL binlog_row_metadata='FULL'`。

## 组件

| 组件 | 版本 | 端口 | 说明 |
| --- | --- | --- | --- |
| MySQL | 8.4.11 | 3307 | log-bin=mysql-bin、binlog-format=ROW、binlog-row-image=FULL、binlog_row_metadata=FULL |
| Kafka | 4.1.2（KRaft） | 9092 | 单节点，日志目录 C:/rt/kafka-data2 |
| Flink | 1.20.6（JDK 17） | 8081 / 6123 | 1 JobManager + 1 TaskManager（4 slots） |
| 采集器 | python | — | rt/binlog_to_kafka.py |
| 流量生成器 | python | — | rt/live_orders.py（演示用） |

## 作业

| 作业 | 输入 | 输出 | 文件 |
| --- | --- | --- | --- |
| Job 1 | Kafka erp.cdc.orders_v2 | rt.rt_order_cdc（CDC 明细，按订单 upsert） | rt/flink/03_detail_sink.sql |
| Job 2 | Kafka erp.cdc.orders_v2 | rt.rt_sales_10s（10 秒窗口销售） | rt/flink/02_kafka_window.sql |
| Job 3 | 同上 | rt.rt_status_10s（10 秒窗口状态分布） | rt/flink/02_kafka_window.sql |

> rt/flink/01_cdc_to_kafka.sql 是「Flink CDC 直连」的原始方案，保留作为对照；
> 由于上述 MySQL 8.4 限制未能跑通，实际使用采集器版本。

## 启动 / 停止（推荐用脚本）

```powershell
# 启动全部组件（已运行的服务会跳过）
.\rt\start_rt.ps1

# 额外启动演示流量（3 单/秒，用于验证实时链路）
.\rt\start_rt.ps1 -Live

# 只看状态
.\rt\start_rt.ps1 -Status

# 停止采集器 / 流量 / 看板
.\rt\stop_rt.ps1

# 连 Flink / Kafka / MySQL 一起停
.\rt\stop_rt.ps1 -All
```

脚本会做这些事：用 `rt/conf/my.ini` 启动 MySQL（binlog 参数已固化）、用 `rt/conf/kafka-server.properties` 启动 Kafka、
把 `rt/conf/flink-conf.yaml` 同步到 Flink 安装目录再起 JM/TM、启动采集器、提交两个 Flink 作业、拉起看板 API。

> 手工启动的等价命令见下一节；脚本只是把顺序和等待逻辑固化，避免漏掉 `--defaults-file` 这类关键参数。

## 手工启动（逐步）

```powershell
# 1. MySQL（必须带 defaults-file，否则 binlog 与 binlog_row_metadata 不生效）
mysqld --defaults-file=<仓库>\rt\conf\my.ini

# 2. Kafka
java -Xmx1G -cp "C:\rt\kafka\libs\*" kafka.Kafka C:\rt\kafka\config\server.properties

# 3. Flink JobManager / TaskManager（1.20 无 Windows 脚本，直接起 JVM）
java -cp "C:\rt\flink\lib\*;C:\rt\flink\conf" org.apache.flink.runtime.entrypoint.StandaloneSessionClusterEntrypoint --configDir C:\rt\flink\conf
java -cp "C:\rt\flink\lib\*;C:\rt\flink\conf" org.apache.flink.runtime.taskexecutor.TaskManagerRunner --configDir C:\rt\flink\conf

# 4. 采集器 / 作业 / 看板
python rt/binlog_to_kafka.py
python rt/submit_sql.py rt/flink/02_kafka_window.sql
python rt/submit_sql.py rt/flink/03_detail_sink.sql
python rt/live_orders.py --rate 3
```

## 验证结果（2026-12-04）

| 项 | 实测 |
| --- | --- |
| 端到端延迟（业务写入 → 落实时表） | **1.1 ~ 1.5 秒** |
| 10 秒窗口产出 | 每 10 秒 1 窗，持续稳定 |
| 近 5 分钟数据 | 187 单 / GMV 84,648 元 / 取消 40 单 |
| CDC 明细 | rt_order_cdc 按 order_id upsert，可回溯状态变更 |

## 已知限制

1. **Flink 在 Windows 上不是官方支持场景**：TaskManager 的工作目录名带 host:port 冒号，
   需要用 `taskmanager.resource-id` 绕开；内存组件必须逐项显式配置（task.heap / task.off-heap /
   network.min / network.max / framework.heap / framework.off-heap / metaspace / overhead），
   否则 TaskExecutor 起不来。
2. **单分区单副本**：演示环境，Kafka 1 分区、Flink 并行度 1，不做吞吐压测。
3. **至少一次语义**：采集器重启从当前位点继续，极端情况下少量重复由 sink 主键覆盖。
4. **告警未接**：延迟/质量告警可复用离线那套飞书、钉钉推送。

## 已修复的问题（2026-12-04 复盘）

| # | 问题 | 影响 | 修复方式 |
| --- | --- | --- | --- |
| 1 | MySQL 参数只在命令行上，没有配置文件 | 重启后 binlog 关闭、`binlog_row_metadata` 回到 MINIMAL，采集器直接失效 | 固化为 `rt/conf/my.ini`，启动统一用 `--defaults-file`；已用"全停 → 脚本冷启动"验证 |
| 2 | 采集器拿到 UNKNOWN_COLn | 投递的 JSON 只有 op/op_ts，没有业务字段 | 配置里显式 `binlog_row_metadata=FULL` |
| 3 | 演示流量生成器字段错位 | province 写成 payment、city 写成 province，1,460 条脏数据进源库 | 改为按字段名构造 INSERT；清理历史脏数据后重建 |
| 4 | 演示流量只写订单不写明细 | DWD「订单金额=明细合计」在 38,631 条上全部失败，品类占比也失真 | 生成器同步写 `erp_sales_order_item`，金额与明细严格相等；修复后 24 条规则全过 |
| 5 | **窗口重复计数** | 同一订单的 INSERT 与 UPDATE 被各算一次：38,238 单被算成 76,446 条（2.0 倍），实时 GMV 虚高一倍 | 改用 `TUMBLE` 表值函数取窗口，再按 `(order_id, window_start)` 取 `op_ts` 最新一条后聚合；修复后比值 0.93~1.00 |
| 6 | 作业重放把已删除订单写回明细 | 明细表混入 31,421 条源库已不存在的旧订单，对账偏差 4 倍 | 对账前先停作业、清空 rt 表、重新提交；并明确"重放 = 至少一次"的语义 |
| 7 | 无启动脚本、无对账手段 | 换机器无法复现，两条链路各算各的没人校验 | 新增 `start_rt.ps1` / `stop_rt.ps1` / `submit_sql.py` / `reconcile_rt.py` |

## 容错验证

| 步骤 | 结果 |
| --- | --- |
| 杀掉 TaskManager | `taskmanagers=0`，3 个作业保持 jobs-running |
| `start_rt.ps1` 检测到 slots=0 自动拉起 TM | 30 秒内 `taskmanagers=1 / slots=4` |
| 作业状态 | 3 个全部回到 RUNNING（tasks running = 1/3/3） |
| 数据连续性 | 故障期间继续产生 786 单，恢复后进入窗口 |
| 恢复后对账 | A = B = 4,344 单 / 2,698,339.92 元，偏差 **0.00%** |

## 实时 vs 离线对账

```powershell
python rt/reconcile_rt.py --date 2026-12-04 --run-offline
```

产出 `docs/实时对账报告.md`，三种口径：

| 口径 | 含义 | 实测（2026-12-04） |
| --- | --- | --- |
| A 离线 ADS | T+1 批次的权威口径 | 3,716 单 / 2,324,246.55 元 |
| B 实时明细 | 按 order_id upsert 后的最新状态 | 3,716 单 / 2,324,246.55 元，**偏差 0.00%** |
| C 实时窗口 | 窗口内每单最新状态，含取消单 | 4,830 单 / 同一 GMV |

判定：B 与 A 的订单数、GMV 偏差 ≤ 5% 视为通过，已固化为第 24 条质量规则 `RT_001`。
