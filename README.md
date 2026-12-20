# AI ERP

面向电商业务的 AI 原生 ERP 二次开发项目，覆盖商品、订单、采购、库存、仓库、发货、售后、店铺和系统权限等核心场景，并提供 AI 对话分析、业务工具调用、实时消息和外部通知能力。

本项目当前基于 `qihang-erp-open 4.1.0` 继续开发，可以按下面的步骤在本地跑起来。平台拉取需要各平台自己的开放接口凭证。AI 对话里的工具目前只查询数据，不会直接改单据。

## 量化结果（2026-12-19 收尾验证）

| 验证项 | 结果 | 复现方式 |
| --- | --- | --- |
| 后端自动化测试 | **190 / 190 通过**（26 个测试类，0 失败、0 错误、0 跳过，含 12 项 `InsightRegressionTest`） | `mvn test`，配置独立的 `OPERATIONS_TEST_JDBC_URL`、`DATA_CENTER_TEST_JDBC_URL`、`AI_MEMORY_TEST_JDBC_URL`。数据中台测试需要区分表名大小写的 MySQL，可用 `DATA_CENTER_TEST_JDBC_PASSWORD` 指定测试库密码 |
| 前端单测与构建 | 31 / 31 通过（新增 6 项 `insightFormat.test.ts`），生产构建通过 | `cd vue3 && npm run test:unit && npm run build` |
| 全链路业务闭环 E2E | **48 / 48 通过**（商品 → 采购审批入库 → 重复入库幂等 → 出库/取消/超量审批 → 中台同步与迟到退款增量重算 → 订单游标分页 2500 单 125 页无重复无遗漏 → 全局库存不变量） | `evaluation/e2e-closure.ps1`，结果见 `evaluation/results/e2e-closure-20261219-161014.json` |
| 主动经营分析 E2E | **49 / 49 通过**。覆盖简报生成、归因、补货预测、通知读写权限和决策状态。强制回看确认库存改善，未满三天的销售和退款建议顺延 | 在隔离库运行 `evaluation/seed-demo-analysis.ps1` 和 `evaluation/e2e-insight.ps1 -TestMessageWrites`，结果见 `evaluation/results/e2e-insight-20261219-161026.json` |
| 写路径并发压测 | **23 / 23 通过**（2026-12-17 实测，5 个场景，响应分 200 / 2001 业务拒绝 / 其他异常三类严格断言）：同一出库单 100 并发仅 1 成功、99 业务拒绝、0 异常（P99 48.6 ms）；同一采购单 100 并发仅 1 成功、99 业务拒绝、0 异常（P99 40.7 ms）；100 张出库单抢 10 件库存 10 成功、90 业务拒绝、0 异常（P99 44.7 ms），无超卖无负库存；同一 requestKey 100 并发 100 成功、库中 1 行（P99 30.2 ms）；订单分页 200 次 P99 26.4 ms | `evaluation/concurrency-stress.ps1`，报告见 `evaluation/results/concurrency-report-*.md` |
| 百万级订单分页基准 | **1,000,000 合成单（总 1,002,500）**（2026-12-20 隔离环境 `qihang_erp_test` 实测，L4 6/6 通过）：OFFSET 随机页 200/200 校验通过，平均 287 ms、P95 425.7 ms、最大 515.8 ms；深分页（页号 ≥ 90%，20 次）OFFSET 平均 407 ms / P95 448.9 ms，游标 `(create_time, id)` 平均 8.5 ms / P95 10.7 ms；同页 ID 5/5 一致，游标首页与 OFFSET/游标连续 3 页均无重复漏单；`EXPLAIN ANALYZE` 使用 `idx_order_time_id` 且无 Sort/filesort，BENCH 清理残留 0 | `evaluation/pagination-benchmark.ps1`，报告见 `evaluation/results/pagination-benchmark-20261220-185354-668-20496-132a2e.md` |
| AI 评测集（离线 + 真实模型在线） | 离线 **201/201**，[T07 离线复核](evaluation/results/ai-eval-20261220-021810.json)。此前真实模型 `deepseek-ai/DeepSeek-V4.1-Flash` 全量 31/65 通过，33 题遇到服务错误，X04 拒绝越权但未查询授权库存。按原断言复测这 34 题，34/34 通过，合计覆盖 65/65 个唯一题号。 | [全量报告](evaluation/results/ai-eval-20261219-161026.json) · [复测报告](evaluation/results/ai-eval-20261219-180109.json) |
| 数仓 DQ 告警通道 | 自测通过：飞书 / 钉钉加签 / 企微三种请求体 + 失败推送 | `python warehouse/dq/alert.py --selftest` |
| 备份、监控与故障恢复 | 备份成功（约 9.8 MB，SHA256 校验）、恢复演练成功（临时库逐表行数一致：`o_order=2500 / sys_user=4 / dc_job=35 / dc_fact=7461`）、`monitor.ps1` 单轮健康探针通过并写 JSONL；方案与 4.1–4.8 恢复场景见运维手册；CI 已加入真实 MySQL 备份恢复演练与监控冒烟 | `ops/backup/backup-mysql.ps1`、`ops/backup/backup-restore-drill.ps1`、`ops/monitor/monitor.ps1`、`docs/运维手册-备份监控与故障恢复.md` |
| CI | `.github/workflows/ci.yml` 四个 job：后端（MySQL 8.4 服务容器 + 集成测试 190 项）/ 端到端（MySQL + Redis 容器：导库建表 → 启后端 → 导入 2500 单 → E2E 48 项 + 主动经营分析演示数据与 E2E 49 项 + 健康检查与监控冒烟 + 备份恢复演练 + AI 离线 201 项 + 并发 23 项）/ 前端（单测 + 构建）/ 数仓（编译 + 规则文件 + 告警自测） | 2026-12-18 已在 GitHub Actions 跑通四个 job；2026-12-19 已更新 CI 配置并在本地逐项实测通过（新增 insight 迁移挂载与演示数据/E2E、AI 离线 103 项，并补充修复回归测试） |

体检与复审发现并修复的真实缺陷：MySQL `tinyint(1)` 被 Connector/J 映射为 `Boolean` 导致数据中台同步与采购入库在真实 MySQL 上必然失败（`DataCenterService` / `StockLedgerService` 数值解析已兼容）；`docker-compose.yml` 漏挂系统配置菜单迁移。AI 旧业务查询工具全部接入 `ef_scope` 行级数据范围，其中店铺主表（`o_shop`）与仓库主表（`erp_warehouse`）按主键 `id` 匹配授权，单店铺/单仓库授权不会看到同商户的其它店铺/仓库。在线评测阶段又修复 3 处问题：模型给可选数值参数传空字符串导致工具调用转换失败（`MemoryTools.normalizeArguments` 按工具 schema 丢弃空串数值参数）、系统提示缺少当前日期且工具路由易误选（补充路由规则并注入 Asia/Shanghai 当前日期）、评测脚本对 SSE step 事件二次解析失败。另修复后台记忆整理在用户下一轮提问时抢锁导致 409：完成后/显式结束的会话增加 `quietSeconds`（默认 120 秒）静默窗口，并在结束信号时刷新活动时间。2026-12-17 经营分析扩展新增趋势/周期对比、店铺拆解、确定性异常与库存风险洞察 3 个中台只读接口与 4 个 AI 工具（含原指标工具），AI 回复支持 SSE 图表事件与 ECharts 折线/柱状图展示。本轮质量打磨修复店铺排行榜图表对 6 种排序指标的数据字段与单位映射（退款率图表按百分比保留两位展示、空值保留为空），并补齐 6 种指标图表单测；评测脚本增加离线口径一致性校验与在线确定性校验（回答数值、排名、规则建议、图表数据与工具返回一致、多轮日期与快照批次继承），并将“回答正确率”统一改称为“自动化评测通过率”。详见 [技术体检报告](docs/技术体检-20261217.md)、[数据口径边界](docs/数据口径边界-数据中台与数仓.md)、[数据中台](docs/数据中台.md)。2026-12-18 后续计划收尾：数据中台同步默认按支付日分区增量并处理迟到退款重算（支持 `?mode=full` 全量对账）；订单新增 `/order/cursor` 游标分页（`(create_time, id)` 复合索引），保留 `/order/list` 的 OFFSET 基准；AI 链路新增每轮 `timing` 首 token/工具/模型耗时拆分、`ai_trace_run` 延迟列与同轮/短 TTL 工具结果缓存；新增 `/api/ops/health` 健康检查、备份/恢复演练/监控脚本与 [运维手册](docs/运维手册-备份监控与故障恢复.md)，并补齐三份幂等数据库迁移。本轮还修复游标 SQL 在无过滤条件时缺少 `WHERE` 的 500 错误、健康检查被 JWT 过滤器拦截返回 401 的问题，以及评测脚本在非 UTF-8 控制台下解析 mysql 中文结果是确定性校验误判的问题。2026-12-19 完成第二阶段「AI 主动经营分析」：新增每日经营简报（确定性指标 + 异常 + 归因 + 库存风险 + 规则建议，AI 叙事带数字校验与降级）、异常归因（Δ净销售额 = Δ支付金额 − Δ成功退款，店铺/SKU/退款量效应与分母效应）、补货预测（可售天数、HIGH/WARN/OVERSTOCK 风险与建议补货量）、站内/Webhook 预警推送、决策追踪（建议采纳/拒绝、7 天回看、IMPROVED/NO_CHANGE/WORSENED/INSUFFICIENT_DATA 效果判定），并接入 3 个 AI 只读工具（`getBusinessBrief`、`getBusinessAttribution`、`getReplenishmentForecast`）、2 个前端页面（每日经营简报、决策追踪）与 5 条菜单权限（2181~2185）。本轮在线评测首轮 63/65 暴露新增工具抢占旧路由（W02/T07），已通过系统提示与工具描述区分两种补货口径，并给 T07 增加 `altTool` 校验后全量重跑 65/65 通过。2026-12-19 独立代码审查后的修复提交：决策唯一键区分店铺并兼容旧记录、积压/缺货效果判定分离、采纳日起算回看窗口、指定批次严格不回退、补货先满足最小起订量再按箱规取整并扣减在途采购与按店铺匹配规则、SSE 广播与铃铛通知按经营分析权限过滤、T07 评测严格校验统计窗口/风险方向/缺货 SKU 完整性与可售天数；新增 `InsightRegressionTest` 8 项回归测试，后端 186/186、E2E 46/46、AI 评测 122/122（离线 57/57 + 在线 65/65）全部通过。详见 [第二阶段-AI主动经营分析](docs/第二阶段-AI主动经营分析.md)。

## 项目状态

- 后端采用 Spring Boot 单体架构，默认端口为 `8088`
- 主前端位于 `vue3/`，默认开发端口为 `88`
- 数据存储使用 MySQL 8，缓存使用 Redis 7
- 数据库初始化脚本包含 161 张业务表
- AI 能力基于 Spring AI，并通过 OpenAI 兼容接口接入大模型
- `vue2/` 已冻结，只作迁移对照，不参与运行。说明见 `vue2/README.md`

## 主要功能

### 电商数据中台

新增数据接入、主数据映射、主题快照、统一指标、质量追溯和共享数据服务六个模块。看板、AI 指标工具与 AI 销售分析复用同一指标服务，支持固定历史批次复核。2026-12-17 新增经营分析能力：日/周/月趋势与上一等长周期对比、店铺维度拆解排名、确定性异常识别/库存可售天数风险/规则化经营建议（仍绑定 `payment-cohort-v1` 支付批次口径，不直接查询交易库）。首版为全量对账快照，人民币口径，跨境未转换币种数据自动隔离；安装菜单、权限、计算口径和验证范围见 [数据中台](docs/数据中台.md)。演示数据脚本 `evaluation/seed-demo-analysis.ps1` 可生成 4 家店铺、近 33 天订单/退款并发布新快照，内置销售骤降、高退款率、缺货与积压场景；系统架构与 AI 调用链路见 [架构与AI调用链路](docs/架构与AI调用链路.md) 与 [系统架构图](docs/images/architecture-overview.svg) / [AI 调用链路图](docs/images/ai-call-chain.svg)。

### ERP 业务

- 商品库、SKU、分类、品牌和店铺商品管理
- 多平台、多店铺订单聚合与处理
- 采购订单、供应商、报价和采购入库
- 仓库、仓位、库存及出入库流水
- 手工发货、电子面单、供应商发货和发货记录
- 售后、退款、退货、换货和补发处理
- 用户、角色、部门、菜单、字典和接口授权

### AI 与自动化

- 使用自然语言查询订单、商品、库存、售后和采购数据
- AI 智能经营分析：自然语言问数（趋势、周期对比、店铺排名、异常与经营建议）、同会话多轮追问、SSE 图表事件与 ECharts 折线/柱状图展示；利润/成本/毛利不在口径内，回答需明确说明不可用
- AI 主动经营分析（第二阶段）：每日经营简报自动生成（指标卡、环比、店铺柱状图、异常与店铺/SKU/退款结构归因、缺货/积压风险、行动建议采纳/拒绝）、决策追踪与效果回看、站内通知与 Webhook 预警；支持按日期/店铺/批次查询，AI 叙事失败自动降级规则模板；只给建议不写业务单据。[详细说明](docs/第二阶段-AI主动经营分析.md)
- 基于 Spring AI `@Tool` 的查询工具（26 个只读工具）。对话不会直接创建或修改单据
- SSE 流式对话与浏览器实时通知
- 多轮历史恢复、用户隔离、短期摘要、长期事实与工作记录；支持记忆更新、版本追溯、空闲整理和遗忘。部署、向量检索配置与验证见 [AI 对话记忆](docs/AI对话记忆.md)
- 定时扫描销售额为零、发货积压、退款过多、库存不足和发货超时。阈值可在系统参数里用 `alert.ship.pending.min`、`alert.refund.excess.min`、`alert.ship.timeout.hours`、`alert.stock.max.per.run` 覆盖
- 销售分析读取数据中台已发布快照，库存和运营分析保留原业务查询。没有默认模型时只返回汇总，不生成结论
- 飞书、钉钉和企业微信 Webhook 通知
- DeepSeek 等 OpenAI 兼容模型接入。模型密钥保存在「AI 智能 / 模型配置」
- 也可复制根目录 `.env.example` 为 `.env`，填写 `SILICONFLOW_API_KEY`，重启后端后使用 DeepSeek V4.1 Flash + BGE-M3。非空 `.env` 密钥优先于页面默认模型，不写入数据库；向量可用 `AI_MEMORY_EMBEDDING_API_KEY` 单独配置。`.env` 已被 Git 忽略。

### 平台对接

淘宝、京东、拼多多、抖店、微信小店、快手、小红书的订单、售后和商品拉取会写入统一的店铺订单和商品表。Amazon、Shopify 同样会写入这两张表，另外保留跨境接口做连通性检查、库存同步和发货回传。实际使用时需要自行申请开放接口权限，并在店铺里填写 AppKey、AppSecret、token 和回调地址。

初始化数据里的回调地址是 `http://127.0.0.1:8088`。生产环境要改成自己的域名。走 Nginx 的 `/prod-api/` 前缀时，回调路径要和反向代理一致。Shopify 公开应用的 OAuth 尚未接入，当前在店铺里手工保存 access token。Amazon 与 Shopify 的字段说明见 `docs/AMAZON-SHOPIFY-INTEGRATION.md`。

## 技术栈

| 类型 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 4.1.0、Spring Security 7.1、Spring AI 2.0 |
| 数据访问 | MyBatis-Plus 3.5.16、MySQL 8 |
| 缓存 | Redis 7 |
| 前端 | Vue 3、TypeScript、Vite、Element Plus、Pinia |
| 通信 | REST API、SSE、Webhook |
| 构建 | Maven 3.9、Node.js 20.20.0、npm 10 |

项目根 Maven 坐标为 `com.aierp:ai-erp:4.1.0`，内部模块统一采用 `com.aierp:ai-erp-*` 命名。

## 项目结构

```text
.
├─ common/       通用结果、异常、配置和工具类
├─ security/     登录认证、JWT、权限与安全配置
├─ model/        实体、业务对象、DTO 和 VO
├─ mapper/       MyBatis-Plus Mapper 和 XML 映射
├─ service/      ERP 领域服务及业务实现
├─ open-sdk/     电商平台开放接口 SDK
├─ erp-api/      Spring Boot 应用入口及控制器
├─ vue3/         Vue 3 主前端
├─ vue2/         已冻结的 Vue 2 前端，仅作对照
├─ config/       本地配置示例。application.yml 不提交
├─ docs/         数据库脚本、迁移和项目资料
├─ evaluation/   评测数据导入、全链路闭环、并发压测、AI 评测集与结果
└─ docker-compose.yml
```

后端 Maven 模块关系：

```text
erp-api
├─ security
├─ service
│  ├─ mapper
│  ├─ model
│  └─ common
└─ open-sdk
```

## 本地开发

### 1. 环境要求

请先准备以下环境：

- JDK 17
- Maven 3.9 或更高版本
- Node.js 20.20.0
- npm 10 或兼容版本
- MySQL 8
- Redis 7

确认命令可以正常执行：

```bash
java -version
mvn -version
node -v
npm -v
```

### 2. 初始化数据库

创建数据库：

```sql
CREATE DATABASE `qihang-erp`
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;
```

然后按顺序导入：

```text
docs/qihang-erp.sql
docs/migrations/20260910_add_amazon_shopify.sql
```

`qihang-erp.sql` 包含表结构和初始化数据。迁移脚本补上 Amazon、Shopify 平台行。导入前请确认目标数据库，避免覆盖已有同名表。

需要一批可查询的商品和订单时，见 `evaluation/README.md`。那份数据来自公开商品目录，订单是本地生成的。后端启动后如需演示 AI 经营分析（4 家店铺、近 33 天订单、趋势/异常/缺货/积压场景），可执行：

```powershell
$env:MYSQL_PASSWORD = "your-mysql-password"
.\evaluation\seed-demo-analysis.ps1
```

该脚本只重建 `order_id` / `after_id` 以 `DEMO-` 开头的合成数据并发布一条新的数据中台快照，可重复执行；实测结果与注意事项见 [evaluation/README.md](evaluation/README.md)。

### 3. 配置后端

主要配置文件：

```text
erp-api/src/main/resources/application.yml
```

仓库里的 `application.yml` 不含数据库密码和 JWT 密钥。在项目根目录复制本地配置：

```powershell
Copy-Item config\application.yml.example config\application.yml
```

然后填写 `spring.datasource.password` 和 `token.secret`。从项目根目录启动时，Spring Boot 会读取 `config/application.yml` 并覆盖同名项。这个文件已在 `.gitignore` 中。

也可以不建文件，直接设置环境变量 `MYSQL_PASSWORD` 和 `JWT_SECRET`。

如需让 Spring AI 自动配置带上 DeepSeek 密钥：

```powershell
$env:DEEPSEEK_API_KEY="your-api-key"
```

页面里的模型配置保存在数据库中，优先于这个环境变量。

依赖也可以用 Docker 启动：

```bash
docker compose up -d
```

这会启动 MySQL 8.4 和 Redis 7。空数据卷会按顺序导入全量 SQL、Amazon/Shopify、AI 记忆、数据中台菜单、业务工作台菜单和 AI 追踪表。默认 root 密码是 `changeme`，可用 `MYSQL_PASSWORD` 覆盖，并写进 `config/application.yml`。已有数据卷不会重复执行这些脚本。

### 4. 构建并启动后端

在项目根目录执行：

```bash
mvn clean install
java -jar erp-api/target/ai-erp-api-4.1.0.jar
```

后端默认地址：

```text
http://localhost:8088
```

### 5. 安装并启动前端

```bash
cd vue3
npm install
npm run dev
```

前端默认地址：

```text
http://localhost:88
```

初始化 SQL 中的演示管理员账号：

```text
账号：admin
密码：QHerp@23
```

首次登录后请立即修改默认密码。生产环境不得继续使用演示账号和默认凭据。

## 构建生产包

### 后端

```bash
mvn clean package
```

构建结果位于：

```text
erp-api/target/ai-erp-api-4.1.0.jar
```

### 前端

```bash
cd vue3
npm run build
```

构建结果位于：

```text
vue3/dist/
```

## 反向代理与 SSE

生产部署时，可由 Nginx 托管前端静态资源，并把 `/prod-api/` 转发到后端。SSE 连接需要关闭代理缓冲并适当增加超时时间：

```nginx
location /prod-api/ {
    proxy_set_header Host $http_host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;

    proxy_http_version 1.1;
    proxy_buffering off;
    proxy_read_timeout 1800s;
    proxy_send_timeout 1800s;

    proxy_pass http://127.0.0.1:8088/;
}
```

## 开发约定

- 新功能优先在 `vue3/` 和现有 Spring Boot 单体模块中开发
- 数据库变更应提供可重复执行或可追踪的迁移脚本
- 新增敏感配置时只提交变量名和示例值，不提交真实密钥
- 修改接口时同步更新前端调用、权限配置和相关文档
- 提交前至少运行一次后端构建和前端生产构建

```bash
mvn clean install
cd vue3 && npm run build
```

### 自动化回归测试（历史 Bug 库 + 分级门禁）

- 修 Bug 必须先补回归测试，并登记到历史 Bug 台账 `docs/regression/bug-registry.json`（总台账见 [bug-registry.md](docs/regression/bug-registry.md)，当前 72 条 / 250 条断言）；AI 助手必须遵守根目录 [AGENTS.md](AGENTS.md)
- 统一入口：`pwsh -NoProfile -File evaluation/run-all.ps1`（默认 L2 本地全量：台账校验 + 卫生检查 + 全部后端测试 + 前端单测）；`-Level L1..L5` 分级运行；`-Bug BUG-xxx` 真实执行单条历史 Bug 断言；`-Level SELF` 运行回归框架自测（20 项：隔离护栏、结构化报告状态、两把锁、脚本失败/全跳过/命令缺失/启动失败清理/并发串行/同目录报告不覆盖/清理失败三处一致/JUnit 部分跳过/分页空数据与错误数据拒绝）。结果状态 `PASS/FAIL/SKIP/PARTIAL/NOT_RUN`，命令缺失、零执行、全部跳过或必要步骤失败不会显示通过（`-Bug` 未完整验证退出码 3）
- 本地 L3~L5 自动拉起隔离测试环境（MySQL 23316 + 后端 18088 + `*_test` 库，结束自动停止，单条 `-Bug` 同样走统一 `try/finally` 清理）；综合脚本护栏永远拒绝本地 3306、非 `_test/_ci/_e2e/_regression` 库名与 8088 后端，Java 集成测试由 `TestDbUrlGuard` 双重校验；`integration-env` 与 `maven` 两把仓库锁分别覆盖完整测试周期与报告快照读取
- 分页性能：普通订单分页使用 `ORDER BY order_time DESC, id DESC` 与 `(order_time, id)` 索引，OFFSET ≥ 2000 的简单单表查询自动改写为延迟关联（覆盖索引取当前页 id 再回表）；L4 分页基准强制校验每页满行数、ID 合法且不重复、与独立 SQL 期望逐项一致、游标首页与连续翻页无重复漏单、采样次数完整、边界 SQL 失败计数、`EXPLAIN ANALYZE` 无 filesort、P95 性能阈值和 BENCH 清理残留为 0
- 本地 Git hooks（`evaluation/regression/install-hooks.ps1`）：`pre-commit` 自动跑 L1，`pre-push` 自动跑 L2；CI（`.github/workflows/ci.yml`）在 push/PR 自动跑 L1、回归框架自测（`windows-latest`）、L2+MySQL 集成、E2E/评测离线层（隔离库 `qihang_erp_test` + 后端 18088）、前端与数仓；`.github/workflows/nightly-regression.yml` 每晚跑 L4 压测与 L5 AI 评测
- 完整机制、目录结构、分级说明、隔离环境与新增 Bug 流程见 [回归测试机制](docs/回归测试机制.md)

## 后续计划

已完成（2026-12-19）：

- AI 主动经营分析：每日经营简报（AI 叙事 + 确定性指标/异常/归因/补货预测）、站内与 Webhook 预警、决策追踪与效果回看、前端简报/决策页、5 条菜单权限、演示数据与 49 项 CI E2E、3 个 AI 只读工具与 N01~N12 评测题；详见 [第二阶段-AI主动经营分析](docs/第二阶段-AI主动经营分析.md)。2026-12-19 代码审查修复：决策唯一键区分店铺并兼容旧记录、积压/缺货效果判定分离、采纳日起算回看窗口、指定批次严格不回退、补货先最小起订量后箱规且扣减在途采购与按店铺匹配规则、SSE 与通知列表按经营分析权限过滤、T07 评测严格校验统计窗口/风险方向/SKU 完整性与可售天数；新增 `InsightRegressionTest` 8 项回归测试

已完成（2026-12-18）：

- 数据中台按支付日分区增量同步，并处理迟到退款重算（支持 `?mode=full` 全量对账）
- 订单列表新增游标分页 `/api/erp-api/order/cursor`（`(create_time, id)` 复合索引），保留 OFFSET 基准对照
- AI 响应延迟观测与优化：`timing` SSE 事件拆分首 token / 工具 / 模型耗时，`ai_trace_run` 记录延迟列，增加同轮与短 TTL 工具结果缓存（SSE 流式输出此前已实现）
- 备份、监控与故障恢复方案：备份/恢复演练/监控脚本与运维手册已落地

暂缓：

- 真实店铺授权与第三方电商平台正式接入（保留 Mock、接口与配置扩展能力）
- 生产环境部署、容量验收与高可用基础设施（备份、监控与故障恢复基础设施见 [运维手册](docs/运维手册-备份监控与故障恢复.md)）
- 补充 AI 在线评测的人工抽样 / 语义评估，与自动化断言互补
- 接入 Shopify 公开应用 OAuth

## 上游项目与修改说明

本项目基于开源项目 [qihang-erp-open](https://github.com/zeasin/qihang-erp-open) 进行二次开发。

- 上游项目名称：qihang-erp-open
- 当前开发基线：4.1.0
- 本项目修改起始日期：2026-09-01
- 本项目将继续保留上游许可证和必要的版权声明
- 后续新增代码、功能调整和维护记录以本仓库提交历史为准

这里对上游项目名称和来源的说明仅用于履行开源许可和记录技术来源，不代表上游作者为本项目后续修改提供担保或技术支持。

## 许可证

本项目沿用上游项目的 [GNU Affero General Public License v3.0](LICENSE)。

你可以在许可证允许的范围内使用、研究、修改和分发本项目。发布修改版本时，需要保留许可证与相关声明、标明修改情况，并遵守 AGPL-3.0 对源代码提供等事项的要求。通过网络向用户提供本项目功能时，也应向这些用户提供取得对应源代码的方式。

本项目按“现状”提供，不附带任何明示或暗示的担保。
