# 测评数据与压测

这个目录用来重复导入公开商品目录、生成可查询的订单，并对本机接口做短时压测。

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

脚本会先删掉上一轮 `DJ` / `FS` / `EVAL-` 数据，再写入。已下载的 JSON 会复用，避免每次都请求外网。非默认 MySQL 可用 `-MysqlPath mysql -MysqlPort 23316 -MysqlUser ci -MysqlPassword *** -Database qihang-erp` 指定客户端与连接参数（CI 中即如此调用）。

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

注意：运行该脚本会写入本机 `qihang-erp` 的业务表并发布一条新的中台快照，从而改变本机 AI 问答所读的数据；运行后可在 AI 对话中查询最近 30 天店铺排行、最近 7 天异常和库存风险等演示场景。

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

需要后端已启动（默认 `http://127.0.0.1:8088`）、MySQL 可连，并设置管理员及数据库密码：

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

用 MySQL 8 递归 CTE 向 `o_order` 写入大量 `BENCH-` 前缀合成订单（默认 100 万条，约 17 秒），合成数据的 `order_time = create_time` 且秒级唯一，使 `/order/list`（`ORDER BY order_time DESC`）与 `/order/cursor`（`ORDER BY create_time DESC, id DESC`）返回相同排序顺序；默认跑完即删除这些合成订单（`-KeepData` 可保留）。**请只在测试库执行，不要对生产库或需要保留的开发库运行。**

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\pagination-benchmark.ps1 -BenchRows 1000000 -Samples 200
# 测试实例示例（空密码测试库需显式传 -MysqlPassword ""）
.\evaluation\pagination-benchmark.ps1 -MysqlPort 23316 -MysqlUser root -MysqlPassword "" -Database ci_qihang -BaseUrl http://127.0.0.1:8089 -BenchRows 1000000
```

脚本分别统计：① `/api/erp-api/order/list` 随机页 200 次（OFFSET 基准，含全表 COUNT 与 OFFSET 扫描）；② 深分页（页号 ≥ 90000）20 次，对比 OFFSET 与 `/api/erp-api/order/cursor` 同一页耗时并校验前 5 次同页订单 ID 顺序一致；③ 游标首页带 `includeTotal=true` 的耗时与总数校验。2026-12-18 在独立测试库（127.0.0.1:23316 / `ci_qihang`，pageSize=10，总订单 1,000,000，写入 17.3s）的结果：OFFSET 随机页 200/200 成功，平均 960.7 ms、P50 935.0 ms、P95 1697.8 ms、P99 1878.0 ms、最大 2098.0 ms；深分页 OFFSET 平均 2000.9 ms / P95 2238.7 ms，游标平均 7.7 ms / P95 8.4 ms（约 259.9 倍），同页 ID 一致 5/5，游标首页含总数 162.3 ms。结果见 `results/pagination-benchmark-20261218-030454.md`。说明：此前 2026-12-17 版本只测 OFFSET 单基准（1,002,500 单、随机页平均 1278.2 ms、深分页平均 2151.4 ms），本轮改为 OFFSET vs 游标同页对照。

## AI 评测 `ai-eval-set.json` + `ai-eval.ps1`

`ai-eval-set.json` 是 53 道题、17 个分类的评测集（9 道明确要求拒答，1 道要求按 `ef_scope` 限定范围，1 道要求产生图表，1 道包含同会话多轮追问），覆盖全部 23 个 `@Tool`：数据中台指标/趋势/店铺拆解/经营洞察、商品、订单、退款、旧库存、业务工作台、采购、出入库、基础资料、记忆、拒答与权限。

```powershell
# 离线层（默认）：校验评测集、源码 @Tool 覆盖、真实 HTTP 权限边界
.\evaluation\ai-eval.ps1

# 在线层：逐题调用 /api/ai/chat/send（SSE），断言工具命中/禁止工具/关键词/拒答词/图表事件与图表数据一致性/确定性核验/多轮追问/耗时
.\evaluation\ai-eval.ps1 -Online
```

- 离线层不依赖大模型，任何环境都可以跑：每次生成 `results/ai-eval-<时间戳>.json`，47 项断言（1~3 段检查：题量/ID/字段/分类/拒答与范围题、源码 `@Tool` 路由覆盖 23/23、admin 可读中台指标/趋势/拆解/洞察与工作台、scoped 账号访问中台 HTTP 被拦截、无授权账号读中台与工作台被拒绝；3b 段 7 项口径一致性校验：趋势 summary 与指标接口/衍生公式一致、店铺拆解合计与指标接口一致、净销售额/退款率/客单价公式、净销售额排名降序且 rank 连续、退款率排名降序、洞察 summary 对齐、洞察规则引擎输出；3c 段 16 项反例自测：指标名-数值绑定正反例（含数值互换、仅堆砌数字、表格本期/上期列错位，表格首列允许“该批订单成功退款”这类不超过 10 个非数字前缀修饰）、退款率百分比、TOP1 店铺与指标值、规则洞察异常类型/日期/建议一致性、无异常持续观察建议、缺货建议 SKU 引用）。
- 在线层（`-Online`）逐题调用真实模型并断言工具命中/禁止工具/关键词/拒答词/图表/确定性核验/多轮/耗时，并解析每轮 `timing` SSE 事件（首 token、总耗时、工具耗时、模型耗时、工具调用数、缓存命中），汇总平均/P50/P95/最大。检查数为 `4-*` 段独立汇总，不混入离线层。真实执行需要 `.env` 中有效模型 key；脚本对同一用户已有对话/记忆整理返回的 HTTP 409 会等待重试（`-BusyWaitSeconds`，等待不计入耗时），对上游网络超时（`AI服务暂时不可用` 或 HTTP 5xx）做有限重试（`-MaxNetRetries`，默认 2 次）。脚本启动时统一控制台与管道为 UTF-8，避免在 GBK 等非 UTF-8 代码页下 mysql 返回的中文 JSON 转义引号被破坏、导致“缺少工具结果”的校验误判。
- 确定性核验与图表一致性：`verify` / `followUp.verify` 通过 SSE `trace` 事件关联 `ai_memory_work` 中对应工具的原始入参与返回；金额/退款率/排名/最高退款率等数值按指标名分段绑定（Markdown 对比表优先读取“本期”列，禁止跨指标或跨列张冠李戴），规则洞察进一步校验异常类型/日期，以及建议主题、SKU 与回答内容一致；支付为 0 时退款率空值必须说明无值；每个 `chart` SSE 事件都与同轮工具返回逐项比对 `xAxis`/`series`/单位/标题；`followUp` 在同一 `sessionId` 发起第二轮并单独断言工具命中、关键词、日期范围与快照批次继承（T10 第二轮不再重复日期，要求继承首轮范围并返回退款率最高日期）。
- 2026-12-18 真实模型（`deepseek-ai/DeepSeek-V4.1-Flash`）最新在线结果：`results/ai-eval-20261218-024642.json`（本地 4 家店铺演示快照，由 `seed-demo-analysis.ps1` 生成），离线 47/47 + 在线 53/53（合计 100/100）。在线指标：工具命中率 100%（53/53）、自动化评测通过率 100%、确定性校验 9/9、图表数据一致 14/14（16 个图表）、拒答/边界 9/9（100%）、禁调工具泄漏 0、图表题 1/1、多轮追问 1/1、平均 5531 ms / P50 4064 ms / P95 17461 ms / 最大 32925 ms；延迟拆分（54 轮 timing）：首 token 平均 3412 ms / P95 12275 ms、工具累计平均 10 ms / P95 36 ms、模型平均 5387 ms / P95 17403 ms、工具调用 97 次（轮均 1.8）、缓存命中 1 次（1 轮）。
- 本轮（质量打磨）在线结果暴露并修正的问题：复审反向验证发现原数值校验是全文数字匹配，构造“支付金额 50、成功退款 300、净销售额 250”的错误回答仍能通过；已改为指标名与对应数值绑定（表格按表头“本期”列取值）并增加 16 项离线正反例自测。此外修复店铺排行榜图表对 6 种 `sortBy` 的指标字段与单位映射（`paidAmount/paidOrders/refundRate/avgOrderValue` 此前错误回退为净销售额且单位固定为元），并补充 6 种指标图表单测。首轮 52/53 中 T03 在支付金额为 0、`refundRate` 为空时被脚本判为“汇总字段为空”；确认回答已明确写“无值/无法计算”后，将空值核验改为要求回答说明无值，重跑后全量通过。
- 此前在线评测推动的产品侧修复继续保留：`MemoryTools.normalizeArguments` 按 schema 丢弃空字符串数值参数；`ChatService` 注入 Asia/Shanghai 当前日期并细化工具路由；`MemoryStore` 为完成后/显式结束会话增加 `quietSeconds`（默认 120 秒）静默窗口并在 `requestEnd` 刷新活动时间，避免后台记忆整理抢锁导致 409（极端静默后竞态已记入技术体检剩余风险）。
- 评测会创建（已存在则复用）一个无角色、无菜单、无 `ef_scope` 的临时账号 `ai_eval_outsider` 用于验证越权拦截，脚本会清空它的角色绑定和 `ef_scope` 授权（走数据库），但不会删除该账号本身。
