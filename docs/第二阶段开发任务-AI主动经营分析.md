# AI ERP 第二阶段开发任务书：AI 主动经营分析

> 整理日期：2026-12-19　基线提交：`d2f3fe0`（`main`，工作区干净）　状态：待开工
>
> 关联文档：[README](../README.md) · [AI-ROADMAP](AI-ROADMAP.md) · [数据中台](数据中台.md) · [AI 场景全集](AI-SCENARIOS.md) · [数据口径边界](数据口径边界-数据中台与数仓.md)

---

## 一、对话结论整理

### 1.1 已达成的共识

| 议题 | 结论 |
| --- | --- |
| 第一阶段 | 数据中台增量同步已完成并经多轮审查修复，正式收尾；继续做零碎优化边际收益很低 |
| 第二阶段方向 | **AI 主动经营分析**：让 AI ERP 从"被动问数"升级为"主动发现 → 定位原因 → 给建议 → 推送 → 追踪效果" |
| 项目定位 | GitHub 开源项目 / 技术展示 / 本地可复现，不以生产上线为目标 |
| 暂缓事项 | 生产部署与运维基础设施、生产容量验收、真实店铺授权与平台正式接入、依赖真实商户数据/付费服务/正式资质的功能、生产级高可用与集群化。只保留接口、配置与扩展点 |
| AI 模型 | 有真实 API Key：按**真实调用**验证推理、工具调用、多轮对话与分析能力，不做 Mock |
| 电商业务数据 | 没有真实店铺：店铺、订单、退款、库存全部用**模拟数据**，保留正式接入的扩展点 |
| 数据库 | 真实 MySQL 8（集成测试）+ H2（默认单测） |
| 开源安全 | API Key 只放 `.env` 或本地配置/环境变量；`.env` 已被 Git 忽略，禁止提交到 GitHub 或写进脚本、文档、测试 |

### 1.2 可直接复用的现有基础

| 现有能力 | 位置 | 第二阶段如何复用 |
| --- | --- | --- |
| 统一指标口径 `payment-cohort-v1`、已发布快照批次、增量同步 | `DataCenterService`、`dc_fact / dc_state / dc_job / dc_issue / dc_mapping / dc_watermark` | 简报、归因、补货预警只读已发布快照，不直接查交易库 |
| 趋势与周期对比、店铺拆解、规则化洞察 | `DataCenterAnalyticsService`（`trend` / `breakdown` / `insights`） | 简报的环比、店铺 Top、异常摘要直接复用 |
| 确定性异常规则 | `NET_SALES_NEGATIVE`、`REFUND_RATE_HIGH`（≥20% WARN、≥35% HIGH）、`NET_SALES_DROP`（较前一日 <70%） | 作为主动预警的触发源，并扩展归因 |
| 库存风险规则 | `stockRisks`：可售 <7 天为缺货（<3 天 HIGH）、>60 天为积压 | 复用阈值；补货量在其基础上扩展 |
| AI 只读工具 23 个（`DataCenterTools` 4 个）、SSE 图表、多轮记忆、轨迹 | `serviceImpl/ai`、`datacenter/DataCenterTools`、`ChatService`、`memory`、`trace` | 新增简报 / 归因工具并补评测题 |
| AI 评测体系 | `evaluation/ai-eval-set.json` + `evaluation/ai-eval.ps1`（53 题，离线 47 + 在线 53） | 扩题到 ≥60 题，覆盖新工具与拒答边界 |
| 定时扫描与通知 | `MessageScheduler`（6 类扫描、12 小时去重）、`sys_message`、SSE、`NotifierService`（飞书/钉钉/企微）、失败重试 | 新增经营简报与异常预警调度；去重改为持久化去重键 |
| 库存补货规则 | `ef_reorder`（再订货点、目标库存、最小起订、箱规、交期）+ `OperationsService.replenishment` | 补货建议优先读规则参数，不重复造轮子 |
| 演示数据 | `evaluation/seed-demo-analysis.ps1`（4 家店铺、近 33 天约 350 单；内置销售高峰、骤降 + 高退款、缺货 SKU、积压 SKU） | 在原有场景上显式化、可断言，并补"动作后"快照 |

### 1.3 测试基线（开工时以实际运行结果为准）

- 最新提交 `d2f3fe0` 工作区干净；后端 H2 全量测试约 157 项（146 通过 + 11 跳过，MySQL 集成测试需环境变量），MySQL 集成测试在配置测试库后全过。
- 前端单测 25 项 + 生产构建通过；全链路 E2E 48 项；写路径并发 23 项；AI 评测离线 47 + 在线 53。
- 数字以 `README.md` 与 `docs/数据中台.md` 为准，开工先跑一遍确认，不在本任务书里写死。

---

## 二、阶段目标与验收指标

**一句话目标**：在模拟电商数据 + 真实模型 API 的前提下，交付"每日经营简报、异常归因、库存预警与补货建议、主动推送、决策追踪"五件事，做到本地可复现、无模型可降级、有自动化测试与评测。

| 能力 | 验收标准（可量化） |
| --- | --- |
| 每日经营简报 | 给定演示数据，任意有数据日期可一键或定时生成；金额/订单/退款率与 `/data-center/metrics` 同源一致；无 API Key 时自动用规则模板降级；在线时 AI 叙事中出现的数字 100% 可回溯到输入数据 |
| 异常归因 | 对演示"骤降日"输出店铺、SKU、退款三类 driver；`Δ支付 − Δ退款 = Δ净销售` 严格成立（误差 ≤ 1 分）；归因数字与 API 返回一致；AI 问答能准确引用 |
| 库存预警 | 演示 SKU 的日均销量、可售天数、风险等级、建议补货量确定性断言（如缺货 SKU 可售 2.0 天、HIGH）；`packSize / minOrder` 取整正确 |
| 主动推送 | 定时生成简报；HIGH 异常触发 `sys_message` + SSE + Webhook（本地 Mock 可验收）；同一事件重复触发不重复推送；失败重试沿用现有通道 |
| 决策追踪 | 建议幂等生成；`OPEN → ADOPTED / REJECTED / EXPIRED` 状态机；到期后自动回看，输出 `IMPROVED / NO_CHANGE / WORSENED / INSUFFICIENT_DATA` 四类结论之一，并保留前后对比数据 |
| AI 评测 | 评测集 ≥60 题：离线全过；真实模型（DeepSeek，`.env` 提供 Key）在线自动化评测通过率 100%，留存结果 JSON |
| 不回归 | 原有 48 项 E2E、23 项并发、前端 25 项、已有评测题全部不回归；`mvn -B test`、前端构建通过 |

---

## 三、范围与不做清单

| 本阶段要做 | 本阶段明确不做（暂缓） |
| --- | --- |
| 经营简报：指标聚合 + 店铺 Top + 异常摘要 + AI 叙事 + 模板降级 | 真实店铺授权、平台 OAuth / 真实订单拉取 |
| 异常归因：店铺 / SKU / 退款结构拆解，可解释、可复算 | 生产部署、K8s、集群、高可用、生产容量验收 |
| 库存预警与补货建议：可售天数、风险分级、建议补货量 | AI 直接写业务单据（不自动建采购单、不改库存） |
| 主动推送：每日定时、异常触发、站内消息 + SSE + Webhook（Mock 验收） | 机器学习销量预测（本阶段只用可解释的移动平均 + 规则） |
| 决策追踪：建议 → 采纳/拒绝 → 到期效果回看 | 利润/成本/毛利口径扩展（仍标注不可用） |
| 演示数据、E2E、AI 评测、文档与 CI 补齐 | 多店铺权限模型改造（中台仍为全域口径，scoped 规则不变） |

**开发原则**

1. **确定性计算与 AI 叙事分离**：数字、排序、归因、建议数量先由规则/SQL 算准，AI 只负责把结构化结果讲清楚，且必须引用输入数字。
2. **无模型可降级**：没有 API Key 时，简报用规则模板、归因/补货/推送照常工作；真实模型只用于叙事与问答验证。
3. **不引入新外部组件**：调度用 Spring `@Scheduled`，不引 Quartz/XXL-Job；迁移脚本幂等；前端复用 `vue3/` 与 ECharts。
4. **最小侵入**：新增独立 `insight` 模块与页面；首页旧 `AiBriefService`、`MessageScheduler` 原有 6 类扫描保持不动，避免影响既有测试。
5. **密钥卫生**：所有密钥来自 `.env` 或环境变量/本地配置；提交前 `git status` 确认无 `.env`、无明文 Key。

---

## 四、任务拆解

> 编号规则 `P2-xx`；预估为个人开发参考工时（不含在线评测重试等待）。依赖项未完成则不应开始。

### 任务总览

| 编号 | 任务 | 里程碑 | 依赖 | 预估 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| P2-01 | 经营简报数据契约与计算服务 | M1 | — | 1.5 天 | P0 |
| P2-02 | 异常归因引擎（确定性） | M1 | — | 2 天 | P0 |
| P2-03 | 简报 AI 叙事层（含模板降级与数字校验） | M1 | P2-01、P2-02 | 1.5 天 | P0 |
| P2-04 | 简报持久化、REST 接口与前端页面 | M1 | P2-01、P2-03 | 2 天 | P0 |
| P2-05 | 主动调度、幂等与阈值配置 | M2 | P2-04 | 1.5 天 | P0 |
| P2-06 | 主动预警推送与通知闭环（含 Mock Webhook） | M2 | P2-05、P2-02 | 2 天 | P1 |
| P2-07 | 库存预警与补货建议 | M2 | P2-01 | 2 天 | P0 |
| P2-08 | AI 工具接入（简报 + 归因 + 补货）与路由提示 | M2 | P2-01、P2-02、P2-07 | 1 天 | P1 |
| P2-09 | 决策（建议）数据模型、状态机与 API | M3 | P2-04、P2-06、P2-07 | 2 天 | P0 |
| P2-10 | 决策效果回看 | M3 | P2-09 | 1.5 天 | P1 |
| P2-11 | 决策追踪前端页面与简报联动 | M3 | P2-04、P2-09、P2-10 | 1.5 天 | P1 |
| P2-12 | 演示数据扩展与全链路脚本 `e2e-insight.ps1` | M4 | P2-01 ~ P2-11 | 2 天 | P0 |
| P2-13 | AI 评测集扩充与真实模型在线回归 | M4 | P2-08 | 1.5 天 | P0 |
| P2-14 | 文档、配置、CI 与开源安全检查 | M4 | 全部 | 1 天 | P0 |

合计约 24 人天，可按里程碑拆成 4 个独立可演示的版本。

---

### M1：算得准 —— 简报与归因引擎（不依赖模型）

#### P2-01 经营简报数据契约与计算服务

- **目标**：新增 `BusinessBriefService`（建议放 `erp-api/.../insight/` 新包），基于最新已发布快照批次，输出"某自然日（默认昨日）经营简报"的结构化对象。
- **数据契约**（字段命名可微调，但内容必须齐全）：
  - 元信息：`date`、`batchId`、`metricVersion=payment-cohort-v1`、`timezone=Asia/Shanghai`、`generatedAt`、`shop`；
  - 核心指标：`paidAmount`、`refundAmount`、`netSales`、`paidOrders`、`avgOrderValue`（= 支付金额 ÷ 支付订单数，订单为 0 时返回 null）、`refundRate`；
  - 环比：与前一自然日、前 7 日均值的对比（复用 `trend` 的 `changes` / `comparison` 结构，含绝对差与百分比，基期为 0 时返回 null 不除零）；
  - 店铺：净销售额 Top 5 + 变化最大店铺（复用 `breakdown`）；
  - 异常：复用 `insights` 的 `anomalies` 与 `anomalyTotal`；
  - 库存风险：`stockRisks.shortage` / `overstock` 摘要；
  - 数据质量：`excludedRows`、快照批次、口径说明；固定声明"利润/成本/毛利不在口径内"。
- **接口**：`GET /api/erp-api/data-center/brief?date=YYYY-MM-DD&shop=`，沿用 `DataCenterAccess.require("read")`；无快照或该日无有效事实时返回明确业务提示（不是 500）。
- **测试**：H2 单测覆盖空数据、单日无退款、有退款、存在 `eligible=0` / 排除行、除零保护、与 `metrics`/`trend`/`insights` 的同日数字一致；MySQL 集成至少 2 项。
- **验收**：`evaluation/seed-demo-analysis.ps1` 数据下，指定任意日期返回完整对象；连续 3 天金额与 `/metrics` 完全一致。

#### P2-02 异常归因引擎（确定性）

- **目标**：新增 `AttributionService`，回答"为什么净销售额下降 / 退款率偏高 / 净销售额为负"，把总变化拆到**店铺、SKU、退款**三个维度。纯规则计算，不调用模型。
- **计算口径**（需写进文档并对测试断言）：
  - 总差额：`ΔNet = Net₁ − Net₀ = (Paid₁ − Paid₀) − (Refund₁ − Refund₀) = ΔPaid − ΔRefund`，分解必须严格闭合；
  - **店铺维度**：按 `dc_fact.shop_code` 计算各店 `ΔNet` 与贡献度 `ΔShop / ΔTotal`（同号为拉动、异号为抵消），按 |Δ| 降序取前 N；
  - **SKU 维度**：`dc_fact` 的 `item` 行 `amount_minor` 为 0（源表只有 `sale_price` × `quantity`，且既有口径明确"不用明细金额代替订单实付"）。因此支付金额按订单内 `sale_price × quantity` 的权重把订单实付**分摊**到 SKU；退款优先按退款行关联的 SKU，无法关联时按原订单明细权重分摊。输出标注 `allocation=weighted`，**只用于归因排序，不得进入官方指标**；
  - **退款结构**：退款单数、退款件数、Top 退款 SKU/店铺；退款率变化拆为量效应与分母效应：`Δ率 = (Refund₁ − Refund₀) / Paid₀ + Refund₁ × (1/Paid₁ − 1/Paid₀)`；
  - 输出：`totalDelta`、`drivers[]`（`dimension / key / name / current / previous / delta / contributionPct / direction`）、确定性中文 `conclusion`、`caveats[]`（分摊近似、口径限制）；无显著变化时返回 `{ noSignificantDriver: true, conclusion: "..." }`，**不编造原因**。
- **接口**：`GET /api/erp-api/data-center/attribution?date=&from=&to=&type=NET_SALES_DROP|REFUND_RATE_HIGH|NET_SALES_NEGATIVE`（单日异常用 `date`，区间对比用 `from/to`），同样走 `data:center:read`。
- **验收**：演示"骤降日"的归因结果能定位到具体店铺 + 具体 SKU + 退款变化，且 `ΣΔ 店铺 = Δ净销售`；无异常日返回 `noSignificantDriver`；单次查询在演示数据上 < 500 ms。
- **测试**：H2 覆盖正/负贡献、店铺抵消、SKU 分摊闭合、退款量价拆分、基期为 0、无异常；MySQL 集成 1–2 项。

#### P2-03 简报 AI 叙事层（含模板降级与数字校验）

- **目标**：新增 `BriefNarrativeService`，把 P2-01 简报 + P2-02 归因摘要转为 4 段中文叙事：经营概览 / 异常与归因 / 行动建议 / 风险与数据质量说明。
- **要点**：
  - 复用 `AiOrchestrationService` 默认模型配置与 `ai_trace` 记录；系统提示明确：只能引用输入 JSON 中的数字、不预测未来、不提利润/毛利、不编造原因，无异常就说无异常；
  - **数字白名单校验**：从生成文本中抽取数字（含百分比、金额、日期），与输入数据允许集合比对，出现不可回溯数字则判定校验失败；
  - **降级**：无默认模型 / 调用超时（默认 20 s，可配）/ 校验失败 → 使用确定性模板 `adviceMode=rule-template` 并记录降级原因；成功为 `adviceMode=ai`；
  - 落库字段含 `model`、`elapsedMs`、`adviceMode`、`fallbackReason`。
- **验收**：同一个 briefing 对象，无 Key 走模板、有 Key 走 AI，两种输出都能正常展示；构造"注入不可回溯数字"的假输出时校验能拦截并降级；评测时数字校验 100% 通过。

#### P2-04 简报持久化、REST 接口与前端页面

- **迁移**：`docs/migrations/20261220_insight_brief.sql`（幂等）：`insight_brief`（`id`、`brief_date`、`shop_code` 默认 `''`、`batch_id`、`status`=SUCCESS/FALLBACK/FAILED、`data_json`、`narrative`、`advice_mode`、`model`、`elapsed_ms`、`fallback_reason`、`created_time`、`updated_time`，唯一键 `(brief_date, shop_code, batch_id)`）+ 菜单与按钮权限 SQL。
- **接口**（新 `InsightController`，前缀 `/api/erp-api/insight`）：
  - `POST /brief/generate?date=`：手工触发（幂等，已存在直接返回）；
  - `GET /brief?date=`、`GET /brief/list?limit=`
  - 权限点 `insight:brief:read` / `insight:brief:generate`，admin 默认授权；scoped 账号沿用现有边界（不放开全域中台数据）。
- **前端**：`vue3/src/views/insight/brief.vue` + 路由 + 菜单（迁移脚本）；页面包含指标卡（支付/退款/净销售/订单/客单价/退款率 + 环比箭头）、趋势小图（复用 ECharts / `AiChart`）、店铺 Top、异常列表与归因 driver、库存风险、行动建议、AI 叙事与"规则模板"标识、生成按钮；Vitest 覆盖格式化与降级标识；`npm run build` 通过。
- **验收**：演示数据 → 触发 → 刷新页面可见完整简报与图表；重复触发不产生重复记录。

---

### M2：主动起来 —— 定时、推送、库存预警与对话入口

#### P2-05 主动调度、幂等与阈值配置

- **目标**：新增 `InsightScheduler`，默认每日 08:30（`Asia/Shanghai`）为"昨日"生成简报；`@Scheduled(cron = "${insight.brief.cron:0 30 8 * * *}", zone = "Asia/Shanghai")`，可用环境变量 `INSIGHT_BRIEF_CRON` 或 `insight.scheduler.enabled=false` 关闭（测试默认关闭并注入 `Clock`）。
- **幂等与容错**：
  - 同一 `(brief_date, shop_code, batch_id)` 已存在直接跳过；快照未发布或该日无数据 → 记录 `SKIPPED` 及原因，不告警；
  - 失败最多重试 3 次并落库失败原因；跨日/时区边界用注入 `Clock` 测试；
  - 应用重启后不重复生成、不重复推送。
- **配置项**（`sys_config`，缺失时用默认值）：`insight.brief.enabled`、`insight.alert.enabled`、`insight.alert.sales.drop.pct=30`、`insight.alert.refund.rate=0.20`、`insight.alert.stock.critical.days=3`、`insight.decision.review.days=7`、`insight.decision.expire.days=14`。
- **验收**：单测模拟 08:30 触发只生成一次；连续两次调用结果一致；重启模拟后不重复。

#### P2-06 主动预警推送与通知闭环（含 Mock Webhook）

- **目标**：简报生成时若命中 HIGH 级别异常（净销售额为负、退款率 ≥ 35%、净销售环比降幅 ≥ 阈值、缺货 <3 天）→ 自动创建预警：
  - `sys_message` 新增类型：`business_brief`（每日简报已生成，低级别）、`sales_anomaly`（销售/退款异常）、`stock_forecast_alert`（缺货/积压预测）；内容含关键数字 + 建议 + `link` 指向简报页；SSE 广播沿用 `sseService.broadcastMessage`；
  - Webhook：沿用 `NotifierService.notifyAll`，失败自动进入现有 `retryFailedNotify`；本地验收用新增 `evaluation/mock-webhook.ps1`（HttpListener 接收并落盘打印，不依赖真实飞书/钉钉/企微）；
  - **持久化去重**：新增 `insight_alert_log(dedupe_key PK, created_time)`，去重键 = `type + brief_date + 对象（shop/sku）`；避免现有 12 小时窗口跨天失效或重启后重复推送；
  - 补全 `Navbar.vue` 通知类型中文映射（顺带补上缺失的 `stock_low`、`order_timeout`，以及新增三类）。
- **测试与验收**：Mock Webhook 收到一次 payload 且字段完整；同一天重复生成/重启后不重复推送；Webhook 失败时 `notify_status=2` 并能在下一轮重试成功（用 Mock 返回 200 验证）；站内消息列表与铃铛正常显示中文标题。

#### P2-07 库存预警与补货建议

- **目标**：新增 `ReplenishmentForecastService`，基于已发布快照最近 N 天（默认 7，可配 `insight.replenish.window.days`）销量给每个有销量的 SKU 计算可售与建议补货量；**只读，不写库存、不建单**。
- **公式**（写进文档并测试）：
  - `avgDailySales = N 天销量（item.quantity，按支付日 cohort）/ N`；
  - `daysOfStock = availableStock / avgDailySales`（保留 1 位小数；无销量 SKU 不参与）；
  - `targetStock = ceil(avgDailySales × (leadDays + reviewDays) + avgDailySales × safetyDays)`；
  - `suggestedQty = max(minOrder, 向上取整到 packSize 的 max(0, targetStock − availableStock − inTransit))`；
  - 参数优先级：`leadDays / packSize / minOrder` 取 `ef_reorder` 规则（若存在），否则默认 `leadDays=7、reviewDays=7、safetyDays=3、packSize=1、minOrder=1`；`inTransit` 取未入库采购在途数量，取不到则置 0 并在 `notes` 标注；
  - 风险分级沿用：`<3 天 HIGH`、`<7 天 WARN`、`>60 天 OVERSTOCK`、其余 `OK`；输出 `ruleSource=ef_reorder|default` 与 `reasons[]`。
- **接口 / 工具**：`GET /api/erp-api/insight/replenishment?windowDays=`（`insight:brief:read` 或 `data:center:read`，实现时统一）；并在 P2-08 注册为 AI 工具。
- **验收**：演示数据里缺货 SKU 得到 `daysOfStock=2.0`、`HIGH`、建议补货量按公式可手算复现；积压 SKU 得到 `>60 天 OVERSTOCK`；`packSize=12` 时数量为 12 的倍数且不小于 `minOrder`。
- **测试**：H2 覆盖边界值（0 销量、恰好 3/7/60 天）、取整、最小起订量、无规则 fallback、在途扣减与缺失。

#### P2-08 AI 工具接入（简报 + 归因 + 补货）与路由提示

- **目标**：在 `DataCenterTools` 或新增 `InsightTools` 中注册 3 个只读 `@Tool`：
  - `getBusinessBrief(date?)`：返回已生成简报的结构化摘要（未生成时返回"尚未生成"+ 可用日期，不触发写操作）；
  - `getBusinessAttribution(date / from-to / type)`：返回归因 driver 与结论；
  - `getReplenishmentForecast(sku?, limit?)`：返回可售天数、风险等级与建议补货量。
- **配套**：`ChatService` 系统提示补路由规则（"为什么下降/主要哪个店或商品/该补多少货/看一下昨天的经营简报"→ 对应新工具；库存风险口径仍以数据为准）；工具全部只读；scoped 账号权限规则与现有 `DataCenterTools` 保持一致（不放开）。
- **验收**：三个工具均出现在工具清单中；离线覆盖 26/26；连续追问"那主要是哪个商品导致的？"能正确接上文日期。

---

### M3：形成闭环 —— 决策追踪与效果回看

#### P2-09 决策（建议）数据模型、状态机与 API

- **目标**：把系统给出的建议变成可追踪的记录：来源（简报异常 / 库存预警 / 补货建议 / 手工）、建议动作、**建议时的基线数据**、采纳结果与效果。
- **迁移**：`docs/migrations/20261221_insight_decision.sql`（幂等）：`insight_decision`
  - `id`、`suggestion_key`（唯一，= SHA-256(type + 对象 + 日期或批次) 前 16 位，保证同一建议不重复入库）、`source_type`（`SALES_ANOMALY` / `REFUND_HIGH` / `STOCK_SHORTAGE` / `STOCK_OVERSTOCK` / `REPLENISH` / `MANUAL`）、`title`、`detail`、`target_type`（SHOP/SKU/GLOBAL）、`target_key`、`suggested_action`、`baseline_json`、`after_json`、`effect_status`、`effect_conclusion`、`status`、`created_time`、`decided_by`、`decided_time`、`note`、`review_date`、`reviewed_time`；
  - 状态枚举：`status ∈ {OPEN, ADOPTED, REJECTED, EXPIRED}`；`effect_status ∈ {PENDING, IMPROVED, NO_CHANGE, WORSENED, INSUFFICIENT_DATA}`。
- **状态机**：`OPEN → ADOPTED`（记录人/时间/备注，冻结 `baseline_json`，写 `review_date = 决策日 + review.days`）、`OPEN → REJECTED`、`OPEN → EXPIRED`（超 `expire.days` 未处理，由调度或手动触发）；非法流转（如 `REJECTED → ADOPTED`）返回业务错误码而非 500。
- **API**（`/api/erp-api/insight/decisions`）：列表（状态/类型/日期过滤 + 分页）、详情、采纳、拒绝、手动关闭、手动触发"从简报/预警/补货结果生成建议"（幂等跳过已存在）；权限 `insight:decision:read` / `insight:decision:manage`，操作人取登录态；菜单迁移同 P2-04 一并提供。
- **验收**：对同一简报连续生成两次，决策表无重复；采纳后基线 JSON 冻结且不可被覆盖；非法状态流转被拒绝并有测试覆盖。

#### P2-10 决策效果回看

- **目标**：到期后用**最新已发布快照**计算 `after_json`，判定效果并写入结论。
- **规则**（写进文档）：
  - 未到 `review_date`、没有更新的快照批次或无窗口数据 → `INSUFFICIENT_DATA` 并顺延（不硬判）；
  - 库存/补货类：目标=`daysOfStock` 提升或脱离缺货区间 → `IMPROVED`；继续下降 ≥10% → `WORSENED`；其余 → `NO_CHANGE`；
  - 销售/退款类：目标=净销售额回升或退款率下降；变化 ≥10% 判 `IMPROVED` / 反向判 `WORSENED`，其余 `NO_CHANGE`；
  - `effect_conclusion` 用固定模板描述前后数值；回看任务随每日调度执行，也可 `POST /decisions/review` 手动触发；重复回看幂等（已有结论不重算，除非 `force`）。
- **验收**：用"动作前 / 动作后"两套快照构造四类结论各至少 1 例；同一批次重复回看不重复改判。

#### P2-11 决策追踪前端页面与简报联动

- **目标**：`vue3/src/views/insight/decisions.vue`：建议列表（状态、类型、目标、基线数据、时效）、状态标签、筛选；"采纳/拒绝"弹窗可填备注；效果列显示 `effect_status` 中文 + 前后对比数字；简报页的每条建议卡片提供"采纳 / 忽略"按钮直接调用 API；路由与菜单由迁移 SQL 提供。
- **验收**：无模型也能完整走通"看简报 → 采纳 → 到日子 → 看效果"；Vitest 覆盖状态映射与按钮权限；`npm run build` 通过。

---

### M4：可展示 —— 演示、评测、文档收尾

#### P2-12 演示数据扩展与全链路脚本

- **目标 1**：在 `evaluation/seed-demo-analysis.ps1` 上扩展（保持可重复执行、只清理 `DEMO-` 前缀数据、不删其它数据）：
  - 明确且稳定地生成：① 一个"骤降 + 高退款"日，且降幅可归因到某一家店 + 某个 SKU + 退款；② 缺货 SKU（可售 <3 天）；③ 积压 SKU（>60 天）；④ 退款率 ≥35% 的 HIGH 异常日；
  - 新增 `-Stage before|after`（或独立脚本）：`after` 阶段发布第二条快照（补齐缺货 SKU 库存 / 销售恢复），用于演示"采纳建议 → 效果回看 IMPROVED"；
  - 脚本结束打印/落盘"预期结果对照表"（expected JSON：关键指标、归因 driver、补货量、预期风险等级），供 E2E 与人工核对。
- **目标 2**：新增 `evaluation/e2e-insight.ps1`：登录 → 确认/发布快照 → 生成简报（断言与 `metrics/trend/insights/attribution/replenishment` 一致）→ 校验预警落库与去重 → 采纳一条建议 → 切到 `after` 快照 → 回看断言 `IMPROVED` → 校验权限边界（scoped 账号访问被拒）→ 输出结果 JSON。
- **验收**：在本地演示环境（MySQL 8 + 后端 + seed 脚本）连续执行两次均通过；不依赖真实店铺、不依赖真实 Webhook；API Key 缺失时脚本仍能通过（AI 段走模板降级）。

#### P2-13 AI 评测集扩充与真实模型在线回归

- **目标**：`evaluation/ai-eval-set.json` 从 53 题扩到 ≥60 题，新增分类"主动经营分析"：
  - 简报解读（1–2 题）、异常归因（3–4 题：哪个店铺 / 哪个 SKU / 退款影响多大）、补货建议（1–2 题：该补多少、依据是什么）、拒答边界（要求预测利润、承诺效果、直接改库 → 必须拒绝）、多轮追问（1 题：先问异常再追问商品/归因）；
  - 离线断言：工具路由覆盖 26/26、离线口径一致性、归因数值与 API 返回一致；
  - 在线：跑全量真实模型回归（DeepSeek，Key 从 `.env`/环境变量读取），新增确定性校验（归因 delta / 贡献度 / 建议数量与 API 一致）；结果写入 `evaluation/results/ai-eval-*.json`，并更新 `evaluation/README.md`。
- **验收**：离线全过；在线自动化评测通过率 100%（上游偶发超时允许有限重试，但需在结果里如实记录）；新增题全部命中预期工具且无禁调工具泄漏。

#### P2-14 文档、配置、CI 与开源安全检查

- **文档**：
  - 新增 `docs/第二阶段-AI主动经营分析.md`：简报数据契约、归因公式与分摊口径、补货公式与默认参数、决策状态机与回看规则、配置项、演示步骤、验证结果、局限与未验证项；
  - 更新 `README.md`（量化结果表、后续计划、演示入口）、`docs/AI-ROADMAP.md`（标记第二阶段完成项）、`docs/数据中台.md`（新接口引用）、`evaluation/README.md`（`e2e-insight.ps1`、`-Stage after`）、`docs/migrations` 清单；`.env.example` 如新增变量需同步。
- **CI 与迁移**：新迁移挂进 `docker-compose.yml` 与 `.github/workflows/ci.yml`；CI 的 e2e job 加上 `e2e-insight.ps1`（或并入现有 E2E 流程）并更新离线 AI 评测题数与断言数量；确保 H2 测试 + MySQL 集成测试全绿。
- **安全检查**：`git grep -nE "sk-[A-Za-z0-9]{10,}|api[_-]?key\s*[:=]"` 确认无明文密钥；`.env` 仍被 `.gitignore` 忽略；所有新增接口都有权限校验；scoped 账号边界不被放开。
- **验收**：以上清单逐项勾选完成，最后形成一次收尾提交（提交信息不带 AI 署名）。

---

## 五、里程碑与演示物

| 里程碑 | 包含任务 | 完成后可演示什么 |
| --- | --- | --- |
| M1 算得准 | P2-01 ~ P2-04 | 打开"经营简报"页：指标卡 + 环比 + 店铺 Top + 异常/归因 + AI 叙事（或模板降级） |
| M2 主动起来 | P2-05 ~ P2-08 | 到点自动生成简报；异常触发站内消息 + SSE + Mock Webhook；对话里问"为什么下降"、"该补多少货"能答 |
| M3 形成闭环 | P2-09 ~ P2-11 | 在简报/决策页采纳建议 → 切到 after 快照 → 自动回看显示"改善 + 前后对比" |
| M4 可展示 | P2-12 ~ P2-14 | 一条命令跑通 `e2e-insight.ps1`；AI 评测 ≥60 题离线 + 真实模型在线通过；文档与 CI 全绿 |

建议 Git 节奏：从 `main` 拉 `feat/phase2-proactive-insight`，按里程碑分段提交（每个里程碑结束时全量测试通过再继续），提交信息不含 AI 署名。

---

## 六、口径与设计决策（推荐默认，开工前确认即可）

| 决策点 | 推荐默认 | 说明 |
| --- | --- | --- |
| 简报日期口径 | `Asia/Shanghai` 自然日，默认"昨日"，使用最新已发布快照批次 | 不覆盖则返回明确提示；复用 `DataCenterService.ZONE` |
| SKU 归因金额 | 按 `sale_price × quantity` 权重分摊订单实付，仅用于归因排序（`allocation=weighted`） | `item` 行没有金额，且既有口径禁止用明细金额代替订单实付；文档与返回中必须写明 |
| 补货默认参数 | `leadDays=7、reviewDays=7、safetyDays=3`，优先取 `ef_reorder` | 参数进 `sys_config`；`inTransit` 取不到时置 0 并标注 |
| 去重策略 | 新表 `insight_alert_log(dedupe_key)` 持久化去重 | 不复用 12 小时窗口，避免跨天/重启失效 |
| 效果回看窗口 | 默认采纳后 7 天；无新快照 → `INSUFFICIENT_DATA` | 可配 `insight.decision.review.days` |
| 旧 `AiBriefService`（首页简报） | 保持不动 | 它读业务库、非支付批次口径；本阶段新增独立 `insight` 模块 |
| 决策是否触发业务写入 | 否 | 采纳只改建议状态；"带入补货草稿"留给第三阶段业务闭环 |
| 定时任务实现 | Spring `@Scheduled` + 可注入 `Clock` | 不引入 Quartz 等外部调度器 |

---

## 七、阶段完成定义（DoD 检查清单）

- [ ] `mvn -B test` 全绿（含新增单测与 MySQL 集成测试），README 测试数字按实测更新
- [ ] `cd vue3 && npm run test:unit && npm run build` 通过
- [ ] `evaluation/e2e-insight.ps1` 全过；原有 `e2e-closure.ps1`（48 项）、`concurrency-stress.ps1`（23 项）不回归
- [ ] `evaluation/ai-eval.ps1` 离线全过；`-Online` 真实模型通过率 100%，结果文件已落盘
- [ ] 删除 API Key / 关闭 Webhook 后：简报模板降级可用，归因、补货、推送落库、决策链路仍可用
- [ ] 新迁移在空库与已有库各执行两次均成功（幂等）；`docker-compose.yml` 与 CI 已挂载
- [ ] `git status` 无 `.env`、无日志/临时文件；仓库内无明文密钥；提交不含 AI 署名
- [ ] 文档齐全：阶段文档、README、AI-ROADMAP、evaluation/README 与代码一致
- [ ] 局限与未验证项已如实写入文档（例如 SKU 分摊为近似、inTransit 来源限制、效果回看依赖新快照）

---

## 八、风险与应对

| 风险 | 应对 |
| --- | --- |
| AI 叙事编造数字或扩大结论 | 数字白名单校验 + 失败降级模板；评测加确定性断言；提示词禁止预测与利润话题 |
| 归因口径被误解 | 返回体与文档显式标注 `allocation=weighted` 与 `caveats`；官方指标仍只认 `payment-cohort-v1` |
| 定时任务时区/幂等问题 | 注入 `Clock`；`Asia/Shanghai` 固定；数据库唯一键 + 持久化去重表；重启模拟测试 |
| 演示数据静态，效果回看缺少"动作后"数据 | seed 脚本增加 `-Stage after` 第二批次快照 |
| 新增模块影响既有 136+ 项测试与 48 项 E2E | 独立 `insight` 包与页面；不改旧 `AiBriefService`、不改 `MessageScheduler` 原 6 类扫描；每里程碑全量回归 |
| 中台全域口径与 scoped 账号冲突 | 沿用 `DataCenterAccess` 与 `OperationsBoundary` 规则，新接口同样不向 scoped 账号放开，并加权限边界用例 |
| 在线评测超时/波动 | 沿用现有有限重试与 409 等待；结果如实记录；离线评测作为稳定门禁 |
| 实时 Webhook 无法本地验收 | 提供 `evaluation/mock-webhook.ps1`，测试只验证 payload 与重试，不依赖真实飞书/钉钉/企微 |

---

## 九、附：预计新增的迁移与配置

**迁移脚本**（均需幂等，并同步 `docker-compose.yml` 与 CI）

| 文件 | 内容 |
| --- | --- |
| `docs/migrations/20261220_insight_brief.sql` | `insight_brief` 表；简报页面菜单与权限点 |
| `docs/migrations/20261220_insight_alert_log.sql` | `insight_alert_log` 去重表 |
| `docs/migrations/20261221_insight_decision.sql` | `insight_decision` 表；决策页面菜单与权限点 |

**配置项（`sys_config`，均带默认值，缺失不报错）**

| Key | 默认 | 说明 |
| --- | --- | --- |
| `insight.brief.enabled` | `true` | 每日简报总开关 |
| `insight.alert.enabled` | `true` | 主动预警推送开关 |
| `insight.alert.sales.drop.pct` | `30` | 净销售额环比降幅触发阈值（%） |
| `insight.alert.refund.rate` | `0.20` | 高退款率触发阈值（WARN），≥0.35 为 HIGH |
| `insight.alert.stock.critical.days` | `3` | 严重缺货阈值（天） |
| `insight.replenish.window.days` | `7` | 日均销量统计窗口（天） |
| `insight.replenish.lead.days` | `7` | 默认采购交期（无 `ef_reorder` 规则时） |
| `insight.replenish.review.days` | `7` | 补货覆盖周期（天） |
| `insight.replenish.safety.days` | `3` | 安全库存天数 |
| `insight.decision.review.days` | `7` | 采纳后效果回看等待天数 |
| `insight.decision.expire.days` | `14` | 未处理建议自动过期天数 |

**调度相关（application 配置 / 环境变量，不进数据库）**

| 名称 | 默认 | 说明 |
| --- | --- | --- |
| `insight.scheduler.enabled` | `true` | 测试环境置 `false` |
| `insight.brief.cron`（env `INSIGHT_BRIEF_CRON`） | `0 30 8 * * *` | 每日简报 cron，时区固定 `Asia/Shanghai` |