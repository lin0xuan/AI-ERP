# AI ERP — AI 能力现状与未来规划

> **最后更新**：2026-12-19 | **版本**：v9（第二阶段：AI 主动经营分析）
>
> **2026-12-19 第二阶段更新**：已实现每日经营简报（确定性指标 + AI 叙事/规则模板降级）、异常归因、库存预警与补货建议、主动通知（站内消息 + SSE + 可选 Webhook）、决策追踪与效果回看，新增 3 个只读 `@Tool`（`getBusinessBrief`、`getBusinessAttribution`、`getReplenishmentForecast`，共 14 个 Tool 类 / 26 个 `@Tool`），新增 `InsightController`、`insight_brief` / `insight_alert_log` / `insight_decision` 三张表与前端「AI 经营分析」菜单（每日经营简报、决策追踪）。详见 [第二阶段实现说明](第二阶段-AI主动经营分析.md)。
>
> 以下 1.2~十 节为 2026-12-17 的扫描基线，工具数（23）与评测题量（53）等数字未逐项改写，最新数字以 [第二阶段实现说明](第二阶段-AI主动经营分析.md) 与 README 为准。
>
> 本文档基于实际代码扫描生成，确保每个 ✅/❌/⚠️ 状态与代码一致。
>
> 相关文档：
> - [AI 场景全集](AI-SCENARIOS.md) — 用户场景定义
> - [数据中台](数据中台.md) — 指标口径 payment-cohort-v1 与 AI 指标工具
> - [AI 对话记忆](AI对话记忆.md) — 短期摘要、长期记忆、工作记录
> - [技术体检报告](技术体检-20261217.md) — 2026-12-17 全量体检与修复记录

---

## 一、当前实现总览

### 1.1 AI 能力矩阵

| 模块 | 前端 | 后端 | 状态 | 备注 |
|------|------|------|------|------|
| AI 配置管理 | `views/ai/config.vue` | `AiConfigController` | ✅ 完整 | 支持多模型配置 |
| AI 对话（SSE 流式） | `components/ChatWidget` | `ChatController` + `ChatService` | 已实现并通过夹具测试 + 真实模型在线评测 | 历史恢复、用户隔离、上下文管理、图表事件与多轮追问；在线 53 题全部通过 |
| 分层对话记忆 | ChatWidget 记忆面板 | `memory/` + `MemoryController` | 已实现并通过独立 MySQL 测试 | [配置与限制](AI对话记忆.md)；向量检索需配置 embedding 模型 |
| AI Tool 系统 | — | 13 个 Tool 类、23 个 @Tool 方法 | ✅ 完整 | Spring AI 2.0 Tool Calling；旧业务查询工具由 `AiToolsetFactory` 每轮按 `ef_scope` 构造并过滤（admin 不过滤，未授权用户看到空结果；店铺/仓库主表按主键 id 精确匹配授权）；中台提供指标、趋势对比、店铺拆解与经营洞察 4 个只读工具 |
| AI 评测集 | — | `evaluation/ai-eval-set.json` + `evaluation/ai-eval.ps1` | ✅ 离线 47/47 + 真实模型在线 53/53 | 53 道题覆盖全部 23 个 @Tool 与拒答/权限边界、图表和多轮追问；含 7 项离线口径一致性校验、16 项指标名-数值绑定/规则建议反例自测与 9 项在线确定性校验；离线/在线合计 100/100 |
| AI 简报（首页） | `dashboard/index.vue` | `AiBriefController` + `AiBriefService` | ✅ 完整 | 含超时降级 |
| AI 主动经营分析（第二阶段） | `views/insight/brief.vue`、`views/insight/decisions.vue` | `InsightController` + `insight/`（简报/归因/补货预测/推送/决策追踪/回看/定时） | ✅ 2026-12-19 完成（含审查修复） | 每日简报 AI 叙事+模板降级、归因闭合、库存预警与补货建议（店铺规则/箱规顺序/在途扣减）、通知去重并按经营分析权限过滤 SSE 与通知列表、建议店铺隔离与旧记录兼容、积压/缺货分离判定、采纳日起算回看窗口、指定批次严格校验；E2E 46/46、离线评测 57/57、在线评测 65/65（合计 122/122）；详见 [第二阶段实现说明](第二阶段-AI主动经营分析.md) |
| 数据分析（通用） | 通过 ChatWidget 对话 | `ChatController` + 23 个 Tool | ✅ 完整 | 替代独立分析页；支持自然语言问数、时间对比、趋势/店铺排名、异常与经营建议、图表展示 |
| 主动预警（定时扫描） | Navbar 铃铛 SSE | `MessageScheduler` | 6 类扫描会执行 | 同标题 12 小时内不重复；无默认模型时跳过 AI 扫描 |
| 系统通知中心 | `Navbar.vue` 下拉 | `SysMessageController` | ✅ 完整 | 5 个 REST 端点 |
| 外部通知 | `views/system/alertChannel/` | `NotifierService` | ✅ 完整 | 飞书/钉钉/企微 |

### 1.2 已实现的 AI Controller

| Controller | 方法数 | 说明 |
|------------|--------|------|
| `ChatController` | 4 | SSE 流式对话、历史、会话列表、删除 |
| `AiConfigController` | 7 | CRUD + 启用/禁用 + 默认设置 + 测试 |
| `AiBriefController` | 1 | 获取 AI 简报 JSON |
| `InsightController` | 10 | 第二阶段新增：简报生成/读取/列表、归因、补货预测、决策列表/详情/采纳/拒绝/回看（前缀 `/api/erp-api/insight`） |

### 1.3 Tool 系统详情

**13 个 Tool 类，共 23 个 @Tool 方法**（全部只读；写操作仍由人工在业务工作台完成）：

| Tool 类 | 文件位置 | @Tool 数 | 主要能力 | 数据范围过滤 |
|---------|----------|----------|----------|--------------|
| `GoodsTools` | `serviceImpl/ai/GoodsTools.java` | 2 | `searchGoods` 商品搜索、`searchSku` SKU 搜索 | merchant_id + shop_id |
| `OrderTools` | `serviceImpl/ai/OrderTools.java` | 1 | `getOrderList` 订单列表 | merchant_id + shop_id |
| `RefundTools` | `serviceImpl/ai/RefundTools.java` | 1 | `getRefundList` 退款列表 | merchant_id + shop_id |
| `InventoryTools` | `serviceImpl/ai/InventoryTools.java` | 1 | `getInventoryList` 库存列表（可按可用库存上限筛选） | merchant_id + shop_id + warehouse_id |
| `PurchaseTools` | `serviceImpl/ai/PurchaseTools.java` | 1 | `getPurchaseOrderList` 采购单列表 | merchant_id + shop_id + warehouse_id |
| `ShopTools` | `serviceImpl/ai/ShopTools.java` | 1 | `getShopList` 店铺列表 | merchant_id + 店铺主键 id（`applyShop`，单店铺授权只返回该店铺） |
| `MemberTools` | `serviceImpl/ai/MemberTools.java` | 1 | `getMemberList` 会员列表 | merchant_id + shop_id |
| `SupplierTools` | `serviceImpl/ai/SupplierTools.java` | 1 | `getSupplierList` 供应商列表 | merchant_id + shop_id |
| `LogisticsTools` | `serviceImpl/ai/LogisticsTools.java` | 1 | `getWaybillList` 运单列表 | merchant_id + shop_id |
| `WarehouseTools` | `serviceImpl/ai/WarehouseTools.java` | 1 | `getWarehouseList` 启用仓库列表 | merchant_id + shop_id + 仓库主键 id（`applyWarehouseMaster`，仓库级授权只返回该仓库） |
| `StockFlowTools` | `serviceImpl/ai/StockFlowTools.java` | 2 | `getStockInList` 入库单、`getStockOutList` 出库单 | merchant_id + shop_id + warehouse_id |
| `OperationsTools` | `operations/OperationsTools.java` | 4 | `getScopedInventory`、`getReplenishmentSuggestions`、`getStockLedger`、`getOperationDocuments`（含成本、补货建议、库存账本、审批状态） | 每轮按登录用户 `ef_scope` 构造 `Actor`，服务层强制校验 |
| `DataCenterTools` | `datacenter/DataCenterTools.java` | 4 | `getDataCenterMetrics` 支付金额/成功退款/净销售额/库存/采购指标；`getDataCenterTrend` 日/周/月趋势与上一等长周期对比；`getDataCenterBreakdown` 店铺维度拆解排名；`getBusinessInsights` 确定性异常识别、库存可售天数风险与经营建议（全部复用 `payment-cohort-v1` 口径与已发布快照） | `data:center:read` 权限，在请求线程捕获 |
| `MemoryTools` | `memory/MemoryTools.java` | 2 | `readWorkMemory`、`readWorkMemoryDetail` 当前会话工作记录 | user + session 在服务端捕获，不接受模型参数 |

**数据范围实现**：`ChatService.send()` 在请求线程取 `OperationsController.actor()` → `OperationsService.toolDataScope(actor)` 生成 `ToolDataScope`（admin 为 `ALL`；非 admin 将 `ef_scope` 授权拼成 `merchant_id/shop_id/warehouse_id` 的 OR 谓词；无任何授权为恒假 `1=0`）→ `AiToolsetFactory.forScope(scope)` 每轮 `new` 一组旧业务 Tool 并注入该范围。业务流水表用 `applyMerchant` / `applyMerchantShop` / `applyWarehouse`；`o_shop`、`erp_warehouse` 两张主表的店铺/仓库标识是主键 `id`，分别用 `applyShop`、`applyWarehouseMaster` 按 id 精确匹配授权，避免单店铺/单仓库授权看到同商户其它店铺/仓库。旧 Tool 不再是 Spring 单例，避免跨请求共享范围；`MessageScheduler` 的定时 AI 分析没有登录用户，显式使用 `ToolDataScope.ALL`。

**Tool 调用方式**：由 `ChatService` 构造 `ChatClient`，Spring AI 2.0 自动处理多轮 Tool Calling；每次调用由 `MemoryTools.observe` 记录到工作记忆并经 `AiTraceService` 写入轨迹。

**评测**：`evaluation/ai-eval-set.json`（53 题、17 个分类、9 道拒答题、1 道带范围题、1 道图表题、1 道多轮追问），`evaluation/ai-eval.ps1` 离线校验数据范围谓词、路由覆盖（23/23）、HTTP 权限边界（含趋势/拆解/洞察接口）、7 项中台口径一致性与 16 项指标名-数值绑定/规则建议反例自测；`-Online` 调用真实模型跑全量问答，并按指标名分段绑定校验金额/退款率/最高退款率/排名值、校验洞察异常类型/日期/建议主题与 SKU、图表数据与工具返回一致性以及同会话第二轮追问（2026-12-17 结果：离线 47/47 + 在线 53/53，合计 100/100；工具命中率 100%（53/53）、自动化评测通过率 100%、确定性校验 9/9、图表数据一致 14/14（21 个图表）、拒答/边界 9/9、禁调工具泄漏 0、图表题 1/1、多轮追问 1/1，平均 6020 ms / P50 3862 ms / P95 16091 ms / 最大 36176 ms，详见 `evaluation/results/ai-eval-20261217-235610.json`）。在线评测推动四项修复：`MemoryTools.normalizeArguments` 丢弃空字符串数值/布尔参数、`ChatService` 注入当前日期并细化工具路由提示、`ai-eval.ps1` 修复 SSE step 二次解析并增加 409 等待与上游网络有限重试、`MemoryStore` 为完成后/显式结束会话增加 `quietSeconds`（默认 120 秒）静默窗口并在 `requestEnd` 刷新活动时间。2026-12-17 经营分析扩展新增 `DataCenterAnalyticsService`（趋势/周期对比/店铺拆解/洞察规则）、`ChatService.chartForTool` 生成图表 SSE 事件、前端 `AiChart.vue`（ECharts 折线/柱状图），并新增 8 个后端回归用例；在线评测复现 T07 在 stockRisks 为空时补充调用旧库存工具，已在系统提示明确库存风险只以 `getBusinessInsights.stockRisks` 为准。本轮质量打磨修复 `chartForTool` 对 6 种 `sortBy` 的数据字段与单位映射（退款率图表按百分比保留两位、空值保留为空）并新增 2 个图表单测（全量后端测试 14 个相关用例、总计 122 通过）；评测增加离线 7 项口径一致性校验与在线 9 项确定性校验（金额/退款率/排名/规则建议/空值说明、图表数据一致、T10 第二轮日期与快照批次继承），并将“回答正确率”统一改称为“自动化评测通过率”。

---

## 二、前端 AI 组件

### 2.1 ChatWidget（已实现）

**位置**：`vue3/src/components/ChatWidget/index.vue`

**状态**：✅ 已完整实现并全局集成（在 `layout/index.vue` 中引入）

**功能清单**：
- 悬浮按钮（右下固定位置，56×56 圆形）
- 可展开对话面板（520×720，圆角阴影）
- SSE 流式对话（对接 `/api/ai/chat/send`）
- Markdown 渲染（代码块、列表、表格）
- ECharts 图表展示（`AiChart.vue`：AI 工具返回的折线/柱状图通过 SSE `chart` 事件流式渲染，支持窗口缩放与销毁清理）
- 会话管理（自动生成 sessionId）
- 中断控制（AbortController）
- 加载态（思考中动画）
- 错误处理

**已实现的引导语**：
```
你好！我是 AI ERP 智能助手，可以帮你：

📦 商品查询 — 搜索商品名称、SKU编码、价格、规格等
🚀 订单查询 — 查看近期订单、订单状态、发货情况
💰 销售分析 — 销售额、热销商品、销售趋势
📦 库存管理 — 库存查询、低库存预警、库存周转率
🔄 售后查询 — 退款统计、退款率、售后原因分析
🚚 物流查询 — 运单查询、发货统计、物流状态
📊 经营分析 — 净销售额趋势与周期对比、店铺排名、异常与经营建议、库存缺货风险
📈 图表展示 — “画一个最近 7 天净销售额趋势图”等自然语言出图
```

### 2.2 其他 AI 相关前端文件

| 文件路径 | 说明 | 状态 |
|----------|------|------|
| `views/ai/config.vue` | AI 模型配置页 | ✅ |
| `views/dashboard/index.vue` | 首页（含 AI 简报区域） | ✅ |
| `api/ai/chat.ts` | AI 对话 API（含 `ChatChartSpec` 图表类型） | ✅ |
| `components/ChatWidget/AiChart.vue` | ECharts 图表组件（折线/柱状图，SSE 流式图表渲染） | ✅ |
| `api/ai/config.ts` | AI 配置 API | ✅ |

---

## 三、数据库表

### 3.1 AI 相关表

| 表名 | 位置 | 说明 |
|------|------|------|
| `ai_config` | `model/entity/AiConfig.java` | AI 模型配置 |
| `ai_conversation_history` | `model/entity/AiConversationHistory.java` | 对话历史 |
| `ai_analysis_record` | `model/entity/AiAnalysisRecord.java` | AI 分析记录 |
| `sys_message` | `model/entity/SysMessage.java` | 系统通知消息 |
| `sys_alert_channel` | `model/entity/SysAlertChannel.java` | 预警渠道配置 |

### 3.2 SQL 定义文件

位置：`docs/qihang-erp.sql`（已包含上述表定义）

---

## 四、平台数据覆盖

### 4.1 ShopPullApiServiceImpl 实现进度

| 平台 | 类型ID | 订单 | 订单详情 | 退款 | 退款详情 | 商品 | 状态 |
|------|--------|------|----------|------|----------|------|------|
| 淘宝/天猫 | 100 | ✅ | ✅ | ✅ | ✅ | ✅ | 完整 |
| 拼多多 | 300 | ✅ | ✅ | ✅ | ✅ | ✅ | 完整 |
| 京东 | 200 | ✅ | ✅ | ✅ | ✅ | ✅ | 已实现（需验证） |
| 抖店 | 400 | ✅ | ✅ | ✅ | ✅ | ✅ | 已实现（需验证） |
| 微信小店 | 500 | ❌ | ❌ | ❌ | ❌ | ❌ | SDK 有，未接入 |
| 快手 | 600 | ❌ | ❌ | ❌ | ❌ | ❌ | SDK 有，未接入 |
| 小红书 | 700 | ❌ | ❌ | ❌ | ❌ | ❌ | SDK 有，未接入 |

> **说明**：JD、DOU 的 SDK（`open/jd`、`open/dou`）已存在，ShopPullApiServiceImpl 中已写好 switch 分支，但 model 转换逻辑（`toOrder`、`toRefund`、`toGoods`）可能需要根据实际 SDK Model 结构调整。

**影响范围**：AI Tool 系统依赖平台数据拉取，未接入平台的 Tool 查询结果为空。

---

## 五、已知问题与 TODO 清单

### 5.1 代码级 TODO（高优先级）

| 文件 | 方法 | 状态 | 说明 |
|------|------|------|------|
| `MessageScheduler.java` | `checkStockLow()` | 已实现 | 按 SKU 预警线和可用库存扫描，单次最多 20 条 |
| `MessageScheduler.java` | `checkOrderTimeout()` | 已实现 | 统计超过 4 小时未发货的新订单和待发货订单，同标题 12 小时内不重复 |
| `MqConsumer.java` | `handleOrderMessage()` 等 | 已实现 | 没有 Kafka 时由业务入口直接调用，写入站内消息并通知外部渠道 |

### 5.2 功能缺失（中优先级）

| 功能 | 位置 | 状态 | 说明 |
|------|------|------|------|
| 操作型 Tool | 所有 Tool 类 | ❌ 缺失 | 无创建/修改/删除类 Tool |
| 操作确认流 | — | ❌ 缺失 | 写入操作无用户确认弹窗 |
| Navbar 通知类型映射 | `layout/components/Navbar.vue` | ⚠️ 不全 | 缺少 `stock_low`、`order_timeout` 中文 |
| 预警阈值配置 | — | ❌ 缺失 | 用户不能自定义预警阈值 |

### 5.3 平台接入待完善（低-中优先级）

| 平台 | 需要做的事 | 工作量 |
|------|------------|--------|
| 微信小店 / 快手 / 小红书 | 拉取分支已写在各自的 `*ShopPull` | 需要用真实店铺凭证验证字段 |
| 京东 / 抖店 | 拉取分支已存在 | 需要用真实店铺凭证验证字段 |

---

## 六、未来规划（按优先级）

### P0 — 立即处理（1-3 天）

| 任务 | 说明 | 工作量 |
|------|------|--------|
| 库存和发货超时预警 | `MessageScheduler` 已按 SKU 和订单状态扫描 | 已完成 |
| Navbar 通知类型补全 | 添加 `stock_low`、`order_timeout` 中文映射 | 0.5 天 |

### P1 — 短期（1-2 周）

| 任务 | 说明 | 工作量 |
|------|------|--------|
| AI 智能经营分析 | 已完成（2026-12-17）：指标口径与衍生指标 → 自然语言问数（趋势/店铺拆解/经营洞察 3 个受控工具）→ 多轮追问与周期对比 → SSE 图表事件 + ECharts 展示 → 53 题离线/在线评测与回归 | 已完成 |
| Tool 权限改造 | 已完成（2026-12-17）：`ToolDataScope` + `AiToolsetFactory` 每轮按 `ef_scope` 过滤 11 个旧业务 Tool；`OperationsTools`/`DataCenterTools` 原本就在请求线程捕获权限；店铺主表 `o_shop` 与仓库主表 `erp_warehouse` 按主键 id 精确匹配授权（复审修复）；无授权用户返回空结果 | 已完成 |
| 操作确认流设计 | 定义确认协议 + 前端弹窗组件 | 3 天 |
| 第一个操作型 Tool | 创建采购单或修改发货地址 | 2-3 天 |
| 预警阈值配置化 | 前端配置页 + 后端持久化 | 3 天 |

### P2 — 中期（2-4 周）

| 任务 | 说明 |
|------|------|
| 补齐 3 个平台接入（微信/快手/小红书） | 完整的 switch 分支 + model 转换 |
| 操作型 Tool 扩展 | 批量发货、创建售后、修改价格等 |
| AI 角色管理（非商业版） | 用户自定义 System Prompt |

### P3 — 长期（按需）

| 能力 | 前置依赖 |
|------|----------|
| 智能供应链预测 | 历史数据 + 更多 Tool |
| RAG 帮助系统 | PGVector 向量库 |
| NL2SQL | 安全代理层 |
| MCP 开放协议 | Tool 系统稳定后 |

---

## 七、AI 场景覆盖分析

基于当前 23 个 @Tool 方法，各角色的覆盖情况（只列实际可做的，不估百分比）：

| AI 角色 | 可用工具 | 说明 |
|---------|----------|------|
| 🚑 救急员 | 商品/订单/退款/库存/物流/采购/供应商/仓库/店铺/会员 列表查询 + 工作台单据/账本/补货建议 | 数据范围按 `ef_scope` 隔离 |
| 📊 经营分析 | `getDataCenterMetrics`、`getDataCenterTrend`、`getDataCenterBreakdown`、`getBusinessInsights`（支付/净销售额/退款率/客单价、周期对比、店铺排名、异常与建议、库存风险，与看板同一口径与快照批次） | 利润/成本/毛利不在中台口径内，回答必须说明不可用；不确定性由规则引擎给出并标注 `adviceMode=rule-based` |
| 📦 供应链顾问 | `getReplenishmentSuggestions`、`getOperationDocuments`、`getScopedInventory`、`getStockLedger` | 补货建议为只读，采购草稿仍需人工在工作台创建 |
| 🔍 质量/异常 | `MessageScheduler` 6 类扫描（销售额为零、发货积压、退款过多、库存不足、发货超时、AI 分析）+ 外部通知 | AI 分析依赖默认模型可用 |
| 🤖 自动化操作 | ❌ 无写入类 Tool | 计划中的「采购草稿→人工确认」尚未实现 |
| 🧠 会话记忆 | `readWorkMemory`、`readWorkMemoryDetail` | 工作记录按用户+会话隔离，分页读取原文 |

**结论**：查询与经营口径分析已覆盖；写操作、预测类能力尚未落地，受 `evaluation/ai-eval-set.json` 约束（拒答题明确禁止编造利润、越权数据或直接写库）。

---

## 八、技术依赖

| 组件 | 版本 | 用途 |
|------|------|------|
| Spring AI | 2.x | ChatClient + Tool Calling |
| 大模型 | DeepSeek | 通过 AiConfig 配置 |
| 前端 | Vue 3.5 + Element Plus | ChatWidget 已实现 |
| 推送 | SSE (Spring SseEmitter) | 实时对话 + 通知 |
| 存储 | MySQL + Redis | 对话历史 + 缓存 |

---

## 九、完整文件索引

### 后端 Java

```
erp-api/src/main/java/com/aierp/erp/
├── controller/ai/
│   ├── ChatController.java          # ✅ 对话（SSE）
│   ├── AiConfigController.java      # ✅ 模型配置
│   ├── AiBriefController.java       # ✅ 简报
│   └── AiTraceController.java       # ✅ 对话轨迹
├── serviceImpl/ai/                  # 旧业务查询 Tool（11 个类 13 个 @Tool，非 Spring 单例）
│   ├── AiToolsetFactory.java        # ✅ 每轮按 ToolDataScope 构造一组 Tool
│   ├── AiOrchestrationService.java  # ChatClient 构建
│   ├── GoodsTools.java              # ✅ Tool (2)
│   ├── OrderTools.java              # ✅ Tool (1)
│   ├── RefundTools.java             # ✅ Tool (1)
│   ├── InventoryTools.java          # ✅ Tool (1)
│   ├── PurchaseTools.java           # ✅ Tool (1)
│   ├── ShopTools.java               # ✅ Tool (1)
│   ├── MemberTools.java             # ✅ Tool (1)
│   ├── SupplierTools.java           # ✅ Tool (1)
│   ├── LogisticsTools.java          # ✅ Tool (1)
│   ├── WarehouseTools.java          # ✅ Tool (1)
│   └── StockFlowTools.java          # ✅ Tool (2)
├── operations/
│   ├── OperationsController.java    # ✅ 业务工作台接口（Actor 从登录态构造）
│   ├── OperationsService.java       # ✅ 草稿/审批/过账/补货/授权 + toolDataScope()
│   ├── OperationsTools.java         # ✅ Tool (4)
│   ├── ToolDataScope.java           # ✅ 读侧数据范围谓词（ALL / ef_scope OR 组合 / 1=0）
│   └── OperationsBoundary.java      # ✅ 拦截 scoped 账号访问旧模块与全域接口
├── datacenter/
│   ├── DataCenterService.java       # ✅ 快照同步与指标服务
│   ├── DataCenterAnalyticsService.java # ✅ 趋势/周期对比/店铺拆解/洞察规则
│   ├── DataCenterTools.java         # ✅ Tool (4) 指标/趋势/拆解/洞察
│   └── DataCenterAccess.java        # ✅ data:center:read/manage 校验
├── memory/
│   ├── MemoryTools.java             # ✅ Tool (2)
│   └── MemoryStore.java             # ✅ 短期/长期/工作记忆
├── serviceImpl/
│   ├── ChatService.java             # ✅ SSE 对话核心（请求线程捕获范围 + 按轮构造 Tool）
│   └── MessageScheduler.java        # ✅ 6 类定时扫描（AI 分析使用 ToolDataScope.ALL）
├── trace/AiTraceService.java        # ✅ 对话/工具轨迹
└── notify/                          # 外部通知（飞书/钉钉/企微）
```

### 前端 Vue

```
vue3/src/
├── components/
│   ├── ChatWidget/index.vue         # ✅ AI 对话组件（已全局集成）
│   └── ChatWidget/AiChart.vue       # ✅ ECharts 折线/柱状图组件
├── views/ai/
│   └── config.vue                   # ✅ 模型配置（数据分析由 ChatWidget + Tool 实现）
├── layout/
│   ├── index.vue                    # ✅ 引入 ChatWidget
│   └── components/Navbar.vue        # ✅ 通知铃铛（类型映射不全）
├── api/ai/
│   ├── chat.ts                      # ✅ 对话 API
│   └── config.ts                    # ✅ 配置 API
└── ...
```

---

## 十、术语对照

| 文中术语 | 含义 |
|----------|------|
| Tool | Spring AI @Tool 注解方法，AI 可自主调用的业务函数 |
| SSE | Server-Sent Events，HTTP 长连接推送 |
| 多租户 | merchant_id 数据隔离 |
| 操作型 Tool | 会修改数据的 Tool（当前缺失） |
| 查询型 Tool | 只读数据的 Tool（当前已实现 23 个 @Tool 方法，13 个类） |
| 拉取 (Pull) | 从第三方平台 API 同步数据到本地 |
