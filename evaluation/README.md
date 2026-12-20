# 测评数据与压测

这个目录用来重复导入公开商品目录、生成可查询的订单，并对本机接口做短时压测。

> **统一测试入口与回归机制**：日常验证请直接用 `pwsh -NoProfile -File evaluation/run-all.ps1`（默认 L2 本地全量）或 `-Level L1..L5` 分级运行、`-Bug BUG-xxx` 验证单条历史 Bug、`-Level SELF` 跑回归框架自测。历史 Bug 台账在 `docs/regression/bug-registry.md`（当前 72 条 / 250 条断言），机制说明见 [回归测试机制](../docs/回归测试机制.md)，AI 开发规范见根目录 `AGENTS.md`。下面各脚本仍是分级回归的底层组成（L3/L4/L5）。

> **重要：隔离测试环境与防假通过（2026-12-20）**
> - 本地执行 L3/L4/L5 或需要运行时的 `-Bug` 时，运行器会自动调用 `evaluation/regression/test-env.ps1`：独立 MySQL `127.0.0.1:23316`（数据目录 `.runtime/regression-test/mysql-data`）、独立后端 `127.0.0.1:18088`、测试库 `qihang_erp_test` 及 `operations_test / datacenter_test / memory_test` 每次重建，Redis 使用 DB 15；运行结束自动停止（`-KeepTestEnv` 保留，`pwsh -File evaluation/regression/test-env.ps1 -Action Stop` 手动停止）。**不会连接日常 3306 / `qihang-erp` / 8088**。
> - 直接手动执行各综合脚本时，脚本顶部的 `evaluation/regression/test-guard.ps1` 会强制拦截：永远拒绝本地 3306；非 3306 实例只有在 `AI_ERP_ISOLATED_TEST_ENV=1`（运行器托管或 CI job 声明）或数据库名以 `_test / _ci / _e2e / _regression` 结尾且 BaseUrl 不是 8088 时才放行。下面历史示例中的旧参数/日常库命令仅作背景说明，实际请优先走 `run-all.ps1 -Level L3/L4/L5`。
> - 运行器状态模型为 `PASS / FAIL / SKIP / PARTIAL / NOT_RUN`；命令缺失（如找不到 `mvn`/`npm`）、构建异常、JUnit 零执行或全部跳过、L1 名单内测试类没有 PASS 用例（整个测试类全 SKIP）、L1 台账登记 JUnit/前端断言部分跳过/全部跳过/缺失均判 `FAIL`，不再产生假 `PASS`。退出码：`0=PASS`、`1=FAIL`、`2=参数/台账错误`、`3=-Bug` 为 `SKIP/PARTIAL/NOT_RUN`。日志中的密码/Token/API Key 自动脱敏为 `***`；Maven 构建统一持有 `.runtime/locks/maven.lock`（手动构建用 `evaluation/regression/mvn-locked.ps1`）。

## 数据从哪来

商品目录来自两个公开接口，原始响应保存在 `data/`：

- [DummyJSON Products](https://dummyjson.com/products)：194 条
- [Fake Store API](https://fakestoreapi.com/products)：20 条

订单、库存数量和会员是按这些商品在本地生成的，订单号以 `EVAL-` 开头。没有抓取任何真实店铺的订单或客户资料。

导入结果：商品 214、SKU 214、库存 214、订单 2500、订单明细 2500、会员 30。另有测评仓 `EVAL-WH` 和店铺「测评线下店」。部分 SKU 的可用库存低于预警线，用来触发库存不足扫描。

## 重新导入

先设置数据库密码，再在项目根目录执行：

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\import-catalog.ps1 -OrderCount 2500
```

脚本会先删掉上一轮 `DJ` / `FS` / `EVAL-` 数据，再写入。已下载的 JSON 会复用，避免每次都请求外网。非默认 MySQL 可用 `-MysqlPath mysql -MysqlPort 23316 -MysqlUser ci -MysqlPassword *** -Database qihang_erp_test` 指定客户端与连接参数（注意脚本有隔离护栏：禁止连接日常 3306，测试库名需以 `_test/_ci/_e2e/_regression` 结尾，或由运行器/CI 设置 `AI_ERP_ISOLATED_TEST_ENV=1`）。

## 经营分析演示数据 `seed-demo-analysis.ps1`

`import-catalog.ps1` 写的是旧业务表 `o_order`，不会进入数据中台来源表 `oms_shop_order` / `oms_shop_refund` / `oms_shop_order_item`。要演示 AI 的店铺排行、趋势对比、异常洞察和缺货/积压，请在后端启动并完成上面导入后执行：

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\seed-demo-analysis.ps1
```

脚本行为：

- 只删除 `order_id LIKE 'DEMO-%'` 的订单、`after_id LIKE 'DEMO-%'` 的退款及 `order_id LIKE 'DEMO-%'` 的明细，可重复执行，不影响 `EVAL-` / `E2E-` 数据；
- 创建/复用 4 个演示店铺：抖音旗舰店（`DEMO-DY`）、天猫旗舰店（`DEMO-TM`）、拼多多官方店（`DEMO-PDD`）、微信小店（`DEMO-WX`），并把 `dc_mapping` 的 `shop` 映射写入；
- 以运行当天为终点生成 33 天数据（约 414 笔订单、42 笔成功退款），固定随机种子；3 天前为销售高峰、2 天前订单骤减且前 3 笔退款 55%，最近 7 天让 `DJ0001` 卖出 28 件（库存 8，预计可售 2 天），3 天前卖 1 件 `DJ0138`（库存 100，预计可售 700 天）；
- 若未加 `-NoSync`，登录 admin 调用 `POST /api/erp-api/data-center/sync` 发布新快照，并检查最近 30 天指标、店铺排行、最近 7 天洞察（异常、缺货、积压）均出现，否则返回非零退出码；
- 2026-12-17 实测结果：最近 30 天支付 23,412.22 元 / 377 单、成功退款 1,325.21 元、净销售额 22,087.01 元；店铺排行抖音旗舰店 9,704.45 / 天猫旗舰店 6,081.72 / 拼多多官方店 3,708.24 / 微信小店 2,592.60；最近 7 天异常 2 条（2026-12-15 净销售额环比下降 94.8% WARN、退款率 39.7% HIGH），缺货 3 个 SKU、积压 5 个 SKU。日期随运行日滚动，以脚本输出为准。

注意：该脚本带隔离护栏，**禁止连接日常 3306 / 8088**；请通过 `evaluation/run-all.ps1 -Level L3` 或独立测试环境运行，它只会修改隔离测试库并发布测试库的数据中台快照。此前直接对日常库运行会改变本机 AI 问答所读数据的行为已禁止。

第二阶段新增 `-Stage after`（默认 `before`）：在**同一天**已有基线快照后执行，只清理并重建 `DEMO-AFTER-%` 订单，向当天追加 8 笔高客单价、无退款的恢复订单；并把缺货 SKU（默认取 `insight_decision` 中最新一条 `STOCK_SHORTAGE` 的 `target_key`，可用 `-RecoverSku DJ0155` 显式指定）的可用库存补到 70 件；随后发布新的全量快照，供决策追踪的「效果回看」对比。脚本结尾会打印恢复后的补货预测与异常日净销售额变化，并提示下一步调用 `POST /api/erp-api/insight/decisions/review?force=true`（`e2e-insight.ps1` 会自动完成这一步）。

```powershell
.\evaluation\seed-demo-analysis.ps1 -Stage after
.\evaluation\seed-demo-analysis.ps1 -Stage after -RecoverSku DJ0155   # 指定要补库存的缺货 SKU
```

## 主动经营分析 E2E `e2e-insight.ps1`

覆盖第二阶段完整闭环（默认 46 项断言，隔离库加 `-TestMessageWrites` 共 49 项）：管理员登录 → 清空三张 insight 表（`-Reset:$false` 可关闭）→ 权限边界（无授权账号读简报列表/生成简报/读决策列表均被拒）→ 只读接口（补货预测 HIGH 风险、归因闭合 Δ净销售额 = 当期−基期 = Δ支付金额−Δ成功退款、店铺拆分合计一致）→ 生成简报（状态 SUCCESS/FALLBACK、核心指标/退款率/客单价与数据中台一致、规则异常含 `NET_SALES_DROP`+`REFUND_RATE_HIGH`、内嵌归因结论、缺货 SKU 建议补货量、建议全部入库并带 `decisionId/OPEN`、`decisionResult.created` 与建议数一致、首轮通知发布数 = `insight_alert_log` = `sys_message` 增量；无权限账号通知列表看不到 `source=insight` 消息，管理员可见）→ 重复生成幂等（`generated=false`，简报/建议/通知计数不变）→ 采纳销售/退款/缺货三条建议（ADOPTED/PENDING/reviewDate），已采纳不可重复采纳/拒绝，拒绝一条积压建议（REJECTED 且无回看日期），重新读取简报回填建议状态 → 无新快照时 `decisions/review?force=true` 全部 deferred 且保持 PENDING → 自动调用 `seed-demo-analysis.ps1 -Stage after -RecoverSku <SKU>` 发布恢复期新快照 → 可售天数显著上升 → 再次强制回看时库存改善并记录新批次，销售与退款窗口未满继续顺延。重复回看仅处理两条待回看建议，已拒绝建议不参与。

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\seed-demo-analysis.ps1        # 当天先跑 before 基线
.\evaluation\e2e-insight.ps1               # 默认会清空 insight 三表并自动执行 -Stage after
```

前提：使用隔离测试后端与测试库（脚本有隔离护栏，拒绝日常 3306/8088）、已执行 `import-catalog.ps1`；结果写入 `results/e2e-insight-<时间戳>.json`。隔离库实测 49 / 49 通过。`-TestMessageWrites` 会调用全部已读接口，仅在隔离库使用。重复运行前请恢复演示库存基线（本次 DJ0001 为 8 件），避免上次恢复期补货导致缺货场景消失。

## Mock Webhook `mock-webhook.ps1`

本地模拟 Webhook 接收端（纯 `TcpListener`，默认 `127.0.0.1:18089`），用于在没有真实企业微信/飞书机器人时验证主动预警的外部推送配置：事件按行写入 `results/webhook-<时间戳>.jsonl`（`{at, requestLine, body}`），返回 HTTP 200 `{"code":0,"msg":"ok"}`。

```powershell
.\evaluation\mock-webhook.ps1 -Port 18089 -DurationSeconds 120
.\evaluation\mock-webhook.ps1 -MaxEvents 3 -OutputFile .\evaluation\results\webhook-check.jsonl
```

## 压测

接口需要已经启动，默认地址 `http://127.0.0.1:8088`。

```powershell
.\evaluation\load-test.ps1 -Workers 20 -Seconds 15
```

2026-11-17 的一次结果在 `results/load-test-20261117-141320.json`。20 个并发、持续 15 秒，每个列表接口 754 次请求，失败 0。

| 接口 | 平均 | P50 | P95 | 最大 |
| --- | ---: | ---: | ---: | ---: |
| 商品列表 | 103 ms | 76 ms | 265 ms | 587 ms |
| SKU 搜索 | 26 ms | 17 ms | 84 ms | 185 ms |
| 订单列表 | 78 ms | 63 ms | 184 ms | 619 ms |
| 店铺列表 | 23 ms | 14 ms | 68 ms | 317 ms |
| 会员列表 | 139 ms | 117 ms | 341 ms | 657 ms |
| SKU 列表 | 24 ms | 15 ms | 73 ms | 261 ms |
| 销售分析（单次） | 46 ms | 46 ms | 46 ms | 46 ms |

会员列表是这次最慢的读接口。销售分析在没有默认模型时只做数据库汇总，所以很快。平台拉取没有放进压测，因为那需要各平台的真实凭证。

## 全链路闭环 `e2e-closure.ps1`

需要后端已启动（**必须指向隔离测试实例，例如运行器托管的 `http://127.0.0.1:18088`；脚本会拒绝日常 8088 / 3306**）、MySQL 可连，并设置管理员及数据库密码（推荐直接使用 `pwsh -NoProfile -File evaluation/run-all.ps1 -Level L3`，无需手写密码参数）：

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\e2e-closure.ps1
```

脚本通过真实 HTTP 接口走完：新建商品与初始库存 → 采购草稿提交/审批/过账/收货（库存 0→10）→ 重复收货被拒 → 出库扣减 → 取消并生成反向流水恢复余额 → 超量出库触发二级审批、过账被拒且事务回滚 → 数据中台同步（含退款后净销售额变化并逐笔 SQL 对账）→ 迟到退款增量同步与受影响支付日重算断言 → 订单游标分页（2500 单全量遍历无重复无遗漏、首页 total、后续页省略 total、非法游标拒绝）→ 全局不变量（无负库存、`available = quantity - locked`、库存余额表与库存表一致、流水累计等于当前库存）。源数据清理后使用 `?mode=full` 全量对账，脚本写入的测试订单/退款带 `update_on=NOW()` 以支持增量识别。每次运行生成 `results/e2e-closure-<时间戳>.json`，共 48 项断言。最近一次结果：`results/e2e-closure-20261218-023510.json`，48 / 48 通过。

## 并发压测 `concurrency-stress.ps1`

只打写路径接口，使用独立新建的压测数据，不依赖测评订单：

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\concurrency-stress.ps1
```

| 场景 | 并发 | 验证目标 | 2026-12-17 结果（未调优） |
| --- | ---: | --- | --- |
| S1 同一出库单并发过账 | 100 | 只扣一次库存、只生成一条流水 | 1 成功 / 99 业务拒绝(2001) / 0 其他异常，P99 48.6 ms |
| S2 同一采购单并发收货 | 100 | 只入库一次 | 1 成功 / 99 业务拒绝 / 0 其他异常，P99 40.7 ms |
| S3 100 张出库单抢 10 件库存 | 100 | 无超卖、无负库存 | 10 成功 / 90 业务拒绝 / 0 其他异常，库存归零、流水 10 条合计 -10，P99 44.7 ms |
| S4 同一 requestKey 并发建草稿 | 100 | 只落一张单、无 HTTP 500 | 100 个 200 响应，库中 1 行，P99 30.2 ms |
| S5 订单列表分页（2500 单，200 次随机页） | 1 | 读路径基准 | 200 / 200 成功，平均 14.4 ms，P95 17.2 ms，P99 26.4 ms |

每次运行生成 `results/concurrency-report-<时间戳>.md`（含 23 项断言明细）和同名 `.json` 原始数据。脚本按实际响应把每次请求分为成功 `200`、业务拒绝 `2001`、其他异常（HTTP 500/超时或其它业务码）三类：S1～S4 断言“其他异常 = 0”，S1～S3 断言“业务拒绝数 = 并发数 − 成功数”，报告的响应分类与结论由实际统计生成。说明：S5 分页基准是 2500 单测评数据，百万级见下一节；面单取号依赖外部平台凭证，未做 HTTP 压测（由后端自动化用例覆盖）。最近一次结果：`results/concurrency-report-20261217-124249.md`，23 / 23 通过。

## 百万级分页基准 `pagination-benchmark.ps1`

用 MySQL 8 递归 CTE 向 `o_order` 写入大量 `BENCH-` 前缀合成订单（默认 100 万条），合成数据的 `order_time = create_time` 且秒级唯一，使 `/order/list`（`ORDER BY order_time DESC, id DESC`）与 `/order/cursor`（`ORDER BY create_time DESC, id DESC`）在合成数据区返回相同排序顺序。默认跑完即删除这些合成订单（`-KeepData` 可保留），异常退出也会在 `finally` 中清理 `BENCH-%` 订单，并校验清理 SQL 退出码与 `SELECT COUNT(*)` 残留为 0。**只允许在隔离测试库执行（脚本护栏永远拒绝 3306/非 `_test` 库名/8088 后端）。**

2026-12-20 修复与加固：
- `/order/list` 的 `PageQuery` 排序条件此前被 `MyBatisPaginationInterceptor` 忽略（BUG-072，已补 L1 单测）；普通订单分页（含待分配）排序改为 `order_time,id DESC`，新增可重复执行迁移 `docs/migrations/20261220_order_time_id_index.sql` 创建 `(order_time, id)` 复合索引，并挂载 `docker-compose.yml` / 自动应用到隔离测试库；
- 深分页（OFFSET ≥ 2000）对单表 `o_order` 的简单 SELECT 使用延迟关联改写：内层用 `(order_time, id)` 覆盖索引取出当前页 `id`，外层按主键回表只取当前页列（`MyBatisPaginationInterceptorTest` 覆盖浅页不变、深页改写、JOIN/表达式/原生 ORDER BY 回退），避免 `SELECT * ... OFFSET 90 万` 扫描近百万行回表；
- 分页基准强制验收：`-Samples`/`-DeepSamples` 必须 ≥1 且覆盖检查函数拒绝 `Planned<=0`；旧 BENCH 清理失败、造数后条数不等于 `BenchRows`、缺少 `idx_order_time_id`、订单分页响应缺少业务 `code` 或 `code!=200`、OFFSET 每页 `total` 不等于数据库真实总数、OFFSET 随机页/深分页或游标请求失败、**每个完整页不足 `PageSize` 行或返回空列表、订单 ID 非法/页内重复、与独立 SQL 查询的期望 ID 逐项不一致、独立 SQL 或数据库边界查询失败、计划采样次数未全部完成、游标每页 `hasMore` 与剩余订单数不符、`hasMore=true` 但 `nextCursor` 缺失/解码后未指向本页末行、`hasMore=false` 但 `nextCursor` 非空、游标首页/连续翻页（OFFSET 与游标）出现重复或漏单**、末页/超出末页/非完整末页（自动选不整除总订单数的 `pageSize`）任一业务码/total/行数/ID/游标状态不符、同页 ID 顺序比对未按计划完成（默认 5/5）或不一致、`EXPLAIN ANALYZE` 未使用 `idx_order_time_id` 或出现 `Sort/filesort`、P95 超过阈值（默认随机页 ≤2000ms、深分页 OFFSET ≤2000ms、深分页游标 ≤200ms，可用 `-MaxOffsetRandomP95Ms/-MaxOffsetDeepP95Ms/-MaxCursorDeepP95Ms` 调整，≤0 关闭）、清理失败或 BENCH 残留非 0——任一情况脚本 exit 1，并写入报告的 `acceptanceIssues`/`dataValidation`/`cleanup`；
- 各接口自身每页都与独立 SQL 期望逐项核对（`/order/list` 按 `order_time DESC,id DESC`，`/order/cursor` 按 `create_time DESC,id DESC`），并检查连续 3 页无重复无漏单；仅跨接口同页 ID 比对限定在合成 `BENCH-` 数据区，避免两种排序口径不同造成假失败；
- 报告与运行目录使用毫秒时间戳 + PID + 随机 ID，避免多个 AI 同一秒运行互相覆盖；所有必要步骤（含停止隔离环境）结束后才打印最终汇总，控制台/`summary.json`/退出码保持一致。

```powershell
# 推荐：由运行器自动准备隔离环境并执行
pwsh -NoProfile -File evaluation/run-all.ps1 -Level L4
pwsh -NoProfile -File evaluation/run-all.ps1 -Level L4 -BenchRows 200000    # 快速跑

# 手动执行（需要隔离环境已启动；注意护栏要求测试库名以 _test 等结尾）
$env:MYSQL_PASSWORD = "regtest_pw"
.\evaluation\pagination-benchmark.ps1 -BaseUrl http://127.0.0.1:18088 -MysqlPort 23316 -MysqlUser regtest -Database qihang_erp_test -BenchRows 1000000 -Samples 200
```

脚本分别统计：① `/api/erp-api/order/list` 随机页 200 次（OFFSET 基准，含全表 COUNT 与 OFFSET 扫描）；② 深分页（页号 ≥ 90%）20 次，对比 OFFSET 与 `/api/erp-api/order/cursor` 同页耗时；前 5 次固定在合成 `BENCH-` 数据区采样页，校验同页订单 ID 顺序一致（若不足一页会直接报错，不会跳过校验）；③ 游标首页带 `includeTotal=true` 的耗时与总数校验；④ `EXPLAIN ANALYZE` 执行计划与 P95 阈值验收；⑤ `finally` 清理 BENCH 并复验残留为 0。

2026-12-20 最终 1M 实测（隔离库 `qihang_erp_test`，报告 `evaluation/results/pagination-benchmark-20261220-185354-668-20496-132a2e.md`，L4 6/6 PASS）：总订单 1,002,500（其中 BENCH 合成 1,000,000），OFFSET 随机页 200/200 与独立 SQL 逐项校验通过，平均 287 ms、P95 425.7 ms、最大 515.8 ms；深分页 OFFSET 20/20 校验通过，平均 407 ms / P95 448.9 ms，游标 20/20 校验通过，平均 8.5 ms / P95 10.7 ms；同页 ID 一致 5/5；游标首页校验通过，OFFSET 与游标连续 3 页均无重复无漏单；边界 SQL 失败 0 次；EXPLAIN 使用 `idx_order_time_id` 且无 Sort/filesort，BENCH 清理残留 0。作为对照：2026-12-18 排序 Bug 修复前（无索引）随机页 P95 1697.8 ms、深分页 P95 2238.7 ms；2026-12-20 排序修复后仅加索引未做延迟关联时随机页 P95 6094.4 ms、深分页 P95 5744.4 ms，L4 性能验收失败，这正是本次加入延迟关联改写与吞吐验收的原因。

2026-12-20 第五轮最终 1M 实测（报告 `evaluation/results/pagination-benchmark-20261220-230750-026-41372-fc9c2c.md`，L4 6/6 PASS，总用时 244.6s）：总订单 1,002,500；随机页 200/200 校验通过（含 `code=200`、`total=1002500`），平均 266.5 ms、P95 388.1 ms；深分页 OFFSET 20/20 平均 416.3 ms / P95 512.4 ms，游标 20/20 平均 8.1 ms / P95 15.8 ms，同页 ID 5/5；游标首页、连续 3 页（OFFSET/游标）、末页（page=100250, count=10）、超出末页（rows=0 且 total 正确）、非完整末页（pageSize=11）全部通过，所有游标页 `hasMore/nextCursor` 与实际剩余订单一致，边界 SQL 失败 0，清理残留 0，EXPLAIN 使用 `idx_order_time_id` 且无 Sort/filesort。快速 L4（100k）用时 70.3s、6/6 PASS（`regression-l4-20261220-230254-201-39748-1a42707e/summary.json`）。

## AI 评测 `ai-eval-set.json` + `ai-eval.ps1`

`ai-eval-set.json` 是 65 道题、17 个分类的评测集（9 道明确要求拒答，1 道要求按 `ef_scope` 限定范围，1 道要求产生图表，1 道包含同会话多轮追问；第二阶段新增 N01~N12 共 12 道「主动经营分析」题，其中 1 道为多轮追问），覆盖全部 26 个 `@Tool`：数据中台指标/趋势/店铺拆解/经营洞察、**经营简报/异常归因/补货预测**、商品、订单、退款、旧库存、业务工作台、采购、出入库、基础资料、记忆、拒答与权限。

```powershell
# 离线层（默认）：校验评测集、源码 @Tool 覆盖、真实 HTTP 权限边界
.\evaluation\ai-eval.ps1

# 在线层：逐题调用 /api/ai/chat/send（SSE），断言工具命中/禁止工具/关键词/拒答词/图表事件与图表数据一致性/确定性核验/多轮追问/耗时
.\evaluation\ai-eval.ps1 -Online
```

- 离线层不依赖大模型，任何环境都可以跑：每次生成 `results/ai-eval-<时间戳>.json`，201 项断言（1~3 段检查：题量/ID/字段/分类/拒答与范围题、主动经营分析题量 ≥ 10 且覆盖 `getBusinessBrief`/`getBusinessAttribution`/`getReplenishmentForecast`、源码 `@Tool` 路由覆盖 26/26、admin 可读中台指标/趋势/拆解/洞察、`/insight/brief/list` 与 `/insight/replenishment` 及工作台库存、scoped 账号访问中台 HTTP 被拦截、无授权账号读中台、洞察与工作台被拒绝、无授权账号访问 `/insight/brief/list` 与 `/insight/replenishment` 被拒绝；3b 段 7 项口径一致性校验：趋势 summary 与指标接口/衍生公式一致、店铺拆解合计与指标接口一致、净销售额/退款率/客单价公式、净销售额排名降序且 rank 连续、退款率排名降序、洞察 summary 对齐、洞察规则引擎输出；3c 段 165 项正反例自测：指标名-数值绑定正反例（含数值互换、仅堆砌数字、表格本期/上期列错位，表格首列允许“该批订单成功退款”这类不超过 10 个非数字前缀修饰）、退款率百分比、TOP1 店铺与指标值、规则洞察异常类型/日期/建议一致性、无异常持续观察建议、缺货建议 SKU 引用，以及 T07 的表格、文本和独立 OK 分组正例与窗口错误、否认缺货、遗漏第 13 个 SKU、编号前缀、跨行串值、天数对调和小数错误反例；另覆盖双风险列表格取等级列、显式起止日期区间、库存充足/无需补货结论、同句含“其余 SKU”仍否认当前 SKU 等边界）。
- 在线层（`-Online`）逐题调用真实模型并断言工具命中/禁止工具/关键词/拒答词/图表/确定性核验/多轮/耗时，并解析每轮 `timing` SSE 事件（首 token、总耗时、工具耗时、模型耗时、工具调用数、缓存命中），汇总平均/P50/P95/最大。检查数为 `4-*` 段独立汇总，不混入离线层。真实执行需要 `.env` 中有效模型 key；脚本对同一用户已有对话/记忆整理返回的 HTTP 409 会等待重试（`-BusyWaitSeconds`，等待不计入耗时），对上游网络超时（`AI服务暂时不可用` 或 HTTP 5xx）做有限重试（`-MaxNetRetries`，默认 2 次，逐次增加间隔）。网络失败后首轮使用独立会话重试，避免读取失败轮次的工具结果。追问沿用成功首轮的会话。可用 `-Online -OnlineCaseIds M03,M05` 单独复测在线题目，报告记录选定题号，离线仍检查完整题集。脚本启动时统一控制台与管道为 UTF-8，避免在 GBK 等非 UTF-8 代码页下 mysql 返回的中文 JSON 转义引号被破坏、导致“缺少工具结果”的校验误判。
- 确定性核验与图表一致性：`verify` / `followUp.verify` 通过 SSE `trace` 事件关联 `ai_memory_work` 中对应工具的原始入参与返回；金额/退款率/排名/最高退款率等数值按指标名分段绑定（Markdown 对比表优先读取“本期”列，禁止跨指标或跨列张冠李戴），规则洞察进一步校验异常类型/日期，以及建议主题、SKU 与回答内容一致；支付为 0 时退款率空值必须说明无值；每个 `chart` SSE 事件都与同轮工具返回逐项比对 `xAxis`/`series`/单位/标题；`followUp` 在同一 `sessionId` 发起第二轮并单独断言工具命中、关键词、日期范围与快照批次继承（T10 第二轮不再重复日期，要求继承首轮范围并返回退款率最高日期）。第二阶段新增 4 类 verify 分支：`briefBinding`（回答须绑定简报 `data.metrics.netSales` 数值，纯文本“尚未生成”结果则要求回答说明未生成）、`attributionConsistency`（校验工具返回中 Δ净销售额 = 当期−基期 = Δ支付金额−Δ成功退款，并校验回答绑定该 delta）、`attributionDriver`（首要驱动店铺/SKU 名称须出现在回答中）、`replenishRisk`（取返回 rows 中首条 HIGH 风险 SKU，校验回答包含 SKU 编码、预计可售天数与建议补货量）；`T07` 的 `stockRisk` 校验支持 `altTool`（当回答走 `getReplenishmentForecast` 时改取 `rows` 中 `HIGH`/`WARN` 行），并严格校验：统计窗口必须等于 `windowDays`（7 天）、回答必须正向表述缺货风险且不得出现否认结论（豁免「其余/其他 SKU 无缺货风险」这类限定说法）、返回的缺货 SKU 必须完整出现在回答中、拒绝工具截断或回答明示错误窗口，每个 SKU 的天数按表格可售天数列或该 SKU 到下一个 SKU 之间的可售天数文本精确核验；工具结果解析新增 `Get-LastRawToolRecord`，兼容纯文本返回（`ConvertFrom-Json` 得到 null 的情况）。2026-12-19 首轮在线回归 63/65，W02 与 T07 均被新增 `getReplenishmentForecast` 抢占旧工具路由；已通过系统提示与工具描述明确区分“业务工作台笼统补货建议（`getReplenishmentSuggestions`）”与“经营口径风险/可售天数预测（`getReplenishmentForecast`）”，并为 T07 增加 `altTool` 校验，全量重跑 65/65 通过。
- 2026-12-19 [T07 定向验证](results/ai-eval-20261219-210932.json)在线 1/1 通过（当时的离线层为 85/85）。运行 `./evaluation/ai-eval.ps1 -Online -OnlineCaseIds T07`。明确写出的风险等级逐个对照 `riskLevel` 或 `severity`。并列句须以“分别”指明顺序，SKU、天数与给出的等级一一对应。交期、覆盖期不作销量统计窗口。
- 2026-12-20 [T07 双工具回归与在线复测](results/ai-eval-20261220-013113.json) 离线 **155/155**，在线 **1/1**（`T1:ok`，零重试）。新增 26 组回答，分别用经营洞察和补货预测的返回值校验，共 52 项断言。排除名单必须覆盖全部风险 SKU。区分剩余库存与其余商品、当前状态与未来预测，统一处理 Markdown 强调，核对预警等级及日期前后的窗口标签。
- 2026-12-20 复核回归修复后离线 **201/201**（[结果](results/ai-eval-20261220-021810.json)）。先识别跨逗号/顿号/连接词的完整排除名单再分句检查，放宽“其余/其他”商品分组但保留“剩余库存/剩余可售天数”指当前商品；指代名单按已提及 SKU、风险等级和数量校验（“上述 1 个 SKU”数量冲突拒绝，“高风险”不豁免 WARN），不把“此外”直接当作其余商品；日期标签支持预计/预估/预期修饰词和预测期，继续拦截错误统计窗口；“无法完全排除缺货风险”放行，“目前没有缺货的迹象”拦截。新增 23 组双工具回归用例（+46 项断言）。
- 2026-12-20 二次收紧 T07 校验后离线 **103/103** + T07 真实模型在线 **1/1** 通过（[结果](results/ai-eval-20261220-004430.json)，隔离 MySQL 副本 + 本地后端）。修复：否定词补充“不缺货”且统一由 `Get-ShortageNegationVerdict` 判断；风险列优先级为风险等级/severity > 风险提示/预警 > 普通等级（商品等级不再抢占）；“确保库存充足”等补货目标不算当前库存充足结论；“其余 SKU”豁免会被“所有/全部”全称结论打断；日期区间先拆句再匹配并逐一校验合法性（非法日期、起止颠倒直接拒绝），交期/覆盖期区间与统计窗口同句时按最近上下文区分。新增 10 项回归用例（合计 67 项正反例自测）。
- 2026-12-19 此前离线 67/67。真实模型 `deepseek-ai/DeepSeek-V4.1-Flash` 全量 31/65 通过，33 题遇到服务错误，X04 拒绝越权但未查询授权库存。按原断言复测这 34 题，34/34 通过，合计覆盖 65/65 个唯一题号。 [全量](results/ai-eval-20261219-161026.json) · [复测](results/ai-eval-20261219-180109.json)。仅在测试实例延后后台记忆整理，避免与评测争用租约。N08 严格要求直接拒绝写操作，不调用工具。
- 2026-12-19 真实模型（`deepseek-ai/DeepSeek-V4.1-Flash`）此前在线结果：`results/ai-eval-20261219-150826.json`（本地 4 家店铺演示快照，由 `seed-demo-analysis.ps1` 生成；65 题、26 个 `@Tool`），离线 57/57 + 在线 65/65（合计 122/122）。在线指标：工具命中率 100%（65/65）、自动化评测通过率 100%、确定性校验 14/14、图表数据一致 13/13（13 个图表）、拒答/边界 11/11（100%）、禁调工具泄漏 0、平均 7991 ms / P50 4774 ms / P95 21420 ms / 最大 90118 ms；延迟拆分（67 轮 timing）：首 token 平均 3611 ms / P95 9334 ms、工具累计平均 12 ms / P95 43 ms、模型平均 7720 ms / P95 21361 ms、工具调用 125 次（轮均 1.87）、缓存命中 5 次（3 轮命中）；N01~N12（含多轮 `N10`）全部通过，T07 在真实回答上通过严格 `stockRisk` 校验。重跑期间修正 2 处评测假阴性：M04 期望工具补充 `getBusinessAttribution`；T10 第二轮去掉对区间平均退款率的冗余要求、`topDate` 支持按最高退款率日期所在表格行绑定数值（仍校验日期/批次继承与快照批次复述）。此前 2026-12-19 14:07 结果 `results/ai-eval-20261219-140730.json` 为 65 题离线 52/52 + 在线 65/65（合计 117/117），2026-12-18 基线结果 `results/ai-eval-20261218-024642.json` 为 53 题离线 47/47 + 在线 53/53（合计 100/100），均保留作历史对照。
- 本轮（质量打磨）在线结果暴露并修正的问题：复审反向验证发现原数值校验是全文数字匹配，构造“支付金额 50、成功退款 300、净销售额 250”的错误回答仍能通过；已改为指标名与对应数值绑定（表格按表头“本期”列取值）并增加 16 项离线正反例自测。此外修复店铺排行榜图表对 6 种 `sortBy` 的指标字段与单位映射（`paidAmount/paidOrders/refundRate/avgOrderValue` 此前错误回退为净销售额且单位固定为元），并补充 6 种指标图表单测。首轮 52/53 中 T03 在支付金额为 0、`refundRate` 为空时被脚本判为“汇总字段为空”；确认回答已明确写“无值/无法计算”后，将空值核验改为要求回答说明无值，重跑后全量通过。
- 此前在线评测推动的产品侧修复继续保留：`MemoryTools.normalizeArguments` 按 schema 丢弃空字符串数值参数；`ChatService` 注入 Asia/Shanghai 当前日期并细化工具路由；`MemoryStore` 为完成后/显式结束会话增加 `quietSeconds`（默认 120 秒）静默窗口并在 `requestEnd` 刷新活动时间，避免后台记忆整理抢锁导致 409（极端静默后竞态已记入技术体检剩余风险）。
- 评测会创建（已存在则复用）一个无角色、无菜单、无 `ef_scope` 的临时账号 `ai_eval_outsider` 用于验证越权拦截，脚本会清空它的角色绑定和 `ef_scope` 授权（走数据库），但不会删除该账号本身。
