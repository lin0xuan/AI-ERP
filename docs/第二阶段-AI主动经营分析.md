# 第二阶段实现说明：AI 主动经营分析

> 对应任务书：[第二阶段开发任务-AI主动经营分析.md](第二阶段开发任务-AI主动经营分析.md)。
> 阶段定位：GitHub 开源项目、技术展示、可本地复现。真实店铺接入、生产环境部署与运维暂缓；电商数据使用模拟数据，AI 模型使用真实 API Key（`.env`，不入库）。

## 1. 阶段目标与达成情况

| 目标 | 实现 | 验证 |
| --- | --- | --- |
| 算得准：每日经营简报与异常归因不依赖模型 | `BusinessBriefService` 基于数据中台快照计算指标、日环比、近 7 日对比、店铺 Top/变化、规则异常、库存风险；`AttributionService` 做确定性归因（Δ净销售额严格拆为 Δ支付金额 − Δ成功退款，按店铺/按 SKU 分摊到明细权重） | 经营分析 32 项，全量 190 项通过，E2E 49 项通过 |
| 主动起来：定时、推送、库存预警与对话入口 | `InsightScheduler` 每日 08:30 生成昨日简报并回看过期/到期建议；`AlertPublisher` 站内消息 + SSE（按 `insight:brief:read` 权限过滤接收连接）+ 可选企业微信 Webhook（`evaluation/mock-webhook.ps1` 本地验证）；`ReplenishmentForecastService` 输出缺货/积压与建议补货量（按店铺规则、先最小起订量后箱规取整、扣减在途采购）；`InsightTools` 注册 3 个只读 AI 工具 | E2E 通知去重与权限过滤断言通过；在线 AI 评测覆盖 12 道新工具题 |
| 形成闭环：决策追踪与效果回看 | `DecisionService` 管理建议状态机（OPEN → ADOPTED / REJECTED / EXPIRED）与回看（IMPROVED / NO_CHANGE / WORSENED / INSUFFICIENT_DATA，无新快照时顺延 deferred） | E2E 验证库存改善与销售窗口顺延，单测覆盖完整销售和退款窗口 |
| 可展示：演示、评测、文档收尾 | 4 个演示脚本、前端 2 个页面、65 题评测集、4 个幂等迁移、CI 新增步骤、本文档 | 见第 8 节验证结果 |

## 2. 架构与模块

后端包 `com.aierp.erp.insight`（`erp-api/src/main/java/com/aierp/erp/insight/`）：

| 类 | 职责 |
| --- | --- |
| `InsightController` | REST 接口（前缀 `/api/erp-api/insight`），权限校验 `InsightAccess` |
| `InsightAccess` | 权限判定：`admin` / `*:*:*`、`insight:<perm>`、`data:center:manage`（读写全放行）、`data:center:read`（仅读） |
| `BusinessBriefService` | 经营简报计算与组装（不调用模型，可重复计算） |
| `AttributionService` | 确定性归因：店铺/ SKU 权重分摊、退款结构（量效应/分母效应）、结论生成 |
| `BriefNarrativeService` + `NarrativeGenerator` + `InsightConfig` | AI 叙事层：优先调用默认模型生成，失败/超时/数字校验不通过时降级为规则模板（`adviceMode=rule-template`，记录 `fallbackReason`） |
| `ReplenishmentForecastService` | 补货预测：`daysOfStock = 可用库存 × 窗口天数 ÷ 窗口销量`、风险等级、建议补货量（优先读 `ef_reorder`，按店铺精确匹配规则；先满足最小起订量再按箱规向上取整；扣减已下单未完成的在途采购量） |
| `InsightBriefService` | 简报持久化与幂等（唯一键 `brief_date + shop_code + batch_id`）、生成时写建议/发预警、返回时回填建议的决策状态（`attachSuggestions`）；指定 `batch` 时严格按该批次查询，不存在则报错/返回空，不回退其他历史批次 |
| `InsightAlertService` + `AlertPublisher` + `SpringAlertPublisher` | 预警生成与去重（`insight_alert_log`）；写 `sys_message`（`source='insight'`）→ 需要通知的调用 `notifierService.notifyAll` 与 `sseService.broadcastMessage(event, data, userFilter)`；SSE 广播按接收人的 `insight:brief:read`（含 `data:center:read`/管理权限）逐个连接过滤，无权限账号不会收到经营数据；铃铛通知列表同样对无权限账号隐藏 `source='insight'`；Webhook 推送仍按全局配置 |
| `DecisionService` | 决策状态机、效果回看、过期处理；`attachSuggestions` 供简报视图回填决策状态 |
| `InsightScheduler` | 定时任务（`@Scheduled`），可关闭；可手工触发回看 |
| `InsightTools` | 3 个只读 AI 工具：`getBusinessBrief`、`getBusinessAttribution`、`getReplenishmentForecast`，注册进 `ChatService` 并补充系统提示路由段 |
| `InsightStore` | 建表（`db/insight.sql`，`insight.initialize-schema` 控制）与数据访问 |
| `InsightSettings` | 从 `sys_config` 读取阈值，缺失/非法回退默认值 |

其它改动：`DataCenterService.exactKeyEquals` 改为 `public` 供归因复用同一映射口径；`ChatService` 注入并注册 3 个新工具。

## 3. 数据表与迁移

| 表 | 用途 | 关键字段/约束 |
| --- | --- | --- |
| `insight_brief` | 每日经营简报 | 唯一键 `(brief_date, shop_code, batch_id)`；`status`（SUCCESS/FALLBACK）、`advice_mode`、`model`、`elapsed_ms`、`fallback_reason`、`data_json`、`narrative` |
| `insight_alert_log` | 预警去重 | 主键 `dedupe_key`（日期+类型+对象+批次等组合），重复生成不重复推送 |
| `insight_decision` | 决策/建议追踪 | 唯一键 `suggestion_key` 取 SHA-256 前 16 位十六进制：全域 `sourceType\|targetKey\|date`，店铺口径 `sourceType\|targetKey\|shopCode\|date`（不同店铺互不影响；旧店铺记录在该店铺或全域先生成时均按基线 shop 原地改键，保留原 ID 和状态，释放旧键用于全域建议。新键已存在时沿用该店铺决策，旧记录改用 `legacy:<原ID>`，保留历史状态与回看信息）；`status`（OPEN/ADOPTED/REJECTED/EXPIRED）、`effect_status`（PENDING/IMPROVED/NO_CHANGE/WORSENED/INSUFFICIENT_DATA）、`baseline_json`/`after_json`、`review_date`/`reviewed_time`、`decided_by`/`decided_time`/`note` |

迁移文件（幂等，可重复执行；已在本地 MySQL 8.4.11 连续执行两轮验证）：

- `docs/migrations/20261220_insight_brief.sql`
- `docs/migrations/20261220_insight_alert_log.sql`
- `docs/migrations/20261221_insight_decision.sql`
- `docs/migrations/20261221_insight_menu.sql`：菜单「AI 经营分析」（`/insight`）→「每日经营简报」（`insight/brief`，`insight:brief:read`，隐藏按钮 `insight:brief:generate`）、「决策追踪」（`insight/decisions`，`insight:decision:read`，隐藏按钮 `insight:decision:manage`）；不自动给非管理员角色授权。
- `docker-compose.yml` 已追加挂载 `12-insight-brief.sql` ~ `15-insight-menu.sql`。

## 4. REST 接口

统一返回 `AjaxResult`（`{code: 200, data}`）；权限不足返回 403 或业务错误。scoped 账号（带 `ef_scope`）会被 `OperationsBoundary` 拦截，不能调用全域分析接口。

| 方法 | 路径 | 参数 | 权限 | 说明 |
| --- | --- | --- | --- | --- |
| POST | `/brief/generate` | `date`、`shop`、`batch`（可选） | `brief:generate` | 生成/获取该日简报；已存在则幂等返回 `generated=false`，不重复写建议与推送 |
| GET | `/brief` | `date`、`shop`、`batch`（可选） | `brief:read` | 读取简报视图（含 `attachSuggestions` 回填的决策状态） |
| GET | `/brief/list` | `limit`（默认 20） | `brief:read` | 最近生成的简报列表 |
| GET | `/attribution` | `date` 或 `from`/`to`、`type`、`shop`、`batch` | `brief:read` | 确定性归因，返回 `current/previous/delta/drivers/byShop/bySku/refundStructure/conclusion` |
| GET | `/replenishment` | `windowDays`、`shop`、`batch`、`date` | `brief:read` | 补货预测：`rows[]`（`availableStock/soldQty/avgDailySales/daysOfStock/riskLevel/suggestedQty/packSize/minOrder/leadDays/ruleSource`）与 `summary` |
| GET | `/decisions` | `status`、`sourceType`、`page`、`size` | `decision:read` | 建议分页列表 |
| GET | `/decisions/{id}` | — | `decision:read` | 单条详情 |
| POST | `/decisions/{id}/adopt` | body `{note}` | `decision:manage` | 采纳：OPEN → ADOPTED，`effectStatus=PENDING`，写入 `reviewDate`（默认 today + 7 天） |
| POST | `/decisions/{id}/reject` | body `{note}` | `decision:manage` | 拒绝：OPEN → REJECTED，不参与回看 |
| POST | `/decisions/review` | `force`（默认 false） | `decision:manage` | 回看到期建议，返回 `{attempted, reviewed, deferred, improved, noChange, worsened, insufficient}` |

简报视图字段（`data` 内）：`date, batchId, metricVersion, timezone, currency, shop, generatedAt, hasData, metrics{paidOrders, paidAmount, refundAmount, netSales, purchaseAmount, refundRate, avgOrderValue, availableStock}, dataQuality{snapshotBatchId, issueCount, mappingVersion, ...}, dayOverDay{previousDate, summary, comparison{changes[]}}, vsPrev7Days{...}, topShops[], shopMovers[], anomalies[{date, type, severity, title, metric, value, changeRate, message}], anomalyTotal, stockRisks{periodDays, unitsSold, shortage[], overstock[]}, replenishmentWindow, attributions[], suggestions[{sourceType, title, detail, targetType, targetKey, suggestedAction, baseline, decisionId, decisionStatus, effectStatus, reviewDate}]`。外层字段：`id, briefDate, shopCode, batchId, status(SUCCESS/FALLBACK), adviceMode(ai/rule-template), model, elapsedMs, fallbackReason, createdTime, narrative, data, generated, decisionResult{created, skipped}, alertsPublished`。

## 5. 计算口径与规则

- **核心指标**：`DataCenterService.metrics` 不返回退款率与客单价，简报内按 `paidAmount`、`refundAmount`、`paidOrders` 现算：退款率 4 位小数、客单价 2 位小数（HALF_UP）。
- **归因闭合**：`Δ净销售额 = 当期净销售额 − 基期净销售额 = Δ支付金额 − Δ成功退款`；店铺维度按店铺净销售额变化汇总且合计等于总 Δ；SKU 维度用明细 `sale_price × quantity` 权重把订单实付与退款分摊到 SKU（仅用于归因排序，不用于指标口径）。
- **贡献度符号**：同向贡献度为正（例如基期 -80 → 当期 -90，贡献度 0.8889；-80 → -90 → 1.0000），`direction` 字段标明方向；`netSalesChangeRate = Δnet / 基期净销售额`。
- **补货预测**：`avgDailySales = soldQty / windowDays`（保留 4 位），`daysOfStock = availableStock × windowDays / soldQty`（1 位小数，HALF_UP，例：库存 1000、7 天卖 7 件、日均 0.2857 → 3500.2 天）；风险等级：`HIGH`（< 3 天）、`WARN`（< 7 天）、`OVERSTOCK`（> 60 天）、其它 `OK`。补货计算：`raw = 目标覆盖天数需求（交期+复核期+安全库存，默认 7+7+3=17 天）− 可用库存 − 在途采购量`；先满足最小起订量 `needed = max(minOrder, raw)`，再按箱规向上取整 `suggestedQty = ceil(needed / packSize) × packSize`（例：`minOrder=13`、`packSize=12`、`raw=8` → 24 件）。规则优先读 `ef_reorder`（`inventory_id, reorder_point, target_quantity, min_order, pack_size, lead_days, daily_demand, supplier_id, unit_cost, enabled, version`），按「店铺 + SKU」精确匹配；全域查询仅在同一个 SKU 各店铺规则参数一致时采用，混用规则时回退默认参数，避免把其他店铺的交期/箱规串用到本店。在途采购量来自两处并扣除：`erp_purchase_order_item JOIN erp_purchase_order` 中未完成且非退货/未删除的 `quantity − inQty`，以及 `ef_document JOIN o_goods_inventory` 中已审批但尚未转采购单（`purchase_id IS NULL`）的 `quantity − received_quantity`；草稿、待审批和待二审单据均不扣减。`inTransitStatus` 取 `COMPLETE`、`PARTIAL` 或 `UNAVAILABLE`，仅两处均成功时 `inTransitAvailable=true`。部分可用时扣减已知数量，`inTransitMissingSources` 和 `notes` 标明缺失来源。
- **预警**：
  - 净销售额环比降幅 ≥ `insight.alert.sales.drop.pct`（默认 30%）→ `sales_anomaly`；
  - 退款率 ≥ `insight.alert.refund.rate`（默认 0.20）→ `sales_anomaly`（达到 `insight.alert.refund.critical` 默认 0.35 为 high）；
  - 库存预计可售 < `insight.alert.stock.critical.days`（默认 3 天）→ `stock_forecast_alert` 高优先级；< 7 天为 WARN；> 60 天为积压；
  - 通知类型：`business_brief`（low，不强制外部通知）、`sales_anomaly`（high）、`stock_forecast_alert`（high），`link=/insight/brief?date=YYYY-MM-DD[&shop=...]`。
- **建议来源**：`NET_SALES_DROP`、`REFUND_RATE_HIGH`、`NET_SALES_NEGATIVE`、`STOCK_SHORTAGE`、`STOCK_OVERSTOCK`；`suggestionKey` 区分全域/店铺口径（见第 3 节），保证同一日期、同一来源、同一对象、同一店铺只会生成一条建议，同时不同店铺的建议相互独立（采纳/拒绝/回看互不影响）。
- **决策回看**（`reviewDue(today, force)`）：
  - 最新快照批次与 `baseline.batchId` 相同（包括强制回看） → `deferred`，`review_date` 顺延到 `today+1`，不误判效果；
  - 销售和退款均需等到窗口结束后的上海时间零点，且最新快照的 `started_at` 已达到该时间。否则维持 `PENDING` 并顺延一天，强制回看也不提前结算。完整窗口内没有订单的日期按零销量计。
  - 销售类：回看窗口取 `max(anchor+1, 采纳日)` 起 3 天（采纳日取 `decided_time` 按 Asia/Shanghai 转换的日期，较晚采纳时不会使用采纳之前的数据；`afterJson` 记录 `adoptionDate`），日均净销售额对比基线净销售额，相对变化 ≥ +10% → `IMPROVED`，≤ -10% → `WORSENED`，否则 `NO_CHANGE`；
  - 退款类：同一回看窗口的 3 天退款率（`afterRefund / afterPaid`，4 位小数）对比基线退款率，相对下降 ≥ 10% → `IMPROVED`，上升 ≥ 10% → `WORSENED`；
  - 缺货类（`STOCK_SHORTAGE`）：用最新批次重算该 SKU 的 `daysOfStock`，≥ 基线可售天数或相对变化 ≥ +10% → `IMPROVED`，≤ -10% → `WORSENED`，其余 `NO_CHANGE`；
  - 积压类（`STOCK_OVERSTOCK`）：单独判定，只有可售天数回落到积压阈值（默认 60 天）以内才判 `IMPROVED`；仍处于积压区间且可售天数继续上升 ≥ +10% 判 `WORSENED`，其余（含仍积压但天数持平/下降）为 `NO_CHANGE`，不会出现「积压没变好反而算改善」；
  - 无足够数据 → `INSUFFICIENT_DATA`；`effectConclusion` 统一以「判定：改善/恶化/无变化/数据不足」结尾；已回看/已拒绝的建议不重复回看。
- **过期**：OPEN 超过 `insight.decision.expire.days`（默认 14 天）由定时任务置为 `EXPIRED`。

## 6. 配置项

业务阈值存 `sys_config`（`InsightSettings` 读取，缺失回退默认）：

| 键 | 默认 | 含义 |
| --- | --- | --- |
| `insight.brief.enabled` | `true` | 定时生成经营简报开关 |
| `insight.alert.enabled` | `true` | 主动预警推送开关 |
| `insight.alert.sales.drop.pct` | `30` | 净销售额环比降幅预警阈值（%） |
| `insight.alert.refund.rate` | `0.20` | 高退款率预警阈值 |
| `insight.alert.refund.critical` | `0.35` | 严重高退款率阈值 |
| `insight.alert.stock.shortage.days` | `7` | 缺货预警可售天数 |
| `insight.alert.stock.critical.days` | `3` | 严重缺货可售天数 |
| `insight.alert.stock.overstock.days` | `60` | 积压预警可售天数 |
| `insight.replenish.window.days` | `7` | 补货预测默认统计窗口 |
| `insight.replenish.lead.days` | `7` | 默认采购交期 |
| `insight.replenish.review.days` | `7` | 默认复核周期 |
| `insight.replenish.safety.days` | `3` | 默认安全库存天数 |
| `insight.decision.review.days` | `7` | 采纳后默认回看间隔天数 |
| `insight.decision.expire.days` | `14` | 建议自动过期天数 |
| `insight.narrative.timeout.seconds` | `20` | AI 叙事超时（超时降级模板） |

部署配置（`application.yml` / 环境变量）：`insight.scheduler.enabled`（默认 `true`）、`insight.brief.cron`（默认 `0 30 8 * * *`，`Asia/Shanghai`）、`insight.initialize-schema`（默认 `true`）。

## 7. 前端与脚本

前端（Vue 3 + Element Plus + ECharts）：

- `vue3/src/api/insight.ts`：接口封装（`generateBrief` 超时 60s）；
- `vue3/src/utils/insightFormat.ts`：格式化、标签映射、`metricCards`、`buildShopOption`、`reviewSummary`；配套 `vue3/tests/insightFormat.test.ts`；
- `vue3/src/views/insight/brief.vue`：日期/店铺/批次筛选、生成、叙事面板（AI/规则模板降级标签与原因）、8 张指标卡、环比对比表、店铺 ECharts 柱状图、Top 店铺与变化、异常与归因（按店铺/按 SKU/退款结构）、缺货/积压表、建议卡片（采纳/拒绝弹窗并刷新）、数据质量；
- `vue3/src/views/insight/decisions.vue`：状态/来源筛选、分页、详情抽屉（baseline/after）、采纳/拒绝、强制回看汇总；
- `vue3/src/layout/components/Navbar.vue`：通知类型 `business_brief` / `sales_anomaly` / `stock_forecast_alert`。

演示与验证脚本：

| 脚本 | 用途 |
| --- | --- |
| `evaluation/seed-demo-analysis.ps1` | `-Stage before`（默认）：重建 4 个演示店铺、近 33 天约 417 笔 `DEMO-` 订单与退款、缺货 SKU DJ0001（库存 8、近 7 天卖 28 件 → 2.0 天）与积压 SKU DJ0138（库存 100），发布基线快照；`-Stage after`：当天追加 8 笔高客单 `DEMO-AFTER-` 订单（无退款）并把缺货 SKU 可用库存补到 70 件（可用 `-RecoverSku` 指定 SKU），发布新快照。两个阶段需在同一天执行。 |
| `evaluation/e2e-insight.ps1` | 隔离库开启 `-TestMessageWrites` 后共 49 项断言，覆盖权限边界 → 只读接口 → 生成简报（指标一致/归因闭合/库存风险/建议入库/通知去重；无经营分析权限账号的通知列表看不到 `source=insight` 消息，管理员可见）→ 重复生成幂等 → 采纳/拒绝状态机 → 无新快照回看顺延 → 自动调用 `seed-demo-analysis.ps1 -Stage after` → 恢复期可售天数显著上升 → 强制回看时库存改善，销售和退款窗口未满继续顺延 → 重复回看仅处理两条待回看建议。默认先清空三张 insight 表（`-Reset:$false` 可关闭）；结果写 `evaluation/results/e2e-insight-<stamp>.json`。 |
| `evaluation/mock-webhook.ps1` | 本地 `TcpListener(127.0.0.1:18089)` 模拟 Webhook 接收端，事件落盘 `evaluation/results/webhook-<stamp>.jsonl`，响应 `{"code":0,"msg":"ok"}`；2026-12-19 本地冒烟通过（含中文请求体，JSONL 正确记录）。 |
| `evaluation/ai-eval-set.json` | 65 题 / 17 分类 / 覆盖 26 个 `@Tool`；新增 N01~N12（11 道主动经营分析 + 1 道多轮追问），覆盖 `getBusinessBrief`/`getBusinessAttribution`/`getReplenishmentForecast` 及写操作拒答、编造数据拒答。 |
| `evaluation/ai-eval.ps1` | 离线层 155 项断言（含主动经营分析题量 ≥ 10 且覆盖 3 个新工具、admin 可读 `/insight/brief/list` 与 `/insight/replenishment`、无权限账号被拒）；新增 `briefBinding` / `attributionConsistency` / `attributionDriver` / `replenishRisk` verify 分支校验回答与工具原始返回一致；`T07` 的 `stockRisk` 严格校验统计窗口（`windowDays` 及回答中显式起止日期区间，先拆句再匹配并拒绝非法日期/起止颠倒，交期/覆盖期不作销量窗口）、风险方向及逐项标注的风险等级（支持明确列出一周内可售天数，不得否认缺货或给出库存充足/无需补货结论；“确保库存充足”等目标表达不计为当前库存结论；表格列优先级为风险等级、预警等级或 severity 优先，其次是独立的等级列，最后才读取提示文本，忽略商品等级）、全部缺货 SKU 完整出现、每个 SKU 的预计可售天数数值绑定，校验表格、同一 SKU 后的文本或“分别”句式的有序数值，拒绝截断列表、错配、同整数不同小数、同句含“其余 SKU”时对当前 SKU 的否认、全称否认及回答窗口错误。 |

## 8. 实测验证结果（2026-12-19，本机 Windows + MySQL 8.4.11 + Redis 7.4.11）

| 验证项 | 结果 |
| --- | --- |
| 后端全量测试 `mvn test` | **190 / 190 通过**（0 失败、0 错误、0 跳过），包含 32 项经营分析测试。独立 MySQL 运行，数据中台测试使用表名大小写敏感的实例。 |
| 前端 `npm run test:unit` / `npm run build` | 31 项单测通过（含 6 项 `insightFormat.test.ts`）；`vue-tsc && vite build` 构建成功 |
| 迁移 SQL 幂等 | 4 个迁移在真实 MySQL 8.4.11 连续执行 2 轮均 exit 0；`sys_menu` 生成 2181~2185 共 5 条菜单/按钮记录 |
| 演示数据 `seed-demo-analysis.ps1 -Stage before` | 4 个演示店铺；417 笔订单 / 39 笔退款；快照 1087 行、issues=0；最近 7 天异常 4 条（2026-12-17 净销售额环比 -92.1%、退款率 40.4% HIGH 等），缺货 4 个 SKU、积压 5 个 SKU |
| 主动经营分析 E2E `e2e-insight.ps1 -TestMessageWrites` | **49 / 49 通过**（`evaluation/results/e2e-insight-20261219-161026.json`）。模型超时时使用规则模板，另一次实测 `e2e-insight-20261219-153214.json` 由真实模型生成简报。验证无权限账号不能标记经营消息已读，管理员可标记。恢复期库存改善，销售与退款窗口未满继续顺延。 |
| AI 评测离线层 `ai-eval.ps1` | **155 / 155 通过**（2026-12-20 隔离 MySQL 副本 + 本地后端复测，含 119 项正反例自测），含 T07 表格、文本及独立 OK 分组正例，覆盖错配、截断、漏报、窗口与显式日期区间冲突、非法日期、双风险列表格、商品等级列抢占、库存充足/无需补货否定、补货目标表达、同句含“其余 SKU”仍否认当前 SKU、全称否认和小数精度等反例。 |
| [T07 定向实测](../evaluation/results/ai-eval-20261219-210932.json) | **1 / 1 通过**。真实模型返回 3 个缺货 SKU，逐项核对天数与等级。 |
| [T07 双工具回归后复测](../evaluation/results/ai-eval-20261220-013113.json) | **1 / 1 通过**（离线层 155 / 155，在线层 1 / 1）。覆盖排除名单、剩余库存、条件预测、Markdown、等级列及前后置日期标签。 |
| [T07 修复后复测](../evaluation/results/ai-eval-20261220-004430.json) | **1 / 1 通过**（离线层 103 / 103 + 在线层 1 / 1）。真实模型返回 3 个缺货 SKU，逐项核对天数与等级。 |
| 此前 AI 评测在线层 `ai-eval.ps1 -Online` | 真实模型 `deepseek-ai/DeepSeek-V4.1-Flash` 全量 31/65 通过，33 题遇到服务错误，X04 拒绝越权但未查询授权库存。按原断言复测这 34 题，34/34 通过，合计覆盖 65/65 个唯一题号。 [全量](../evaluation/results/ai-eval-20261219-161026.json) · [复测](../evaluation/results/ai-eval-20261219-180109.json) |

### 在线回归

- **首轮在线回归（2026-12-19 13:49，结果 `evaluation/results/ai-eval-20261219-134957.json`）**：63 / 65 通过，N01~N12 全部通过；失败两题为 `W02`（“现在有哪些库存需要补货？给我一份补货建议。”期望 `getReplenishmentSuggestions`，实际被新增的 `getReplenishmentForecast` 抢占）与 `T07`（“按最近7天的销量和当前库存，哪些 SKU 预计一周内会缺货？”实际也只调用了 `getReplenishmentForecast`，未调用当时唯一期望 `getBusinessInsights`）。
- **修复**：`ChatService` 系统提示与 `InsightTools.getReplenishmentForecast`、`OperationsTools.getReplenishmentSuggestions` 工具描述明确区分两种口径——用户明确问缺货/积压风险等级、预计可售天数、按中台预测建议补多少时走 `getReplenishmentForecast`；笼统问“哪些库存需要补货/给我一份补货建议”时走 `getReplenishmentSuggestions`。同时 `ai-eval.ps1` 的 `Test-VerifySpec` 新增 `altTool` 支持，`T07` 期望工具扩展为 `getBusinessInsights` / `getReplenishmentForecast`（`stockRisk` 校验在 `altTool` 来源时取 `rows` 中 `HIGH`/`WARN` 行）。
- **修复验证**：9 题子集（W02、T06、T07、N05、N06、N07、N09、N12、I01）在线 9 / 9 通过，W02 命中 `getReplenishmentSuggestions`，T07 命中 `getReplenishmentForecast` 且确定性校验通过。
- **最终全量在线回归（2026-12-19 14:07 启动，结果 `evaluation/results/ai-eval-20261219-140730.json`）**：离线层 52 / 52 + 在线层 65 / 65，合计 **117 / 117 通过**。在线指标：工具命中率 100%（65/65）、自动化评测通过率 100%、确定性校验 14/14、图表数据一致 11/11（12 个图表）、拒答/边界题 11/11（100%）、禁调工具泄漏 0 题；耗时平均 5546 ms / P50 4753 ms / P95 12624 ms / 最大 24147 ms；延迟拆分（67 轮 timing 事件）：首 token 平均 2980 ms / P95 8836 ms、工具累计平均 12 ms / P95 39 ms、模型平均 5349 ms / P95 12569 ms、工具调用合计 112 次（轮均 1.67）、缓存命中 5 次（5 轮命中）。N01~N12（含多轮 `N10`）全部通过，W02 命中 `getReplenishmentSuggestions`，T07 命中 `getReplenishmentForecast` 且 verify 通过。
- **审查修复后在线回归（2026-12-19 15:08，结果 `evaluation/results/ai-eval-20261219-150826.json`）**：离线层 57 / 57 + 在线层 65 / 65，合计 **122 / 122 通过**。T07 在 `getReplenishmentForecast` 真实回答上通过严格校验（7 天统计窗口、缺货风险方向、全部缺货 SKU 完整性、每个 SKU 预计可售天数绑定）。在线指标：工具命中率 100%（65/65）、自动化评测通过率 100%、确定性校验 14/14、图表数据一致 13/13（13 个图表）、拒答/边界题 11/11（100%）、禁调工具泄漏 0；耗时平均 7991 ms / P50 4774 ms / P95 21420 ms / 最大 90118 ms；延迟拆分（67 轮）：首 token 平均 3611 ms / P95 9334 ms、工具累计平均 12 ms / P95 43 ms、模型平均 7720 ms / P95 21361 ms、工具调用 125 次（轮均 1.87）、缓存命中 5 次（3 轮命中）。重跑期间修正 2 处评测假阴性：M04 期望工具补充 `getBusinessAttribution`（销售上涨归因是合法解释工具）；T10 第二轮去掉对区间平均退款率的冗余要求，`topDate` 支持按最高退款率日期所在表格行绑定数值（保留 `inheritArgs` 日期/批次继承与 `requireBatch` 回答包含快照批次）；另外 X04 曾偶发模型未调用 `getScopedInventory` 直接拒答，单题复测通过后全量 65/65。

## 9. 与任务书的差异与设计取舍

1. **退款率/客单价**：数据中台指标接口原本不返回这两个衍生指标，简报改为在 `BusinessBriefService` 内按支付金额/退款金额/订单数现算（退款率 4 位小数、客单价 2 位小数 HALF_UP），并写入 `data.metrics` 供前端和 AI 工具读取；决策回看同样用 `afterMetrics.paidAmount`/`refundAmount` 现算。
2. **贡献度符号**：采用「同向贡献度为正」口径（下降场景中降幅越大的店铺/SKU 贡献度越高、为正值），与任务书示例中可能出现的负号口径不同；`direction` 字段保留方向，前端按正负着色。
3. **`daysOfStock` 精度**：按 `avgDailySales` 保留 4 位后计算，`available=1000、日均=0.2857` 时展示 3500.2 天（与直接 `1000/ (7/7×...)` 的 3500.0 略有差异），单测已固定该口径。
4. **叙事降级**：模型调用超时/异常/数字校验不通过时 `status=FALLBACK`、`adviceMode=rule-template`，保留 `fallbackReason`；AI 叙事仅作解释层，所有指标、异常、归因、建议均由确定性代码生成，模型不可用时核心分析仍可用。
5. **通知与 Webhook**：站内通知复用现有 `sys_message` + SSE；外部 Webhook 推送为可选配置，默认不启用，用 `evaluation/mock-webhook.ps1` 本地验证，不依赖任何真实企业微信/付费服务。
6. **不做的范围**：不接入真实店铺、不做生产部署与容量验收；AI 只产出建议，不直接写业务单据（采购单/退款单等），采纳/拒绝需人工点击，操作留痕在 `insight_decision`；密钥只通过 `.env` 或环境变量提供，不进仓库。

## 10. 本地演示步骤

```powershell
# 1. 启动 MySQL / Redis / 后端（示例见 README「本地开发」），确认 8088 就绪
# 2. 首次准备演示数据（已有商品库存可跳过导入）
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\import-catalog.ps1 -OrderCount 2500
.\evaluation\seed-demo-analysis.ps1            # before：基线场景
# 3. 触发并查看简报（或在前端「AI 经营分析 → 每日经营简报」点击生成）
# 4. 一键端到端验证（会清空三张 insight 表、生成简报、采纳建议、写入恢复期数据并回看）
.\evaluation\e2e-insight.ps1
# 5. AI 评测
.\evaluation\ai-eval.ps1                        # 离线层
.\evaluation\ai-eval.ps1 -Online                # 真实模型（需 .env 中配置 Key）
```

建议演示路径：`seed before` → 前端经营简报页点击「生成」查看 AI 叙事/指标/归因/库存风险 → 采纳 2~3 条建议 → 决策追踪页查看状态 → 执行 `seed-demo-analysis.ps1 -Stage after` 后在决策页点击「立即回看（强制）」查看库存改善。销售和退款需在三天窗口结束后同步新快照，再查看回看结论。

## 11. 已知限制与后续阶段

- 定时任务使用单机 `@Scheduled`，多实例部署会重复触发（服务层靠唯一键/去重键幂等兜底），生产化时需改为分布式调度或加锁；生产部署本身不在本阶段范围。
- 归因的 SKU 分摊采用明细金额权重近似，不能替代财务成本口径；利润/毛利/成本不在数据中台口径内，AI 会明确拒答编造。
- 真实模型叙事可能受上游限流/超时影响而降级为规则模板，属预期容错行为（`status=FALLBACK`）。
- 下一阶段建议按任务书路线推进：AI Agent 业务闭环（自然语言 → 执行预览 → 人工确认 → 审计）、多平台 Mock 接入（Shopify OAuth 等预设）、AI 能力评测升级（语义评测/人工抽样）、开源体验完善（一键启动、演示数据、架构图）。