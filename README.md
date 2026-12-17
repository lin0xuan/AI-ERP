# AI ERP

面向电商业务的 AI 原生 ERP 二次开发项目，覆盖商品、订单、采购、库存、仓库、发货、售后、店铺和系统权限等核心场景，并提供 AI 对话分析、业务工具调用、实时消息和外部通知能力。

本项目当前基于 `qihang-erp-open 4.1.0` 继续开发，可以按下面的步骤在本地跑起来。平台拉取需要各平台自己的开放接口凭证。AI 对话里的工具目前只查询数据，不会直接改单据。

## 量化结果（2026-12-17 体检）

| 验证项 | 结果 | 复现方式 |
| --- | --- | --- |
| 后端自动化测试 | **122 / 122 通过**（18 个测试类，含 3 组独立 MySQL 集成测试） | `mvn -B test`，并配置 `OPERATIONS_TEST_JDBC_URL` / `DATA_CENTER_TEST_JDBC_URL` / `AI_MEMORY_TEST_JDBC_URL` |
| 前端单测与构建 | 25 / 25 通过，生产构建通过 | `cd vue3 && npm run test:unit && npm run build` |
| 全链路业务闭环 E2E | **43 / 43 通过**（商品 → 采购审批入库 → 重复入库幂等 → 出库/取消/超量审批 → 中台快照对账 → 全局库存不变量） | `evaluation/e2e-closure.ps1`，结果见 `evaluation/results/e2e-closure-*.json` |
| 写路径并发压测 | **23 / 23 通过**（5 个场景，响应分 200 / 2001 业务拒绝 / 其他异常三类严格断言）：同一出库单 100 并发仅 1 成功、99 业务拒绝、0 异常（P99 48.6 ms）；同一采购单 100 并发仅 1 成功、99 业务拒绝、0 异常（P99 40.7 ms）；100 张出库单抢 10 件库存 10 成功、90 业务拒绝、0 异常（P99 44.7 ms），无超卖无负库存；同一 requestKey 100 并发 100 成功、库中 1 行（P99 30.2 ms）；订单分页 200 次 P99 26.4 ms | `evaluation/concurrency-stress.ps1`，报告见 `evaluation/results/concurrency-report-*.md` |
| 百万级订单分页基准 | **1,002,500 单**随机页 200 次：平均 1278.2 ms、P50 1265.1 ms、P95 2212.1 ms、P99 2760.4 ms；深分页（页号 ≥ 90225）平均 2151.4 ms —— OFFSET 分页固有成本，如实记录 | `evaluation/pagination-benchmark.ps1`，在独立测试库（127.0.0.1:23316 / `ci_qihang`）执行，报告见 `evaluation/results/pagination-benchmark-*.md` |
| AI 评测集（离线 + 真实模型在线） | **100 / 100 通过**：离线层 47 / 47（53 题覆盖全部 23 个 `@Tool`、17 个分类、9 道拒答题、1 道 scoped 题、1 道图表题、1 道多轮追问 + HTTP 权限边界 + 7 项中台口径一致性校验 + 16 项指标名-数值绑定与规则建议反例自测）；在线层（DeepSeek-V4.1-Flash）**53 / 53 通过**，工具命中率 100%、自动化评测通过率 100%、确定性校验 9 / 9（指标名与数值绑定、金额/退款率/排名/规则建议/空值说明与多轮继承）、图表数据一致性 14 / 14（21 个图表，基于 4 家店铺演示快照）、拒答/边界 9 / 9（100%）、禁调工具泄漏 0、图表题 1 / 1、多轮追问 1 / 1、平均 6020 ms / P50 3862 ms / P95 16091 ms / 最大 36176 ms（0 次上游网络重试、0 次 409 等待） | `evaluation/ai-eval.ps1`；加 `-Online` 跑真实问答，结果见 `evaluation/results/ai-eval-20261217-235610.json` |
| 数仓 DQ 告警通道 | 自测通过：飞书 / 钉钉加签 / 企微三种请求体 + 失败推送 | `python warehouse/dq/alert.py --selftest` |
| CI | `.github/workflows/ci.yml` 四个 job：后端（MySQL 8.4 服务容器 + 集成测试）/ 端到端（MySQL + Redis 容器：导库建表 → 启后端 → 导入 2500 单 → E2E 43 项 + AI 离线 47 项 + 并发 23 项）/ 前端（单测 + 构建）/ 数仓（编译 + 规则文件 + 告警自测） | **已在 GitHub Actions 在线跑通，四个 job 全绿**（2026-12-17） |

体检与复审发现并修复的真实缺陷：MySQL `tinyint(1)` 被 Connector/J 映射为 `Boolean` 导致数据中台同步与采购入库在真实 MySQL 上必然失败（`DataCenterService` / `StockLedgerService` 数值解析已兼容）；`docker-compose.yml` 漏挂系统配置菜单迁移。AI 旧业务查询工具全部接入 `ef_scope` 行级数据范围，其中店铺主表（`o_shop`）与仓库主表（`erp_warehouse`）按主键 `id` 匹配授权，单店铺/单仓库授权不会看到同商户的其它店铺/仓库。在线评测阶段又修复 3 处问题：模型给可选数值参数传空字符串导致工具调用转换失败（`MemoryTools.normalizeArguments` 按工具 schema 丢弃空串数值参数）、系统提示缺少当前日期且工具路由易误选（补充路由规则并注入 Asia/Shanghai 当前日期）、评测脚本对 SSE step 事件二次解析失败。另修复后台记忆整理在用户下一轮提问时抢锁导致 409：完成后/显式结束的会话增加 `quietSeconds`（默认 120 秒）静默窗口，并在结束信号时刷新活动时间。2026-12-17 经营分析扩展新增趋势/周期对比、店铺拆解、确定性异常与库存风险洞察 3 个中台只读接口与 4 个 AI 工具（含原指标工具），AI 回复支持 SSE 图表事件与 ECharts 折线/柱状图展示。本轮质量打磨修复店铺排行榜图表对 6 种排序指标的数据字段与单位映射（退款率图表按百分比保留两位展示、空值保留为空），并补齐 6 种指标图表单测；评测脚本增加离线口径一致性校验与在线确定性校验（回答数值、排名、规则建议、图表数据与工具返回一致、多轮日期与快照批次继承），并将“回答正确率”统一改称为“自动化评测通过率”。详见 [技术体检报告](docs/技术体检-20261217.md)、[数据口径边界](docs/数据口径边界-数据中台与数仓.md)、[数据中台](docs/数据中台.md)。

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
- 基于 Spring AI `@Tool` 的查询工具（23 个只读工具）。对话不会直接创建或修改单据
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

## 后续计划

- 数据中台从全量快照演进为分区增量同步，并处理迟到退款重算
- 订单列表深分页改为游标分页（`(create_time, id)` 复合索引），保留 OFFSET 基准对照
- AI 响应延迟观测与优化：补充首 token / 工具轮次耗时拆分，减少工具轮次与结果缓存（SSE 流式输出已实现）
- 补充 AI 在线评测的人工抽样 / 语义评估，与自动化断言互补
- 接入 Shopify 公开应用 OAuth
- 完善生产部署、备份、监控和故障恢复方案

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
