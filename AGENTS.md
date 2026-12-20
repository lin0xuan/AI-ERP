# AGENTS.md — AI ERP 开发规范（所有 AI 编码助手必须遵守）

本文件适用于所有接手本仓库的 AI 编码助手（DeepSeek、Codex、Claude Code、Cursor 等）与开发人员。

核心原则：**每踩一次坑，就永久留下一道回归测试题；同一个坑只踩一次。**
自动化回归测试是独立于 AI 对话记忆的长期技术记忆——换模型、换人、重构模块后，历史业务规则和边界条件仍然会被自动验证。

## 1. 修复 Bug 的强制流程（Definition of Done）

1. **先写复现测试**：在对应测试文件中补一条自动化测试，确保修复前它会失败（能复现问题），修复后通过。
   - **遵循 Maven 标准目录**：测试代码放在业务代码所在模块的 `src/test/java` 下，包路径与业务类保持一致，回归测试就是普通 JUnit `@Test`（不另建 regression 代码目录）。
     - `erp-api/src/test/java/com/aierp/...`（`operations` 库存/采购/工作台、`datacenter` 数据中台、`insight` 经营分析、`ewaybill` 电子面单、`memory` AI 记忆、`trace` 可观测、`ops` 运维、`service` 订单分页/图表）
     - `security/src/test/java/com/aierp/security/`（鉴权过滤器匿名白名单 `JwtAnonymousPathsTest`）
     - 其它模块同理：测试跟随业务类所在模块（`service`、`common` 等）
   - 前端：`vue3/tests/`
   - 跨模块/端到端/并发/AI 评测（项目级综合测试）：`evaluation/`（如 `e2e-closure.ps1`、`e2e-insight.ps1`、`concurrency-stress.ps1`、`ai-eval.ps1`）
2. **再写修复代码**，让复现测试与原有测试全部通过。
3. **登记历史 Bug 台账**：在 `docs/regression/bug-registry.json` 追加一条 `BUG-XXX` 记录（字段与 checks 类型见第 5 节），然后运行 `pwsh -NoProfile -File evaluation/regression/render-registry.ps1` 重新生成 `docs/regression/bug-registry.md`。
4. **跑回归**：
   - 改完代码 → `pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L1`（或直接 `evaluation/run-all.ps1 -Level L1`）
   - 提交前 → `pwsh -NoProfile -File evaluation/run-all.ps1`（默认 L2 本地全量）
   - 只验证某条历史 Bug → `pwsh -NoProfile -File evaluation/run-all.ps1 -Bug BUG-003`（单条模式会真实执行登记的 JUnit / 前端结构化 JUnit XML / 卫生 / 脚本断言，必要时自动拉起并在结束后停止隔离测试环境；脚本退出非 0 即使断言 PASS 也 FAIL；未加 `-Online` 的在线评测题记 SKIP）
   - 改了接口/数据库/评测相关 → 按第 4 节分级说明补跑 L3/L4/L5 或交给 CI。本地运行 L3~L5 时运行器会自动启动隔离测试环境（MySQL 23316 + 后端 18088 + 库 `qihang_erp_test`），结束后自动停止；**禁止把 L3~L5 或脚本指向日常业务库（3306 / `qihang-erp` / 8088）**。
5. **验证台账**：`pwsh -NoProfile -File evaluation/regression/verify-registry.ps1` 必须退出码为 0（所有测试引用真实存在、级别与 L1 名单一致、md 与 json 同步）。
6. **看懂测试结果，不许假通过**：运行器状态模型为 `PASS / FAIL / SKIP / PARTIAL / NOT_RUN`；退出码 `0=PASS`、`1=FAIL`（含命令缺失、构建异常、零测试执行、全部跳过、脚本/步骤进程失败或环境启动失败）、`2=参数/台账错误`、`3=-Bug` 为 `SKIP/PARTIAL/NOT_RUN`（未完整验证，不能当通过汇报）。登记断言全 PASS 但步骤失败必须 FAIL；目标断言全 SKIP 即使有无关用例通过也必须 SKIP。修改回归框架后必须额外运行 `evaluation/run-all.ps1 -Level SELF`。

## 2. 禁止事项（红线）

- **禁止为了通过测试而删除、注释、跳过或弱化测试断言**（包括改成恒真断言、放宽容差、去掉校验分支）。如确需调整，必须在提交说明中写明原因并经人工确认，同时更新台账。
- **禁止修改测试输入数据/期望值来掩盖 Bug**；测试数据必须能暴露缺陷。
- **禁止只改 `bug-registry.json` 不重新生成 md**，或只改 md 不改 json（`verify-registry.ps1` 会失败）。
- **禁止提交后不登记台账**：每个 `fix:` 提交都应对应至少一条 `BUG-XXX` 登记。
- 禁止在源码/文档/脚本里写入任何真实凭据（`hygiene-check.ps1` 的 H-01 会拦截；本地密钥只放 `.env`，该文件不入库）。
- 禁止在 `docs/migrations/` 新增迁移却忘记在 `docker-compose.yml` 挂载（H-02 会拦截；已并入 `docs/qihang-erp.sql` 的迁移需加入卫生检查豁免清单并在 dump 中能验证）。
- 禁止在数仓 `.py` 脚本中硬编码 `C:/Users/...` 绝对路径（H-03 会拦截）。
- 禁止用 `git commit --no-verify` / `SKIP_REGRESSION=1` 绕过本地回归门禁（紧急情况需在提交说明写明原因）。
- **禁止绕过数据隔离护栏**：不得删除/弱化 `evaluation/regression/test-guard.ps1` 或 `TestDbUrlGuard`，不得让 L3~L5、并发/分页/E2E/AI 评测脚本直连本地 3306、日常库 `qihang-erp` 或 8088 后端；任何规则始终生效——本地 3306 永远拒绝、数据库名必须以 `_test/_ci/_e2e/_regression` 结尾、`BaseUrl` 永远拒绝 8088；`AI_ERP_ISOLATED_TEST_ENV=1` 仅用于声明远端/一次性 CI 隔离实例且不能绕过前三项。本地由 `test-env.ps1` 托管隔离环境（MySQL 23316 + 后端 18088 + 库 `qihang_erp_test`）。
- **禁止绕过仓库锁**：Maven 手动构建请使用 `pwsh -NoProfile -File evaluation/regression/mvn-locked.ps1 <mvn 参数>`，不要并发裸 `mvn` 踩踏 `target`；`run-regression.ps1` 的 Maven 锁覆盖“清报告→构建→校验→复制 Surefire 快照”，`integration-env` 锁覆盖“启动环境→数据准备→执行→清理→停止”完整周期，不得删除或缩短其保护范围。
- **禁止弱化回归框架自测**：修改 `evaluation/regression/`、`vue3/scripts/run-unit-tests.mjs`、隔离护栏、锁或 CI workflow 后，必须运行 `pwsh -NoProfile -File evaluation/run-all.ps1 -Level SELF` 且 exit 0；不得删除/放宽 `selftest-runner.ps1` 中的假通过、全部跳过、命令缺失、启动失败清理、并发互斥、隔离护栏用例来换取通过。
- **禁止把 SKIP / PARTIAL / NOT_RUN 当成 PASS 汇报**；登记断言全 PASS 但脚本/步骤进程失败仍必须 FAIL；目标用例全跳过即使存在无关用例 PASS 仍必须 SKIP；测试日志/报告里的凭据字段已脱敏，也不得在脚本输出中打印明文密码、Token、API Key。

## 3. 目录结构与存放约定（测试代码分散、入口与台账集中）

```
qihang-erp-open/
├── AGENTS.md                       # 本文件：AI 开发规范
├── erp-api/src/test/java/          # 后端自动化测试（Maven 标准目录，包路径与业务代码一致）
│   └── com/aierp/...               # operations / datacenter / insight / ewaybill / memory / trace / ops / service
├── security/src/test/java/         # security 模块测试（JwtAnonymousPathsTest 匿名白名单回归）
├── service/src/test/java/          # 其它模块测试同理：跟随业务代码所在模块
├── vue3/tests/                     # 前端自动化测试（printProtocol、insightFormat 等）
├── vue3/scripts/run-unit-tests.mjs # 前端单测入口（显式文件列表，兼容 Node 20+）
├── evaluation/
│   ├── run-all.ps1                 # 统一测试入口（默认 L2 本地全量）
│   ├── regression/                 # 历史 Bug 回归与分级运行器
│   │   ├── run-regression.ps1      # 分级运行器（L1~L5 / -Bug / -List，含状态模型与隔离环境编排）
│   │   ├── selftest-runner.ps1     # 回归框架自测（护栏矩阵/状态判定/两把锁/fixture 假通过等元测试）
│   │   ├── test-env.ps1            # 本地隔离测试环境管理（MySQL 23316 + 后端 18088 + *_test 库；Start/Stop，持有 integration-env 锁）
│   │   ├── test-guard.ps1          # 隔离护栏：禁止综合测试脚本连接 3306 / 非测试库名 / 8088
│   │   ├── common.ps1              # 公共函数：凭据脱敏、两把仓库锁、Surefire/前端 JUnit/脚本断言解析、状态汇总
│   │   ├── mvn-locked.ps1          # 带仓库互斥锁的 Maven 包装器（手动构建用）
│   │   ├── verify-registry.ps1     # 台账引用校验（JUnit/脚本/前端/评测题/卫生项）
│   │   ├── render-registry.ps1     # 生成 docs/regression/bug-registry.md
│   │   ├── hygiene-check.ps1       # 仓库卫生静态护栏（H-01 凭据只报路径行号 / H-02 迁移挂载 / H-03 数仓路径）
│   │   └── levels.json             # L1 测试类名单
│   ├── e2e-closure.ps1 / e2e-insight.ps1
│   ├── concurrency-stress.ps1 / pagination-benchmark.ps1
│   ├── ai-eval.ps1 / ai-eval-set.json
│   └── results/                    # 测试报告（regression-* 运行目录不入库）
├── docs/regression/
│   ├── bug-registry.json           # 历史 Bug 台账（唯一数据源，机器可读）
│   └── bug-registry.md             # 历史 Bug 总台账（由脚本生成，人类可读）
├── docs/回归测试机制.md             # 机制说明与操作手册
├── .githooks/                      # pre-commit（L1）/ pre-push（L2）
└── .github/workflows/              # ci.yml（PR/推送门禁）+ nightly-regression.yml（每晚 L4/L5）
```

## 4. 测试分级与触发时机

| 级别 | 触发时机 | 内容 | 命令 |
|---|---|---|---|
| L1 快速测试 | 每次修改代码（本地 pre-commit / AI 改完即跑） | 台账校验 + 卫生检查 + 核心逻辑与参数边界（L1 测试类名单 + 前端单测） | `evaluation/run-all.ps1 -Level L1` |
| L2 回归测试 | 每次提交代码（pre-push / PR） | 全量后端单元/回归测试 + 前端单测 + 台账校验 | `evaluation/run-all.ps1`（默认） |
| L3 集成测试 | 每次合并代码 / 需要真实 MySQL 时 | 运行器自动拉起隔离环境（MySQL 23316 + 后端 18088 + 库 `qihang_erp_test`）：MySQL 集成测试 + 全链路 E2E + 经营分析 E2E + AI 评测离线层 + 监控冒烟，结束后自动停止 | `evaluation/run-all.ps1 -Level L3`（本地无需手动启动后端/MySQL） |
| L4 压力测试 | 每晚 / 发布前 | 自动隔离环境：并发压测 + 订单分页基准（默认 100 万行；校验 `(order_time,id)` 索引、`EXPLAIN ANALYZE` 无 filesort、同页比对全完成、P95 阈值、清理退出码与残留复验为 0） | `evaluation/run-all.ps1 -Level L4`（可加 `-BenchRows 200000` 快速跑） |
| L5 AI 评测 | 模型、提示词或工具更新后 | 自动隔离环境：AI 离线评测 + 可选 `-Online` 真实模型在线评测；单条 `-Bug -Online` 仅按登记题号传 `-OnlineCaseIds` | `evaluation/run-all.ps1 -Level L5 -Online` |
| SELF 框架自测 | 修改回归框架/护栏/锁/前端测试入口/CI 后必跑（CI `regression-selftest`） | 护栏矩阵、脱敏、JUnit/前端 XML 状态判定、两把锁、fixture 脚本失败仍 PASS/前端全跳过/命令缺失/启动失败清理/并发串行 | `evaluation/run-all.ps1 -Level SELF` |
| ALL | 本地发布前/手动 | 依次 L1→L5，任一级失败即停 | `evaluation/run-all.ps1 -Level ALL -Online` |

> 本地 L3~L5 与需要运行时的 `-Bug` 都会自动调用 `evaluation/regression/test-env.ps1`：使用独立 MySQL `127.0.0.1:23316`、独立后端 `127.0.0.1:18088`、独立测试库（每次重建）和 Redis DB 15；默认结束后停止（`-KeepTestEnv` 可保留，手动停止用 `pwsh -File evaluation/regression/test-env.ps1 -Action Stop`）。脚本入口的 `test-guard.ps1` 永远拒绝本地 3306、非 `_test/_ci/_e2e/_regression` 库名和 8088 后端，`AI_ERP_ISOLATED_TEST_ENV=1` 不能绕过；Java 集成测试经 `TestDbUrlGuard` 做同类校验。未执行测试、全部跳过、命令缺失、构建异常或必要脚本步骤失败一律记为 `FAIL/SKIP/PARTIAL/NOT_RUN`，不会产生假 `PASS`；单条 `-Bug` 统一 `try/finally` 停止环境，启动半途失败也会清理。

本地 Git hooks 已通过 `evaluation/regression/install-hooks.ps1` 安装（`core.hooksPath=.githooks`）：`pre-commit` 自动跑 L1，`pre-push` 自动跑 L2。CI（`.github/workflows/ci.yml`）在 push/PR 自动跑 L1、回归框架自测（`regression-selftest`）、L2（含 MySQL 集成）、L3（E2E + AI 评测离线）、前端、数仓；`nightly-regression.yml` 每晚跑 L4 与 L5（在线评测需要仓库 Secret `SILICONFLOW_API_KEY`）。

## 5. 如何登记一条新 Bug

编辑 `docs/regression/bug-registry.json`，在 `bugs` 数组追加：

```json
{
  "id": "BUG-071",
  "module": "库存/采购/工作台",
  "title": "一句话描述问题",
  "symptom": "用户可见/接口可见的错误现象",
  "trigger": "什么操作/数据条件会复现",
  "fixCommit": "修复提交的短 hash（未提交时写 working-tree，提交后补全）",
  "fixedAt": "2026-12-20",
  "level": "L1",
  "checks": [
    { "type": "junit", "class": "com.aierp.erp.operations.OperationsTest", "method": "新增的测试方法" },
    { "type": "script", "script": "evaluation/e2e-closure.ps1", "name": "脚本中断言名" }
  ],
  "notes": "可选备注"
}
```

`checks` 支持的引用类型（`verify-registry.ps1` 会逐一验证真实存在）：

| type | 字段 | 说明 |
|---|---|---|
| `junit` | `class`（全限定类名）、`method` | 后端 `@Test` 方法；`level=L1` 时类必须在 `evaluation/regression/levels.json` 的 `l1JunitClasses` 中 |
| `script` | `script`（相对仓库根）、`name`（断言名片段） | PowerShell 脚本中 `Check` 行的静态片段 |
| `frontend` | `file`、`name` | `vue3/tests/` 中的 `test('...')` 名称 |
| `eval-case` | `id` | `evaluation/ai-eval-set.json` 的在线评测题号 |
| `hygiene` | `id` | `evaluation/regression/hygiene-check.ps1` 中的检查项（H-01…） |
| `file-contains` | `file`、`text` | 静态防回归护栏：某文件必须包含的关键片段 |

`level` 取最早能执行到其验证的级别（有 L1 名单内的 JUnit / 前端 / 卫生 / 静态片段 → `L1`；只在 MySQL 集成测试 → `L3`；只在并发/分页脚本 → `L4`；只在线评测 → `L5`）。

登记后依次执行：

```powershell
pwsh -NoProfile -File evaluation/regression/render-registry.ps1
pwsh -NoProfile -File evaluation/regression/verify-registry.ps1
pwsh -NoProfile -File evaluation/run-all.ps1 -Bug BUG-071
```

## 6. 提交与协作约定

- 修复提交用 `fix:` / `fix(scope):` 前缀，建议在提交正文写 `Bug: BUG-XXX`，方便追溯。
- 新功能如果修复了边界问题、拒绝对抗性输入或调整了口径，同样登记为 `BUG-XXX`（历史踩坑记录不限于线上故障）。
- 测试代码、测试数据生成脚本、`docs/regression/` 台账必须纳入 Git 版本管理；`evaluation/results/regression-*/` 本地运行报告不强制入库。
- 接手任务前先读本文件与 `docs/regression/bug-registry.md`，了解历史坑；改完代码必须执行 L1；提交/推送由 hooks 自动跑 L1/L2。