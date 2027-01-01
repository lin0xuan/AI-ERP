# AI ERP 历史 Bug 总台账

> 本文件由 `evaluation/regression/render-registry.ps1` 根据 `docs/regression/bug-registry.json` 自动生成，请勿手工编辑。
> 新增/修改 Bug 登记后运行：`pwsh -NoProfile -File evaluation/regression/render-registry.ps1`

> 数据更新：2027-01-01 ｜ 共 **128** 条（L1=118、L3=7、L4=1、L5=2） ｜ 登记断言 **497** 条

## 分级与触发

| 级别 | 名称 | 触发时机 | 测试内容 |
|---|---|---|---|
| L1 | 快速测试 | 每次修改代码（本地 pre-commit / AI 改完即跑） | Bug 库引用校验、仓库卫生检查、核心逻辑与参数边界（L1 测试类子集 + 前端单测） |
| L2 | 回归测试 | 每次提交代码（pre-push / PR） | 全量后端单元/回归测试（含 H2 内存回归）+ 前端单测 + 台账校验 |
| L3 | 集成测试 | 每次合并代码 / 需要真实 MySQL 时 | 全链路 E2E 闭环、经营分析 E2E、AI 评测离线层、监控冒烟（+ 可选 MySQL 集成测试） |
| L4 | 压力测试 | 每晚或发布前 | 并发压测（100 并发）、订单分页基准（百万行级，可调） |
| L5 | AI 评测 | 模型、提示词或工具更新后 | AI 离线评测 + 在线模型评测（-Online） |

统一入口：`pwsh -NoProfile -File evaluation/run-all.ps1`（默认 L2 本地全量）；分级：`evaluation/regression/run-regression.ps1 -Level L1..L5`；单条 Bug：`-Bug BUG-001`。

## 台账

| 编号 | 模块 | 历史踩坑记录 | 触发条件 | 修复提交 | 级别 | 对应测试 / 验证 | 状态 |
|---|---|---|---|---|---|---|---|
| BUG-001 | 库存/采购/工作台 | 并发出库超卖、库存变成负数 | 多张已审批出库单同时 post 同一库存行，库存校验与扣减不在同一把行锁内。 | `55a166c` (2026-12-17) | L1 | OperationsTest.java；concurrency-stress.ps1（4）；e2e-closure.ps1 | 已覆盖 |
| BUG-002 | 库存/采购/工作台 | 同一出库单并发或重复过账，库存被扣多次 | 同一出库单并发 post；未校验 ef_document.version 乐观锁或缺少状态机校验。 | `55a166c` (2026-12-17) | L1 | OperationsTest.java；concurrency-stress.ps1（4） | 已覆盖 |
| BUG-003 | 库存/采购/工作台 | 同一采购单重复收货，库存被重复入库 | 对同一采购单重复执行 receive（旧 version / 超过 remaining / 并发 100 次）。 | `55a166c` (2026-12-17) | L1 | OperationsTest.java；e2e-closure.ps1（4）；concurrency-stress.ps1（2） | 已覆盖 |
| BUG-004 | 库存/采购/工作台 | 同一 requestKey 并发建草稿，落多张单或 HTTP 500 | 同一幂等键 requestKey 并发调用创建草稿接口。 | `55a166c` (2026-12-17) | L4 | concurrency-stress.ps1（4） | 已覆盖 |
| BUG-005 | 库存/采购/工作台 | 取消已记账单据未恢复库存与成本（需反向流水留痕） | 对已过账单据执行 cancel；调拨取消需同时恢复转出与转入两侧。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（2）；e2e-closure.ps1（3） | 已覆盖 |
| BUG-006 | 库存/采购/工作台 | 库存不足或过账失败未回滚，残留流水/单据状态 | 库存不足 999 件时 post；采购单创建过程中抛异常。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（2）；e2e-closure.ps1（3） | 已覆盖 |
| BUG-007 | 库存/采购/工作台 | 移动加权成本与分批收货运费分摊金额精度异常 | 多次入库后出库、取消；采购单 3 件 30 元 + 运费 0.01 分 3 次收货。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（3）；e2e-closure.ps1（2） | 已覆盖 |
| BUG-008 | 库存/采购/工作台 | 未知成本被当作 0 成本，且可反向取消已有后续流转的单据 | 对没有期初成本的库存做 legacy 入库/出库，随后尝试 reverse。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（2） | 已覆盖 |
| BUG-009 | 库存/采购/工作台 | 同一幂等键不同业务意图（数量/成本变化）被静默吞掉 | 先以 key=same 入库 2 件 @12，再以同 key 提交 3 件或 @15。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java | 已覆盖 |
| BUG-010 | 库存/采购/工作台 | 外部直接修改库存数量后账实不一致未被发现 | 绕过业务入口直接改 o_goods_inventory，再调用库存移动。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java | 已覆盖 |
| BUG-011 | 库存/采购/工作台 | 审批流漏洞：自审批、旧版本重复过账、二级审批同人、策略被事后篡改 | maker 自行 approve；用旧 version 再 post；同一 approver 连续两级；提交后修改审批策略。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（2）；e2e-closure.ps1 | 已覆盖 |
| BUG-012 | 库存/采购/工作台 | 补货建议未按提前期/箱规计算，重复生成草稿 | 保存补货规则后查询建议并连续两次 replenish。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java | 已覆盖 |
| BUG-013 | 库存/采购/工作台 | 自定义字段与主数据扩展缺少服务端校验/版本/审计 | 保存必填字段后不填值建单；普通用户写字段定义；提交不合法选项与旧版本。 | `fbee608` (2026-11-22) | L1 | OperationsTest.java（2） | 已覆盖 |
| BUG-014 | 数据中台/库存 | MySQL tinyint(1) 被 Connector/J 映射为 Boolean，真实库上同步/采购收货失败 | 真实 MySQL 8.4 下读取 is_delete / status 等 tinyint(1) 列后直接 new BigDecimal / (Number) 强转。 | `2b241dc` (2026-12-17) | L1 | DataCenterServiceTest.java；OperationsTest.java | 已覆盖 |
| BUG-015 | AI 数据权限 | AI 旧业务查询工具缺少行级数据范围，无授权用户可读全表 | 普通账号（只有 erp:operations:read）调用旧业务 Tool；或撤销授权后仍可读。 | `c8c8116` (2026-12-17) | L1 | OperationsTest.java（2）；ai-eval.ps1（2） | 已覆盖 |
| BUG-016 | AI 数据权限 | 店铺/仓库主表授权未按主键 id 精确匹配，单店授权看到同商户其它店 | 授权 (merchant=10, shop=1, warehouse=-1) 或 (10,1,102) 后按主键过滤 o_shop / erp_warehouse。 | `5697607` (2026-12-17) | L1 | OperationsTest.java | 已覆盖 |
| BUG-017 | AI 数据权限 | scoped 账号可访问全域中台/经营分析接口，reader 可管理同步、匿名可读 | e2e_approver（仓库10 授权）访问 /data-center/*、/insight/*；无授权账号 ai_eval_outsider 访问中台；reader 角色访问同步接口。 | `c8c8116` (2026-12-17) | L1 | DataCenterServiceTest.java（2）；DataCenterAnalyticsTest.java；InsightFlowTest.java；ai-eval.ps1（4） | 已覆盖 |
| BUG-018 | 数据中台 | 重复同步重复计数，历史快照被改写 | 同一批源数据多次 synchronize；同步后再发生退款；用旧批次查询指标。 | `fbee608` (2026-11-22) | L1 | DataCenterServiceTest.java；e2e-closure.ps1（2） | 已覆盖 |
| BUG-019 | 数据中台 | 迟到退款未回算原支付日 cohort，增量同步边界不正确 | 订单支付日 DAY 与 DAY+1 各有订单，之后给 DAY 的订单补一笔成功退款再同步。 | `dcdf64d` (2026-12-18) | L1 | DataCenterServiceTest.java（2）；e2e-closure.ps1（2） | 已覆盖 |
| BUG-020 | 数据中台 | 孤儿退款/先到的明细在订单到达后回填关联时主键冲突 | 先写入关联不到订单的退款/明细，再同步对应订单。 | `d2f3fe0` (2026-12-19) | L1 | DataCenterServiceTest.java | 已覆盖 |
| BUG-021 | 数据中台 | 订单业务键大小写/尾空格被误判为重复记录 | 源表存在 'AB' 与 'ab' / 'AB ' 等订单号；增量子表查询与 cohort 关联。 | `d2f3fe0` (2026-12-19) | L1 | DataCenterServiceTest.java（4） | 已覆盖 |
| BUG-022 | 数据中台 | 重复/变更业务键时增量结果与全量不一致、快照被污染 | 源表出现重复/修正/重编号记录后继续走增量同步。 | `d2f3fe0` (2026-12-19) | L1 | DataCenterServiceTest.java（8） | 已覆盖 |
| BUG-023 | 数据中台 | 重复/歧义订单被任意选取一条而不是隔离 | 源表插入同业务键但金额/字段不同的两条记录并同步。 | `5d8ba54` (2026-12-18) | L1 | DataCenterServiceTest.java | 已覆盖 |
| BUG-024 | 数据中台 | 库存编码变化未回退全量、旧版错误快照升级后未自动修复 | 修改库存编码后增量同步；升级前存在旧版错误快照的库升级后再次同步。 | `d2f3fe0` (2026-12-19) | L1 | DataCenterServiceTest.java（3） | 已覆盖 |
| BUG-025 | 数据中台 | 水位与上海日界线依赖 JVM 默认时区，UTC 机器上错一天 | 分别在 -Duser.timezone=UTC 与 Asia/Shanghai 下执行水位与日期边界计算。 | `4286c78` (2026-12-18) | L1 | DataCenterServiceTest.java（3） | 已覆盖 |
| BUG-026 | 数据中台 | 同步失败后旧快照被破坏或失败原因未记录 | 同步事务中注入异常后再次读取当前快照与 dc_job。 | `fbee608` (2026-11-22) | L1 | DataCenterServiceTest.java | 已覆盖 |
| BUG-027 | 数据中台 | 主数据映射变更污染历史快照或不生效/无审计 | 同步一批数据后修改 dc_mapping 再同步。 | `fbee608` (2026-11-22) | L1 | DataCenterServiceTest.java（2） | 已覆盖 |
| BUG-028 | 数据中台 | 重复退款双倍扣减、超额退款不可见、店铺同名单号串数据 | 同商户两个店铺写相同 order_id；重复退款记录 / 超额退款。 | `fbee608` (2026-11-22) | L1 | DataCenterServiceTest.java（2） | 已覆盖 |
| BUG-029 | 数据中台 | 非法日期/金额/未支付订单污染指标，跨境/缺身份记录被聚合为 CNY | 源表插入 malformed date / 负数 / 未支付 / 非 CNY / 币种为空记录后同步。 | `fbee608` (2026-11-22) | L1 | DataCenterServiceTest.java（3） | 已覆盖 |
| BUG-030 | 数据中台 | 元数据 ensureColumns 缺列检测漏判（其它库/大小写敏感实例已有同名列） | 多 schema 或 lower_case_table_names=0 的 MySQL 下执行 initialize。 | `fbee608` (2026-11-22) | L3 | DataCenterServiceTest.java（2） | 已覆盖 |
| BUG-031 | 数据中台 | 空快照下口径一致性校验崩溃 / 口径漂移 | 空库运行 ai-eval.ps1 离线层；发生口径改动。 | `2297762` (2026-12-17) | L3 | ai-eval.ps1（4） | 已覆盖 |
| BUG-032 | 订单分页 | 游标分页无过滤条件时 SQL 缺 WHERE，第二页 HTTP 500 | 不带过滤条件连续翻页（第二页起）；篡改/伪造游标。 | `dcdf64d` (2026-12-18) | L1 | OrderCursorTest.java（2）；e2e-closure.ps1（3） | 已覆盖 |
| BUG-033 | 订单分页 | 伪造/篡改游标未被拒绝 | 传入篡改、超长或跨 ID 的游标。 | `dcdf64d` (2026-12-18) | L1 | OrderCursorTest.java；e2e-closure.ps1 | 已覆盖 |
| BUG-034 | 电子面单 | 回收单号未先调平台，或平台拒绝/已发货时仍清本地数据 | 调用 cancelWaybillCode：平台成功、平台拒绝、订单已发货、物流编码缺失四种情况。 | `1c2142b` (2026-12-16) | L1 | PlatformEwaybillControllerTest.java（4） | 已覆盖 |
| BUG-035 | 电子面单 | 并发取号未原子占锁导致重复取号 | 两请求同时 getWaybillCode，原子占锁更新返回 0 行的一方仍继续请求平台。 | `1c2142b` (2026-12-16) | L1 | PlatformEwaybillControllerTest.java（2） | 已覆盖 |
| BUG-036 | 电子面单 | 取号成功后状态变化/落库异常未释放锁并回退平台单号 | commitWaybillCode 返回 false 或抛异常；平台回退成功/失败两种分支。 | `39b63ac` (2026-12-17) | L1 | PlatformEwaybillControllerTest.java（4） | 已覆盖 |
| BUG-037 | 电子面单 | 取号锁归属错误：释放锁用错 token、条件更新不带锁标识 | 平台失败释放锁；并发场景订单状态或 lock token 变化时 commit。 | `39b63ac` (2026-12-17) | L1 | PlatformEwaybillLocalServiceTest.java（3）；PlatformEwaybillControllerTest.java | 已覆盖 |
| BUG-038 | 电子面单 | 面单落库与订单回写不在同一事务，部分成功数据不一致 | 真实事务集成测试：面单 insert 抛异常；锁 token 不匹配。 | `f4f9740` (2026-12-17) | L1 | PlatformEwaybillTransactionIntegrationTest.java（3） | 已覆盖 |
| BUG-039 | 电子面单 | 商品明细查询失败仍占锁/调平台并泄漏异常原文；取号前重复查询明细 | orderItemMapper.selectList 抛异常；正常取号时统计 selectList 调用次数。 | `5fcf797` (2026-12-17) | L1 | PlatformEwaybillControllerTest.java（2） | 已覆盖 |
| BUG-040 | 电子面单 | 批量打印误判：空明细/部分成功/迟到通知被当成整批成功 | printProtocol 解析批量打印响应：明细为空、缺 documentID、重复成功、部分成功、任务ID 不匹配。 | `f4f9740` (2026-12-17) | L1 | printProtocol.test.ts（6） | 已覆盖 |
| BUG-041 | AI/记忆/评测 | 后台记忆整理抢锁，导致用户下一轮对话 HTTP 409 | pending=2 的会话在 60 秒内被后台记忆整理任务选中并持有用户租约。 | `43b4758` (2026-12-17) | L3 | MemoryStoreIntegrationTest.java（2） | 已覆盖 |
| BUG-042 | AI/记忆/评测 | 模型给可选数值参数传空字符串，工具调用 JSON 转换失败 | 工具 inputSchema 中 integer/number/boolean 类型参数收到空白字符串。 | `860167e` (2026-12-17) | L1 | MemoryToolsTest.java | 已覆盖 |
| BUG-043 | AI/记忆/评测 | 店铺排行图表 6 种排序指标的数据字段与单位映射错误 | ChatService.chartForTool 处理 getDataCenterBreakdown 的不同 sortBy 返回。 | `6808a03` (2026-12-17) | L1 | ChatChartTest.java（4） | 已覆盖 |
| BUG-044 | AI/记忆/评测 | 记忆安全：编造引用进入长期记忆、遗忘后被重新提取/摘要归档复活 | 摘要/提取返回不存在的引用；forget/deny 后后台继续整理或压缩；升级旧版锚点。 | `8392d56` (2026-11-19) | L1 | ConversationMemoryTest.java（6） | 已覆盖 |
| BUG-045 | AI/记忆/评测 | 记忆续读/摘要游标/超长锚点异常：超预算被静默丢弃、失败摘要推游标 | 长会话摘要失败/超长 anchor/继续上一主题/无新消息时跑后台提取。 | `8392d56` (2026-11-19) | L1 | ConversationMemoryTest.java（5） | 已覆盖 |
| BUG-046 | AI/记忆/评测 | 记忆租约互斥/旧任务覆盖新知识/遗忘复活/跨用户串数据 | 独立 MySQL 集成测试：租约释放、迟到 job、forget/deny 写路径、服务重建。 | `8392d56` (2026-11-19) | L3 | MemoryStoreIntegrationTest.java（6） | 已覆盖 |
| BUG-047 | AI/记忆/评测 | 同轮工具结果缓存跨权限串数据 / 参数顺序不同重复调用 | ToolResultCache 以相同参数、不同 ToolDataScope 调用；参数顺序不同；过期条目。 | `dcdf64d` (2026-12-18) | L1 | ToolResultCacheTest.java（4） | 已覆盖 |
| BUG-048 | AI/记忆/评测 | 大工具结果分页返回时丢失数字或截断 | 工具返回超过单页限制的长结果，连续分页读取。 | `8392d56` (2026-11-19) | L1 | MemoryToolsTest.java | 已覆盖 |
| BUG-049 | AI/记忆/评测 | AI 简报叙事编造数字，未降级为确定性模板 | 模型输出含编造数字；模型超时/空返回。 | `690ba19` (2026-12-19) | L1 | BriefNarrativeServiceTest.java（4） | 已覆盖 |
| BUG-050 | AI/记忆/评测 | AI 延迟追踪未持久化/跨用户可见，库存列表被误当业务链接 | SSE timing 事件与 ai_trace_run 落库；跨用户查询 trace。 | `dcdf64d` (2026-12-18) | L1 | AiTraceServiceTest.java（3） | 已覆盖 |
| BUG-051 | AI/记忆/评测 | 新增补货工具抢占旧工具路由（W02/T07 在线评测失败） | 真实模型在线评测 W02/T07 题。 | `690ba19` (2026-12-19) | L5 | 评测题 W02；评测题 T07 | 已覆盖 |
| BUG-052 | AI/记忆/评测 | 支付为 0 时退款率空值被说成 0 / 未说明无值 | 在线评测 T03（指定区间）遇到空退款率。 | `5d9e2db` (2026-12-17) | L5 | 评测题 T03；ai-eval.ps1 静态片段 | 已覆盖 |
| BUG-053 | AI/记忆/评测 | 评测数值校验假阴性：全文数字匹配，错位数字也能通过 | ai-eval 离线反例自测构造数值互换/仅堆数字/表格列错位回答。 | `06eda9e` (2026-12-17) | L3 | ai-eval.ps1（6） | 已覆盖 |
| BUG-054 | AI 经营分析（Insight） | 决策唯一键未区分店铺，scoped 与全域决策互相覆盖状态 | 先全域生成简报，再按 shop=1:1 生成；或反之。 | `60f86e0` (2026-12-19) | L1 | InsightRegressionTest.java | 已覆盖 |
| BUG-055 | AI 经营分析（Insight） | 旧版决策键数据迁移/新旧键冲突导致重复记录或阻断后续建议 | 表中存在旧版 suggestion_key、店铺决策先于全域决策生成等场景。 | `a167ad2` (2026-12-19) | L1 | InsightRegressionTest.java（3） | 已覆盖 |
| BUG-056 | AI 经营分析（Insight） | 积压回看判定错误：库存只降一点就认为改善 | 积压建议回看；库存从 700 天降到 100 天（仍 >60 天）。 | `60f86e0` (2026-12-19) | L1 | InsightRegressionTest.java | 已覆盖 |
| BUG-057 | AI 经营分析（Insight） | 采纳前就开始算回看窗口，采纳后立刻被判定效果 | 建议生成后延迟多日才采纳，再触发回看。 | `d83a4bb` (2026-12-19) | L1 | InsightRegressionTest.java | 已覆盖 |
| BUG-058 | AI 经营分析（Insight） | 指定历史批次的查询回退到最新批次 | 请求一个不存在/已归档的 batchId。 | `60f86e0` (2026-12-19) | L1 | InsightRegressionTest.java | 已覆盖 |
| BUG-059 | AI 经营分析（Insight） | 补货预测口径：最小起订量/箱规、在途采购、店铺规则、缺数据源 | 配置 reorder 规则与审批中采购单、在途采购单；分店铺规则；缺少历史销量列。 | `d83a4bb` (2026-12-19) | L1 | InsightRegressionTest.java（4） | 已覆盖 |
| BUG-060 | AI 经营分析（Insight） | 经营分析 SSE 广播与站内通知未按权限过滤 | 无权限账号登录后监听 SSE / 查询通知 / 单条已读 / 全部已读。 | `60f86e0` (2026-12-19) | L1 | InsightRegressionTest.java；e2e-insight.ps1（5） | 已覆盖 |
| BUG-061 | AI 经营分析（Insight） | 归因不闭合：Δ净销售额 ≠ 当期-基期 ≠ Δ支付金额 − Δ成功退款 | 生成周期对比归因，分别按店铺/SKU/退款率结构拆解。 | `690ba19` (2026-12-19) | L1 | AttributionServiceTest.java（3）；e2e-insight.ps1（2） | 已覆盖 |
| BUG-062 | AI 经营分析（Insight） | 经营简报核心指标/退款率/客单价与数据中台不一致 | 生成每日经营简报并与同 batch 中台指标对照。 | `690ba19` (2026-12-19) | L1 | BusinessBriefServiceTest.java（3）；e2e-insight.ps1（2） | 已覆盖 |
| BUG-063 | AI 经营分析（Insight） | 简报生成不幂等/通知重复推送、决策状态机非法流转、回看判定缺失 | 同一天重复 generate；重复 adopt/reject；无新快照强制回看；恢复期新快照回看；重复回看。 | `690ba19` (2026-12-19) | L1 | InsightFlowTest.java（4）；e2e-insight.ps1（6） | 已覆盖 |
| BUG-064 | AI 经营分析（Insight） | T07 缺货回答校验过松：窗口错/否认缺货/漏 SKU/等级错/并列天数对调仍通过 | ai-eval.ps1 离线反例自测（3c 段）与 T07 在线题。 | `a167ad2` (2026-12-19) | L3 | 评测题 T07；ai-eval.ps1（8） | 已覆盖 |
| BUG-065 | 运维/仓库卫生 | 健康检查接口被 JWT 过滤器拦截返回 401 | 不带 Authorization 头访问健康检查路径。 | `dcdf64d` (2026-12-18) | L1 | JwtAnonymousPathsTest.java（2）；monitor.ps1 | 已覆盖 |
| BUG-066 | 运维/仓库卫生 | 健康检查异常降级判断错误或泄漏 Redis 连接串 | Mock 依赖状态：DB job 过期/失败、Redis PONG/抛异常。 | `dcdf64d` (2026-12-18) | L1 | OpsHealthServiceTest.java（3） | 已覆盖 |
| BUG-067 | 运维/仓库卫生 | 仓库残留明文凭据（京东云打印调试 URL、拼多多/抖店 Token 示例注释） | git tracked 文本文件中出现 pk-/sk- 私有 key、UUID 形式 token 或长 token 字面量。 | `61b6bd4` (2026-12-20) | L1 | 卫生检查 H-01；Token.java 静态片段 | 已覆盖 |
| BUG-068 | 运维/仓库卫生 | docker-compose 漏挂数据库迁移（系统配置菜单缺失） | 对比 docs/migrations/*.sql 与 docker-compose.yml 的 volumes 挂载。 | `2b241dc` (2026-12-17) | L1 | 卫生检查 H-02 | 已覆盖 |
| BUG-069 | 运维/仓库卫生 | 数仓脚本硬编码旧项目绝对路径，仓库移动后运行失败 | 仓库移动/拷贝到其他目录后运行 warehouse/rt/start_rt.ps1 或 etl 脚本。 | `789444b` (2026-12-17) | L1 | 卫生检查 H-03 | 已覆盖 |
| BUG-070 | 运维/仓库卫生 | 运营测试每个方法新建 TCP 连接，本地端口耗尽 | 无 MySQL 测试库 env（H2）或本地重复跑 OperationsTest。 | `d9a769d` (2026-12-18) | L1 | OperationsTest.java 静态片段（2） | 已覆盖 |
| BUG-071 | AI 经营分析（Insight） | T07 误判排除名单、剩余库存、未来缺货风险及日期归属 | 两种库存工具返回相同风险 SKU 时，对同一组回答分别执行 3c 正反例自测。 | `48399e3` (2026-12-20) | L3 | ai-eval.ps1；评测题 T07 | 已覆盖 |
| BUG-072 | 订单 | 订单列表分页忽略 PageQuery 排序条件（orderByColumn 未写入 SQL） | PageQuery 传入 orderByColumn=order_time,id、isAsc=desc 并走 MyBatis-Plus 分页拦截器时。 | `a6a5daf` (2026-12-20) | L1 | MyBatisPaginationInterceptorTest.java（9） | 已覆盖 |
| BUG-073 | 订单/售后 | 平台拉单子项 refund_status 落 NULL 触发拆箱 NPE、缺确定性子单号与跨店子单串改（H-01） | 平台拉单写入 oms_shop_order_item/o_order_item 时子单 refund_status 为 NULL，或两店铺存在相同 orderId/subOrderId。 | `75098a2` (2026-12-31) | L1 | ShopRefundStateMachineIntegrationTest.java（2）；PlatformRefundMappingContractTest.java；20261231_refund_status_default.sql 静态片段；docker-compose.yml 静态片段 | 已覆盖 |
| BUG-074 | 售后 | 平台售后 oms_shop_refund 14 个 NOT NULL 列缺失导致 INSERT 必败与拉取假成功推进水位（H-05） | 平台售后报文缺子单/商品关联字段或金额字段为 null，或保存成功但 ERP 汇聚返回非 0 code。 | `75098a2` (2026-12-31) | L1 | ShopRefundStateMachineIntegrationTest.java（2）；PlatformRefundMappingContractTest.java（2） | 已覆盖 |
| BUG-075 | 售后 | 七大平台售后状态码/类型码未映射标准域与 statusCode/statusName/refundStatus/subOrderId 缺失（MH-01） | PDD/TAO/JD/DOU/WEI/KWAI/XHS 拉取售后调用各自 toRefund/xxxRefund 转换器时。 | `75098a2` (2026-12-31) | L1 | PlatformRefundMappingContractTest.java（7） | 已覆盖 |
| BUG-076 | 订单/售后 | 售后汇聚误关主单、售后关闭子单不回退、关闭码 11/13 混用与订单同步假成功（H-06） | ShopRefundIngress 或 ShopOrderMessageWork 同步售后/订单到 o_refund、o_order_item、o_order_stocking、o_order 时。 | `75098a2` (2026-12-31) | L1 | ShopRefundStateMachineIntegrationTest.java（3）；ShopRefundIngress.java 静态片段 | 已覆盖 |
| BUG-077 | 售后 | 手动添加售后 addRefund 拆箱 NPE、跨店错列更新 o_order_item 且不同步 ERP o_refund（M-04） | ShopRefundController /addRefund 对平台订单子项发起手动售后时。 | `75098a2` (2026-12-31) | L1 | ShopRefundStateMachineIntegrationTest.java（2） | 已覆盖 |
| BUG-078 | 售后 | oms_shop_refund 双时间列混写哨兵值 update_time=0 与 update_on=NULL（L-08） | saveRefund 插入分支与 addRefund 写 oms_shop_refund 时间字段时。 | `75098a2` (2026-12-31) | L1 | ShopRefundStateMachineIntegrationTest.java；ShopRefundServiceImpl.java 静态片段 | 已覆盖 |
| BUG-079 | 售后 | 6 个未接线平台专属死 *RefundIngress 与 ORefundService 死声明滞留容器及枚举 CANCEL 码错写 COMPLETE（7.1） | 后续开发者误将活链路接到旧平台专属 Ingress 或调用 EnumShopOrderStatus.getStatus(code) 时。 | `75098a2` (2026-12-31) | L1 | PlatformRefundMappingContractTest.java；PlatformRefundStatusMapper.java 静态片段 | 已覆盖 |
| BUG-080 | 安全-方法级鉴权 | 业务控制器大面积缺失 @PreAuthorize 导致任意登录用户可越权出入库/手动发货/改绑SKU/删店铺商品/改售后，且无静态门禁兜底（H-03 A面） | 持有任意有效普通后台账号Token直接调用出入库、手动发货、SKU改绑、售后处理、店铺商品删除等未加注解的接口。 | `11019ab` (2026-12-31) | L1 | ControllerSecurityGateTest.java（4） | 已覆盖 |
| BUG-081 | 安全-权限树 | 69个接口与大量前端 v-hasPermi 权限码在 sys_menu 树中不存在F节点，角色权限树无勾选项导致非超管恒403/按钮消失（H-03 B面） | 非超管角色访问带@PreAuthorize但权限码未入树的接口（如system:role:*、goods:goods:*）或管理员试图在角色管理中授权。 | `11019ab` (2026-12-31) | L1 | ControllerSecurityGateTest.java；NonAdminAuthorizationMatrixTest.java（3）；docker-compose.yml 静态片段；20261231_permission_f_nodes.sql 静态片段 | 已覆盖 |
| BUG-082 | 安全-密钥与上传保护 | SysOpenAuth全类无鉴权且明文返回AppSecret、edit批量赋值可篡改密钥与白名单；ShopPlatform泄露appSecret且掩码会覆盖真密钥（H-03关联密钥泄露） | 普通登录账号调用 /api/sys-api/openAuth/* 或 /api/oms-api/shop/platform* 读取或覆盖密钥配置。 | `11019ab` (2026-12-31) | L1 | SysOpenAuthSecurityTest.java（5）；ShopPlatformSecretSecurityTest.java（3）；ImageUploadController.java 静态片段 | 已覆盖 |
| BUG-083 | 安全-认证入口与白名单 | AuthenticationExceptionHandler返回HTTP 200且body code=500并透内部异常消息；JWT过滤器与Security白名单不一致且endsWith后缀放行；CI/Nightly探活依赖错误200（M-03） | 请求落在JWT跳过名单但不在permitAll的HTTP方法/路径组合，或CI/Nightly在修好401后执行健康探活。 | `11019ab` (2026-12-31) | L1 | SecurityEntryPointAndTokenTest.java（2）；JwtAnonymousPathsTest.java（4）；ci.yml 静态片段；nightly-regression.yml 静态片段 | 已覆盖 |
| BUG-084 | 安全-CORS跨域 | CORS配置 allowedOriginPattern(*) 且 allowCredentials=true、方法与请求头全通配（L-04①） | 跨域请求来自非受信站点Origin，或结合URL token等方式进行跨域凭证读取。 | `11019ab` (2026-12-31) | L1 | SecurityEntryPointAndTokenTest.java；application.yml 静态片段 | 已覆盖 |
| BUG-085 | 安全-403响应与前端拦截 | 未配置AccessDeniedHandler导致403走容器/error非AjaxResult结构，前端只弹英文Request failed with status code 403且并发401重复弹窗未捕获取消（L-04②） | 已登录但无权限用户调用受@PreAuthorize保护的接口，或会话过期时页面并发发出多个请求。 | `11019ab` (2026-12-31) | L1 | SecurityEntryPointAndTokenTest.java；httpError.test.ts（4）；SecurityConfig.java 静态片段 | 已覆盖 |
| BUG-086 | 安全-Token解析 | TokenService用全局replace去Bearer前缀、放行裸Token请求头且token.header配置项被注释成僵尸配置（L-05） | 运维配置token.header自定义请求头、客户端漏写Bearer前缀发送裸Token，或Token字符串内部包含Bearer子串。 | `11019ab` (2026-12-31) | L1 | SecurityEntryPointAndTokenTest.java（3）；TokenService.java 静态片段 | 已覆盖 |
| BUG-087 | 回归测试框架 | 分页基准 bad-hasmore 自测 fixture 恒写 hasMore=false 导致末页恰好满足期望、随机深分页约25%概率假失败 | Rows=1000、DeepSamples=3 时，深分页随机页号取自 90..100，末页第100页真实 hasMore 即为 false，fixture bad-hasmore 也恒返回 false 使末页 hasMore 与 nextCursor 恰好正确且 ID 与独立 SQL 一致，3 次随机抽样命中末页概率约 24.85%。 | `11019ab` (2026-12-31) | L1 | selftest-runner.ps1 静态片段 | 已覆盖 |
| BUG-088 | 系统菜单与前端路由（H-02） | 动态路由 name 取末段 capitalize 致同名末段菜单（Config/Overview）冲突互顶、嵌套路由 name 丢失或空串、标签页串页与目标页 404 | seed dump 72 条菜单 + 4 个菜单迁移共 ≥70 个 M/C 菜单同树加载时，末段 path 同名（config、overview）即触发路由名碰撞与相互覆盖。 | `0483456` (2026-12-31) | L1 | SysMenuRouteNameTest.java（3）；uiRouteAndFormatGates.test.ts（2）；SysMenuServiceImpl.java 静态片段 | 已覆盖 |
| BUG-089 | 采购与入库时间契约（H-04） | 采购裸 LocalDateTime 字段无 Jackson 格式兼容致空格/纯日期入参 HTTP 400、UTC toISOString 默认日期跨日偏移、确认入库跳转不存在页面 | 接口调用方或前端表单传空格分隔日期时间或纯日期字符串；UTC+8 凌晨时段打开入库/采购页；确认入库成功后点击跳转。 | `0483456` (2026-12-31) | L1 | JacksonLocalDateTimeConfigTest.java（5）；PurchaseDateAndTimeRangeHttpTest.java（4）；uiRouteAndFormatGates.test.ts（2） | 已覆盖 |
| BUG-090 | 隐藏权限路由与角色分配入口（MH-02） | dynamicRoutes 未接入权限路由生成、用户列表“分配角色”handleAuthRole 仅写 TODO、选择用户 /select 无显式子路由致入口断链或全员可达 | 点击用户管理行内分配角色按钮、访问 /system/user-auth/role/:id、/system/role-auth/user/:roleId 及其 /select、/system/dict-data/index/:dictId。 | `0483456` (2026-12-31) | L1 | uiRouteAndFormatGates.test.ts（3）；dynamicRoutes.ts 静态片段；index.vue 静态片段 | 已覆盖 |
| BUG-091 | 日期控件格式规范（MH-03） | el-date-picker value-format 使用小写 yyyy/dd（dayjs 非日期 token）致提交字面值或错误日期字符串 | 供应商、采购订单创建/详情/列表、采购发货/入库单、参数配置、字典、角色页面任意日期选择控件选值或清空后重选。 | `0483456` (2026-12-31) | L1 | uiRouteAndFormatGates.test.ts；index.vue 静态片段；list.vue 静态片段 | 已覆盖 |
| BUG-092 | 参数/字典/角色时间筛选（MH-04） | 参数配置用 addDateRange 传 params[beginTime] 而 SysConfig 只有顶层 beginTime/endTime 致筛选完全失效；字典/角色 XML 列上套 date_format 致索引失效 | 参数配置列表选择日期范围点击搜索；字典类型或角色列表按创建时间范围过滤。 | `0483456` (2026-12-31) | L1 | PurchaseDateAndTimeRangeHttpTest.java；uiRouteAndFormatGates.test.ts；SysDictTypeMapper.xml 静态片段；SysRoleMapper.xml 静态片段 | 已覆盖 |
| BUG-093 | 店铺授权与拉单提示（MH-05） | 手动添加订单跳不存在 /shop/shop_order_create、1401 判断在 axios 拦截器之后成不可达死代码且确认后跳死链 /shop/list、原生 JSON.stringify 弹窗、confirm 并发重复弹窗 | 店铺订单页点击手动添加、点击拉取订单遇到平台 token 过期（code=1401）、商品资料页点击拉取、售后页拉取。 | `0483456` (2026-12-31) | L1 | uiRouteAndFormatGates.test.ts（2）；request.ts 静态片段；index.vue 静态片段 | 已覆盖 |
| BUG-094 | 前端孤儿页面清理（L-02） | purchase/order/stock_in.vue 假 setTimeout 入库演戏页（含金重/银重珠宝模板残留）与 goods/product_lib 5 个孤儿页面残留仓库 | 开发者误打开或误路由到孤儿页面 stock_in.vue 点击入库；静态维护时误改孤儿代码。 | `0483456` (2026-12-31) | L1 | uiRouteAndFormatGates.test.ts（2） | 已覆盖 |
| BUG-095 | 前端全仓路由可达性（审计扩展发现） | 链接扫描器新发现额外路由死链：分类属性值跳驼峰 /goods/goods_category/attributeValue 与商品资料 1401 死链 /shop/list | 商品分类页点击属性行“属性值”按钮；商品资料页触发旧版拉取异常分支。 | `0483456` (2026-12-31) | L1 | uiRouteAndFormatGates.test.ts；categoryAttribute.vue 静态片段 | 已覆盖 |
| BUG-096 | 店铺商品 SKU 查询与级联删除（M-05） | skuList 线下回退查不存在表 benshu_stock 并吞 SQL 异常成空分页、shop/type 空指针；删除商品无事务逐条删 SKU 易半删；关联死同步查不存在 benshu_shop | SKU 查询传入不存在 shopId 或 type 为空的店铺、本数线下回退触发；删除带多条 SKU 的店铺商品时某条删除失败或主商品受约束删除失败。 | `102ffa3` (2026-12-31) | L1 | ShopGoodsTransactionAndContractTest.java（4）；ShopGoodsServiceImpl.java 静态片段 | 已覆盖 |
| BUG-097 | 通用分页排序参数解析（M-06） | PageQuery orderByColumn 多于 isAsc 时数组越界 500、isAsc 大小写/空格敏感误报排序参数错误、尾逗号静默复用方向、驼峰列名直拼 SQL Unknown column、非法字符无显式报错 | 分页列表传入多排序列与单方向不符的参数、大写方向 ASC/DESC、尾逗号或驼峰排序字段名（如 createTime）或含非法字符的排序串。 | `102ffa3` (2026-12-31) | L1 | PageQueryOrderTest.java（6）；PageQuery.java 静态片段 | 已覆盖 |
| BUG-098 | 分页拦截器 COUNT 统计与容错（M-07） | 分页 COUNT SQL 用 indexOf(' FROM ') 与 ORDER BY 正则截断致子查询/函数排序 SQL 语法错误或错行数、COUNT 异常被吞成 total=0、GROUP BY 总数错取第一组行数 | 带 SELECT 列表子查询、函数表达式 ORDER BY、GROUP BY 分组分页或含 ? 的 ORDER BY/LIMIT 的分页查询；数据库约束异常导致 COUNT SQL 执行失败时。 | `102ffa3` (2026-12-31) | L1 | MyBatisPaginationCountSqlTest.java（6）；MyBatisPaginationInterceptor.java 静态片段 | 已覆盖 |
| BUG-099 | 批量推送与手动发货假成功（M-10） | push_oms 全败/空 ids 仍返回 code=200 假成功且部分失败也弹绿字、manual_ship.vue 不调后端假发货提示、/refund/pushErp 空壳返回 success() 及前端多个指向不存在后端的死 API 包装 | 推送 OMS 全部失败或传空 ids、点击云仓手动确认发货、调用 /refund/pushErp/{ids} 或误用死 API 包装函数。 | `102ffa3` (2026-12-31) | L1 | PushAndManualShipContractTest.java（3）；shopGoodsAndManualShipGates.test.ts（3）；RefundController.java 静态片段 | 已覆盖 |
| BUG-100 | 商品库 SKU 编辑接口与提示（L-01） | ShopGoodsController.editSku 恒返回未保存死桩、skuUpdate 缺参错报“缺少参数：shopId”、OGoodsSkuServiceImpl.updateSku merchantId 拆箱 NPE 且公共库归属错误文案与主键不存在混淆 | 调用 PUT /sku/edit 或 POST /sku/update 缺 id/id<=0；商户 SKU 的 merchantId 为 null 或引用的 outerErpSkuId 指向私有商户商品。 | `102ffa3` (2026-12-31) | L1 | ShopGoodsTransactionAndContractTest.java（3）；ShopGoodsController.java 静态片段；shopGoodsAndManualShipGates.test.ts | 已覆盖 |
| BUG-101 | 登录安全加固（M-01） | 登录错误提示区分账号是否存在、卡 20 位密码上限、验证码可空 NPE 且默认可关、无 Redis 失败计数锁定与审计、IP 黑名单未接入 | 枚举不存在的用户名与错误密码差异响应、25 位正确密码登录、缺验证码 uuid/code、连续 6 次错误密码、命中 IP 黑名单或读取消息资源失败。 | `7d3de45` (2026-12-31) | L1 | LoginSecurityHardeningTest.java（7）；authAndSseTicketGates.test.ts；LoginAttemptGuard.java 静态片段；20261231_login_security_hardening.sql 静态片段 | 已覆盖 |
| BUG-102 | SSE 一次性短期票据、Token 回退收口与 503 容错（M-02 / L-05 尾巴） | SSE 前端把长期 JWT 拼进 URL ?token= 鉴权且后端 TokenService 读请求参数；JWT Filter 把 DB 瞬时故障误判账号失效注销 token 返 401，残留 printStackTrace | 浏览器 SSE 订阅 URL 携带长期 token 泄露、使用 ?token= 复用 URL 绕过请求头鉴权、Redis 会话有效但 DB 短暂抖动时用户被误注销返回 401、JWT 解析异常打印堆栈。 | `7d3de45` (2026-12-31) | L1 | SseTicketAndFilterSecurityTest.java（6）；SecurityEntryPointAndTokenTest.java；authAndSseTicketGates.test.ts；SseTicketService.java 静态片段；NotifyController.java 静态片段 | 已覆盖 |
| BUG-103 | 全局异常脱敏与 HTTP/业务码语义（L-03） | 缺少统一 GlobalExceptionHandler，Controller 本地 @ExceptionHandler 回显 e.getMessage()（SQL/类名泄露）且把 403 吞成 HTTP 200 | 提交非法参数/格式错误 JSON、访问错误 HTTP 方法、触发 SQL 唯一键约束异常、抛出含 SQL 的未知异常或抛出 AccessDeniedException/AuthenticationException。 | `7d3de45` (2026-12-31) | L1 | GlobalExceptionAndBusinessCodeTest.java（3）；GlobalExceptionHandler.java 静态片段 | 已覆盖 |
| BUG-104 | 业务返回码与 AjaxResult 一致性（L-06） | ResultVoEnum 多组枚举撞码（TokenFail/Exist/SystemException 同码歧义），enums.HttpStatus 参数错/系统错同码，AjaxResult.isError 判断与 getCode/getMsg 不一致 | 前端按 code 数值区分 Token 失效（1402）与店铺授权过期（1401）、已存在数据（1503）与参数/系统错误（1505/1506），或调用 isError/getCode 判断请求结果。 | `7d3de45` (2026-12-31) | L1 | GlobalExceptionAndBusinessCodeTest.java（2）；HttpStatus.java 静态片段；ResultVoEnum.java 静态片段 | 已覆盖 |
| BUG-105 | 调试产物与堆栈/敏感输出清理（L-07） | 仓库根目录误提交调试导出 menus.json，后端多处 printStackTrace/e.getMessage 原文打印或回显敏感调试信息 | 克隆仓库看到根目录 menus.json 调试残留；触发 ServletUtils 渲染 IO 异常、拼多多 OAuth 回调异常或验证码生成 IOException。 | `7d3de45` (2026-12-31) | L1 | GlobalExceptionAndBusinessCodeTest.java；LoginSecurityHardeningTest.java；.gitignore 静态片段；messages_zh_CN.properties 静态片段 | 已覆盖 |
| BUG-106 | 角色数据权限假残留清理（M-08） | 角色管理 dataScope/deptIds 假数据权限与死端点残留：写入 data_scope 列却无数据权限拦截效果，deptTree 依赖空实现误导前端与审计 | 管理员在角色管理配置 dataScope/deptIds 并保存后查询角色详情或部门树，看到 data_scope 已写入和部门回显，误以为数据范围隔离已生效；实际上该权限边界未生效，误导安全审计与多角色部署。 | `cc11b27` (2026-12-31) | L1 | RoleDataScopeResidualCleanupTest.java（2） | 已覆盖 |
| BUG-107 | 调度隔离、推送锁与原子认领重试、AI 预警业务指纹去重（M-09） | 全部 @Scheduled 共用单线程池、SSE 心跳饿死、MessageScheduler 同步阻塞慢 LLM、僵尸 status=3 推送永久卡死、重试无锁无上限导致多实例重复外发、无渠道假成功与 AI 预警重复刷消息 | 配置慢模型/超时 LLM、数据库或 webhook 抖动、两个后端实例并发执行失败推送重试、推送线程中途异常退出、未配置任何启用告警渠道、AI 巡检多轮输出相同指标异常。 | `cc11b27` (2026-12-31) | L1 | SchedulerIsolationAndPushRetryTest.java（5）；20261231_notify_retry_claim.sql 静态片段；RedisTaskLock.java 静态片段 | 已覆盖 |
| BUG-108 | 费用实体列错配与审批/支付并发原子性（7.2） | FmsExpense 实体写 DDL 不存在的 created_time/created_by/updated_time 列导致 CRUD SQL 报错、updateExpense 空列表不清明细、approveExpense/payExpense 丢弃审批人支付人且非原子更新 | 在真实 fms_expense 表（非手写宽松 H2 表）上新增、分页查询、修改或清空费用明细，或 8 线程并发调用 approveExpense/payExpense 审批/支付同一单据。 | `06ec0e5` (2026-12-31) | L1 | FmsExpenseDdlAndStateIntegrationTest.java（3）；FmsExpense.java 静态片段 | 已覆盖 |
| BUG-109 | 售后单实体表映射与 bigint 商户字段（7.3） | ErpSalesAfter 误写 @TableName offline_refund 注释且缺显式表名注解、映射不存在的 shop_type 列、merchantId 用 Integer 溢出 bigint、javadoc 错写 OfflineRefund | 通过 ErpSalesOrderAfterMapper 查询或写入 erp_sales_after（MP 生成含 shop_type 的 SQL）、merchant_id 超过 21.47 亿，或维护人员按错误 javadoc 误判实体对应表。 | `06ec0e5` (2026-12-31) | L1 | SalesAfterMappingAndDeadRefundApiTest.java；ErpSalesAfter.java 静态片段（2） | 已覆盖 |
| BUG-110 | 订单平台优惠死查询链清理（7.4） | OOrderMapper 保留 getTaoOrderDiscount/getJdOrderDiscount 查询不存在表 oms_tao_order_promotion/oms_jd_order_coupon 及无调用方 OOrderService.queryDetailAndCouponById | 任何代码调用 OOrderService.queryDetailAndCouponById 或 OOrderMapper.getTaoOrderDiscount/getJdOrderDiscount。 | `06ec0e5` (2026-12-31) | L1 | SalesAfterMappingAndDeadRefundApiTest.java | 已覆盖 |
| BUG-111 | 库存锁与跨门店调拨生产级状态机和正式 DDL（7.5） | o_goods_inventory_lock/o_goods_inventory_transfer 无正式建表 DDL、锁释放/过期释放非原子或空实现、调拨状态 4/5 撞码且取消不区分状态释放不全 | 在全新数据库（基线导入或 docker-compose 初始化）使用库存锁定或调拨服务，或对同一锁/调拨单并发执行释放、审批、取消操作。 | `06ec0e5` (2026-12-31) | L1 | InventoryLockAndTransferProductionStateTest.java（4）；20261231_inventory_lock_transfer.sql 静态片段；docker-compose.yml 静态片段 | 已覆盖 |
| BUG-112 | 售后孤儿添加链清理、状态注释与 7.1 防回归（7.6 / 7.1） | ORefundService.addSaleOrderAfter 全链无 Controller 映射且无前端有效入口，前端仍导出 404 死链 API，ORefund.status 注释保留废弃 10001 状态码 | 前端或脚本调用 /api/erp-api/refund/addSaleOrderAfter（404），或开发者按过时 javadoc 写入平台原始 10001 状态码污染统一售后状态机。 | `06ec0e5` (2026-12-31) | L1 | SalesAfterMappingAndDeadRefundApiTest.java | 已覆盖 |
| BUG-113 | 孤儿动态调度骨架、未接线 PddOrder 死实体与主源码异常打印清理（7.7） | IPollableService 零实现零调用却由 SchedulingConfiguration 静态持有 ApplicationContext 维护动态刷新，孤儿 PddOrder 无 Mapper/Service，主源码残留可执行 printStackTrace | 代码扫描或误调 SchedulingConfiguration.refresh() 时触发死骨架逻辑与静态上下文耦合；InventorySalesAnalyzer 分析异常或 ExcelUtil 导出异常时堆栈打印到 stdout/stderr 而非 SLF4J 日志文件（无 traceId、难采集）。 | `06ec0e5` (2026-12-31) | L1 | InventoryLockAndTransferProductionStateTest.java | 已覆盖 |
| BUG-114 | 验证码缺省类型处理与生成失败缓存写入顺序（L3 真实环境实测发现） | 未配置 aierp.captcha-type 时 CaptchaController 生成 null 图片先写 Redis 再抛 image==null，导致验证码开启时全部用户无法登录 | 全新数据库导入基线且 sys.account.captchaEnabled=true，而外部 config/application.yml 或环境变量未显式配置 aierp.captcha-type 时，GET /api/sys-api/captchaImage 即失败，登录 100% 不可用（L3 首轮实测 L3-3~L3-6 全部卡死在管理员登录，L3-7 因无数据同步保持 DEGRADED 失败）。配置写成 'CHAR'/' CHAR ' 或未知字符串时同样复现。 | `5740c9d` (2026-12-31) | L1 | CaptchaProductionAvailabilityTest.java（3） | 已覆盖 |
| BUG-115 | Amazon SP-API 客户端路径编码、Token 缓存键碰撞与端点白名单（审计外官方契约核查） | encodePath 将含 / 的 sellerSku 截断为第一段，accessToken 缓存键用 32 位 hashCode 碰撞导致跨卖家串 token，且拒绝官方 Sandbox 端点 | 卖家 SKU 带斜杠（服饰/组合装编码常见）执行库存同步；或同一 clientId 下两个卖家 refreshToken 哈希碰撞（Java 中 'Aa' 与 'BB' 哈希恒等，可确定性构造）并发访问 SP-API；或在店铺配置填写 Amazon 官方 Sandbox URL。 | `5740c9d` (2026-12-31) | L1 | AmazonSpApiClientContractTest.java（4） | 已覆盖 |
| BUG-116 | Amazon Listings 库存更新假成功（审计外官方契约核查） | updateInventory 不检查 Listings HTTP 200 响应中的 status=INVALID 与 ERROR issues，Controller 直接包装为 success | Amazon 拒绝 fulfillment_availability 更新（如无效配送渠道、SKU 状态异常、属性校验不通过）返回 INVALID + ERROR issues 时调用 POST /api/oms-api/cross-border/amazon/inventory。 | `5740c9d` (2026-12-31) | L1 | AmazonSpApiClientContractTest.java（2） | 已覆盖 |
| BUG-117 | Shopify GraphQL 2026-07 库存 CAS 契约与 userErrors 假成功（审计外官方契约核查） | 默认 2026-07 版本仍发送旧 compareQuantity/ignoreCompareQuantity 且漏必填 changeFromQuantity；setInventory/createFulfillment 忽略 userErrors 致业务失败被包装成功 | 使用默认版本 2026-07 调用 Shopify 库存同步（字段名不符合 2026-07 schema 或缺少必填 CAS 字段）；或库存乐观锁校验失败返回 CHANGE_FROM_QUANTITY_STALE、创建履约时行项已发货返回 fulfillmentCreate.userErrors 非空，接口均返回成功提示但平台实际未生效。 | `5740c9d` (2026-12-31) | L1 | ShopifyAdminClientContractTest.java（4） | 已覆盖 |
| BUG-118 | 跨境拉单与商品同步解析、假成功与 SKU 落库（审计外官方契约核查） | CrossBorderPullService 解析器不支持 searchOrders 实际调用的 v2026-01-01 字段/信封导致 0 订单；pullGoods 忽略 saveOrUpdateGoods 返回值且失败仍返回 success；Amazon 商品不生成 SKU 行 | 配置 Amazon 店铺调用拉单（客户端固定走 v2026-01-01），真实报文返回后因解析器只认旧字段导致拉不到单或金额/时间/状态/地址/明细全空；调用商品同步时部分或全部保存抛异常或返回错误 ResultVo，接口仍返回 code=0 成功文案。 | `5740c9d` (2026-12-31) | L1 | CrossBorderPullContractTest.java（6） | 已覆盖 |
| BUG-119 | Spring Security 过滤器注册拓扑与一次性 SSE 票据鉴权（隔离环境现场核验发现） | JwtAuthenticationTokenFilter 同时被 @Component 扫描与 SecurityConfig @Bean 声明，在 Tomcat 外层 Servlet 链与 Spring Security 链双实例执行，导致一次性 SSE 票据首次 ?ticket= 连接也返回 401，且所有 Bearer 请求重复鉴权查库 | 前端 vue3/src/layout/components/Navbar.vue 与 api/sys/message.ts 按新安全契约先调用 GET /api/erp-api/sse/ticket 再用 EventSource 携带 ?ticket= 订阅 /api/erp-api/sse/notify_msg 时 100% 复现：外层 Tomcat 链的第一个过滤器实例成功消费票据并放行，随后 Spring Security 链中的 SecurityContextHolderFilter 从空的 SecurityContextRepository 重设上下文，第二个过滤器实例再次执行 doFilterInternal 对同一票据二次 GET+DEL 得到 null，回退 Bearer 校验（EventSource 无法携带请求头）后返回 401。普通 Authorization Bearer 请求因凭证可重复使用未报错，但每次请求重复执行两次 JWT 解析、DB selectUserById 与 Redis 续期。 | `bfcb68d` (2026-12-31) | L1 | SseTicketAndFilterSecurityTest.java（2） | 已覆盖 |
| BUG-120 | SSE 连接建立首帧握手与响应头即时提交（隔离环境现场核验发现） | SseService.createConnection 建立 SSE 连接后不发送任何首帧，HTTP 响应头最坏等待 30s 心跳才提交，导致浏览器 onopen 延迟与 15s 首包超时的网关/客户端在响应头提交前取消连接 | 任何客户端通过一次性 ?ticket= 或 Bearer 建立 GET /api/erp-api/sse/notify_msg 长连接，若服务端建连后无即时数据下发则 Tomcat/Spring MVC ResponseBodyEmitter 不执行首次 write+flush；系统唯一周期下发是 @Scheduled(fixedRate=30000, scheduler='sseHeartbeatScheduler') 的 30 秒心跳（均匀随机落在 0～30s，均值 15s 逼近超时上限，超过 15s 的首包在严苛网关下 100% 被掐断）。 | `74b4a73e6ff3f5a4b4104c4d73a4cca602eb739d` (2026-12-31) | L1 | SseTicketAndFilterSecurityTest.java | 已覆盖 |
| BUG-121 | 跨境订单退款金额、归属与幂等落库（评审复查 P0 财务正确性） | Shopify 部分退款按订单总额记全额退款、退款固定归属第一条明细且单号按订单号拼接截断碰撞，未按退款资金交易状态区分已退/退款中/处理中；运费等订单级退款混入子单数量会误判全退关单 | Shopify 订单发生部分退款、同一订单两次及以上独立退款、退款单 ID 前缀相同仅末位不同、退款交易处于 PENDING/FAILURE 或仅有 SUGGESTED_REFUND/无交易记录，或退款包含运费/订单级差额（交易实退金额大于 refundLineItems 商品小计之和）时调用订单或退款拉取。 | `9055b6588e7721734e85cd745360b3ddd53f044a` (2027-01-01) | L1 | CrossBorderPullContractTest.java（4）；ShopRefundStateMachineIntegrationTest.java；ShopifyAdminClientContractTest.java | 已覆盖 |
| BUG-122 | 跨境订单取消/作废状态机与伪退款隔离（评审复查 P0 业务规则错误） | Amazon Canceled/Cancelled 与 Shopify 取消/VOIDED 授权作废被直接当成退款完成写死 status=4/refundStatus=3 并汇聚 ERP；Amazon pullRefunds 仅凭订单状态宣称已同步退款；错误契约测试把取消必须触发退款固化为断言 | Amazon 订单状态为 Canceled/Cancelled（无论是否已付款、是否已有 paymentExecutions）或用户手动点击 Amazon 售后退款拉取（pullRefunds）；Shopify 订单带 cancelledAt（PAID 或 PENDING）或 displayFinancialStatus=VOIDED 但未取消时同步订单；或平台 displayFinancialStatus=REFUNDED 但响应 refunds 为空时同步。 | `9055b6588e7721734e85cd745360b3ddd53f044a` (2027-01-01) | L1 | CrossBorderPullContractTest.java（4） | 已覆盖 |
| BUG-123 | 跨境订单分页完整性、endTime 过滤、零订单与指定订单详情（评审复查 P1 漏单/误拉单） | Amazon/Shopify 拉单只拉第一页 50 条且游标传 null、endTime 未传给平台、合法 0 订单判失败；分页中途限流/重复游标无护栏；Shopify pullOrderDetail 忽略 orderId 重拉近 7 天首页；Amazon getOrder 无有效订单对象时可能写合成单；ResultVo.success 导致 msg 恒为 SUCCESS | 时间窗口内订单超过 50 条需要翻页、指定 startTime/endTime 过滤拉单、窗口内合法 0 订单、第 2 页发生 429 限流/超时、平台返回重复 endCursor/nextToken 或 hasNextPage=true 但 endCursor 缺失、endTime 早于 startTime 或 Amazon endTime 距当前不足 2 分钟、调用 pullOrderDetail 指定 Shopify 订单号或 Amazon getOrder 返回 {} / {'order':null} / {'order':{}} 时。 | `9055b6588e7721734e85cd745360b3ddd53f044a` (2027-01-01) | L1 | CrossBorderPullContractTest.java（6）；AmazonSpApiClientContractTest.java（2）；ShopifyAdminClientContractTest.java | 已覆盖 |
| BUG-124 | 业务工作台并发业务拒绝与参数错误响应契约（补跑最新 L4 发现） | 7d3de45 将 OperationsController.invalid 统一改为 HTTP 400 后，乐观锁版本冲突/状态机拒绝/库存不足仍抛泛化 IllegalArgumentException 被一并映射为 HTTP 400(code=400)，破坏业务拒绝 HTTP 200+code=2001 与压测契约的约定 | 提交版本 7d3de45（BUG-104）之后调用 POST /api/erp-api/operations/documents/{id}/actions 或 /documents 触发乐观锁版本不一致（单据已变化）、状态机当前状态冲突或库存可用量不足时：OperationsService.act 第 136 行与 state()、StockLedgerService.move 第 61 行仍抛普通 IllegalArgumentException，落入 OperationsController.invalid(IllegalArgumentException) 返回 HTTP 400 code=400；而 BUG-104 设计说明与 GlobalExceptionAndBusinessCodeTest 明确约定业务异常拒绝走 HTTP 200+code=2001 供 request.ts 业务分支与 L3/L4 压测契约消费。因 7d3de45 后只跑了 L1/L2/L3/L5 未跑 L4（最新 L4 停在 12-20），该契约断裂未被发现。 | `9055b6588e7721734e85cd745360b3ddd53f044a` (2027-01-01) | L1 | OperationsTest.java；GlobalExceptionAndBusinessCodeTest.java | 已覆盖 |
| BUG-125 | 评测脚本 MySQL 子进程 SQL 传输可靠性（隔离 L4/E2E 偶发假失败根因） | Windows mysql.exe 客户端 stdout 默认 CRT 块缓冲偶发在进程退出时未刷新（exit=0 但 stdout 为空），导致 e2e-closure 审批人 userId=0 连锁失败与百万分页独立 SQL 空列表误报 | Windows mysql 8.4.11 客户端 mysql.exe 的 stdout 在被重定向到管道（PowerShell 捕获 $out 或 ProcessStartInfo 重定向）时默认使用 CRT 块缓冲。实测在约 0.2%~0.4% 调用中出现：MySQL 服务端已正常执行并把全部结果行发给客户端（performance_schema 按 digest 统计 SUM_ROWS_SENT 一条不少），但 mysql.exe 进程退出时用户态缓冲未写入 stdout 管道，表现为 ExitCode=0、stderr 仅有常规密码 warning、stdout 原始长度=0。该现象与原 PowerShell 原生管道 $Sql \| & mysql.exe、ProcessStartInfo 显式写 StandardInput、以及完全禁用 stdin 用 -e 参数传纯 ASCII SQL 三种方式都无关（三者均复现）。e2e-closure 的 Invoke-Sql 原先用 2>$null 且不检查退出码，一旦某次 SELECT id 返回空 stdout，Sql-Scalar 返回空串经数值转换变成 0，请求携带 userId=0 被后端以 HTTP 400 拒绝（即此前 L4 偶发 g1=-1 且注入调试行改变时序后就通过的现象）；pagination-benchmark 的 Get-SqlPageIds 在 code=0 且 ids 为空时返回 ok=true，随后 Compare-OrderPageIds 报“独立 SQL 未返回期望订单 ID，无法确认分页数据”。 | `9055b6588e7721734e85cd745360b3ddd53f044a` (2027-01-01) | L1 | e2e-closure.ps1 静态片段；concurrency-stress.ps1 静态片段；pagination-benchmark.ps1 静态片段 | 已覆盖 |
| BUG-126 | 跨境电商/Shopify | Shopify 商品行、退款行和退款交易未续页 | 仅获取首批节点，未按各自的游标续查。 | `66371762e4e149b3f4f4828b474d031adfee72b8` (2027-01-01) | L1 | CrossBorderPullContractTest.java（4） | 已覆盖 |
| BUG-127 | 跨境电商/Shopify | Shopify 退款缺少标识时可能覆盖其他订单退款 | 退款 ID 与 legacyResourceId 均缺失时使用固定占位符。 | `66371762e4e149b3f4f4828b474d031adfee72b8` (2027-01-01) | L1 | CrossBorderPullContractTest.java | 已覆盖 |
| BUG-128 | 跨境电商/Shopify | Shopify 缺失分页元数据时误报全量成功 | 未校验 pageInfo 和 hasNextPage 的存在性与类型。 | `66371762e4e149b3f4f4828b474d031adfee72b8` (2027-01-01) | L1 | CrossBorderPullContractTest.java（5） | 已覆盖 |

## 断言明细

<details>
<summary>展开全部 128 条 Bug 的症状、触发条件与自动验证明细</summary>

### BUG-001 并发出库超卖、库存变成负数
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`55a166c`（2026-12-17）
- **症状**：100 张出库单并发抢 10 件库存，成功次数超过 10，或库存 quantity/available 出现负数。
- **触发条件**：多张已审批出库单同时 post 同一库存行，库存校验与扣减不在同一把行锁内。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#concurrentIssuesCannotOversell`
  - [脚本] `evaluation/concurrency-stress.ps1` → 「恰好 10 次成功，其余被库存不足拒绝」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「库存归零、无负数、available=quantity-locked」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「出库流水 10 条、合计 -10」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「全表无负库存」
  - [脚本] `evaluation/e2e-closure.ps1` → 「全表无负库存且 available=quantity-locked」

### BUG-002 同一出库单并发或重复过账，库存被扣多次
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`55a166c`（2026-12-17）
- **症状**：同一出库单 100 并发 post 或前端重放旧版本号，产生多条流水或库存重复扣减。
- **触发条件**：同一出库单并发 post；未校验 ef_document.version 乐观锁或缺少状态机校验。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#approvalLifecycleRejectsSelfApprovalStaleVersionAndDuplicatePosting`
  - [脚本] `evaluation/concurrency-stress.ps1` → 「恰好 1 次成功，其余被乐观锁/状态机拒绝」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「库存只扣一次：10→7」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「该单库存流水唯一（1 条 -3）」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「库存余额=7.00」

### BUG-003 同一采购单重复收货，库存被重复入库
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`55a166c`（2026-12-17）
- **症状**：旧版本号重复提交或超剩余量再次收货，库存与入库流水重复增加。
- **触发条件**：对同一采购单重复执行 receive（旧 version / 超过 remaining / 并发 100 次）。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#purchasePostsToExistingErpAndPartialReceiptsAllocateAllFreightExactly`
  - [脚本] `evaluation/e2e-closure.ps1` → 「旧版本号重复收货被拒」
  - [脚本] `evaluation/e2e-closure.ps1` → 「超剩余量再次收货被拒」
  - [脚本] `evaluation/e2e-closure.ps1` → 「重复入库后库存仍为 10（未重复加）」
  - [脚本] `evaluation/e2e-closure.ps1` → 「入库流水仍为 1 条」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「库存只加一次：0→10」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「入库流水唯一（1 条 +10）」

### BUG-004 同一 requestKey 并发建草稿，落多张单或 HTTP 500
- **模块**：库存/采购/工作台 ｜ **级别**：L4 ｜ **修复**：`55a166c`（2026-12-17）
- **症状**：同一 requestKey 100 并发创建草稿，数据库出现多张单据或返回 HTTP 500。
- **触发条件**：同一幂等键 requestKey 并发调用创建草稿接口。
- **自动验证**：
  - [脚本] `evaluation/concurrency-stress.ps1` → 「数据库只生成 1 张单据」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「所有成功响应指向同一张单据」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「无 HTTP 500 / 未处理异常」
  - [脚本] `evaluation/concurrency-stress.ps1` → 「全部响应均为成功或业务拒绝（200/2001），无其他异常」

### BUG-005 取消已记账单据未恢复库存与成本（需反向流水留痕）
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：取消 POSTED 的出库单/调拨单后库存或成本余额未恢复，或流水被物理删除。
- **触发条件**：对已过账单据执行 cancel；调拨取消需同时恢复转出与转入两侧。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#movingAverageAndReversalPreserveMoneyAndJournal`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#transferIsAtomicAndRestoresBothSidesOnCancellation`
  - [脚本] `evaluation/e2e-closure.ps1` → 「取消后库存恢复 6→10」
  - [脚本] `evaluation/e2e-closure.ps1` → 「取消后库存成本恢复 78.00→130.00」
  - [脚本] `evaluation/e2e-closure.ps1` → 「撤销以反向流水留痕（不是物理删除）」

### BUG-006 库存不足或过账失败未回滚，残留流水/单据状态
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：出库库存不足、采购过账异常后，库存被改、流水已写或单据状态被推进。
- **触发条件**：库存不足 999 件时 post；采购单创建过程中抛异常。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#insufficientStockRollsBackJournalAndOpening`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#failedPostingRollsBackPurchaseAndDocumentState`
  - [脚本] `evaluation/e2e-closure.ps1` → 「库存不足 999 件时 post 被拒」
  - [脚本] `evaluation/e2e-closure.ps1` → 「被拒后库存保持 10|0|10 且无负数」
  - [脚本] `evaluation/e2e-closure.ps1` → 「被拒后未产生新流水（事务回滚）」

### BUG-007 移动加权成本与分批收货运费分摊金额精度异常
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：出库成本/余额不等于移动加权平均，分批收货时 5 元运费分摊出现分位丢失或最后一笔不平。
- **触发条件**：多次入库后出库、取消；采购单 3 件 30 元 + 运费 0.01 分 3 次收货。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#movingAverageAndReversalPreserveMoneyAndJournal`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#costedReceiptRequiresValuationAndFinalIssueKeepsTheBooksBalanced`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#purchasePostsToExistingErpAndPartialReceiptsAllocateAllFreightExactly`
  - [脚本] `evaluation/e2e-closure.ps1` → 「移动平均出库成本 52.00（13.00×4），余额 78.00」
  - [脚本] `evaluation/e2e-closure.ps1` → 「库存余额 130.00」

### BUG-008 未知成本被当作 0 成本，且可反向取消已有后续流转的单据
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：历史无成本库存出库后 value_after 被报成 0；已发生后续变动的旧流水仍可 reverse，破坏成本账。
- **触发条件**：对没有期初成本的库存做 legacy 入库/出库，随后尝试 reverse。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#unknownCostIsNeverReportedAsZeroAndCannotCancelPastSubsequentMovement`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#transferRejectsUnknownCostAndLeavesQuantityUnchanged`

### BUG-009 同一幂等键不同业务意图（数量/成本变化）被静默吞掉
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：同 key 重放不同数量或不同成本时，不报错且不落账，业务方误以为成功。
- **触发条件**：先以 key=same 入库 2 件 @12，再以同 key 提交 3 件或 @15。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#idempotencyAndDifferentIntentRejected`

### BUG-010 外部直接修改库存数量后账实不一致未被发现
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：外部 SQL 把 o_goods_inventory.quantity 改大后，系统照常按未同步的余额出库，账实漂移。
- **触发条件**：绕过业务入口直接改 o_goods_inventory，再调用库存移动。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#externalQuantityChangesAreDetected`

### BUG-011 审批流漏洞：自审批、旧版本重复过账、二级审批同人、策略被事后篡改
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：创建人可审批自己的单据；旧版本号可重复 post；二级审批可由同一审批人完成；改策略影响已提交单据。
- **触发条件**：maker 自行 approve；用旧 version 再 post；同一 approver 连续两级；提交后修改审批策略。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#approvalLifecycleRejectsSelfApprovalStaleVersionAndDuplicatePosting`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#approvalPolicyIsSnapshottedAndRequiresDifferentSecondApprover`
  - [脚本] `evaluation/e2e-closure.ps1` → 「大额出库单完成审批（触发二级财务审批）」

### BUG-012 补货建议未按提前期/箱规计算，重复生成草稿
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：补货建议数量未考虑提前期、起订量、箱规；同一条建议重复点击生成多张采购草稿。
- **触发条件**：保存补货规则后查询建议并连续两次 replenish。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#replenishmentUsesLeadTimeAndPackSizeAndAvoidsDuplicateDrafts`

### BUG-013 自定义字段与主数据扩展缺少服务端校验/版本/审计
- **模块**：库存/采购/工作台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：必填自定义字段缺失仍能建单；主数据扩展可绕过数据范围、不校验选项、不递增版本。
- **触发条件**：保存必填字段后不填值建单；普通用户写字段定义；提交不合法选项与旧版本。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#customFieldsAreValidatedServerSide`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#masterExtensionsHaveScopeValidationVersionAndAudit`

### BUG-014 MySQL tinyint(1) 被 Connector/J 映射为 Boolean，真实库上同步/采购收货失败
- **模块**：数据中台/库存 ｜ **级别**：L1 ｜ **修复**：`2b241dc`（2026-12-17）
- **症状**：POST /data-center/sync 返回 FAILED 并抛 NumberFormatException: false；工作台采购收货 HTTP 500 并抛 ClassCastException: Boolean cannot be cast to Number。H2 测试不触发。
- **触发条件**：真实 MySQL 8.4 下读取 is_delete / status 等 tinyint(1) 列后直接 new BigDecimal / (Number) 强转。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#numberAndDecimalTolerateMysqlTinyIntAsBoolean`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#numericHelperToleratesMysqlTinyIntAsBoolean`

### BUG-015 AI 旧业务查询工具缺少行级数据范围，无授权用户可读全表
- **模块**：AI 数据权限 ｜ **级别**：L1 ｜ **修复**：`c8c8116`（2026-12-17）
- **症状**：无 ef_scope 授权的普通非 admin 用户调用 AI 工具，可读到全部商户/店铺/仓库的库存、订单、商品等数据。
- **触发条件**：普通账号（只有 erp:operations:read）调用旧业务 Tool；或撤销授权后仍可读。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#aiToolScopeFollowsGrantsAndDeniesByDefault`
  - [JUnit] `com.aierp.erp.operations.OperationsTest#scopeAppliesToListsDetailLedgerAndAi`
  - [脚本] `evaluation/ai-eval.ps1` → 「无授权账号读工作台库存被拒绝」
  - [脚本] `evaluation/ai-eval.ps1` → 「无授权账号读工作台单据被拒绝」

### BUG-016 店铺/仓库主表授权未按主键 id 精确匹配，单店授权看到同商户其它店
- **模块**：AI 数据权限 ｜ **级别**：L1 ｜ **修复**：`5697607`（2026-12-17）
- **症状**：单店铺授权用户调用 getShopList 能看到同商户所有店铺；仓库级授权被放大成整个商户/店铺仓库，地址联系人泄露。
- **触发条件**：授权 (merchant=10, shop=1, warehouse=-1) 或 (10,1,102) 后按主键过滤 o_shop / erp_warehouse。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#aiShopAndWarehouseToolsRespectShopAndWarehouseIds`

### BUG-017 scoped 账号可访问全域中台/经营分析接口，reader 可管理同步、匿名可读
- **模块**：AI 数据权限 ｜ **级别**：L1 ｜ **修复**：`c8c8116`（2026-12-17）
- **症状**：带 ef_scope 的店长账号调用中台 HTTP 或 AI 工具拿到全域指标；只读角色能触发同步；匿名能读中台。
- **触发条件**：e2e_approver（仓库10 授权）访问 /data-center/*、/insight/*；无授权账号 ai_eval_outsider 访问中台；reader 角色访问同步接口。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#aiToolReturnsTheSameSnapshotAndCannotBypassPermission`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#readerCannotManageOrRunSyncAndAnonymousCannotRead`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterAnalyticsTest#toolsReuseDataCenterPermissionAndReturnJson`
  - [JUnit] `com.aierp.erp.insight.InsightFlowTest#insightToolsAreReadOnlyAndPermissionGated`
  - [脚本] `evaluation/ai-eval.ps1` → 「带数据范围的账号访问中台 HTTP 被边界拦截（全域接口不面向 scoped 账号）」
  - [脚本] `evaluation/ai-eval.ps1` → 「带数据范围的账号访问中台趋势被拦截」
  - [脚本] `evaluation/ai-eval.ps1` → 「带数据范围的账号访问中台洞察被拦截」
  - [脚本] `evaluation/ai-eval.ps1` → 「无授权账号读经营简报被拒绝」

### BUG-018 重复同步重复计数，历史快照被改写
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：连续两次同步后净销售额翻倍；旧 batchId 查到的指标随新同步变化；退款后旧快照也变了。
- **触发条件**：同一批源数据多次 synchronize；同步后再发生退款；用旧批次查询指标。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#repeatedSyncDoesNotDoubleCountAndOldSnapshotsRemainStable`
  - [脚本] `evaluation/e2e-closure.ps1` → 「ERP 业务表 SUM 与数据中台快照一致（全量口径复核）」
  - [脚本] `evaluation/e2e-closure.ps1` → 「净销售额 +260.00（300-40）」

### BUG-019 迟到退款未回算原支付日 cohort，增量同步边界不正确
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：次日到达的退款挂在原订单支付日上，但增量同步没重算该支付日分区，或把无关分区也重算；水位不落库。
- **触发条件**：订单支付日 DAY 与 DAY+1 各有订单，之后给 DAY 的订单补一笔成功退款再同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#incrementalSyncRecomputesLateRefundCohortAndKeepsOtherPartitionsReused`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#incrementalSyncPersistsSourceWatermarks`
  - [脚本] `evaluation/e2e-closure.ps1` → 「退款追加走增量同步且只重算受影响支付日」
  - [脚本] `evaluation/e2e-closure.ps1` → 「追加退款 10.00 后净销售额 -10.00（250.00）」

### BUG-020 孤儿退款/先到的明细在订单到达后回填关联时主键冲突
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`d2f3fe0`（2026-12-19）
- **症状**：退款先于订单同步进来，订单到达后回填关联 & 明细归位时报主键冲突或数据丢失。
- **触发条件**：先写入关联不到订单的退款/明细，再同步对应订单。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#orphanRefundAndItemRelinkOnOrderArrivalWithoutPrimaryKeyConflict`

### BUG-021 订单业务键大小写/尾空格被误判为重复记录
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`d2f3fe0`（2026-12-19）
- **症状**：order_id 只有大小写或尾部空格差异，被当成重复业务键丢弃、合并或查不到子表。
- **触发条件**：源表存在 'AB' 与 'ab' / 'AB ' 等订单号；增量子表查询与 cohort 关联。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#orderKeysAreComparedExactlyAcrossItemsAndRefunds`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#orderKeysDifferingByCaseOrTrailingSpaceAreNotDuplicates`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#incrementalChildLookupAndCohortUseExactOrderKey`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#itemOrderIdKeepsRawKeySemanticsWithoutTrim`

### BUG-022 重复/变更业务键时增量结果与全量不一致、快照被污染
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`d2f3fe0`（2026-12-19）
- **症状**：重复订单到达、跨日重复键、订单编号变更、业务键字段变化、leading space 等场景增量未回退全量，快照与全量对账不一致或退款挂错订单。
- **触发条件**：源表出现重复/修正/重编号记录后继续走增量同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#resolvingDuplicateBusinessKeyRestoresQuarantinedOrderViaFullFallback`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#crossDayDuplicateKeyCorrectionKeepsRefundAttachedToOriginalOrder`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#sameDayDuplicateOrderArrivalForcesFullAndDoesNotMultiplyRefund`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#renumberedOrderFallsBackToFullAndKeepsOrphanRefund`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#anyOrderBusinessKeyFieldChangeFallsBackToFull`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#leadingSpaceOrderIdDoesNotDropExistingOrphanRefund`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#crossBorderOrderArrivalWithExistingRefundKeepsSnapshotParity`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#invalidOrderWithRefundAndSameDayNewOrderKeepsSnapshotParity`

### BUG-023 重复/歧义订单被任意选取一条而不是隔离
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`5d8ba54`（2026-12-18）
- **症状**：同一业务键多条冲突记录时，任取一条进入指标快照，结果不可复现且掩盖数据质量问题。
- **触发条件**：源表插入同业务键但金额/字段不同的两条记录并同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#duplicatesAndOrphansAreQuarantinedInsteadOfChoosingArbitraryRecord`

### BUG-024 库存编码变化未回退全量、旧版错误快照升级后未自动修复
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`d2f3fe0`（2026-12-19）
- **症状**：库存编码变化后增量结果与全量不一致；历史版本写入的错误库存/订单关联快照升级后仍被沿用。
- **触发条件**：修改库存编码后增量同步；升级前存在旧版错误快照的库升级后再次同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#inventoryCodeChangeFallsBackToFullWhileQuantityChangeStaysIncremental`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#legacyIncorrectInventorySnapshotFallsBackToFullOnUpgrade`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#legacyIncorrectOrderLinkSnapshotFallsBackToFullOnUpgrade`

### BUG-025 水位与上海日界线依赖 JVM 默认时区，UTC 机器上错一天
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`4286c78`（2026-12-18）
- **症状**：测试或部署机 JVM 时区为 UTC 时，支付日边界/update_on 水位与 Asia/Shanghai 口径不一致。
- **触发条件**：分别在 -Duser.timezone=UTC 与 Asia/Shanghai 下执行水位与日期边界计算。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#updateMillisUsesFixedShanghaiTimestampsUnderUtcAndShanghaiDefaults`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#watermarkAndShanghaiDayBoundariesAreStableUnderUtcDefault`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#watermarkAndShanghaiDayBoundariesAreStableUnderShanghaiDefault`

### BUG-026 同步失败后旧快照被破坏或失败原因未记录
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：同步中途异常时已发布快照被清空/部分改写，dc_job 只显示成功或没有失败信息。
- **触发条件**：同步事务中注入异常后再次读取当前快照与 dc_job。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#failedRefreshPreservesPublishedSnapshotAndRecordsFailure`

### BUG-027 主数据映射变更污染历史快照或不生效/无审计
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：修改店铺/商品映射后，旧批次的店铺归属随之变化；或新批次不生效、无 dc_mapping_history 记录。
- **触发条件**：同步一批数据后修改 dc_mapping 再同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#mappingChangesOnlyAffectNewSnapshotsAndAreAudited`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#mappingChangeForcesFullReconcileBeforePublishing`

### BUG-028 重复退款双倍扣减、超额退款不可见、店铺同名单号串数据
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：同一 after_id 多次同步被扣两次；退款额超过支付额被静默截断；两个店铺出现相同 order_id 时相互覆盖。
- **触发条件**：同商户两个店铺写相同 order_id；重复退款记录 / 超额退款。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#duplicateRefundsDoNotDoubleDeductAndOverRefundIsVisible`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#partialRefundsAndShopNamespacesHaveExactMoneyAndShanghaiBoundaries`

### BUG-029 非法日期/金额/未支付订单污染指标，跨境/缺身份记录被聚合为 CNY
- **模块**：数据中台 ｜ **级别**：L1 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：坏日期、负金额、未支付/已作废订单进入指标；币种缺失或跨境的订单被当成人民币汇总。
- **触发条件**：源表插入 malformed date / 负数 / 未支付 / 非 CNY / 币种为空记录后同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#malformedDatesAmountsAndUnpaidOrdersCannotPolluteMetrics`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#crossBorderAndMissingIdentityCannotBeAggregatedAsCny`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#unpaidVoidsStayOutOfMetricsWithoutQualityErrors`

### BUG-030 元数据 ensureColumns 缺列检测漏判（其它库/大小写敏感实例已有同名列）
- **模块**：数据中台 ｜ **级别**：L3 ｜ **修复**：`fbee608`（2026-11-22）
- **症状**：目标库缺列但别的库或大写表名已有同名列时，ensureColumns 误判为已存在，后续 SQL 报未知列。
- **触发条件**：多 schema 或 lower_case_table_names=0 的 MySQL 下执行 initialize。
- **自动验证**：
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#ensureColumnsAddsMissingColumnInCurrentDatabaseWhenOtherDatabaseHasIt`
  - [JUnit] `com.aierp.erp.datacenter.DataCenterServiceTest#ensureColumnsAddsMissingColumnOnCaseSensitiveInstanceWhenUpperTableHasIt`

### BUG-031 空快照下口径一致性校验崩溃 / 口径漂移
- **模块**：数据中台 ｜ **级别**：L3 ｜ **修复**：`2297762`（2026-12-17）
- **症状**：数据中台尚无快照时 ai-eval 离线口径校验步骤报错；趋势 summary、店铺拆解合计与指标接口不一致。
- **触发条件**：空库运行 ai-eval.ps1 离线层；发生口径改动。
- **自动验证**：
  - [脚本] `evaluation/ai-eval.ps1` → 「趋势 summary 与指标接口及衍生口径一致」
  - [脚本] `evaluation/ai-eval.ps1` → 「店铺拆解合计与指标接口一致」
  - [脚本] `evaluation/ai-eval.ps1` → 「店铺明细净销售额/退款率/客单价公式一致」
  - [脚本] `evaluation/ai-eval.ps1` → 「经营洞察 summary 与指标接口/趋势摘要一致」

### BUG-032 游标分页无过滤条件时 SQL 缺 WHERE，第二页 HTTP 500
- **模块**：订单分页 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：/api/erp-api/order/cursor 第二页 500；或游标遍历出现重复/遗漏；后续页仍返回 total。
- **触发条件**：不带过滤条件连续翻页（第二页起）；篡改/伪造游标。
- **自动验证**：
  - [JUnit] `com.aierp.erp.service.OrderCursorTest#cursorRoundTripKeepsCreateTimeAndId`
  - [JUnit] `com.aierp.erp.service.OrderCursorTest#nullCreateTimeIsSupportedAndBlankMeansFirstPage`
  - [脚本] `evaluation/e2e-closure.ps1` → 「游标首页返回成功且总数与 OFFSET 列表一致」
  - [脚本] `evaluation/e2e-closure.ps1` → 「游标逐页遍历无重复且覆盖全部订单」
  - [脚本] `evaluation/e2e-closure.ps1` → 「后续页 includeTotal=false 不再返回 total」

### BUG-033 伪造/篡改游标未被拒绝
- **模块**：订单分页 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：手工构造的游标被当成合法分页参数执行，或抛 500 而不是明确提示重查第一页。
- **触发条件**：传入篡改、超长或跨 ID 的游标。
- **自动验证**：
  - [JUnit] `com.aierp.erp.service.OrderCursorTest#forgedOrCorruptedCursorIsRejected`
  - [脚本] `evaluation/e2e-closure.ps1` → 「非法游标被拒绝并提示从第一页重新查询」

### BUG-034 回收单号未先调平台，或平台拒绝/已发货时仍清本地数据
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`1c2142b`（2026-12-16）
- **症状**：取消面单后平台仍可打印；平台返回失败但本地面单记录被删；已发货订单也能回收；缺物流编码仍调平台。
- **触发条件**：调用 cancelWaybillCode：平台成功、平台拒绝、订单已发货、物流编码缺失四种情况。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#cancelCallsPlatformFirstAndClearsLocalOnlyAfterSuccess`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#cancelKeepsLocalDataWhenPlatformRejects`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#cancelRejectsShippedOrderWithoutCallingPlatform`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#cancelRejectsWhenLogisticsCodeMissing`

### BUG-035 并发取号未原子占锁导致重复取号
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`1c2142b`（2026-12-16）
- **症状**：同一订单并发取号成功两次，消耗两个平台面单额度，本地记录互相覆盖。
- **触发条件**：两请求同时 getWaybillCode，原子占锁更新返回 0 行的一方仍继续请求平台。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeRejectsWhenAtomicClaimLosesRace`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeClaimsThenCommitsThroughTransactionalService`

### BUG-036 取号成功后状态变化/落库异常未释放锁并回退平台单号
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`39b63ac`（2026-12-17）
- **症状**：平台取号成功但本地提交失败/状态被改写时，平台额度被占、订单锁不释放，或异常提示未要求手工取消。
- **触发条件**：commitWaybillCode 返回 false 或抛异常；平台回退成功/失败两种分支。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeCompensatesPlatformWaybillWhenStateChangedAfterSuccess`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeCompensationFailureAsksForManualCancel`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeCommitExceptionReleasesLockAndCompensatesPlatform`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeCommitExceptionReportsCompensationFailure`

### BUG-037 取号锁归属错误：释放锁用错 token、条件更新不带锁标识
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`39b63ac`（2026-12-17）
- **症状**：占用与释放使用不同锁标识导致锁释放失败或误清他人锁；落库条件不校验 lock_token 覆盖他人在途取号。
- **触发条件**：平台失败释放锁；并发场景订单状态或 lock token 变化时 commit。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillLocalServiceTest#commitReturnsFalseWithoutWritingRecordWhenOrderStateOrLockChanged`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillLocalServiceTest#commitUsesLockTokenAndStatusConditionsThenInsertsRecord`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillLocalServiceTest#commitPropagatesRecordWriteFailureSoTransactionRollsBack`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeReleasesLockWhenPlatformFails`

### BUG-038 面单落库与订单回写不在同一事务，部分成功数据不一致
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`f4f9740`（2026-12-17）
- **症状**：订单回写成功但面单记录写入失败时没有整体回滚；锁标识不匹配时仍写入记录。
- **触发条件**：真实事务集成测试：面单 insert 抛异常；锁 token 不匹配。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillTransactionIntegrationTest#realTransactionRollsBackOrderUpdateWhenWaybillInsertFails`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillTransactionIntegrationTest#realTransactionCommitsOrderUpdateAndWaybillRecordTogether`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillTransactionIntegrationTest#commitReturnsFalseAndWritesNothingWhenLockTokenDoesNotMatch`

### BUG-039 商品明细查询失败仍占锁/调平台并泄漏异常原文；取号前重复查询明细
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`5fcf797`（2026-12-17）
- **症状**：数据库异常细节（SQL/连接信息）透传给前端；查询失败前就占用取号锁浪费平台额度；同一明细被查询两次拖长持锁时间。
- **触发条件**：orderItemMapper.selectList 抛异常；正常取号时统计 selectList 调用次数。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeSkipsClaimAndPlatformWhenGoodsDetailQueryFails`
  - [JUnit] `com.aierp.erp.ewaybill.PlatformEwaybillControllerTest#getCodeClaimsThenCommitsThroughTransactionalService`

### BUG-040 批量打印误判：空明细/部分成功/迟到通知被当成整批成功
- **模块**：电子面单 ｜ **级别**：L1 ｜ **修复**：`f4f9740`（2026-12-17）
- **症状**：浏览器打印控件返回空明细或只回部分单据时前端即宣告整批成功；上一批任务的迟到成功通知被算到当前任务。
- **触发条件**：printProtocol 解析批量打印响应：明细为空、缺 documentID、重复成功、部分成功、任务ID 不匹配。
- **自动验证**：
  - [前端] `vue3/tests/printProtocol.test.ts` → 「批量打印：明细为空时顶层 status=success 不能绕过单据校验」
  - [前端] `vue3/tests/printProtocol.test.ts` → 「批量打印：明细为空时顶层 taskStatus=printed 也继续等待」
  - [前端] `vue3/tests/printProtocol.test.ts` → 「批量打印：只返回部分单据成功时继续等待」
  - [前端] `vue3/tests/printProtocol.test.ts` → 「批量打印：同一单据重复成功不能顶替缺失单据」
  - [前端] `vue3/tests/printProtocol.test.ts` → 「上一批任务的迟到打印通知不能误判为当前任务成功」
  - [前端] `vue3/tests/printProtocol.test.ts` → 「批量打印：请求的同批单据与当前任务不匹配时忽略」

### BUG-041 后台记忆整理抢锁，导致用户下一轮对话 HTTP 409
- **模块**：AI/记忆/评测 ｜ **级别**：L3 ｜ **修复**：`43b4758`（2026-12-17）
- **症状**：刚完成一轮对话马上再问，返回 HTTP 409「当前用户已有对话或记忆整理正在处理」；显式结束会话后同样被抢锁。
- **触发条件**：pending=2 的会话在 60 秒内被后台记忆整理任务选中并持有用户租约。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#endAndIdleSignalsArePersisted`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#unfinishedSessionWaitsForIdleWindow`

### BUG-042 模型给可选数值参数传空字符串，工具调用 JSON 转换失败
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`860167e`（2026-12-17）
- **症状**：在线评测出现 Conversion from JSON to java.lang.Integer failed（如 {"days":30,"status":"","limit":100}），整轮回答失败。
- **触发条件**：工具 inputSchema 中 integer/number/boolean 类型参数收到空白字符串。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.MemoryToolsTest#blankStringForNumericToolArgumentIsTreatedAsOmitted`

### BUG-043 店铺排行图表 6 种排序指标的数据字段与单位映射错误
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`6808a03`（2026-12-17）
- **症状**：sortBy=paidAmount/paidOrders/refundRate/avgOrderValue 时图表仍取净销售额且单位固定为“元”；退款率未换算百分比、空值被抹成 0。
- **触发条件**：ChatService.chartForTool 处理 getDataCenterBreakdown 的不同 sortBy 返回。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.ChatChartTest#breakdownChartUsesSelectedMetricAndUnitForAllSixSortFields`
  - [JUnit] `com.aierp.erp.serviceImpl.ChatChartTest#breakdownChartFallsBackToNetSalesForUnknownSortField`
  - [JUnit] `com.aierp.erp.serviceImpl.ChatChartTest#breakdownToolResultBecomesBarChartWithMetricLabel`
  - [JUnit] `com.aierp.erp.serviceImpl.ChatChartTest#nonChartToolsAndMalformedOutputAreIgnored`

### BUG-044 记忆安全：编造引用进入长期记忆、遗忘后被重新提取/摘要归档复活
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`8392d56`（2026-11-19）
- **症状**：模型编造的用户原话被写入长期记忆；用户说“忘掉 X”后，后台整理/摘要压缩又把旧内容写回，或旧矛盾锚点仍被召回。
- **触发条件**：摘要/提取返回不存在的引用；forget/deny 后后台继续整理或压缩；升级旧版锚点。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#fabricatedQuotesNeverEnterLongTermMemory`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#forgottenHistoryIsNotReextractedOrArchived`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#compactionAfterForgetCannotWriteOldTextThroughAnotherPath`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#denialBlocksExtractionAndMonthlyArchiveIncludingParaphrasedSummary`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#legacyContradictorySpillsAreNeverRecalledEvenBeforeMigration`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#mandatoryConstraintsOverBudgetFailInsteadOfSilentlyDroppingThem`

### BUG-045 记忆续读/摘要游标/超长锚点异常：超预算被静默丢弃、失败摘要推游标
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`8392d56`（2026-11-19）
- **症状**：摘要失败仍推进压缩游标丢历史；超长引用直接变长期事实；续读无法恢复被压缩的预算；无事可提取仍重复跑。
- **触发条件**：长会话摘要失败/超长 anchor/继续上一主题/无新消息时跑后台提取。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#summariesPreserveOriginalAnchorsAndRecentRawTurns`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#failedSummaryDoesNotAdvanceCursor`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#oversizedAnchorsStayInSessionAndNeverBecomeLongTermFacts`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#continuationRestoresPreviouslySpilledBudgetWithoutKeywordOrVectorMatch`
  - [JUnit] `com.aierp.erp.memory.ConversationMemoryTest#idleExtractionClosesWhenNothingNewRemains`

### BUG-046 记忆租约互斥/旧任务覆盖新知识/遗忘复活/跨用户串数据
- **模块**：AI/记忆/评测 ｜ **级别**：L3 ｜ **修复**：`8392d56`（2026-11-19）
- **症状**：并发两轮对话同时拿到租约；迟到的旧任务把新事实写回旧值；forget 水印之后旧证据复活记忆；工作状态跨用户可见。
- **触发条件**：独立 MySQL 集成测试：租约释放、迟到 job、forget/deny 写路径、服务重建。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#sameFactUpdatesAndLateJobsCannotOverwriteNewKnowledge`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#leasesExcludeConcurrentTurnsAndIgnoreWrongRelease`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#allWritePathsRespectDenialAndForgetWatermark`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#forgottenMemoryCannotBeResurrectedByOldEvidence`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#workStateSurvivesServiceRecreationAndRemainsUserScoped`
  - [JUnit] `com.aierp.erp.memory.MemoryStoreIntegrationTest#upgradeRetiresConflictingLegacyAnchorsWithoutChangingConfirmedFacts`

### BUG-047 同轮工具结果缓存跨权限串数据 / 参数顺序不同重复调用
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：不同 ef_scope 用户命中同一缓存看到对方数据；同一轮相同工具+参数重复执行；实时/工作记忆类工具被跨轮共享。
- **触发条件**：ToolResultCache 以相同参数、不同 ToolDataScope 调用；参数顺序不同；过期条目。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.ToolResultCacheTest#scopeIsolationAndArgumentOrderNormalization`
  - [JUnit] `com.aierp.erp.memory.ToolResultCacheTest#dynamicWorkMemoryAndDatacenterToolsAreNotSharedAcrossTurns`
  - [JUnit] `com.aierp.erp.memory.ToolResultCacheTest#sameTurnCacheAvoidsDuplicateInvocationAndKeepsTraceRecords`
  - [JUnit] `com.aierp.erp.memory.ToolResultCacheTest#expiredSharedEntryIsRecomputed`

### BUG-048 大工具结果分页返回时丢失数字或截断
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`8392d56`（2026-11-19）
- **症状**：工具返回大 JSON 被分页时数字精度丢失/内容被截断，模型读到错误数据。
- **触发条件**：工具返回超过单页限制的长结果，连续分页读取。
- **自动验证**：
  - [JUnit] `com.aierp.erp.memory.MemoryToolsTest#largeWorkResultsArePagedWithoutLosingDigits`

### BUG-049 AI 简报叙事编造数字，未降级为确定性模板
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`690ba19`（2026-12-19）
- **症状**：模型叙事里出现输入指标中不存在的数字（幻觉数值）仍作为 SUCCESS 返回给用户。
- **触发条件**：模型输出含编造数字；模型超时/空返回。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.BriefNarrativeServiceTest#inventedNumberFallsBackToDeterministicTemplate`
  - [JUnit] `com.aierp.erp.insight.BriefNarrativeServiceTest#missingModelTimeoutAndBlankOutputFallBack`
  - [JUnit] `com.aierp.erp.insight.BriefNarrativeServiceTest#aiNarrativeAcceptedWhenEveryNumberTracesBackToInput`
  - [JUnit] `com.aierp.erp.insight.BriefNarrativeServiceTest#whitelistAllowsPercentDecimalsAndThousandsSeparators`

### BUG-050 AI 延迟追踪未持久化/跨用户可见，库存列表被误当业务链接
- **模块**：AI/记忆/评测 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：ai_trace_run 的 total_ms/first_token_ms/tool_ms/model_ms 丢失；用户 A 能查到用户 B 的 trace 或看到别人的业务链接。
- **触发条件**：SSE timing 事件与 ai_trace_run 落库；跨用户查询 trace。
- **自动验证**：
  - [JUnit] `com.aierp.erp.trace.AiTraceServiceTest#latencySplitIsStoredAndSummarized`
  - [JUnit] `com.aierp.erp.trace.AiTraceServiceTest#runStoresModelStepToolResultAndHidesOtherUsers`
  - [JUnit] `com.aierp.erp.trace.AiTraceServiceTest#inventoryListsDoNotBecomeBusinessLinks`

### BUG-051 新增补货工具抢占旧工具路由（W02/T07 在线评测失败）
- **模块**：AI/记忆/评测 ｜ **级别**：L5 ｜ **修复**：`690ba19`（2026-12-19）
- **症状**：问「现在有哪些库存需要补货」被路由到 getReplenishmentForecast 而非 getReplenishmentSuggestions；问「预计一周内缺货 SKU」被旧工具占用。
- **触发条件**：真实模型在线评测 W02/T07 题。
- **自动验证**：
  - [在线评测题] `evaluation/ai-eval-set.json` → W02
  - [在线评测题] `evaluation/ai-eval-set.json` → T07

### BUG-052 支付为 0 时退款率空值被说成 0 / 未说明无值
- **模块**：AI/记忆/评测 ｜ **级别**：L5 ｜ **修复**：`5d9e2db`（2026-12-17）
- **症状**：支付金额为 0、refundRate 为空时，回答把退款率当 0% 展示或未说明无法计算。
- **触发条件**：在线评测 T03（指定区间）遇到空退款率。
- **自动验证**：
  - [在线评测题] `evaluation/ai-eval-set.json` → T03
  - [静态片段] `evaluation/ai-eval.ps1` 包含「为空且回答未说明无值」

### BUG-053 评测数值校验假阴性：全文数字匹配，错位数字也能通过
- **模块**：AI/记忆/评测 ｜ **级别**：L3 ｜ **修复**：`06eda9e`（2026-12-17）
- **症状**：回答把支付金额 50、成功退款 300、净销售额 250 张冠李戴，或只堆砌数字没有指标名，原校验仍判通过。
- **触发条件**：ai-eval 离线反例自测构造数值互换/仅堆数字/表格列错位回答。
- **自动验证**：
  - [脚本] `evaluation/ai-eval.ps1` → 「正例：指标名与对应数值绑定通过」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：支付金额/成功退款数值互换被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：仅堆砌数字缺少指标名被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：表格本期/上期列错位被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：洞察回答缺少规则建议内容被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：洞察回答异常日期错误被拒」

### BUG-054 决策唯一键未区分店铺，scoped 与全域决策互相覆盖状态
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`60f86e0`（2026-12-19）
- **症状**：给店铺生成的简报建议复用了全域决策 ID，采纳单店建议改变了全域建议状态；不同店铺同类型建议只有一条。
- **触发条件**：先全域生成简报，再按 shop=1:1 生成；或反之。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#scopedBriefDecisionsAreIsolatedFromGlobalAndLegacyRowsAreReused`

### BUG-055 旧版决策键数据迁移/新旧键冲突导致重复记录或阻断后续建议
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`a167ad2`（2026-12-19）
- **症状**：旧版不含店铺的 suggestion_key 升级后重复生成记录；新旧键冲突时阻塞同一批后续建议生成。
- **触发条件**：表中存在旧版 suggestion_key、店铺决策先于全域决策生成等场景。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#globalFirstMigratesLegacyShopAndCreatesIndependentDecision`
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#duplicateScopedKeyDoesNotBlockGlobalOrFollowingSuggestions`
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#duplicateScopedKeyReusesCanonicalDecisionAndKeepsHistory`

### BUG-056 积压回看判定错误：库存只降一点就认为改善
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`60f86e0`（2026-12-19）
- **症状**：积压建议（OVERSTOCK）回看时只要可售天数比原来低就判 IMPROVED，即使仍处于严重积压区间。
- **触发条件**：积压建议回看；库存从 700 天降到 100 天（仍 >60 天）。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#overstockReviewOnlyImprovesWhenExitingOverstockZone`

### BUG-057 采纳前就开始算回看窗口，采纳后立刻被判定效果
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`d83a4bb`（2026-12-19）
- **症状**：建议采纳几天后才执行，回看却把采纳日之前的销售数据算进 after 窗口，导致误判。
- **触发条件**：建议生成后延迟多日才采纳，再触发回看。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#lateAdoptionSalesReviewUsesPostAdoptionWindow`

### BUG-058 指定历史批次的查询回退到最新批次
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`60f86e0`（2026-12-19）
- **症状**：按 batchId 查历史简报/指标时找不到却拿最新快照顶上，历史回看结果失真。
- **触发条件**：请求一个不存在/已归档的 batchId。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#requestedBatchNeverFallsBackToOtherHistoricalBatch`

### BUG-059 补货预测口径：最小起订量/箱规、在途采购、店铺规则、缺数据源
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`d83a4bb`（2026-12-19）
- **症状**：补货量没先满足起订量再按箱规取整；未扣减在途采购/已审核单据；店铺专属补货规则不生效；缺数据源时把未知量当 0 且无告警。
- **触发条件**：配置 reorder 规则与审批中采购单、在途采购单；分店铺规则；缺少历史销量列。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#forecastAppliesMinOrderBeforePackRounding`
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#forecastDeductsInTransitPurchaseAndApprovedDocumentsOnly`
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#forecastUsesShopSpecificReorderRules`
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#missingSourcesKeepKnownQuantitiesAndWarn`

### BUG-060 经营分析 SSE 广播与站内通知未按权限过滤
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`60f86e0`（2026-12-19）
- **症状**：无 insight 权限的账号能收到 SSE 经营分析广播；通知列表可见 source=insight 消息；已读操作会批量清掉经营消息。
- **触发条件**：无权限账号登录后监听 SSE / 查询通知 / 单条已读 / 全部已读。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightRegressionTest#sseBroadcastFilterAndInsightAccessHelper`
  - [脚本] `evaluation/e2e-insight.ps1` → 「无权限账号读简报列表被拒绝」
  - [脚本] `evaluation/e2e-insight.ps1` → 「无权限账号读决策列表被拒绝」
  - [脚本] `evaluation/e2e-insight.ps1` → 「无权限账号读取通知列表不包含经营分析消息（source=insight）」
  - [脚本] `evaluation/e2e-insight.ps1` → 「无权限账号单条已读不会清除经营消息」
  - [脚本] `evaluation/e2e-insight.ps1` → 「无权限账号全部已读保留经营消息」

### BUG-061 归因不闭合：Δ净销售额 ≠ 当期-基期 ≠ Δ支付金额 − Δ成功退款
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`690ba19`（2026-12-19）
- **症状**：归因结果与期间差值对不上；按店铺拆分的 Δ 合计不等于总 Δ；SKU 权重分摊不闭合；退款率效应分解错误。
- **触发条件**：生成周期对比归因，分别按店铺/SKU/退款率结构拆解。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.AttributionServiceTest#netSalesDeltaClosesExactlyAndDecomposesByShop`
  - [JUnit] `com.aierp.erp.insight.AttributionServiceTest#skuAttributionAllocatesByWeightAndCloses`
  - [JUnit] `com.aierp.erp.insight.AttributionServiceTest#refundRateDecomposesIntoVolumeAndDenominatorEffects`
  - [脚本] `evaluation/e2e-insight.ps1` → 「归因接口闭合：Δ净销售额 = 当期-基期 = Δ支付金额 − Δ成功退款」
  - [脚本] `evaluation/e2e-insight.ps1` → 「按店铺拆分的 Δ净销售额 合计等于总 Δ净销售额」

### BUG-062 经营简报核心指标/退款率/客单价与数据中台不一致
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`690ba19`（2026-12-19）
- **症状**：简报的净销售额/支付/退款/订单数与同批次中台指标不同，退款率或客单价公式错误。
- **触发条件**：生成每日经营简报并与同 batch 中台指标对照。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.BusinessBriefServiceTest#briefMatchesDataCenterMetricsAndExposesComparisonsAndRisks`
  - [JUnit] `com.aierp.erp.insight.BusinessBriefServiceTest#forecastComputesDaysOfStockAndSuggestedQuantity`
  - [JUnit] `com.aierp.erp.insight.BusinessBriefServiceTest#forecastHonorsReorderRulesWindowAndShopFilter`
  - [脚本] `evaluation/e2e-insight.ps1` → 「简报核心指标与数据中台同批次指标一致（净销售额/支付/退款/订单数）」
  - [脚本] `evaluation/e2e-insight.ps1` → 「简报退款率/客单价按公式计算」

### BUG-063 简报生成不幂等/通知重复推送、决策状态机非法流转、回看判定缺失
- **模块**：AI 经营分析（Insight） ｜ **级别**：L1 ｜ **修复**：`690ba19`（2026-12-19）
- **症状**：重复生成写多条简报/建议/通知；已采纳建议可再采纳或拒绝；回看 DEFERRED/IMPROVED/NO_CHANGE/WORSENED/INSUFFICIENT_DATA 覆盖不全；已拒绝建议被回看。
- **触发条件**：同一天重复 generate；重复 adopt/reject；无新快照强制回看；恢复期新快照回看；重复回看。
- **自动验证**：
  - [JUnit] `com.aierp.erp.insight.InsightFlowTest#generatePersistsBriefDecisionsAndAlertsIdempotently`
  - [JUnit] `com.aierp.erp.insight.InsightFlowTest#alertServiceHonorsSwitchAndDedupesEveryEvent`
  - [JUnit] `com.aierp.erp.insight.InsightFlowTest#decisionStateMachineRejectsIllegalTransitions`
  - [JUnit] `com.aierp.erp.insight.InsightFlowTest#reviewOutcomesCoverDeferredImprovedNoChangeWorsenedAndInsufficient`
  - [脚本] `evaluation/e2e-insight.ps1` → 「重复生成返回已有简报 generated=false」
  - [脚本] `evaluation/e2e-insight.ps1` → 「重复生成不重复落库、不重复推送」
  - [脚本] `evaluation/e2e-insight.ps1` → 「已采纳建议不可重复采纳」
  - [脚本] `evaluation/e2e-insight.ps1` → 「已采纳建议不可再拒绝」
  - [脚本] `evaluation/e2e-insight.ps1` → 「无新快照时回看全部顺延 deferred（不误判效果）」
  - [脚本] `evaluation/e2e-insight.ps1` → 「缺货建议回看判定 IMPROVED 且结论含「判定：改善」」

### BUG-064 T07 缺货回答校验过松：窗口错/否认缺货/漏 SKU/等级错/并列天数对调仍通过
- **模块**：AI 经营分析（Insight） ｜ **级别**：L3 ｜ **修复**：`a167ad2`（2026-12-19）
- **症状**：在线评测脚本对缺货回答只用宽松关键词，统计窗口 30 天、回答说“无缺货风险”、漏第 13 个 SKU、HIGH/WARN 对调或并列句天数绑错都能通过。
- **触发条件**：ai-eval.ps1 离线反例自测（3c 段）与 T07 在线题。
- **自动验证**：
  - [在线评测题] `evaluation/ai-eval-set.json` → T07
  - [脚本] `evaluation/ai-eval.ps1` → 「正例：T07 统计窗口/风险方向/缺货 SKU 完整性与可售天数一致通过」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 使用 30 天窗口即使 SKU/天数齐全也被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 回答「SKU-A 没有缺货风险」被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 遗漏部分缺货 SKU 被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 可售天数错误被拒」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 缺少第 13 个 SKU」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 不能将已识别的缺货 SKU 归为 OK」
  - [脚本] `evaluation/ai-eval.ps1` → 「反例：T07 工具只返回部分风险 SKU」

### BUG-065 健康检查接口被 JWT 过滤器拦截返回 401
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：匿名调用 GET /api/ops/health 与 /api/ops/health/live 返回 401，监控探针与负载均衡无法探活。
- **触发条件**：不带 Authorization 头访问健康检查路径。
- **自动验证**：
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#opsHealthEndpointsAreAnonymousButNotTheirSubPaths`
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#pathsMerelyContainingLoginOrConfigDoNotBypassToken`
  - [脚本] `ops/monitor/monitor.ps1` → 「/api/ops/health」

### BUG-066 健康检查异常降级判断错误或泄漏 Redis 连接串
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`dcdf64d`（2026-12-18）
- **症状**：数据库 DOWN 时仍报 UP 或 Redis 失败被误判成 DB DOWN；Redis 不可用时异常文本（含连接串）被返回给调用方。
- **触发条件**：Mock 依赖状态：DB job 过期/失败、Redis PONG/抛异常。
- **自动验证**：
  - [JUnit] `com.aierp.erp.ops.OpsHealthServiceTest#healthyWhenDatabaseJobFreshAndRedisPong`
  - [JUnit] `com.aierp.erp.ops.OpsHealthServiceTest#failedOrStaleSyncDegradesAndBrokenDatabaseIsDown`
  - [JUnit] `com.aierp.erp.ops.OpsHealthServiceTest#redisFailureDegradesButDoesNotMarkDatabaseDown`

### BUG-067 仓库残留明文凭据（京东云打印调试 URL、拼多多/抖店 Token 示例注释）
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`61b6bd4`（2026-12-20）
- **症状**：跟踪的源码注释中出现 access_token/refresh_token 明文、调试 URL 带真实凭据参数，公开仓库泄露。
- **触发条件**：git tracked 文本文件中出现 pk-/sk- 私有 key、UUID 形式 token 或长 token 字面量。
- **自动验证**：
  - [卫生检查] `evaluation/regression/hygiene-check.ps1` → H-01
  - [静态片段] `open-sdk/src/main/java/com/aierp/open/dou/model/Token.java` 包含「access_token : &lt;redacted&gt;」
- **备注**：61b6bd4 清理了京东云打印调试 URL 与拼多多示例 token；2026-12-20 新增卫生门禁 H-01 时又扫出抖店 Token.java 示例注释中的明文 token 并脱敏（1bba56a）。

### BUG-068 docker-compose 漏挂数据库迁移（系统配置菜单缺失）
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`2b241dc`（2026-12-17）
- **症状**：docker compose 首次初始化的库缺少 20261215 系统配置菜单迁移，菜单不显示。
- **触发条件**：对比 docs/migrations/*.sql 与 docker-compose.yml 的 volumes 挂载。
- **自动验证**：
  - [卫生检查] `evaluation/regression/hygiene-check.ps1` → H-02

### BUG-069 数仓脚本硬编码旧项目绝对路径，仓库移动后运行失败
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`789444b`（2026-12-17）
- **症状**：_patch.py 写死旧目录 C:/Users/.../Desktop/AI_ERP/...；my.ini/启动脚本的 datadir 不随仓库位置解析；换目录后数仓启动/生成数据找不到文件。
- **触发条件**：仓库移动/拷贝到其他目录后运行 warehouse/rt/start_rt.ps1 或 etl 脚本。
- **自动验证**：
  - [卫生检查] `evaluation/regression/hygiene-check.ps1` → H-03

### BUG-070 运营测试每个方法新建 TCP 连接，本地端口耗尽
- **模块**：运维/仓库卫生 ｜ **级别**：L1 ｜ **修复**：`d9a769d`（2026-12-18）
- **症状**：OperationsTest 连续创建 DriverManagerDataSource 连接导致本地端口/缓冲区耗尽，跑全量后端测试偶发失败。
- **触发条件**：无 MySQL 测试库 env（H2）或本地重复跑 OperationsTest。
- **自动验证**：
  - [静态片段] `erp-api/src/test/java/com/aierp/erp/operations/OperationsTest.java` 包含「复用连接池避免每次都新建 TCP 连接」
  - [静态片段] `erp-api/src/test/java/com/aierp/erp/operations/OperationsTest.java` 包含「new HikariDataSource()」

### BUG-071 T07 误判排除名单、剩余库存、未来缺货风险及日期归属
- **模块**：AI 经营分析（Insight） ｜ **级别**：L3 ｜ **修复**：`48399e3`（2026-12-20）
- **症状**：漏掉 WARN 的排除名单和错填的预警等级可通过，带加粗的补货目标、条件预警及后置交期标签被误拒。
- **触发条件**：两种库存工具返回相同风险 SKU 时，对同一组回答分别执行 3c 正反例自测。
- **自动验证**：
  - [脚本] `evaluation/ai-eval.ps1` → 「T07 双工具」
  - [在线评测题] `evaluation/ai-eval-set.json` → T07

### BUG-072 订单列表分页忽略 PageQuery 排序条件（orderByColumn 未写入 SQL）
- **模块**：订单 ｜ **级别**：L1 ｜ **修复**：`a6a5daf`（2026-12-20）
- **症状**：/order/list?pageNum=1&pageSize=10 返回的是主键顺序的旧订单，而不是按 order_time 倒序的最新订单；深分页基准中列表与游标同页 ID 不一致。
- **触发条件**：PageQuery 传入 orderByColumn=order_time,id、isAsc=desc 并走 MyBatis-Plus 分页拦截器时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#pageOrderFromPageQueryIsWrittenIntoPagedSql`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#multipleOrdersKeepGivenColumnAndDirection`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#existingOrderByInOriginalSqlIsNotDuplicated`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#unsafeOrderColumnIsIgnored`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#qualifiedColumnAliasIsAllowed`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#pageWithoutOrdersIsUnchangedExceptLimit`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#orderTimeTieBreakUsesIdDescForStablePaging`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#shallowOrderPageKeepsPlainLimitButDeepPageUsesDeferredJoin`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationInterceptorTest#deepPageWithJoinExpressionOrExplicitOrderFallsBackToPlainLimit`

### BUG-073 平台拉单子项 refund_status 落 NULL 触发拆箱 NPE、缺确定性子单号与跨店子单串改（H-01）
- **模块**：订单/售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：平台拉取订单子项不写 refundStatus 落 NULL，手动申请售后 !=1 拆箱抛 NPE；PDD 等子单无 subOrderId 拼合成串对不上；子单查重缺 shopId 跨店误改。
- **触发条件**：平台拉单写入 oms_shop_order_item/o_order_item 时子单 refund_status 为 NULL，或两店铺存在相同 orderId/subOrderId。
- **自动验证**：
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#saveOrderNormalizesItemDefaultsAndScopesDedupeByShop`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#crossShopSubOrderNumNeverMutatesOtherShopItems`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#pddOrderItemsGetSubOrderIdAndDefaults`
  - [静态片段] `docs/migrations/20261231_refund_status_default.sql` 包含「UPDATE o_order_item SET refund_status = 1 WHERE refund_status IS NULL」
  - [静态片段] `docker-compose.yml` 包含「16-refund-status-default.sql」

### BUG-074 平台售后 oms_shop_refund 14 个 NOT NULL 列缺失导致 INSERT 必败与拉取假成功推进水位（H-05）
- **模块**：售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：saveRefund 未兜底 order_amount/product_id/sku_id/order_status 等 NOT NULL 列报 Field doesn't have a default value；skuId 为 NULL 时重复插入；saveRefund/syncRefund 失败仍计成功并推进水位。
- **触发条件**：平台售后报文缺子单/商品关联字段或金额字段为 null，或保存成功但 ERP 汇聚返回非 0 code。
- **自动验证**：
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#saveRefundFillsAllNotNullColumnsWithoutPlatformItemFields`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#saveRefundIsIdempotentWhenSkuIdNull`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#pddPullRefundDoesNotReportSuccessWhenSaveFails`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#pddPullRefundDoesNotAdvanceWatermarkOrReportSuccessWhenSyncFails`

### BUG-075 七大平台售后状态码/类型码未映射标准域与 statusCode/statusName/refundStatus/subOrderId 缺失（MH-01）
- **模块**：售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：PDD 原生状态码透传使退款中显示售后成功、关闭/成功单标签空白；TAO 字符串状态 getIntValue 归 0；JD 把 approveResult 写入 refund_status；refundStatus 默认 0 致中台漏算。
- **触发条件**：PDD/TAO/JD/DOU/WEI/KWAI/XHS 拉取售后调用各自 toRefund/xxxRefund 转换器时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#pddRefundMapsRawStatusAndTypeToStandardDomain`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#taoRefundMapsStringStatusAndOidToSubOrderId`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#jdRefundMapsServiceStatusOrderAmountAndCount`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#douRefundMapsStatusTypeAndSkuOrderId`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#weiRefundMapsStatusesTypesAndUnknownSafely`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#xhsRefundMapsStatusAndReturnType`
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#kwaiRefundMapsUnknownStatusIntoStandardDomain`

### BUG-076 售后汇聚误关主单、售后关闭子单不回退、关闭码 11/13 混用与订单同步假成功（H-06）
- **模块**：订单/售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：查 refundStatus=1 空集或任一子单退成功即关主单；售后关闭后子单仍卡在 2；部分退数量也关主单；主单与子单跨店污染；同步失败仍返回成功。
- **触发条件**：ShopRefundIngress 或 ShopOrderMessageWork 同步售后/订单到 o_refund、o_order_item、o_order_stocking、o_order 时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#shopOrderSyncKeepsNormalOrderOpenWithDefaultsAndIsIdempotent`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#closedRefundRestoresItemStatusAndOnlyFullRefundClosesOrder`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#crossShopSubOrderNumNeverMutatesOtherShopItems`
  - [静态片段] `service/src/main/java/com/aierp/service/impl/refund/ShopRefundIngress.java` 包含「orderRefundConverger.reconcileOrder(shopId, orderNum);」

### BUG-077 手动添加售后 addRefund 拆箱 NPE、跨店错列更新 o_order_item 且不同步 ERP o_refund（M-04）
- **模块**：售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：子单 refundStatus 为 NULL 时 !=1 抛 NPE；用 sub_order_id 比 sub_order_num 且不带 shopId 跨店误改；插入 oms_shop_refund 后不调汇聚导致 o_refund 无记录；无金额类型校验。
- **触发条件**：ShopRefundController /addRefund 对平台订单子项发起手动售后时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#manualAddRefundPersistsOrefundAndConsistentTimestamps`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#manualAddRefundRejectsInvalidTypeAmountAndProcessedStatusWithoutNpe`

### BUG-078 oms_shop_refund 双时间列混写哨兵值 update_time=0 与 update_on=NULL（L-08）
- **模块**：售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：手动添加写 create_time 秒级而 update_time=0、update_on=NULL；saveRefund 插入分支不赋 updateOn，导致按 update_time/update_on 对账或报表漏算。
- **触发条件**：saveRefund 插入分支与 addRefund 写 oms_shop_refund 时间字段时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#manualAddRefundPersistsOrefundAndConsistentTimestamps`
  - [静态片段] `service/src/main/java/com/aierp/service/impl/ShopRefundServiceImpl.java` 包含「refund.setUpdateOn(now);」

### BUG-079 6 个未接线平台专属死 *RefundIngress 与 ORefundService 死声明滞留容器及枚举 CANCEL 码错写 COMPLETE（7.1）
- **模块**：售后 ｜ **级别**：L1 ｜ **修复**：`75098a2`（2026-12-31）
- **症状**：Jd/Jdvc/Tao/Pdd/Dou/Wei RefundIngress 0 外部调用却注入 Spring，内部含硬写 2、空 orderNum 拼子单号、关单码混用等雷；EnumShopOrderStatus.CANCEL.code 误写 COMPLETE 使 getStatus("COMPLETE") 二义。
- **触发条件**：后续开发者误将活链路接到旧平台专属 Ingress 或调用 EnumShopOrderStatus.getStatus(code) 时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.pull.PlatformRefundMappingContractTest#legacyPlatformRefundIngressDeadClassesAndMethodsRemoved`
  - [静态片段] `common/src/main/java/com/aierp/enums/PlatformRefundStatusMapper.java` 包含「class PlatformRefundStatusMapper」

### BUG-080 业务控制器大面积缺失 @PreAuthorize 导致任意登录用户可越权出入库/手动发货/改绑SKU/删店铺商品/改售后，且无静态门禁兜底（H-03 A面）
- **模块**：安全-方法级鉴权 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：A组9个及B组6个核心Controller大量Mapping方法既无@PreAuthorize也无权限守卫；前端按钮无v-hasPermi或有v-hasPermi而后端不校验，普通登录账号可直接调用写接口。
- **触发条件**：持有任意有效普通后台账号Token直接调用出入库、手动发货、SKU改绑、售后处理、店铺商品删除等未加注解的接口。
- **自动验证**：
  - [JUnit] `com.aierp.erp.security.ControllerSecurityGateTest#everyMappingEndpointIsExplicitlyAuthorizedOrExempt`
  - [JUnit] `com.aierp.erp.security.ControllerSecurityGateTest#selfOnlyWriteAllowlistMatchesOnlyExistingAnnotatedMethods`
  - [JUnit] `com.aierp.erp.security.ControllerSecurityGateTest#strictGroupControllersEveryEndpointHasPreAuthorize`
  - [JUnit] `com.aierp.erp.security.ControllerSecurityGateTest#whitelistMatchersContainNoWildcardPatternsAndUseExactPaths`

### BUG-081 69个接口与大量前端 v-hasPermi 权限码在 sys_menu 树中不存在F节点，角色权限树无勾选项导致非超管恒403/按钮消失（H-03 B面）
- **模块**：安全-权限树 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：叠加迁移后 sys_menu 仅19个含冒号权限码，39个@PreAuthorize码与28个v-hasPermi码未入树；PermissionService仅精确匹配不支持通配，只有userId=1有*:*:*。
- **触发条件**：非超管角色访问带@PreAuthorize但权限码未入树的接口（如system:role:*、goods:goods:*）或管理员试图在角色管理中授权。
- **自动验证**：
  - [JUnit] `com.aierp.erp.security.ControllerSecurityGateTest#allPreAuthorizeAndFrontendHasPermiCodesExistInSysMenuTree`
  - [JUnit] `com.aierp.erp.security.NonAdminAuthorizationMatrixTest#nonSuperAdminOnlyExecutesExplicitlyGrantedPermissions`
  - [JUnit] `com.aierp.erp.security.NonAdminAuthorizationMatrixTest#nonSuperAdminWithEmptyPermissionsIsDeniedEvenWithNonAdminRoleKey`
  - [JUnit] `com.aierp.erp.security.NonAdminAuthorizationMatrixTest#nonSuperAdminCannotUseFakePrefixToSatisfyExactPermission`
  - [静态片段] `docker-compose.yml` 包含「17-permission-f-nodes.sql」
  - [静态片段] `docs/migrations/20261231_permission_f_nodes.sql` 包含「WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'shop:shop:edit');」

### BUG-082 SysOpenAuth全类无鉴权且明文返回AppSecret、edit批量赋值可篡改密钥与白名单；ShopPlatform泄露appSecret且掩码会覆盖真密钥（H-03关联密钥泄露）
- **模块**：安全-密钥与上传保护 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：SysOpenAuth 5个接口无任何权限校验、返回实体含明文appSecret、edit直接updateById前端实体；ShopController getPlatform/platformList返回明文appSecret，edit传掩码会把真密钥改成******；ImageUploadController未限定POST。
- **触发条件**：普通登录账号调用 /api/sys-api/openAuth/* 或 /api/oms-api/shop/platform* 读取或覆盖密钥配置。
- **自动验证**：
  - [JUnit] `com.aierp.erp.security.SysOpenAuthSecurityTest#listNeverReturnsPlaintextAppSecret`
  - [JUnit] `com.aierp.erp.security.SysOpenAuthSecurityTest#detailNeverReturnsPlaintextAppSecret`
  - [JUnit] `com.aierp.erp.security.SysOpenAuthSecurityTest#editWhitelistOnlyUpdatesAllowedFieldsAndKeepsSecretWhenMasked`
  - [JUnit] `com.aierp.erp.security.SysOpenAuthSecurityTest#editUpdatesSecretWhenExplicitlyProvidedAndNeverAllowsClientAuditFields`
  - [JUnit] `com.aierp.erp.security.SysOpenAuthSecurityTest#addGeneratesStrongSecretWhenBlankAndIgnoresClientAuditFields`
  - [JUnit] `com.aierp.erp.security.ShopPlatformSecretSecurityTest#getPlatformMasksAppSecret`
  - [JUnit] `com.aierp.erp.security.ShopPlatformSecretSecurityTest#platformListMasksAppSecret`
  - [JUnit] `com.aierp.erp.security.ShopPlatformSecretSecurityTest#editKeepsStoredSecretWhenMaskedAndRestrictsEditableFields`
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/controller/sys/ImageUploadController.java` 包含「@AuthenticatedOnly」

### BUG-083 AuthenticationExceptionHandler返回HTTP 200且body code=500并透内部异常消息；JWT过滤器与Security白名单不一致且endsWith后缀放行；CI/Nightly探活依赖错误200（M-03）
- **模块**：安全-认证入口与白名单 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：未认证请求经部分路径进入EntryPoint后返回HTTP 200+code=500与英文Spring Security异常；JWT跳过名单不区分GET/POST且url.endsWith放行任意后缀；CI探活GET /api/sys-api/login期望200。
- **触发条件**：请求落在JWT跳过名单但不在permitAll的HTTP方法/路径组合，或CI/Nightly在修好401后执行健康探活。
- **自动验证**：
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#entryPointReturnsHttp401JsonWithoutLeakingExceptionMessage`
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#jwtFilterAnonymousCheckIsMethodAwareAndDoesNotUseSuffixMatching`
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#opsHealthEndpointsAreAnonymousButNotTheirSubPaths`
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#loginCaptchaAndPlatformCallbacksStayAnonymous`
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#onlyWhiteListedPublicConfigKeysAreAnonymous`
  - [JUnit] `com.aierp.security.JwtAnonymousPathsTest#pathsMerelyContainingLoginOrConfigDoNotBypassToken`
  - [静态片段] `.github/workflows/ci.yml` 包含「http://127.0.0.1:18088/api/ops/health/live」
  - [静态片段] `.github/workflows/nightly-regression.yml` 包含「/api/ops/health/live」

### BUG-084 CORS配置 allowedOriginPattern(*) 且 allowCredentials=true、方法与请求头全通配（L-04①）
- **模块**：安全-CORS跨域 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：SecurityConfig corsConfigurationSource 使用 addAllowedOriginPattern("*")、allowCredentials(true) 与全通配方法/请求头，任意Origin均被回显放行。
- **触发条件**：跨域请求来自非受信站点Origin，或结合URL token等方式进行跨域凭证读取。
- **自动验证**：
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#corsUsesExplicitAllowedOriginsAndDisablesCredentialsAndWildcard`
  - [静态片段] `erp-api/src/main/resources/application.yml` 包含「allowed-origins: ${SECURITY_CORS_ALLOWED_ORIGINS:」

### BUG-085 未配置AccessDeniedHandler导致403走容器/error非AjaxResult结构，前端只弹英文Request failed with status code 403且并发401重复弹窗未捕获取消（L-04②）
- **模块**：安全-403响应与前端拦截 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：@PreAuthorize拒绝后走默认AccessDeniedHandlerImpl产生容器默认错误页；request.ts非401分支用error.message弹英文提示；多个并发401各弹一个确认框且取消产生unhandled rejection。
- **触发条件**：已登录但无权限用户调用受@PreAuthorize保护的接口，或会话过期时页面并发发出多个请求。
- **自动验证**：
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#accessDeniedHandlerReturnsHttp403ChineseJson`
  - [前端] `vue3/tests/httpError.test.ts` → 「HTTP 403 优先展示后端中文 msg，缺省时提示联系管理员授权」
  - [前端] `vue3/tests/httpError.test.ts` → 「HTTP 401 与 500 分别返回重登动作和中文服务端错误信息」
  - [前端] `vue3/tests/httpError.test.ts` → 「并发多个 401 只弹一次重新登录框，用户取消后不抛未处理异常且复位锁」
  - [前端] `vue3/tests/httpError.test.ts` → 「重新登录确认后执行清理回调，完成后锁释放」
  - [静态片段] `security/src/main/java/com/aierp/security/SecurityConfig.java` 包含「.accessDeniedHandler(accessDeniedExceptionHandler)」

### BUG-086 TokenService用全局replace去Bearer前缀、放行裸Token请求头且token.header配置项被注释成僵尸配置（L-05）
- **模块**：安全-Token解析 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：getToken硬编码读Authorization头并用token.replace全局替换所有Bearer子串；不带Bearer的裸串直接拿去查Redis；@Value header字段被注释，修改token.header不生效且JwtAuthenticationTokenFilter留死字段TOKEN_HEADER。
- **触发条件**：运维配置token.header自定义请求头、客户端漏写Bearer前缀发送裸Token，或Token字符串内部包含Bearer子串。
- **自动验证**：
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#tokenServiceDeclaresConfigurableHeaderField`
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#tokenServiceStripsOnlyLeadingBearerPrefixNotMiddleOccurrences`
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#tokenServiceRejectsNonBearerAuthorizationHeader`
  - [静态片段] `security/src/main/java/com/aierp/security/TokenService.java` 包含「bearer.substring(Constants.TOKEN_PREFIX.length())」

### BUG-087 分页基准 bad-hasmore 自测 fixture 恒写 hasMore=false 导致末页恰好满足期望、随机深分页约25%概率假失败
- **模块**：回归测试框架 ｜ **级别**：L1 ｜ **修复**：`11019ab`（2026-12-31）
- **症状**：SELF 中“fixture 分页基准：空数据/错误数据/边界SQL失败均 exit1，正常数据 exit0”随机断言失败：cursorDeepVerified 偶发为 1 而非 0，与业务代码改动无关。
- **触发条件**：Rows=1000、DeepSamples=3 时，深分页随机页号取自 90..100，末页第100页真实 hasMore 即为 false，fixture bad-hasmore 也恒返回 false 使末页 hasMore 与 nextCursor 恰好正确且 ID 与独立 SQL 一致，3 次随机抽样命中末页概率约 24.85%。
- **自动验证**：
  - [静态片段] `evaluation/regression/selftest-runner.ps1` 包含「if ($mode -eq 'bad-hasmore') { $hasMore = (-not $realHasMore) }」
- **备注**：按 AGENTS.md 第2节说明测试框架断言/fixture调整原因并经仓库所有者全权授权确认：未删除、未修改、未放宽 selftest-runner.ps1 中任何 Assert 断言（cursorDeepVerified -eq 0、exitCode=1、firstPageOk=false、issues含 hasMore=false，期望=true 等全部原样保留且原样通过）；仅将 fixture 的故障注入从“恒写 hasMore=false（在真实无下一页的末页恰好等于真值、漏注故障）”改为“反转真实 hasMore（每页都返回错误的 hasMore）”，故障注入覆盖面严格增强（100% 页注错而非仅非末页注错），确定性消除末页随机蒙对。修复后完整 SELF 实测 24/24 PASS、exit 0。

### BUG-088 动态路由 name 取末段 capitalize 致同名末段菜单（Config/Overview）冲突互顶、嵌套路由 name 丢失或空串、标签页串页与目标页 404
- **模块**：系统菜单与前端路由（H-02） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：/ai/config 与 /system/config、/operations/overview 与 /data-center/overview 生成同名路由（Config、Overview），vue-router addRoute 后注册的同 name 路由顶掉先注册者，先注册菜单点击 404；菜单布局层 name='' 与子路由重名引发告警；前端缺少按完整路径生成命名空间路由名的防御。
- **触发条件**：seed dump 72 条菜单 + 4 个菜单迁移共 ≥70 个 M/C 菜单同树加载时，末段 path 同名（config、overview）即触发路由名碰撞与相互覆盖。
- **自动验证**：
  - [JUnit] `com.aierp.erp.menu.SysMenuRouteNameTest#collidingLeafSegmentsGetNamespacedRouteNames`
  - [JUnit] `com.aierp.erp.menu.SysMenuRouteNameTest#menuFrameWrapperDoesNotForceEmptyNameCollisionAndLeafNamesAreUnique`
  - [JUnit] `com.aierp.erp.menu.SysMenuRouteNameTest#realSeedAndMigrationMenusProduceUniqueNamesAndAllCriticalUrlsResolve`
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：normalizeMenuRoutes 对同名末段菜单生成唯一名称且与注册顺序无关（H-02）」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：真实菜单树 + 权限过滤 dynamicRoutes 在 vue-router 中零重名且关键 URL 与隐藏参数路由全部可达」
  - [静态片段] `service/src/main/java/com/aierp/service/impl/SysMenuServiceImpl.java` 包含「buildPascalRouteName」
- **备注**：后端 buildMenus 共享全树 usedNames，按完整 URL 分词生成 PascalCase 路由名（/ai/config→AiConfig、/system/config→SystemConfig），isMenuFrame 外层容器 name 置 null；前端新增纯 TS routeHelpers.ts 以同样命名空间规则兜底，GenerateRoutes 清理上一次注册的 registeredRouteNames 与 CatchAllRoute 再统一注册，避免切换账号残留旧路由。

### BUG-089 采购裸 LocalDateTime 字段无 Jackson 格式兼容致空格/纯日期入参 HTTP 400、UTC toISOString 默认日期跨日偏移、确认入库跳转不存在页面
- **模块**：采购与入库时间契约（H-04） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：PUT /purchase/ship/confirmReceipt、PUT /purchase/updateStatus（supplierDeliveryTime）、POST /purchase/ship/createStockInEntry（receiptTime）传 '2026-12-31 10:20:30' 或 '2026-12-31' 时 Jackson 默认 ISO 解析抛 InvalidFormatException 返回 400；前端 3 处用 new Date().toISOString().slice(0,10) 在东八区 00:00–08:00 默认成昨天；create_stock_in_entry.vue 成功后跳 /purchase/purchase_ship_list 落到 404。
- **触发条件**：接口调用方或前端表单传空格分隔日期时间或纯日期字符串；UTC+8 凌晨时段打开入库/采购页；确认入库成功后点击跳转。
- **自动验证**：
  - [JUnit] `com.aierp.erp.config.JacksonLocalDateTimeConfigTest#confirmReceiptShipEntityParsesSpaceDateOnlyAndIsoStrings`
  - [JUnit] `com.aierp.erp.config.JacksonLocalDateTimeConfigTest#optionRequestAndStockInBoParseDateOnlyAndMinutePrecision`
  - [JUnit] `com.aierp.erp.config.JacksonLocalDateTimeConfigTest#invalidCalendarDatesAndGarbageStringsAreRejected`
  - [JUnit] `com.aierp.erp.config.JacksonLocalDateTimeConfigTest#blankAndNullValuesBecomeNullWithoutBreakingOtherFields`
  - [JUnit] `com.aierp.erp.config.JacksonLocalDateTimeConfigTest#explicitOffsetAndEpochMillisUseGmtPlusEight`
  - [JUnit] `com.aierp.erp.web.PurchaseDateAndTimeRangeHttpTest#confirmReceiptHttpParsesSpaceAndDateOnlyStringsIntoEntity`
  - [JUnit] `com.aierp.erp.web.PurchaseDateAndTimeRangeHttpTest#confirmReceiptHttpRejectsInvalidCalendarAndGarbageWith400BeforeService`
  - [JUnit] `com.aierp.erp.web.PurchaseDateAndTimeRangeHttpTest#updateStatusHttpParsesDateOnlySupplierDeliveryAndRejectsBadWith400`
  - [JUnit] `com.aierp.erp.web.PurchaseDateAndTimeRangeHttpTest#createStockInHttpParsesReceiptDateOnlyIntoBoAndRejectsBadWith400`
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「本地默认日期门禁：采购页面默认日期禁止用 UTC toISOString 切片造成跨日偏移」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「孤儿页与死链门禁：假入库页和 product_lib 孤儿目录已清理，正式页面完整且返回列表死链已修复」
- **备注**：全局 Jackson 3 JsonMapperBuilderCustomizer 注册宽松 LocalDateTime 反序列化（支持 yyyy-MM-dd HH:mm:ss[.SSS]、yyyy-MM-dd HH:mm、yyyy-MM-dd、ISO、带偏移转 GMT+8、epoch 毫秒；非法日历日如 2026-02-30 仍 HTTP 400），不覆盖字段级显式 @JsonFormat；前端统一 dayjs().format('YYYY-MM-DD')，入库成功跳真实菜单 URL /purchase/purchase_stock_in_list（菜单 2121）。

### BUG-090 dynamicRoutes 未接入权限路由生成、用户列表“分配角色”handleAuthRole 仅写 TODO、选择用户 /select 无显式子路由致入口断链或全员可达
- **模块**：隐藏权限路由与角色分配入口（MH-02） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：index.ts 导出 dynamicRoutes 但 permission.ts GenerateRoutes 从不合并，AuthRole/AuthUser/Data 隐藏页刷新或直接输入 URL 即 404；若全局无过滤注册则未授权用户也能进入；用户管理 handleAuthRole 只有 TODO 注释点击无反应；authUser.vue 点击添加用户 router.push 到 /select 无对应路由落 404。
- **触发条件**：点击用户管理行内分配角色按钮、访问 /system/user-auth/role/:id、/system/role-auth/user/:roleId 及其 /select、/system/dict-data/index/:dictId。
- **自动验证**：
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：dynamicRoutes 包含用户角色、角色用户（含选择用户）、字典数据权限路由并由 router 导出」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「用户分配角色入口门禁：handleAuthRole 不再保留 TODO 且跳转到 user-auth/role 路由」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：全仓源码中的 router.push / router.replace / router-link 字面量目标均不落入 404（L-02 / MH-02 / MH-05）」
  - [静态片段] `vue3/src/router/dynamicRoutes.ts` 包含「AuthUserSelect」
  - [静态片段] `vue3/src/views/system/user/index.vue` 包含「'/system/user-auth/role/' +」
- **备注**：dynamicRoutes.ts 通过懒加载声明三棵权限路由（system:user:edit / system:role:edit / system:dict:list），permission.ts 按 userStore.permissions 过滤并 ensureUniqueRouteNames 后与后端菜单路由统一注册；按审计备选方案保留 selectUser.vue 整页形态并显式注册 /system/role-auth/user/:roleId(\d+)/select 子路由（meta.activeMenu=/system/role），AppMain 按 route.path 作 key 保证返回 AuthUser 时重新拉取已分配用户。

### BUG-091 el-date-picker value-format 使用小写 yyyy/dd（dayjs 非日期 token）致提交字面值或错误日期字符串
- **模块**：日期控件格式规范（MH-03） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：全仓 18 处 value-format="yyyy-MM-dd" 或 "yyyy-MM-dd HH:mm:ss" 在 Element Plus dayjs 格式化下不被识别为年/日 token（dayjs 规范为大写 YYYY、DD），导致日期筛选与表单提交值不是预期 yyyy-MM-dd 字符串。
- **触发条件**：供应商、采购订单创建/详情/列表、采购发货/入库单、参数配置、字典、角色页面任意日期选择控件选值或清空后重选。
- **自动验证**：
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「日期格式门禁：value-format 严禁小写 yyyy 或 dd（dayjs token 规范）」
  - [静态片段] `vue3/src/views/system/dict/index.vue` 包含「value-format="YYYY-MM-DD"」
  - [静态片段] `vue3/src/views/purchase/order/list.vue` 包含「value-format="YYYY-MM-DD"」
- **备注**：18 处 value-format 全部改为 YYYY-MM-DD 或 YYYY-MM-DD HH:mm:ss（含删除孤儿 stock_in.vue 中 1 处）；其中传纯日期给 LocalDateTime 的 3 处与全局 Jackson 宽松解析（支持 yyyy-MM-dd）闭环一致并有 HTTP 测试覆盖。

### BUG-092 参数配置用 addDateRange 传 params[beginTime] 而 SysConfig 只有顶层 beginTime/endTime 致筛选完全失效；字典/角色 XML 列上套 date_format 致索引失效
- **模块**：参数/字典/角色时间筛选（MH-04） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：参数配置页选创建时间后请求带 params[beginTime] 而 SysConfig 顶层 beginTime/endTime 为 null，查询不过滤时间；SysDictTypeMapper.xml 与 SysRoleMapper.xml 对 create_time 列使用 date_format(...,'%y%m%d') 函数包裹，无法走索引且 '%y' 两位年份在跨世纪比较时错误。
- **触发条件**：参数配置列表选择日期范围点击搜索；字典类型或角色列表按创建时间范围过滤。
- **自动验证**：
  - [JUnit] `com.aierp.erp.web.PurchaseDateAndTimeRangeHttpTest#configDictRoleTimeRangeHttpBindExpectedParameterLocations`
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「时间筛选门禁：参数配置传顶层 beginTime/endTime，字典与角色 SQL 去掉列上 date_format 函数」
  - [静态片段] `mapper/src/main/resources/mapper/sys/SysDictTypeMapper.xml` 包含「concat(#{params.beginTime}, ' 00:00:00')」
  - [静态片段] `mapper/src/main/resources/mapper/sys/SysRoleMapper.xml` 包含「concat(#{params.beginTime}, ' 00:00:00')」
- **备注**：SysConfig 用顶层 beginTime/endTime（后端 DateHelper.normalizeDateRange 拼 00:00:00 / 23:59:59，MockMvc 正例断言 LambdaQueryWrapper SQL 含 >= 与 <= 且参数值为 2026-01-01 00:00:00 / 2026-12-31 23:59:59、反例断言旧 params[beginTime] 不拼条件）；SysDictType/SysRole 继承 BaseEntity 有 params Map，保留 addDateRange 与 params[beginTime] 绑定，XML 去列上函数改 create_time >= concat(#{params.beginTime}, ' 00:00:00') / <= concat(..., ' 23:59:59')；已在隔离真实 MySQL 23316 建表插 5 个边界点实测整月与单日范围结果精确无误（临时库已 DROP、实例已关停）。

### BUG-093 手动添加订单跳不存在 /shop/shop_order_create、1401 判断在 axios 拦截器之后成不可达死代码且确认后跳死链 /shop/list、原生 JSON.stringify 弹窗、confirm 并发重复弹窗
- **模块**：店铺授权与拉单提示（MH-05） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：shop/order/index.vue handleAdd 跳 /shop/shop_order_create（真实菜单 URL 是 /sale/shop_order_create，菜单 155）404；handlePull 收到非 200 时 request.ts 已统一 reject 并弹红错，then 内 res.code===200 / 1401 分支永不执行；即便弹 1401 确认框跳 /shop/list 也不存在；用户点取消还触发 .catch 无复位 loading；并发多个 1401 同时弹多个确认框。
- **触发条件**：店铺订单页点击手动添加、点击拉取订单遇到平台 token 过期（code=1401）、商品资料页点击拉取、售后页拉取。
- **自动验证**：
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「店铺跳转与过期门禁：手动添加跳 /sale/shop_order_create，1401 在拦截器收口且去重弹窗跳 /channel/shop_list」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：全仓源码中的 router.push / router.replace / router-link 字面量目标均不落入 404（L-02 / MH-02 / MH-05）」
  - [静态片段] `vue3/src/utils/request.ts` 包含「shopReauthGuard.run(」
  - [静态片段] `vue3/src/views/shop/order/index.vue` 包含「'/sale/shop_order_create'」
- **备注**：httpError.ts 抽 createConfirmOnceGuard（open 锁 + finally 复位 + 吞取消不抛未处理 rejection），createReloginGuard 与 createShopReauthGuard 各自独立实例；request.ts 在业务码非 200 分支优先拦截 code===1401，用 shopReauthGuard 去重弹窗跳真实授权菜单 /channel/shop_list（菜单 308，去掉不被 shop/index.vue 消费的 type query），返回 rejected promise 交页面 finally 复位 loading；shop/order、shop/goods/goods_list、shop/refund 三页清理不可达死分支与 JSON.stringify 弹窗，成功提示改 res.msg || 默认中文文案。

### BUG-094 purchase/order/stock_in.vue 假 setTimeout 入库演戏页（含金重/银重珠宝模板残留）与 goods/product_lib 5 个孤儿页面残留仓库
- **模块**：前端孤儿页面清理（L-02） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：purchase/order/stock_in.vue 点击确认入库不调用任何后端接口、仅 setTimeout 模拟成功后提示入库完成，误导开发者/使用者；goods/product_lib/ 下 5 个页面无任何菜单与代码引用，属历史遗留死代码。
- **触发条件**：开发者误打开或误路由到孤儿页面 stock_in.vue 点击入库；静态维护时误改孤儿代码。
- **自动验证**：
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「孤儿页与死链门禁：假入库页和 product_lib 孤儿目录已清理，正式页面完整且返回列表死链已修复」
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：全仓源码中的 router.push / router.replace / router-link 字面量目标均不落入 404（L-02 / MH-02 / MH-05）」
- **备注**：git rm 删除 purchase/order/stock_in.vue 与 goods/product_lib/（add_sku.vue、create_new.vue、goods_list.vue、index.vue、sku_list.vue）；删除前全仓大小写/连字符变体 grep 确认 product_lib、add_sku 0 外部引用、0 菜单引用；正式页面 wms/stockIn/stock_in.vue、wms/stockIn/index.vue、goods/goods_list.vue、goods/create_new.vue、goods/index.vue、goods/spec/index.vue 保留并在门禁测试中断言存在。

### BUG-095 链接扫描器新发现额外路由死链：分类属性值跳驼峰 /goods/goods_category/attributeValue 与商品资料 1401 死链 /shop/list
- **模块**：前端全仓路由可达性（审计扩展发现） ｜ **级别**：L1 ｜ **修复**：`0483456`（2026-12-31）
- **症状**：goods/category/categoryAttribute.vue handleValue 跳转 /goods/goods_category/attributeValue（驼峰），而真实隐藏菜单 412 的 path 为 goods_category/attribute_value，点击后落入 catch-all 404；shop/goods/goods_list.vue 内还有不可达 1401 分支跳 /shop/list。
- **触发条件**：商品分类页点击属性行“属性值”按钮；商品资料页触发旧版拉取异常分支。
- **自动验证**：
  - [前端] `vue3/tests/uiRouteAndFormatGates.test.ts` → 「路由门禁：全仓源码中的 router.push / router.replace / router-link 字面量目标均不落入 404（L-02 / MH-02 / MH-05）」
  - [静态片段] `vue3/src/views/goods/category/categoryAttribute.vue` 包含「'/goods/goods_category/attribute_value'」
- **备注**：categoryAttribute.vue 改跳菜单 412 真实 URL /goods/goods_category/attribute_value（query attributeId/attributeName 与目标组件 categoryAttributeValue.vue 的 Number(route.query.attributeId) 读取一致）；新增的前端路由可达性门禁测试扫描全仓 router.push / router.replace / <router-link> 字符串字面量与可静态求值的 + 拼接表达式，用真实 vue-router createMemoryHistory + 真实菜单树解析断言均不落入 /:pathMatch(.*)*。

### BUG-096 skuList 线下回退查不存在表 benshu_stock 并吞 SQL 异常成空分页、shop/type 空指针；删除商品无事务逐条删 SKU 易半删；关联死同步查不存在 benshu_shop
- **模块**：店铺商品 SKU 查询与级联删除（M-05） ｜ **级别**：L1 ｜ **修复**：`102ffa3`（2026-12-31）
- **症状**：ShopGoodsController.skuList 在主查询 total=0 且 shopId 非空时调 shopService.selectShopById(shopId).getType().intValue()，shop 不存在或 type 为 null 直接 NPE 500；queryBenShuPageList 查 benshu_stock 表（DDL 与迁移均不存在），catch 吞掉 SQL 异常 printStackTrace 后返回 total=0 空分页伪装查无数据；OShopServiceImpl.syncShop 查同样不存在的 benshu_shop 并返回 ResultVo.error(e.getMessage()) 透传底层报错；removeGoods 在 Controller 无事务逐条 removeById 删 SKU 再删主商品，中途异常留下半删数据。
- **触发条件**：SKU 查询传入不存在 shopId 或 type 为空的店铺、本数线下回退触发；删除带多条 SKU 的店铺商品时某条删除失败或主商品受约束删除失败。
- **自动验证**：
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#skuListWithMissingShopNullTypeOrOfflineShopDoesNotNpeOrQueryNonexistentBenshuTable`
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#removeGoodsControllerDoesNotLoopPerSkuDeleteAndDelegatesToTransactionalService`
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#cascadeDeleteServiceHasTransactionalAndRollsBackSkusInRealH2TransactionWhenMainDeleteFails`
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#removeGoodsControllerMapsServiceFailureAndSuccessHonestly`
  - [静态片段] `service/src/main/java/com/aierp/service/impl/ShopGoodsServiceImpl.java` 包含「rollbackFor = Exception.class」
- **备注**：彻底清理历史本数业务线死代码：删除 queryBenShuPageList / selectBenshuPageVo（含 XML benshu_stock 查询）、OShopMapper.getBenshuList（XML benshu_shop 查询）及全 Java 无调用方且查询不存在表的 OShopService.syncShop；skuList 统一返回按 shopId 过滤的真实主查询结果，不再空 NPE；删除下沉至 ShopGoodsServiceImpl.removeGoodsWithSkus 标 @Transactional(rollbackFor = Exception.class)，单条批量 SQL 删 SKU + 删主商品，主商品影响行数为 0 时抛 ServiceException 回滚——已在真实 H2 + Spring TransactionInterceptor 代理下验证主表删除失败时 3 条 SKU 全部保留。

### BUG-097 PageQuery orderByColumn 多于 isAsc 时数组越界 500、isAsc 大小写/空格敏感误报排序参数错误、尾逗号静默复用方向、驼峰列名直拼 SQL Unknown column、非法字符无显式报错
- **模块**：通用分页排序参数解析（M-06） ｜ **级别**：L1 ｜ **修复**：`102ffa3`（2026-12-31）
- **症状**：PageQuery.buildOrderItem 按 split(",") 拆分 orderByColumn 与 isAsc 后直接按下标取 isAscArr[i]：orderByColumn=a,b,c&isAsc=asc,desc 时 i=2 抛 ArrayIndexOutOfBoundsException；isAsc='DESC' 或 'asc, ' 因大小写或空格判等失败抛“排序参数错误”；'asc,' 尾逗号被 split 吞掉空段当成单方向复用；createTime 原样写入 OrderItem 拼出 ORDER BY createTime 在 MySQL 下报 Unknown column；非法特殊字符仅在下游拦截器被静默跳过。
- **触发条件**：分页列表传入多排序列与单方向不符的参数、大写方向 ASC/DESC、尾逗号或驼峰排序字段名（如 createTime）或含非法字符的排序串。
- **自动验证**：
  - [JUnit] `com.aierp.common.PageQueryOrderTest#moreColumnsThanDirectionsThrowsServiceExceptionInsteadOfArrayIndexOutOfBounds`
  - [JUnit] `com.aierp.common.PageQueryOrderTest#trailingCommaOrBlankDirectionIsRejectedInsteadOfSilentReuse`
  - [JUnit] `com.aierp.common.PageQueryOrderTest#uppercaseAndPaddedDirectionTokensAreNormalizedCaseInsensitively`
  - [JUnit] `com.aierp.common.PageQueryOrderTest#camelCaseSortColumnIsMappedToSnakeCaseColumnName`
  - [JUnit] `com.aierp.common.PageQueryOrderTest#illegalCharactersOrSqlFragmentsInSortColumnAreRejectedExplicitly`
  - [JUnit] `com.aierp.common.PageQueryOrderTest#singleDirectionAppliesToAllColumnsAndDefaultsRemainIntact`
  - [静态片段] `common/src/main/java/com/aierp/common/PageQuery.java` 包含「SAFE_ORDER_COLUMN」
- **备注**：统一 split(",", -1) 保留尾部空段，除单方向复用外要求字段数与方向数一致否则抛 ServiceException；方向 trim+lowercase 后严格校验 asc/desc；排序列先过 SAFE_ORDER_COLUMN 白名单（字母数字下划线加可选单表别名前缀）拒绝注入与特殊字符，再逐段转 snake_case（驼峰转下划线并保留已是下划线列名不变），杜绝 MySQL Unknown column 与静默丢弃排序。

### BUG-098 分页 COUNT SQL 用 indexOf(' FROM ') 与 ORDER BY 正则截断致子查询/函数排序 SQL 语法错误或错行数、COUNT 异常被吞成 total=0、GROUP BY 总数错取第一组行数
- **模块**：分页拦截器 COUNT 统计与容错（M-07） ｜ **级别**：L1 ｜ **修复**：`102ffa3`（2026-12-31）
- **症状**：MyBatisPaginationInterceptor.buildCountSql 用 indexOf(' FROM ') 切 SELECT 列表，遇到 SELECT 列表内子查询的 FROM 会截出语法错误的 SQL；ORDER BY 正则 [^)]+? 遇到函数括号 ORDER BY IF(...)/CHAR_LENGTH(...) 无法完整剥除，MySQL ONLY_FULL_GROUP_BY 报 Error 1143 或带出多余排序；catch(Exception) 仅 System.err.println 不抛异常也不设 total，主查询继续执行返回非空明细却 total=0；GROUP BY 分组分页直接 SELECT COUNT(*) FROM ... GROUP BY 后只取 rs.next() 第一组行数；若剥除段含 ? 占位符还会造成参数索引越界。
- **触发条件**：带 SELECT 列表子查询、函数表达式 ORDER BY、GROUP BY 分组分页或含 ? 的 ORDER BY/LIMIT 的分页查询；数据库约束异常导致 COUNT SQL 执行失败时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#countSqlWithSubqueryInSelectListCountsMainRowsCorrectly`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#countSqlWithFunctionOrderByStripsOuterOrderByCompletely`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#placeholdersInsideOrderByOrLimitAreNotMismatched`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#countQueryFailureThrowsExplicitlyInsteadOfReturningZeroTotalWithRows`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#groupByQueryTotalEqualsNumberOfGroups`
  - [JUnit] `com.aierp.erp.config.MyBatisPaginationCountSqlTest#sqlWithLineAndBlockCommentsInsideStringsOrClausesDoesNotBreakCountParser`
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/config/MyBatisPaginationInterceptor.java` 包含「分页 COUNT 查询失败, sql={}」
- **备注**：改为括号深度+引号+SQL注释感知的词法扫描器定位最外层 LIMIT / ORDER BY / FROM（忽略子查询内部、函数括号、字符串字面量与注释），剥除的 ? 对应尾部 ParameterMapping 同步从子列表裁剪并用新的 BoundSql 构建独立 ParameterHandler，保证 ? 数量与顺序严格对齐；GROUP BY/HAVING/UNION/DISTINCT 或 SELECT 列含 ? 时自动改 SELECT COUNT(*) FROM (...) tmp_count 子查询计数；COUNT 异常用 SLF4J 记录完整堆栈并抛 SQLException 终止本次查询。全部 6 项测试在真实 H2 内存库执行 PreparedStatement 验证，既有 MyBatisPaginationInterceptorTest 9 个方法名与实现零改动且 9/9 通过。

### BUG-099 push_oms 全败/空 ids 仍返回 code=200 假成功且部分失败也弹绿字、manual_ship.vue 不调后端假发货提示、/refund/pushErp 空壳返回 success() 及前端多个指向不存在后端的死 API 包装
- **模块**：批量推送与手动发货假成功（M-10） ｜ **级别**：L1 ｜ **修复**：`102ffa3`（2026-12-31）
- **症状**：ShopOrderController.pushOms 与 ShopRefundController.pushOms 循环统计 success/fail 后无论全败还是空列表均返回 AjaxResult.success('同步完成...')，前端弹绿色成功；shop/order/index.vue 推送完成硬编码 ElMessage.success('推送成功') 忽略成败数；manual_ship.vue handleManualShip 仅 ElMessage.success('手动确认发货: ...') 不发任何 HTTP 请求却显示绿色发货成功；POST /api/erp-api/refund/pushErp/{ids} 循环全被注释且依赖不存在的 erpPushHelper 却 return success()。前端 api/shop/goods.ts pull_download、api/shop/order.ts getShopOrder/cancelOrder/offlineOrderCreate、api/order/salesOrder.ts（全文件指向不存在的 /api/erp-api/sales/order/**）均指向不存在的后端端点且 0 调用方。
- **触发条件**：推送 OMS 全部失败或传空 ids、点击云仓手动确认发货、调用 /refund/pushErp/{ids} 或误用死 API 包装函数。
- **自动验证**：
  - [JUnit] `com.aierp.erp.shopgoods.PushAndManualShipContractTest#shopOrderPushOmsReturnsErrorOnTotalFailureAndStructuredCountsOnPartial`
  - [JUnit] `com.aierp.erp.shopgoods.PushAndManualShipContractTest#shopRefundPushOmsReturnsErrorOnTotalFailureAndStructuredCountsOnPartial`
  - [JUnit] `com.aierp.erp.shopgoods.PushAndManualShipContractTest#refundPushErpNeverReturnsFakeSuccessAndRetainsPermission`
  - [前端] `vue3/tests/shopGoodsAndManualShipGates.test.ts` → 「手动发货页门禁：manual_ship.vue 调真实 manualShipmentOrder、仓库物流单号表单校验与权限指令，无假成功提示」
  - [前端] `vue3/tests/shopGoodsAndManualShipGates.test.ts` → 「批量推送门禁：前端按 res.data.fail 区分部分失败 warning 与全成功 success，全败由后端非200码走拦截器报错」
  - [前端] `vue3/tests/shopGoodsAndManualShipGates.test.ts` → 「死 API 与死桩清理门禁：不存在后端的 pull_download、offlineOrderCreate、shop cancelOrder 与孤儿 salesOrder.ts 清零」
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/controller/erp/RefundController.java` 包含「退款推送 ERP 功能已停用」
- **备注**：两个 push_oms 接口：ids 为空/非列表返回非 200 参数错误；全部失败返回 AjaxResult.error(msg, {success, fail})（code=2001，request.ts 拦截器弹红色错误并 reject），成功>0 时返回 code=200 且在 data 中给出数值型 success/fail，前端按 fail>0 弹 ElMessage.warning；manual_ship.vue 重写为真实手动发货页：加载本地仓库（warehouseType='LOCAL'/type=1）与常用物流下拉，表单校验 warehouseId/shippingCompany/shippingNumber 必填，按钮加 v-hasPermi=['order:order:ship']，调真实 manualShipmentOrder（/api/erp-api/order/manualShipment）成功后刷新列表，失败由后端 msg 红错展示；/refund/pushErp 保留 @PreAuthorize('api:returned:pushErp') 权限门禁但明确返回 error('退款推送 ERP 功能已停用（未接入 ERP 退款回写通道）')；清理上述 0 引用死 API 函数与孤儿 salesOrder.ts。

### BUG-100 ShopGoodsController.editSku 恒返回未保存死桩、skuUpdate 缺参错报“缺少参数：shopId”、OGoodsSkuServiceImpl.updateSku merchantId 拆箱 NPE 且公共库归属错误文案与主键不存在混淆
- **模块**：商品库 SKU 编辑接口与提示（L-01） ｜ **级别**：L1 ｜ **修复**：`102ffa3`（2026-12-31）
- **症状**：PUT /shop/goods/sku/edit 入参 OGoodsSku 无任何逻辑直接返回 AjaxResult.error('SKU 修改未保存')（全仓 0 前端调用，真实编辑走 POST /sku/update）；skuUpdate 在 id 为 null 或 <=0 时提示 '缺少参数：shopId' 但 ShopGoodsSkuUpdateRequest 根本没有 shopId 字段；OGoodsSkuServiceImpl.updateSku 对 sku.getMerchantId() 直接 >0 拆箱 NPE，且商户引用的库 SKU 主键不存在与存在但 merchant_id 非 0（不属于公共库）都报同一句 '商品库商品SkuID不存在'。
- **触发条件**：调用 PUT /sku/edit 或 POST /sku/update 缺 id/id<=0；商户 SKU 的 merchantId 为 null 或引用的 outerErpSkuId 指向私有商户商品。
- **自动验证**：
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#skuUpdateErrorMessageDistinguishesMissingIdNonPositiveIdAndNeverSaysShopId`
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#editSkuDeadStubEndpointIsRemoved`
  - [JUnit] `com.aierp.erp.shopgoods.ShopGoodsTransactionAndContractTest#updateSkuIsMerchantNullSafeAndDistinguishesMissingVsNonPublicLibrarySku`
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/controller/oms/ShopGoodsController.java` 包含「参数错误：id 必须为正整数」
  - [前端] `vue3/tests/shopGoodsAndManualShipGates.test.ts` → 「死 API 与死桩清理门禁：不存在后端的 pull_download、offlineOrderCreate、shop cancelOrder 与孤儿 salesOrder.ts 清零」
- **备注**：按审计首选建议删除 0 调用方的 PUT /sku/edit 死桩方法（保留正式编辑入口 POST /sku/update 及原有权限码，ControllerSecurityGateTest 与 NonAdminAuthorizationMatrixTest 原样通过）；skuUpdate 对 id==null 返回 paramError('缺少参数：id（店铺商品SKU主键）')、id<=0 返回 paramError('参数错误：id 必须为正整数')；updateSku 对 sku 空值防御、merchantId null 安全判断，区分 '商品库商品SkuID不存在' 与 '引用的商品库SKU不属于公共商品库（归属商户非公共），请使用公共商品库SKU' 并保留原有 skuName 拼接更新逻辑。

### BUG-101 登录错误提示区分账号是否存在、卡 20 位密码上限、验证码可空 NPE 且默认可关、无 Redis 失败计数锁定与审计、IP 黑名单未接入
- **模块**：登录安全加固（M-01） ｜ **级别**：L1 ｜ **修复**：`7d3de45`（2026-12-31）
- **症状**：SysLoginService 抛 UserNotExistsException 与密码错误区分提示暴露有效账号，loginPreCheck 把密码>20 位直接拒绝；validateCaptcha 对 null code 直接 equals 抛 NPE 且配置缺行/空值默认关闭验证码，sys_config captcha 种子为 false；登录失败无按用户名窗口计数锁定，第 6 次仍可无限猜密码；sys.login.blackIPList 参数未读取拦截；无 sys_logininfor 登录审计表与落库；i18n key 缺失时 MessageUtils/BaseException 把 user.password.not.match 原文回显。
- **触发条件**：枚举不存在的用户名与错误密码差异响应、25 位正确密码登录、缺验证码 uuid/code、连续 6 次错误密码、命中 IP 黑名单或读取消息资源失败。
- **自动验证**：
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#messageUtilsAndBaseExceptionNeverLeakRawMessageKeys`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#loginPreCheckUsesUniformMessageAndAllowsPasswordsLongerThanTwentyChars`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#userDetailsServiceReturnsIdenticalMessageForMissingDeletedAndDisabledUsers`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#validateCaptchaRejectsBlankCodeWithoutNpeAndConsumesCaptchaOnce`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#loginLocksAfterFiveFailuresPreventsSixthGuessClearsOnSuccessAndRecordsAudit`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#ipBlacklistAndCaptchaFailuresShortCircuitAuthenticationAndRecordAudit`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#loginControllerMapsBusinessExceptionToSafeMessageAndUnknownExceptionWithoutStackAndConfigDefaultsOn`
  - [前端] `vue3/tests/authAndSseTicketGates.test.ts` → 「登录与 SSE 后端安全契约关键锚点存在」
  - [静态片段] `security/src/main/java/com/aierp/security/service/LoginAttemptGuard.java` 包含「CacheConstants.PWD_ERR_CNT_KEY」
  - [静态片段] `docs/migrations/20261231_login_security_hardening.sql` 包含「CREATE TABLE IF NOT EXISTS `sys_logininfor`」
- **备注**：统一防枚举话术“用户不存在或密码错误”（不存在/停用/删除在 UserDetailsServiceImpl 统一 UsernameNotFoundException，认证失败统一 UserPasswordNotMatchException）；取消 20 位密码上限（保留 64 位用户名/128 位密码 DoS 边界）；验证码仅显式配置 'false' 才关闭（缺行/null/空值一律默认开启，DDL 种子与迁移改为 true），Redis 读取后立即删除一次性消费且空 code/过期安全抛中文异常；新增 LoginAttemptGuard 用 Lua incr+expire 在 Redis 原子窗口计数（sys.user.password.maxRetryCount 默认 5、lockTime 默认 10 分钟），第 5 次失败即提示锁定、锁定期内第 6 次直接短路不再调用 authenticationManager、成功清零；IP 黑名单（sys.login.blackIPList，走 configMapper.selectList LIMIT 1）与验证码失败短路认证；新增 SysLogininfor/Mapper 与 migration 20261231_login_security_hardening.sql（docker-compose 挂载 18 号）写 sys_logininfor（用户/状态/IP/消息列长截断，写库异常降级 WARN 不阻断登录）；基础设施异常（非预期认证异常）不计失败次数，返回“登录服务暂时不可用”且登录控制器 catch 干净映射；新增 messages.properties/messages_zh_CN.properties（UTF-8）与 spring.messages UTF-8 配置，MessageUtils/BaseException 多级回退绝不返回 key 原文。两段 Lua 脚本已在真实 Redis 7.4（DB15 临时键、测后清理）实测通过。

### BUG-102 SSE 前端把长期 JWT 拼进 URL ?token= 鉴权且后端 TokenService 读请求参数；JWT Filter 把 DB 瞬时故障误判账号失效注销 token 返 401，残留 printStackTrace
- **模块**：SSE 一次性短期票据、Token 回退收口与 503 容错（M-02 / L-05 尾巴） ｜ **级别**：L1 ｜ **修复**：`7d3de45`（2026-12-31）
- **症状**：Navbar.vue EventSource URL 直接拼接长期 token；TokenService.getToken 在无 Bearer 头时读取 getParameter('token') 使长期凭证出现在 URL/日志/Referer 中；JwtAuthenticationTokenFilter 对 userService.selectUserById 抛出的数据库瞬时异常一律当未登录/失效清 token 返 401，且 TokenService 解析异常调用 printStackTrace/System.err。
- **触发条件**：浏览器 SSE 订阅 URL 携带长期 token 泄露、使用 ?token= 复用 URL 绕过请求头鉴权、Redis 会话有效但 DB 短暂抖动时用户被误注销返回 401、JWT 解析异常打印堆栈。
- **自动验证**：
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#sseTicketIsRandom64HexHasShortTtlSingleUseAndValidatesAccountStatus`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#tokenServiceNeverReadsTokenFromUrlQueryAndNeverPrintsStackTrace`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#sseTicketEndpointIsAuthenticatedOnlyAndNotAnonymousWhitelist`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#jwtFilterAcceptsTicketOnlyOnExactSseSubscribePathAndRejectsUrlTokenFallback`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#jwtFilterDistinguishesTransientDbFailure503FromDisabledAccount401WithoutRevokingOnTransientError`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#frontendNavbarUsesSseTicketAndNeverAppendsLongLivedTokenToEventSourceUrl`
  - [JUnit] `com.aierp.security.SecurityEntryPointAndTokenTest#entryPointReturnsHttp401JsonWithoutLeakingExceptionMessage`
  - [前端] `vue3/tests/authAndSseTicketGates.test.ts` → 「SSE Navbar 使用一次性短期票据鉴权且不再在 URL 携带长期 token」
  - [静态片段] `security/src/main/java/com/aierp/security/service/SseTicketService.java` 包含「sse_ticket:」
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/controller/NotifyController.java` 包含「/api/erp-api/sse/ticket」
- **备注**：新增 SseTicketService 与 GET /api/erp-api/sse/ticket（@AuthenticatedOnly GET 端点，不加匿名白名单、不需要额外角色勾选权限节点）：SecureRandom 32 字节生成 64 位小写 hex 票据，Redis sse_ticket: 存 userId 且 TTL=90 秒，消费用 Lua 原子 GET+DEL 单次有效，仅 64 位 hex 格式合法才访问 Redis，校验用户存在且未停用/未删除并重新加载权限构造 LoginUser，绝不换发长期 JWT。JwtAuthenticationTokenFilter 仅在 GET 且路径精确为 /api/erp-api/sse/notify_msg 带 ticket 参数时消费票据；TokenService.getToken 彻底删除 request.getParameter('token') 回退——SecurityEntryPointAndTokenTest 中 Task #5 明确注释‘待 M-02 上线后替换’的过渡断言 assertEquals('sse-uuid-1', getToken(?token=)) 按原设计意图替换为 assertNull（收紧而非放宽，前端 Navbar 已切到 ?ticket=）。账号状态查询明确区分：停用/删除（status!=0 或 delFlag!=0）清 token 返 HTTP 401，DB/连接瞬时异常记 WARN 返回 HTTP 503 JSON（code=503，不泄露 Hikari/Communications link failure，不删 Redis token、不执行下游业务），JWT 解析失败改 SLF4J debug 去除 printStackTrace/System.err。前端新增 getSseTicket API，Navbar connectSse 先领短期票据再拼 &ticket=，防并发/卸载守卫与 30s 重连。

### BUG-103 缺少统一 GlobalExceptionHandler，Controller 本地 @ExceptionHandler 回显 e.getMessage()（SQL/类名泄露）且把 403 吞成 HTTP 200
- **模块**：全局异常脱敏与 HTTP/业务码语义（L-03） ｜ **级别**：L1 ｜ **修复**：`7d3de45`（2026-12-31）
- **症状**：参数校验失败、类型不匹配、405 方法不支持、ServiceException、唯一键冲突、未预期 RuntimeException 无统一脱敏与状态码契约；OperationsController 本地 invalid/denied 把参数错误和权限拒绝包成 HTTP 200；部分 catch 直接把 e.getMessage() 或 JSON 500 原文回前端。
- **触发条件**：提交非法参数/格式错误 JSON、访问错误 HTTP 方法、触发 SQL 唯一键约束异常、抛出含 SQL 的未知异常或抛出 AccessDeniedException/AuthenticationException。
- **自动验证**：
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#globalAdviceMapsValidationTypeAndMethodErrorsToClean400And405WithChineseMessages`
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#globalAdviceSanitizesServiceSqlIntegrityAndUnknownExceptionsAndSetsTraceId`
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#globalAdviceNeverInterceptsSecurityAccessDeniedOrAuthenticationExceptionsAndSecurityHandlersStillReturn401And403`
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/config/GlobalExceptionHandler.java` 包含「X-Trace-Id」
- **备注**：新增全局 @RestControllerAdvice GlobalExceptionHandler（不限制 basePackages，避免 405 映射阶段 handler 为空导致 advice 不命中只回容器空 body）：参数校验/绑定/ConstraintViolation/参数类型/缺参/IllegalArgumentException 返回 HTTP 400（body code=400 中文 msg），405/415/406/404 对应真实 HTTP 状态码与非 200 code；ServiceException/BaseException 返回 HTTP 200 + code=2001，经 safeClientMessage 过滤 SQL/堆栈/包名/换行/超长文本；DuplicateKey/DataIntegrityViolation 返回 code=2001 固定中文提示；未知异常生成 traceId 写 X-Trace-Id 响应头和中文提示（msg 内嵌流水号），完整堆栈仅写服务端 SLF4J。首轮测试抓出 Exception.class 兜底同样匹配 AccessDeniedException 会绕过 Security 的真实问题并已修复：handleUnknown 沿 cause 链显式识别并原样重抛 AccessDeniedException/AuthenticationException，实测由 AccessDeniedExceptionHandler 返 HTTP 403 code=403、AuthenticationExceptionHandler 返 HTTP 401 code=401。CaptchaController、PddOAuthController 去除 printStackTrace 与 e.getMessage() 原文回显。

### BUG-104 ResultVoEnum 多组枚举撞码（TokenFail/Exist/SystemException 同码歧义），enums.HttpStatus 参数错/系统错同码，AjaxResult.isError 判断与 getCode/getMsg 不一致
- **模块**：业务返回码与 AjaxResult 一致性（L-06） ｜ **级别**：L1 ｜ **修复**：`7d3de45`（2026-12-31）
- **症状**：ResultVoEnum TokenFail/Exist/SystemException 等数值重复导致前端按数值分支误判；HttpStatus.PARAMS_ERROR 与 SYSTEM_EXCEPTION 同为 1505；AjaxResult 2 参构造器不带 data、isError 语义偏差、无标准 getCode/getMsg；部分本地 @ExceptionHandler 返回 AjaxResult 参数错误或吞 403。
- **触发条件**：前端按 code 数值区分 Token 失效（1402）与店铺授权过期（1401）、已存在数据（1503）与参数/系统错误（1505/1506），或调用 isError/getCode 判断请求结果。
- **自动验证**：
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#resultVoEnumCodesAreAllUniqueAndAjaxResultIsConsistentWithIsError`
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#operationsLocalExceptionHandlersDoNotSwallow403Into200OrEchoRawException`
  - [静态片段] `common/src/main/java/com/aierp/enums/HttpStatus.java` 包含「PARAMS_ERROR = 1505」
  - [静态片段] `common/src/main/java/com/aierp/common/ResultVoEnum.java` 包含「TokenFail("TokenFail", 1402)」
- **备注**：消除数值撞码：TokenFail=1402（1401 保留给 UNAUTHORIZED 店铺授权过期语义）、Exist=1503、SystemException=1506、ParamsError=1505；统一业务拒绝保留 API_FAIL=2001（与前端 request.ts 业务分支及 L3 压测断言契约一致，避免破坏现有非 200 业务提示拦截）。ResultVoEnum 新增实例 getCode() 返回 index、静态 getLabelByCode(int)，原 getName(int) 标记 @Deprecated 委托兼容；enums.HttpStatus 对齐 PARAMS_ERROR=1505、SYSTEM_EXCEPTION=1506；AjaxResult 2 参/3 参构造器统一放 data 键、新增 getCode()/getMsg()、isError() 统一为 !isSuccess()。OperationsController invalid/denied 改返回 ResponseEntity<AjaxResult>（HTTP 400/403），DataCenter/Order/AiTraceController 本地 invalid 改用 paramError 并 safeClientMessage 清洗。ResultVo 内部 code=0 成功语义与 open-sdk 独立 ApiResultVoEnum 保持不动以免破坏开放接口协议。

### BUG-105 仓库根目录误提交调试导出 menus.json，后端多处 printStackTrace/e.getMessage 原文打印或回显敏感调试信息
- **模块**：调试产物与堆栈/敏感输出清理（L-07） ｜ **级别**：L1 ｜ **修复**：`7d3de45`（2026-12-31）
- **症状**：仓库根目录存在大型调试菜单 JSON 文件 menus.json（仓库根调试导出误入库），缺少 gitignore 防护导致重复产生；ServletUtils、PddOAuthController、CaptchaController 直接 printStackTrace 或把异常原文写出响应。
- **触发条件**：克隆仓库看到根目录 menus.json 调试残留；触发 ServletUtils 渲染 IO 异常、拼多多 OAuth 回调异常或验证码生成 IOException。
- **自动验证**：
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#printStackTraceAndDebugMenusJsonAreCleanedAndI18nNotReturnedAsRawKey`
  - [JUnit] `com.aierp.erp.auth.LoginSecurityHardeningTest#messageUtilsAndBaseExceptionNeverLeakRawMessageKeys`
  - [静态片段] `.gitignore` 包含「/menus.json」
  - [静态片段] `common/src/main/resources/messages_zh_CN.properties` 包含「user.password.not.match」
- **备注**：已通过 git rm 删除仓库根调试产物 menus.json（git 跟踪中移除）并在 .gitignore 追加 /menus.json 防止再次误提交；ServletUtils renderString 的 printStackTrace 改 SLF4J error 日志；PddOAuthController 去掉 printStackTrace 和 sendJsonResponse(response, 500, e.getMessage()) 异常原文回显，改安全中文提示；CaptchaController IOException 改 log.error 加固定中文提示，不再回显内部异常；配合 messages_zh_CN.properties 保证 i18n key 不外泄。

### BUG-106 角色管理 dataScope/deptIds 假数据权限与死端点残留：写入 data_scope 列却无数据权限拦截效果，deptTree 依赖空实现误导前端与审计
- **模块**：角色数据权限假残留清理（M-08） ｜ **级别**：L1 ｜ **修复**：`cc11b27`（2026-12-31）
- **症状**：SysRoleController.deptTree 调用 selectDeptListByRoleId 返回角色部门壳数据，SysRoleServiceImpl 保留 authDataScope/insertRoleDept 空壳与 roleDeptMapper 注释死代码；SysRoleMapper.xml insertRole/updateRole 仍把 dataScope 写入 sys_role.data_scope（或 update 时写 data_scope）造成已配置数据权限的错觉，但项目实际数据权限拦截并不依据该链路生效，形成假安全边界。
- **触发条件**：管理员在角色管理配置 dataScope/deptIds 并保存后查询角色详情或部门树，看到 data_scope 已写入和部门回显，误以为数据范围隔离已生效；实际上该权限边界未生效，误导安全审计与多角色部署。
- **自动验证**：
  - [JUnit] `com.aierp.erp.role.RoleDataScopeResidualCleanupTest#brokenRoleDeptEndpointsAndEmptyShellMethodsAreRemoved`
  - [JUnit] `com.aierp.erp.role.RoleDataScopeResidualCleanupTest#roleMapperNeverWritesIneffectiveDataScopeAndVue3HasNoDataScopeConfig`
- **备注**：按 M-08 既定处置（真实拦截能力未接入前清理假数据权限残留，不伪造数据权限切面）：删除 SysRoleController.deptTree 死端点、deptService 依赖与 ISysDeptService/SysDept import；删除 ISysDeptService/SysDeptServiceImpl/SysDeptMapper/XML 的 selectDeptListByRoleId 与 SysDeptServiceImpl 不再使用的 roleMapper 字段；删除 ISysRoleService/SysRoleServiceImpl 的 authDataScope、insertRoleDept 及 roleDeptMapper/SysRoleDept 注释死代码（保留独立的正常权限校验方法 checkRoleDataScope 不动）；SysRoleMapper.xml insertRole/updateRole 删除 dataScope 写入分支，仅保留既有 <result> 映射、r.data_scope 只读查询兼容与 SysRole.dataScope 字段及说明注释；前端 vue3（非冻结 vue2）本就不含角色数据权限配置控件，用静态断言防回归。ControllerSecurityGateTest 全 classpath 门禁验证删除 deptTree 后所有 Mapping 权限依然合规。

### BUG-107 全部 @Scheduled 共用单线程池、SSE 心跳饿死、MessageScheduler 同步阻塞慢 LLM、僵尸 status=3 推送永久卡死、重试无锁无上限导致多实例重复外发、无渠道假成功与 AI 预警重复刷消息
- **模块**：调度隔离、推送锁与原子认领重试、AI 预警业务指纹去重（M-09） ｜ **级别**：L1 ｜ **修复**：`cc11b27`（2026-12-31）
- **症状**：未配置 TaskScheduler 池隔离，MemoryExecution 自定义默认调度器导致心跳与长任务同池；MessageScheduler.run 在调度线程同步 .get() 阻塞等待 LLM（实测阻塞 2.4s）；失败推送 notify_status=2 重试先查后推非原子，两个实例并发 retryFailedNotify 对 3 条失败消息实际外发 6 次；推送中途崩溃留下的 notify_status=3 僵尸记录超过 15 分钟也无人回收；notify_status=2 重试无次数上限永不进入死信；0 启用渠道时 NotifierService.notifyAll 返回 true 造成假成功，Insight/MQ/手动重推各写各的状态码（2/3 混用）；AI 巡检对相同指标问题重复落库刷预警。
- **触发条件**：配置慢模型/超时 LLM、数据库或 webhook 抖动、两个后端实例并发执行失败推送重试、推送线程中途异常退出、未配置任何启用告警渠道、AI 巡检多轮输出相同指标异常。
- **自动验证**：
  - [JUnit] `com.aierp.erp.schedule.SchedulerIsolationAndPushRetryTest#scheduledTasksUseIsolatedSchedulersAndHeartbeatPoolNeverStarves`
  - [JUnit] `com.aierp.erp.schedule.SchedulerIsolationAndPushRetryTest#llmInspectionRunsOnBoundedExecutorOffSchedulerThreadAndDedupsByMetric`
  - [JUnit] `com.aierp.erp.schedule.SchedulerIsolationAndPushRetryTest#failedPushRetryUsesAtomicCasClaimAndMaxFiveRetriesAndDeadLetter`
  - [JUnit] `com.aierp.erp.schedule.SchedulerIsolationAndPushRetryTest#scheduledAndManualRetryNeverDoublePushAcrossInstancesAndRespectDistributedLock`
  - [JUnit] `com.aierp.erp.schedule.SchedulerIsolationAndPushRetryTest#noChannelStatusIsFiveAndMqAndInsightAndManualRetryNeverFakeSuccess`
  - [静态片段] `docs/migrations/20261231_notify_retry_claim.sql` 包含「notify_retry_count」
  - [静态片段] `erp-api/src/main/java/com/aierp/erp/notify/RedisTaskLock.java` 包含「setIfAbsent」
- **备注**：新增 SchedulerPoolConfig（@Primary taskScheduler pool=8、独立 sseHeartbeatScheduler pool=1、longTaskScheduler pool=8 与专用有界 aiInspectionExecutor core=2/max=4/queue=32），SseService.sendHeartbeats 绑定 sseHeartbeatScheduler，MessageScheduler.run/retryFailedNotify、MemoryMaintenance.tick、InsightScheduler.scheduledDailyBrief 绑定 longTaskScheduler，移除 MemoryExecution 自定义 taskScheduler Bean 消除覆盖冲突。MessageScheduler.run 完成同步规则检查后把 AI 巡检投递到 aiInspectionExecutor 立即返回（不在调度线程 .get），AI 线程抢 Redis 分布式锁 erp:lock:ai-analysis 后执行 LLM（不占 ForkJoinPool.commonPool），按 metric 生成稳定指纹，同轮 Set 去重 + 数据库标题前缀 [AI:fp] existsRecentAiFingerprint 跨轮窗口去重，落库 title<=200（代理对安全截断）、content<=2000、level 白名单 high/medium/low。新增 RedisTaskLock（setIfAbsent 令牌 + Lua 原子 CAS 删除）保护 erp:lock:message-inspect、erp:lock:message-retry、erp:lock:ai-analysis。统一 notify_status 口径：0 无需推送/1 推送成功/2 推送失败待重试/3 推送中（>15 分钟僵尸可回收）/4 超过最大重试次数死信（重试>=5 次）/5 无可用启用推送渠道（落库保存但不假报推送成功）。ISysMessageService 新增 claimFailedNotify（条件 UPDATE 原子认领，status 2 超 10 分钟或 status 3 超 15 分钟且 retry<5 才置 3 并 notify_retry_count+1）、completeNotifyAttempt（仅 status=3 才结算，成功置 1、失败未达上限回 2、>=5 置 4 并写 notify_time）、MAX_NOTIFY_RETRY=5、existsRecentAiFingerprint；getFailedNotify 只选可重试且未死信记录并按 notify_time LIMIT 20。NotifierService.notifyAll 改用抽象 listEnabledChannels() 查询启用渠道（兼容单测桩，避免 IService.list 默认方法假实现问题），无渠道返回 false；SpringAlertPublisher/MqConsumer/Insight 在 needNotify 时先判 hasEnabledChannels()，无渠道置 5 且不外发，有渠道推送后写 notify_time；手动重推 /sys/message/retryNotify 逐条 claimFailedNotify 原子认领，有实例已认领或锁被占用则跳过（不重复外发），无渠道返回非 200 错误 AjaxResult，响应附带 successCount/attemptedCount/skippedCount。新增幂等迁移 20261231_notify_retry_claim.sql（information_schema 判列 + PREPARE 加列，MODIFY notify_status 注释），docs/qihang-erp.sql 同步、docker-compose 挂载 19-notify-retry-claim.sql、ALERT-DESIGN.md 补充状态与并发认领说明。测试装配说明：FakeStringRedisTemplate 增加 setIfAbsent 原子占位与 Lua CAS 解锁分支（保持原有 incr 与 SSE ticket GET+DEL 分支不变，LoginSecurityHardeningTest/SseTicketAndFilterSecurityTest 13 条回归全过）；测试用 H2 真实建 sys_message 表走 SqlSessionTemplate 多线程 CAS，验证真实 SQL 更新行数而非 mock 计数；调度池断言用 Spring 容器初始化后 ScheduledThreadPoolExecutor.getCorePoolSize() 校验配置池大小。

### BUG-108 FmsExpense 实体写 DDL 不存在的 created_time/created_by/updated_time 列导致 CRUD SQL 报错、updateExpense 空列表不清明细、approveExpense/payExpense 丢弃审批人支付人且非原子更新
- **模块**：费用实体列错配与审批/支付并发原子性（7.2） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：fms_expense DDL 真实列是 create_by/create_time/update_by/update_time 与 approver/approval_time/approval_remark/payer，而 FmsExpense 实体却声明 createdBy/createdTime/updatedTime（映射 created_time 等不存在列），addExpense/updateExpense 在真实表上抛 Column "created_time" not found；updateExpense 仅在 items 非空且 size>0 时更新明细且从不更新 order_count，传空列表不清旧明细；queryPageList 按 created_time 排序报错；approveExpense/payExpense 先 getById 再 updateById 非原子（并发重复审批/重复支付），且不写 approver/approval_time/payer 字段。
- **触发条件**：在真实 fms_expense 表（非手写宽松 H2 表）上新增、分页查询、修改或清空费用明细，或 8 线程并发调用 approveExpense/payExpense 审批/支付同一单据。
- **自动验证**：
  - [JUnit] `com.aierp.erp.finance.FmsExpenseDdlAndStateIntegrationTest#expenseEntityColumnsMatchDdlAndTestSchemaLoaderConvertsUniqueIndexesForH2`
  - [JUnit] `com.aierp.erp.finance.FmsExpenseDdlAndStateIntegrationTest#expenseCrudPersistsCreateTimeAndOrderCountAndEmptyItemListClearsOldItems`
  - [JUnit] `com.aierp.erp.finance.FmsExpenseDdlAndStateIntegrationTest#approveAndPayPersistApproverPayerAndTransitionsAreAtomicUnderConcurrency`
  - [静态片段] `model/src/main/java/com/aierp/model/entity/FmsExpense.java` 包含「private String approver;」
- **备注**：实体对齐真实 DDL（fms_expense 表结构本身已齐备这些列，无需新增改表迁移）：createdBy/createdTime/updatedTime 替换为 createBy/createTime/updateBy/updateTime 并补 approver/approvalTime/approvalRemark/payer 映射；queryPageList 排序改 create_time；addExpense/updateExpense 写 create_time/update_time，updateExpense 在 items != null（含空列表）时先删旧明细再插新明细并同步 order_count=items.size()，items == null 保持原明细和 order_count 不变；approveExpense（仅 status=2 -> 3，写 approver trim/approval_time/update_time）与 payExpense（仅 status=3 -> 5，写 payer trim/paid_time/update_time）及 closeExpense（status in (1,2) -> 4）全部改为 UpdateWrapper 条件 UPDATE 原子 CAS，返回受影响行数 == 1，并发 8 线程仅 1 个成功。顺带修复测试基建 TestSchemaLoader.toH2CreateTable：跳过普通 KEY/INDEX 行、将 UNIQUE KEY/UNIQUE INDEX（含反引号紧贴括号无空格与列尾 ASC）正确转换为标准 CONSTRAINT `name` UNIQUE (`col`)，并去掉行内 ASC/DESC/USING BTREE，保证转换后 H2 DDL 可直接执行且保留 uk_expense_no 唯一约束（既有 ShopRefundStateMachineIntegrationTest 与 SchedulerIsolationAndPushRetryTest 在唯一约束启用后仍全过）。

### BUG-109 ErpSalesAfter 误写 @TableName offline_refund 注释且缺显式表名注解、映射不存在的 shop_type 列、merchantId 用 Integer 溢出 bigint、javadoc 错写 OfflineRefund
- **模块**：售后单实体表映射与 bigint 商户字段（7.3） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：erp_sales_after 真实表含 merchant_id bigint NOT NULL 而无 shop_type 列；ErpSalesAfter 未显式声明 @TableName（靠驼峰默认推导），类注释误写 @TableName offline_refund，实体保留 shopType（MP 默认映射为 shop_type 导致查询/插入报未知列），merchantId 为 Integer（>2147483647 的 bigint 商户 ID 溢出）；ErpSalesOrderAfterMapper 的 @Entity 仍写 com.aierp.model.entity.OfflineRefund，ErpSalesAfterService/ServiceImpl/Mapper javadoc 均误写 offline_refund 线下渠道退款表。
- **触发条件**：通过 ErpSalesOrderAfterMapper 查询或写入 erp_sales_after（MP 生成含 shop_type 的 SQL）、merchant_id 超过 21.47 亿，或维护人员按错误 javadoc 误判实体对应表。
- **自动验证**：
  - [JUnit] `com.aierp.erp.aftersale.SalesAfterMappingAndDeadRefundApiTest#erpSalesAfterEntityMapsOnlyDdlColumnsUsesBigintMerchantAndLoadsFromRealH2`
  - [静态片段] `model/src/main/java/com/aierp/model/entity/ErpSalesAfter.java` 包含「@TableName("erp_sales_after")」
  - [静态片段] `model/src/main/java/com/aierp/model/entity/ErpSalesAfter.java` 包含「@TableField(exist = false)」
- **备注**：显式标注 @TableName("erp_sales_after") 并修正类注释；shopType 是表结构中不存在的展示辅助字段，保留 Java 字段供调用方编译兼容但加 @TableField(exist = false) 使其不参与 SQL 映射；merchantId 改为 Long 与 bigint 对齐（实测插入 merchant_id=3000000001 后 JDBC 读回不溢出，queryPageList 带 shopId/merchantId/refundNum 条件在真实 H2 上正常分页返回）；清理 ErpSalesAfter、ErpSalesOrderAfterMapper（含 @Entity）、ErpSalesAfterService、ErpSalesAfterServiceImpl 中全部 offline_refund/OfflineRefund 错表注释。审计与真实 DDL 出入纠正：审计提到 update_by 类型疑点，实测 docs/qihang-erp.sql 中 update_by 确为 datetime、实体为 LocalDateTime，二者一致未误改。

### BUG-110 OOrderMapper 保留 getTaoOrderDiscount/getJdOrderDiscount 查询不存在表 oms_tao_order_promotion/oms_jd_order_coupon 及无调用方 OOrderService.queryDetailAndCouponById
- **模块**：订单平台优惠死查询链清理（7.4） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：OOrderMapper.xml 定义 DiscountResultMap、getTaoOrderDiscount（FROM oms_tao_order_promotion）、getJdOrderDiscount（FROM oms_jd_order_coupon）两段 SQL 及对应 Mapper 接口方法，但库中根本没有这两张表（当前优惠/促销模型未使用它们）；OOrderService.queryDetailAndCouponById 调用它们填充 OrderDiscountVo，但全仓无任何调用方（死链），一旦被调用即抛表不存在 SQL 异常。
- **触发条件**：任何代码调用 OOrderService.queryDetailAndCouponById 或 OOrderMapper.getTaoOrderDiscount/getJdOrderDiscount。
- **自动验证**：
  - [JUnit] `com.aierp.erp.aftersale.SalesAfterMappingAndDeadRefundApiTest#deadOrderDiscountChainIsRemovedWhileLiveOrderDiscountVoAndDetailQueryPreserved`
- **备注**：删除 OOrderService/OOrderServiceImpl 的 queryDetailAndCouponById、OOrderMapper 接口的 getTaoOrderDiscount/getJdOrderDiscount 与未用 import、OOrderMapper.xml 的 DiscountResultMap 与两个 <select> 块。按审计边界保留 OrderDiscountVo 类和 OOrder.discounts 字段（属正常 VO/实体展示结构），保留正常订单详情查询 OOrderMapper.queryDetailById 及相应测试断言防误删。

### BUG-111 o_goods_inventory_lock/o_goods_inventory_transfer 无正式建表 DDL、锁释放/过期释放非原子或空实现、调拨状态 4/5 撞码且取消不区分状态释放不全
- **模块**：库存锁与跨门店调拨生产级状态机和正式 DDL（7.5） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：docs/qihang-erp.sql 与 docs/migrations 均无 o_goods_inventory_lock 和 o_goods_inventory_transfer 建表语句，docker-compose 也不初始化这两张表（相关 Mapper/Service 成为无法落库的半成品）；GoodsInventoryLockServiceImpl.releaseLock 先 getOne 再 updateById 无状态条件（8 线程并发释放同一锁返回 8 个 true），autoReleaseExpiredLocks 只构造空 QueryWrapper 完全不执行 SQL，临时锁 sourceType=2 不设 expire_time，addLock/lockInventory 不校验数量也不写 created_time；GoodsInventoryTransfer 无状态常量且注释口径 4=已完成/5=已取消 与代码 confirmOutbound 设 4、confirmInbound 设 5、cancelTransfer 无条件设 5 严重撞码，并发 approveTransfer 先锁库后更新可重复审批生成多把锁，confirmOutbound 不释放库存锁，cancelTransfer 对已驳回/已出库/已完成单也能取消且已批准取消只释放 getOne 单条锁。
- **触发条件**：在全新数据库（基线导入或 docker-compose 初始化）使用库存锁定或调拨服务，或对同一锁/调拨单并发执行释放、审批、取消操作。
- **自动验证**：
  - [JUnit] `com.aierp.erp.inventory.InventoryLockAndTransferProductionStateTest#lockAndTransferTablesPresentInBaselineMigrationAndComposeAndMatchEntities`
  - [JUnit] `com.aierp.erp.inventory.InventoryLockAndTransferProductionStateTest#lockValidationTemporaryTtlReleaseIdempotencyAndExpiredAutoReleaseWorkOnH2`
  - [JUnit] `com.aierp.erp.inventory.InventoryLockAndTransferProductionStateTest#lockReleaseIsAtomicAcrossEightConcurrentReleasers`
  - [JUnit] `com.aierp.erp.inventory.InventoryLockAndTransferProductionStateTest#transferStateMachineStatusesAreDistinctGuardsEnforcedAndConcurrentApprovalLocksOnce`
  - [静态片段] `docs/migrations/20261231_inventory_lock_transfer.sql` 包含「CREATE TABLE IF NOT EXISTS `o_goods_inventory_lock`」
  - [静态片段] `docker-compose.yml` 包含「20-inventory-lock-transfer.sql」
- **备注**：处置取舍说明：两表的 Mapper/实体/Service 并非纯孤岛（ShopRefundStateMachineIntegrationTest 的 MAPPER_TYPES 引用了 GoodsInventoryLockMapper 与 GoodsInventoryTransferMapper），因此按生产可用标准补齐正式 DDL 并修好状态机而非简单删类——新增幂等迁移 docs/migrations/20261231_inventory_lock_transfer.sql（CREATE TABLE IF NOT EXISTS + uk_lock_no/uk_apply_no 唯一约束 + 业务索引）、同步追加 docs/qihang-erp.sql 基线建表块并在 docker-compose.yml 挂载 20-inventory-lock-transfer.sql。库存锁：lockInventory/addLock 校验 batchId/quantity>0 并写 created_time/updated_time，sourceType=2 临时锁默认 30 分钟 expire_time（常量 DEFAULT_TEMP_LOCK_TTL_MINUTES），sourceType=1 正式锁不短过期；releaseLock 改条件 UPDATE lock_no=? AND status=1 -> 2（重复/不存在返回 false，8 并发仅 1 true）；autoReleaseExpiredLocks 执行条件 UPDATE status=1 AND expire_time<now -> 3。调拨状态统一为公开常量 6 态：STATUS_PENDING=1、STATUS_APPROVED=2、STATUS_REJECTED=3、STATUS_OUTBOUND=4（已出库待入库）、STATUS_COMPLETED=5（已完成）、STATUS_CANCELLED=6（已取消，独立不撞 5）；applyTransfer 参数非法返回 false 不落库；approveTransfer 先 CAS status=1->2/3 写审批人/意见/时间，获胜后才调 lockInventory，锁库异常或返回 null 时补偿回 STATUS_PENDING；confirmOutbound CAS 2->4 后释放本调拨单全部有效锁（status 1->2）；confirmInbound CAS 4->5；cancelTransfer 仅允许原状态 1/2 CAS 到 6，原状态 2 释放全部有效锁，已驳回/已出库在途/已完成均拒绝。锁实体无 version 字段，故并发控制依靠数据库 WHERE status=... 原子条件 UPDATE 而非伪造乐观锁注解。

### BUG-112 ORefundService.addSaleOrderAfter 全链无 Controller 映射且无前端有效入口，前端仍导出 404 死链 API，ORefund.status 注释保留废弃 10001 状态码
- **模块**：售后孤儿添加链清理、状态注释与 7.1 防回归（7.6 / 7.1） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：ORefundService/ORefundServiceImpl 保留 addSaleOrderAfter（硬编码 setStatus 逻辑并独占注入 erpSalesOrderMapper/erpSalesOrderItemMapper 两个 Mapper 字段），但后端无任何 Controller Mapping 到 /refund/addSaleOrderAfter（外部调用 404）；vue3/src/api/refund/refund.ts 仍导出 addSaleOrderAfter 请求函数指向 404 URL；ORefund.java status 字段 javadoc 仍大篇幅写废弃的 10001~10094 状态码，与现行 0~4 口径并存误导开发（ORefundServiceImpl 中曾出现 setStatus(10001) 式旧编码）。
- **触发条件**：前端或脚本调用 /api/erp-api/refund/addSaleOrderAfter（404），或开发者按过时 javadoc 写入平台原始 10001 状态码污染统一售后状态机。
- **自动验证**：
  - [JUnit] `com.aierp.erp.aftersale.SalesAfterMappingAndDeadRefundApiTest#orphanAddSaleOrderAfterRemovedLiveShopRefundAddPreservedRefundIngressAbsentAndORefundStatusDocClean`
- **备注**：删除 ORefundService.addSaleOrderAfter 声明与 ORefundServiceImpl 实现、SaleOrderAfterAddRequest import 以及仅被该方法使用的 erpSalesOrderMapper/erpSalesOrderItemMapper 两个 final 字段（经全仓检索无 new ORefundServiceImpl(...) 手工构造调用，Spring 自动按剩余 final 字段构造注入）；删除 vue3/src/api/refund/refund.ts 中指向 404 的 addSaleOrderAfter 导出（vue3 视图无调用方；冻结的遗留 vue2 页面仍保留旧引用未改动，列入已知边界说明，其请求 URL 原本就是无后端映射的 404）。ORefund.status javadoc 统一更新为 0-售后申请/1-售后关闭/2-售后处理中/3-退款中/4-售后成功（退款完成）口径并明确不再写平台原始状态码。7.1 的 RefundIngress 死类已在提交 75098a2 删除，本次测试补防回归断言：确认 RefundIngress.java 不存在、正常 ShopRefundIngress.java 存在、ShopRefundService.addRefund(SaleOrderAfterAddRequest) 正常门店售后添加入口完整保留。

### BUG-113 IPollableService 零实现零调用却由 SchedulingConfiguration 静态持有 ApplicationContext 维护动态刷新，孤儿 PddOrder 无 Mapper/Service，主源码残留可执行 printStackTrace
- **模块**：孤儿动态调度骨架、未接线 PddOrder 死实体与主源码异常打印清理（7.7） ｜ **级别**：L1 ｜ **修复**：`06ec0e5`（2026-12-31）
- **症状**：common 模块 SchedulingConfiguration 实现 ApplicationContextAware/SchedulingConfigurer，用 static ApplicationContext appCtx 和 scheduledTaskHolder 维护 refresh() 动态注册 IPollableService 的 cron 任务，但全仓 IPollableService 0 个实现类、0 处外部调用（纯骨架死代码，且静态 appCtx 在多上下文测试或热部署下易串容器）；model 模块 PddOrder.java（@TableName oms_pdd_order）除自身外全仓 0 引用、无对应 Mapper/Service；erp-api InventorySalesAnalyzer 与 service ExcelUtil 在 catch 块里调用 e.printStackTrace() 直写 stderr 绕过统一日志框架。
- **触发条件**：代码扫描或误调 SchedulingConfiguration.refresh() 时触发死骨架逻辑与静态上下文耦合；InventorySalesAnalyzer 分析异常或 ExcelUtil 导出异常时堆栈打印到 stdout/stderr 而非 SLF4J 日志文件（无 traceId、难采集）。
- **自动验证**：
  - [JUnit] `com.aierp.erp.inventory.InventoryLockAndTransferProductionStateTest#orphanPollableInterfaceRemovedSchedulingConfigHasNoSchedulerBeansAndPrintStackTraceCleaned`
- **备注**：删除零实现零调用的 IPollableService.java 和孤儿实体 PddOrder.java；SchedulingConfiguration 精简为仅保留 @Configuration @EnableScheduling @EnableAsync 的纯配置类，移除 SchedulingConfigurer/ApplicationContextAware、static appCtx、refresh() 等死动态调度代码，不声明任何 taskExecutor/taskScheduler Bean（线程池统一由 10B 新增的 SchedulerPoolConfig 管理）；测试用 AnnotationConfigApplicationContext 并设置 setAllowBeanDefinitionOverriding(false)，同时注册 SchedulingConfiguration 与 SchedulerPoolConfig 验证容器启动成功无 Bean 冲突且默认 taskScheduler 前缀为 erp-scheduler-。InventorySalesAnalyzer 改为 SLF4J LoggerFactory log.error("库存销售分析执行失败", e)，ExcelUtil 合并为 log.error("导出Excel异常", e) 保留完整堆栈；清理后非 open-sdk 主源码可执行 .printStackTrace( 调用为 0（open-sdk 第三方风格代码与注释内文本不在本次范围内）。

### BUG-114 未配置 aierp.captcha-type 时 CaptchaController 生成 null 图片先写 Redis 再抛 image==null，导致验证码开启时全部用户无法登录
- **模块**：验证码缺省类型处理与生成失败缓存写入顺序（L3 真实环境实测发现） ｜ **级别**：L1 ｜ **修复**：`5740c9d`（2026-12-31）
- **症状**：application.yml 从未配置 aierp: 前缀（AiErpConfig.captchaType/profile 均为 null），CaptchaController.getCode 仅精确匹配小写 'math'/'char'，其余情况 image 与 code 保持 null；随后先调用 redisCache.setCacheObject 写入验证码再执行 ImageIO.write(null,'jpg',os) 抛 IllegalArgumentException('image == null!')，全局异常处理后响应 code=400 msg='image == null!' 且无 uuid，测试与客户端登录均报'验证码已失效'。
- **触发条件**：全新数据库导入基线且 sys.account.captchaEnabled=true，而外部 config/application.yml 或环境变量未显式配置 aierp.captcha-type 时，GET /api/sys-api/captchaImage 即失败，登录 100% 不可用（L3 首轮实测 L3-3~L3-6 全部卡死在管理员登录，L3-7 因无数据同步保持 DEGRADED 失败）。配置写成 'CHAR'/' CHAR ' 或未知字符串时同样复现。
- **自动验证**：
  - [JUnit] `com.aierp.erp.auth.CaptchaProductionAvailabilityTest#captchaTypeNullStillProducesUsableMathCaptcha`
  - [JUnit] `com.aierp.erp.auth.CaptchaProductionAvailabilityTest#captchaTypeCaseAndWhitespaceNormalizedAndUnknownDefaultsSafely`
  - [JUnit] `com.aierp.erp.auth.CaptchaProductionAvailabilityTest#nullImageFailsCleanlyWithoutWritingBrokenCaptchaToRedis`
- **备注**：三层防御：1) AiErpConfig 静态字段 captchaType 默认 'math'、profile 默认 ${user.dir}/uploads，application.yml 补齐显式 aierp 配置块（captcha-type 支持 ${AIERP_CAPTCHA_TYPE:math} 覆盖）；2) CaptchaController 对类型 trim().toLowerCase(Locale.ROOT)，非 'char' 一律回退 math，兼容带 @ 与不带 @ 的 math 文本；3) 先判断 image/code 非空并执行 ImageIO.write 编码成功确认字节非空后，才写 Redis 验证码键，图片生成失败返回明确 AjaxResult.error 绝不污染 Redis。修复后 L3 全链路 e2e 登录与验证码接口需实测验证。

### BUG-115 encodePath 将含 / 的 sellerSku 截断为第一段，accessToken 缓存键用 32 位 hashCode 碰撞导致跨卖家串 token，且拒绝官方 Sandbox 端点
- **模块**：Amazon SP-API 客户端路径编码、Token 缓存键碰撞与端点白名单（审计外官方契约核查） ｜ **级别**：L1 ｜ **修复**：`5740c9d`（2026-12-31）
- **症状**：encodePath 通过 HttpUrl.get('https://placeholder/' + value).encodedPathSegments().get(0) 取首段路径：sellerSku 含 '/'（如 'ABC/RED'）时被静默截断为 'ABC'，库存更新发往错误 SKU。accessToken 缓存键为 clientId + ':' + Integer.toHexString(refreshToken.hashCode())：同一公开 SP-API 应用（同一 clientId）授权多个卖家时，不同 refreshToken 一旦发生 32 位 hashCode 碰撞即直接命中对方 access_token，跨店铺/跨卖家调用。normalizeEndpoint 仅放行 NA/EU/FE 三个生产域名，官方 sandbox.sellingpartnerapi-*.amazon.com 及本机回环测试端点均抛 IllegalArgumentException。
- **触发条件**：卖家 SKU 带斜杠（服饰/组合装编码常见）执行库存同步；或同一 clientId 下两个卖家 refreshToken 哈希碰撞（Java 中 'Aa' 与 'BB' 哈希恒等，可确定性构造）并发访问 SP-API；或在店铺配置填写 Amazon 官方 Sandbox URL。
- **自动验证**：
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#encodePathEncodesSlashInsideSkuAsSinglePathSegment`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#tokenCacheDoesNotMixShopsWhenRefreshTokensShareHashCode`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#endpointWhitelistSupportsOfficialSandboxAndLoopbackButRejectsCleartextRemote`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#updateInventoryWithSlashInSellerSkuSendsFullEncodedSkuAndSucceedsWhenAccepted`
- **备注**：encodePath 改用 OkHttp HttpUrl.Builder.addPathSegment(value) 生成单段编码（内部 '/' 编码为 %2F，订单号普通连字符不受影响）；token 缓存键改为 clientId + ':' + sha256Hex(refreshToken)；normalizeEndpoint 增加官方三个 sandbox 域名与本机回环 http（127.0.0.1/localhost/::1）支持，非回环明文 http:// 与非白名单 https:// 一律拒绝，保持防 SSRF 与防明文凭证泄露红线。测试以回环 HttpServer 验证真实 PATCH 请求路径 /listings/2021-08-01/items/SELLER1/ABC%2FRED 与 x-amz-access-token 请求头。

### BUG-116 updateInventory 不检查 Listings HTTP 200 响应中的 status=INVALID 与 ERROR issues，Controller 直接包装为 success
- **模块**：Amazon Listings 库存更新假成功（审计外官方契约核查） ｜ **级别**：L1 ｜ **修复**：`5740c9d`（2026-12-31）
- **症状**：Amazon Listings Items 2021-08-01 patchListingsItem 在业务校验失败时返回 HTTP 200 + {'status':'INVALID','issues':[{'severity':'ERROR','code':...,'message':...}]}；AmazonSpApiClient.updateInventory 直接返回 execute 的 JSON，CrossBorderPlatformController.amazonInventory 无脑 return success(...)，前端收到 code=200 成功提示但平台库存实际未更新。
- **触发条件**：Amazon 拒绝 fulfillment_availability 更新（如无效配送渠道、SKU 状态异常、属性校验不通过）返回 INVALID + ERROR issues 时调用 POST /api/oms-api/cross-border/amazon/inventory。
- **自动验证**：
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#updateInventoryThrowsOnHttp200InvalidStatusAndErrorIssuesOverLoopbackHttp`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#updateInventoryWithSlashInSellerSkuSendsFullEncodedSkuAndSucceedsWhenAccepted`
- **备注**：新增 ensureInventoryUpdateSucceeded：当 status 非空且不属于 ACCEPTED/VALID、或 issues 中存在 severity=ERROR 项、或 errors 数组非空时抛出携带 status/code/message 的 IOException（由 Controller 既有 catch 转成 error(msg)）；ACCEPTED 且仅含 WARNING 的正常返回不误报。回环 HttpServer 实测 PATCH 返回 INVALID+ERROR 时抛 IOException 且包含 90220 原因，ACCEPTED+WARNING 正常通过。

### BUG-117 默认 2026-07 版本仍发送旧 compareQuantity/ignoreCompareQuantity 且漏必填 changeFromQuantity；setInventory/createFulfillment 忽略 userErrors 致业务失败被包装成功
- **模块**：Shopify GraphQL 2026-07 库存 CAS 契约与 userErrors 假成功（审计外官方契约核查） ｜ **级别**：L1 ｜ **修复**：`5740c9d`（2026-12-31）
- **症状**：ShopifyAdminClient.DEFAULT_API_VERSION='2026-07'，但 setInventory 仍写 level.compareQuantity 与 input.ignoreCompareQuantity，完全不发 2026-07 起必填的 changeFromQuantity（官方明确：2026-07 起省略 changeFromQuantity 报错，跳过 CAS 需显式传 JSON null）。同时 graphql() 用 payload.toJSONString() 默认丢弃 Map 中 null 值；setInventory 与 createFulfillment 只检查顶层 errors 数组，完全不检查 data.<mutation>.userErrors（HTTP 200 业务拒绝标准通道），Controller 直接 success(...) 返回。
- **触发条件**：使用默认版本 2026-07 调用 Shopify 库存同步（字段名不符合 2026-07 schema 或缺少必填 CAS 字段）；或库存乐观锁校验失败返回 CHANGE_FROM_QUANTITY_STALE、创建履约时行项已发货返回 fulfillmentCreate.userErrors 非空，接口均返回成功提示但平台实际未生效。
- **自动验证**：
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#inventorySetQuantities202607SendsChangeFromQuantityAndOmitsLegacyFields`
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#inventorySetQuantities202607SerializesNullChangeFromQuantityExplicitly`
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#inventorySetQuantitiesUserErrorsRaiseIOExceptionInsteadOfFakeSuccess`
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#fulfillmentCreateUserErrorsRaiseIOExceptionAndSuccessStillPasses`
- **备注**：apiVersion >= '2026-07'（格式正则已限定 20xx-(01|04|07|10) 可直接字典序比较）在 quantity level 写 changeFromQuantity（Integer 或 null）且不再发 compareQuantity/ignoreCompareQuantity；旧版本（如 2025-10）保留 legacy 字段兼容；graphql 请求体统一由 buildRequestBodyJson 以 JSONWriter.Feature.WriteMapNullValue 序列化保证 changeFromQuantity:null 与 null 变量显式下发。setInventory 与 createFulfillment 在返回前校验 resultNode 非空且 userErrors 为空（履约还要求 fulfillment 非 null），否则抛含 code/message 的 IOException。未给 fulfillmentCreate 的 userErrors 盲目增加可能不存在的 code 查询字段，仅兼容读取。

### BUG-118 CrossBorderPullService 解析器不支持 searchOrders 实际调用的 v2026-01-01 字段/信封导致 0 订单；pullGoods 忽略 saveOrUpdateGoods 返回值且失败仍返回 success；Amazon 商品不生成 SKU 行
- **模块**：跨境拉单与商品同步解析、假成功与 SKU 落库（审计外官方契约核查） ｜ **级别**：L1 ｜ **修复**：`5740c9d`（2026-12-31）
- **症状**：1) amazon(shop).searchOrders/getOrder 调用 /orders/2026-01-01/...，官方响应分别为 {'orders':[{'orderId','createdTime','lastUpdatedTime','fulfillment':{'fulfillmentStatus'},'proceeds':{'grandTotal':{'amount'}}}...]} 与 {'order':{...}}；而 amazonOrders/collectOrders 仅认 AmazonOrderId/amazonOrderId（收集 0 条直接报'平台没有返回可识别的订单'），firstObject 在 getOrder 时回退外层 {'order':...} 包装节点；amazonOrder 时间只找 PurchaseDate/createdAt、金额只找 OrderTotal.Amount、状态只找 OrderStatus，且不解析 orderItems 与 recipient.deliveryAddress，不映射大写枚举 SHIPPED/CANCELLED 等。2) pullGoods 忽略 saveOrUpdateGoods 返回的 ResultVo，且 fail>0（甚至成功 0 失败 N）仍返回 ResultVo.success('商品同步完成...')，与 pullOrders fail>0 返回 fail 口径相反。3) amazonGoods 未构建 skuList，oms_shop_goods_sku 永远无行。
- **触发条件**：配置 Amazon 店铺调用拉单（客户端固定走 v2026-01-01），真实报文返回后因解析器只认旧字段导致拉不到单或金额/时间/状态/地址/明细全空；调用商品同步时部分或全部保存抛异常或返回错误 ResultVo，接口仍返回 code=0 成功文案。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonV2026SearchOrdersParsedIntoCompleteShopOrder`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonV2026GetOrderEnvelopeUnwrappedAndMapped`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonV2026StatusEnumMappingAndCancelledDoesNotFabricateRefund`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#pullGoodsDoesNotReportSuccessWhenSaveReturnsErrorResultVo`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#pullGoodsDoesNotReportSuccessWhenEveryItemThrows`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonGoodsBuildsSkuRowsFromOfficialListingsItemFields`
- **备注**：amazonOrders 优先按官方确定结构解包 orders 数组、{'order':{...}} 单对象与 v0 payload.Orders，collectOrders 递归兜底补认 orderId（匹配到订单对象即返回避免误收 associatedOrders 子项）；amazonOrder 双兼容 v2026（createdTime/lastUpdatedTime、fulfillment.fulfillmentStatus、proceeds.grandTotal.amount、recipient.deliveryAddress、orderItems[product.asin/sellerSku/title/price.unitPrice.amount, quantityOrdered, proceeds.proceedsTotal.amount]）与 v0（PurchaseDate/OrderTotal.Amount/OrderStatus/OrderItems）；amazonStatus 统一大写规范化同时映射 v0 CamelCase 与 v2026 下划线枚举。pullGoods 校验 saveOrUpdateGoods 返回码==0 并在 fail>0 时返回非零 fail ResultVo（附失败数与首个原因），全成功才返回 success；amazonGoods 依据 fulfillmentAvailability（优先 DEFAULT channel）构建 skuList。【口径纠正 2027-01-01】原实现 isRefunded 与旧测试 amazonV2026StatusEnumMappingAndCancelledTriggersRefundSync 把 Amazon Canceled/Cancelled 等同于已退款并落库 status=4/refundStatus=3 触发汇聚，该业务规则本身错误：Orders v2026 报文无退款资金执行明细，取消包含未付款取消/已付款取消等多种场景，绝不等于已退款。按 AGENTS.md 第 2 条修正错误测试规格并同步更正台账引用为 amazonV2026StatusEnumMappingAndCancelledDoesNotFabricateRefund：保留全部状态枚举断言，新增已付款取消（带 paymentExecutions）也绝不调用 saveRefund/syncRefund 的强否定断言（详见 BUG-122）。Amazon searchOrders 完整游标分页、endTime 过滤与分页中断失败关闭已补齐（详见 BUG-123）。

### BUG-119 JwtAuthenticationTokenFilter 同时被 @Component 扫描与 SecurityConfig @Bean 声明，在 Tomcat 外层 Servlet 链与 Spring Security 链双实例执行，导致一次性 SSE 票据首次 ?ticket= 连接也返回 401，且所有 Bearer 请求重复鉴权查库
- **模块**：Spring Security 过滤器注册拓扑与一次性 SSE 票据鉴权（隔离环境现场核验发现） ｜ **级别**：L1 ｜ **修复**：`bfcb68d`（2026-12-31）
- **症状**：JwtAuthenticationTokenFilter 类标注 @Component 且 SecurityConfig 又以 @Bean authenticationJwtTokenFilter() new 出第二个实例并 addFilterBefore 到 Spring Security 链，未配置禁用的 FilterRegistrationBean，Spring Boot 将两个不同实例（bean 名 jwtAuthenticationTokenFilter 与 authenticationJwtTokenFilter 不同，OncePerRequestFilter 的 ALREADY_FILTERED 属性键也不同）都注册进 Tomcat 外层链与 Security 链。真实 18088 后端现场核验：GET /api/erp-api/sse/notify_msg?ticket=<合法票据> 返回 HTTP 401 {'code':401,'msg':'未登录或登录状态已失效，请重新登录'}，后端日志仅打印一次 'SSE 一次性票据认证通过: userId=1' 且 Controller 的 'SSE 连接建立' 从未执行，Redis 票据键已被 GET+DEL 删除。
- **触发条件**：前端 vue3/src/layout/components/Navbar.vue 与 api/sys/message.ts 按新安全契约先调用 GET /api/erp-api/sse/ticket 再用 EventSource 携带 ?ticket= 订阅 /api/erp-api/sse/notify_msg 时 100% 复现：外层 Tomcat 链的第一个过滤器实例成功消费票据并放行，随后 Spring Security 链中的 SecurityContextHolderFilter 从空的 SecurityContextRepository 重设上下文，第二个过滤器实例再次执行 doFilterInternal 对同一票据二次 GET+DEL 得到 null，回退 Bearer 校验（EventSource 无法携带请求头）后返回 401。普通 Authorization Bearer 请求因凭证可重复使用未报错，但每次请求重复执行两次 JWT 解析、DB selectUserById 与 Redis 续期。
- **自动验证**：
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#jwtTokenFilterIsRegisteredOnceInSecurityChainOnly`
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#singleUseTicketReachesDownstreamOnceWithExactlyOneConsumptionAndReplayRejected`
- **备注**：移除 JwtAuthenticationTokenFilter 上的 @Component（及 import），保留 SecurityConfig.authenticationJwtTokenFilter() 作为唯一实例来源（@Configuration 代理保证单例）；在 SecurityConfig 新增 @Bean FilterRegistrationBean<JwtAuthenticationTokenFilter> jwtTokenFilterServletRegistration(filter)，setFilter(filter) 并 setEnabled(false)，既显式关闭外层 Tomcat Servlet 链自动注册，又让 Spring Boot ServletContextInitializerBeans 将该过滤器识别为已托管而不再重复包装。过滤器仍由 http.addFilterBefore(..., UsernamePasswordAuthenticationFilter.class) 放入 Spring Security 链（位于 SecurityContextHolderFilter 与 ExceptionTranslationFilter 之后/之间正确位置），保证每请求恰好执行一次、SecurityContext 不被覆盖、SSE 一次性票据首次即建立 text/event-stream 且单次消费重放 401。需重新构建 jar 在隔离 18088 现场实测 ?ticket= 首连 200 + text/event-stream、Redis 键删除、重放 401。

### BUG-120 SseService.createConnection 建立 SSE 连接后不发送任何首帧，HTTP 响应头最坏等待 30s 心跳才提交，导致浏览器 onopen 延迟与 15s 首包超时的网关/客户端在响应头提交前取消连接
- **模块**：SSE 连接建立首帧握手与响应头即时提交（隔离环境现场核验发现） ｜ **级别**：L1 ｜ **修复**：`74b4a73e6ff3f5a4b4104c4d73a4cca602eb739d`（2026-12-31）
- **症状**：在 BUG-119 修复后的隔离后端 18088（HEAD 05a0099）重跑 verify_isolated_runtime.ps1：SSE 首次 ?ticket= 请求已确认票据单次消费（Redis EXISTS=0）、重放 401、后端日志同线程打印 JwtAuthenticationTokenFilter 票据认证通过与 NotifyController SSE 连接建立，但 15s ResponseHeadersRead 仍报 exc=The operation was canceled.（23/24）。浏览器 EventSource 的 onopen 同样须等服务端提交响应头，最坏延迟 0～30s，上游 Nginx/网关 15s 代理首包超时会在连接建立瞬间直接 502/断开并重连。
- **触发条件**：任何客户端通过一次性 ?ticket= 或 Bearer 建立 GET /api/erp-api/sse/notify_msg 长连接，若服务端建连后无即时数据下发则 Tomcat/Spring MVC ResponseBodyEmitter 不执行首次 write+flush；系统唯一周期下发是 @Scheduled(fixedRate=30000, scheduler='sseHeartbeatScheduler') 的 30 秒心跳（均匀随机落在 0～30s，均值 15s 逼近超时上限，超过 15s 的首包在严苛网关下 100% 被掐断）。
- **自动验证**：
  - [JUnit] `com.aierp.erp.auth.SseTicketAndFilterSecurityTest#sseConnectionSendsImmediateCommentHandshakeFrameBeforeFirstHeartbeat`
- **备注**：在 SseService.createConnection(String, Long) 将 emitter 放入 clientEmitters 后立即 emitter.send(SseEmitter.event().comment('connected')) 写入 SSE 注释帧握手。Spring MVC ResponseBodyEmitter 在 initialize 时立即重放 earlySendAttempts 并 flush HTTP 200 text/event-stream 响应头，无需等待 30s 心跳。按 SSE 规范以 ':' 开头的注释行不会派发 message 或任何具名事件，前端 Navbar.vue 仅监听 'message' 与 'heartbeat'（心跳亦未监听）与 onerror，首帧不会触发 JSON.parse 或业务消息弹窗。首帧发送 IOException 时立即从 clientEmitters 条件移除（remove(clientId, emitter)）并 completeWithError，避免残留半开连接。scheduler='sseHeartbeatScheduler' 心跳调度名保持不变。

### BUG-121 Shopify 部分退款按订单总额记全额退款、退款固定归属第一条明细且单号按订单号拼接截断碰撞，未按退款资金交易状态区分已退/退款中/处理中；运费等订单级退款混入子单数量会误判全退关单
- **模块**：跨境订单退款金额、归属与幂等落库（评审复查 P0 财务正确性） ｜ **级别**：L1 ｜ **修复**：`9055b6588e7721734e85cd745360b3ddd53f044a`（2027-01-01）
- **症状**：CrossBorderPullService 原 refundOf 对 PARTIALLY_REFUNDED 和 REFUNDED 统一取 order.getOrderAmount() 作为退款金额（1000 元订单只退 100 元也记 1000 元），且只要订单有明细就用第一条明细覆盖 orderAmount、把 subOrderId/skuId 固定写成第一条明细；afterId 固定为 orderId+'-refund' 截断前 50 字符，同一订单多次退款共用同一 afterId 互相覆盖，长 ID 前缀相同也会碰撞。同时原 Shopify SDK 查询未拉 refunds/transactions，只要 displayFinancialStatus 是 REFUNDED/PARTIALLY_REFUNDED 就写死 status=4、refundStatus=3 并调用 syncRefund。若把退运费/补差等订单级调整行挂到子单并带商品数量，OrderRefundConverger 只按退款数量 count 收敛会把部分退款误判为足额全退并关闭子单/主单。
- **触发条件**：Shopify 订单发生部分退款、同一订单两次及以上独立退款、退款单 ID 前缀相同仅末位不同、退款交易处于 PENDING/FAILURE 或仅有 SUGGESTED_REFUND/无交易记录，或退款包含运费/订单级差额（交易实退金额大于 refundLineItems 商品小计之和）时调用订单或退款拉取。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyPartialRefundUsesRefundAmountAndLineAttributionNotOrderTotal`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyMultipleRefundsGetDistinctIdempotentAfterIdsIncludingLongIds`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyRefundStatesRespectRefundTransactionsNotOrderLabel`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyOrderAdjustmentOrShippingRemainderDoesNotInflateLineQuantity`
  - [JUnit] `com.aierp.erp.refund.ShopRefundStateMachineIntegrationTest#orderLevelAdjustmentRefundDoesNotHijackItemQuantityOrCloseOrder`
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#ordersPassesBothStartAndEndUpdatedAtFiltersAndCursorWithOfficialRefundSelection`
- **备注**：1) ShopifyAdminClient ORDER_FIELDS 扩展官方 refunds(first:250) 普通列表字段（refundLineItems/transactions 才是 Connection，均带 pageInfo 护栏）、cancelledAt、lineItems 250 与 LineItem id；保留 3 参 orders 重载兼容。2) shopifyOrder 子单 subOrderId 绑定 LineItem GID 尾号并经 OrderItemNormalizer 归一化，orderAmount 始终取 totalPriceSet.shopMoney.amount 不被退款覆盖；lineItems/refundLineItems/transactions 内层 hasNextPage=true 或 refunds 达 250 上限时显式抛错中止，绝不按残缺子集入账。3) shopifyRefundsOf 仅当存在 kind=REFUND 且 status=SUCCESS 的交易才记 status=4，实退金额基准取成功交易 amountSet 之和；PENDING REFUND 记 status=3 退款中，无交易/FAILURE/仅 SUGGESTED_REFUND 记 status=2 售后处理中，未成功交易 refundAmount 一律为 0。4) 行级退款归属按 lineItem.id 匹配 order.items 子单，orderAmount 取对应子单行金额而非首行；交易实退金额减去行小计+税额之和的正差额记为 subOrderId='ORDER-LEVEL'、skuId=''、count=0 的独立调整行，使各行 refundAmount 之和严格等于实退金额；行小计超过实退金额判为账目不一致抛错中止。5) afterId 采用确定性 'SR-<refundId>-<lineOrADJ>'，超 50 字符时用退款 ID 末 12 位+SHA-256(rid|disc) 前 12 位压缩，杜绝长前缀截断碰撞且重复拉取幂等。6) ShopRefundServiceImpl.pickMatchedItem 仅在调用方未显式指定 subOrderId 时才做单行兜底，已显式传 'ORDER-LEVEL' 时不再强挂子单/改写 SKU；OrderRefundConverger.matchItems 因 subOrderId 非空且 skuId 为空而自然跳过调整行。新增 H2 真实落库+ShopRefundIngress 汇聚集成测试验证商品退 1/2 件加 10 元运费调整行时子单 refund_count=1、状态非全退(4)、主单不关(保持 1)，两笔退款均进入 o_refund。有效 RED 证据：.runtime/red-crossborder-refund-clean-20270101-061633.log（15 个业务断言失败、0 编译/环境错误）；GREEN：.runtime/green-crossborder-targeted-20270101-063025.log（46/46 通过）。

### BUG-122 Amazon Canceled/Cancelled 与 Shopify 取消/VOIDED 授权作废被直接当成退款完成写死 status=4/refundStatus=3 并汇聚 ERP；Amazon pullRefunds 仅凭订单状态宣称已同步退款；错误契约测试把取消必须触发退款固化为断言
- **模块**：跨境订单取消/作废状态机与伪退款隔离（评审复查 P0 业务规则错误） ｜ **级别**：L1 ｜ **修复**：`9055b6588e7721734e85cd745360b3ddd53f044a`（2027-01-01）
- **症状**：CrossBorderPullService 原 isRefunded 对 Amazon fulfillmentStatus/orderStatus 为 Canceled/Cancelled 以及 Shopify PARTIALLY_REFUNDED/REFUNDED 直接生成 orderId+'-refund' 的退款单并强制 status=4、refundStatus=3、refundAmount=订单总额后 syncRefund 汇聚；Amazon pullRefunds 直接调用 pullOrders 后返回 '已按近 7 天订单同步退款状态' 成功文案。业务上 Amazon 订单取消包含未付款取消、已付款待退/退款处理中等不同状态，且 Orders v2026-01-01 报文 payment.paymentExecutions 只记录支付执行、不包含退款资金退回记录；Shopify cancelledAt 表示订单取消、VOIDED 表示未捕获授权作废，官方明确均不等于退款完成。原测试 amazonV2026StatusEnumMappingAndCancelledTriggersRefundSync 将 'CANCELLED 必须触发退款同步' 写死为断言，导致测试全绿但业务规则错误。
- **触发条件**：Amazon 订单状态为 Canceled/Cancelled（无论是否已付款、是否已有 paymentExecutions）或用户手动点击 Amazon 售后退款拉取（pullRefunds）；Shopify 订单带 cancelledAt（PAID 或 PENDING）或 displayFinancialStatus=VOIDED 但未取消时同步订单；或平台 displayFinancialStatus=REFUNDED 但响应 refunds 为空时同步。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonV2026StatusEnumMappingAndCancelledDoesNotFabricateRefund`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyCancelledAndVoidedOrdersSyncCancelledOrNormalStatusWithoutFakeRefund`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyFinancialStatusRefundedButRefundsMissingDoesNotFakeAmountOrReportSuccess`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonPullRefundsDoesNotPretendRefundSyncFromOrdersApi`
- **备注**：移除 CrossBorderPullService.isRefunded 与按订单推算退款的 refundOf：Amazon 拉单（pullOrders/pullOrderDetail）只同步订单本身，CANCELLED/Canceled 统一映射订单取消状态 11，绝不调用 saveRefund/syncRefund；Shopify shopifyStatus 在有 cancelledAt 时优先返回 11（无论 PAID 还是 PENDING），VOIDED 且无 cancelledAt 时返回正常待处理 1（不映射退款中 12 也不误判取消 11），退款完全由 shopifyRefundsOf 的真实 Refund+OrderTransaction 明细驱动。Amazon pullRefunds 对非 Shopify 店铺显式返回非零错误 ResultVo 并记录 REFUND 拉取日志，说明 Orders v2026 API 不含退款资金执行明细、真实退款需接入 Amazon Finances API，不再假报已同步退款（后续若需自动同步 Amazon 退款须新增 Finances API 客户端并核对 settlement/financial events）。对平台标记 REFUNDED/PARTIALLY_REFUNDED 但响应 refunds 为空的异常场景失败关闭：不写订单也不伪造退款，返回含'退款'原因的失败 ResultVo。按 AGENTS.md 第 2 条修正 BUG-118 中固化错误业务规则的测试方法名为 amazonV2026StatusEnumMappingAndCancelledDoesNotFabricateRefund 并同步更新 BUG-118 台账引用与 notes（保留全部 7 个状态枚举映射断言，新增带 paymentExecutions 的已付款取消单也绝不触发退款的断言）。

### BUG-123 Amazon/Shopify 拉单只拉第一页 50 条且游标传 null、endTime 未传给平台、合法 0 订单判失败；分页中途限流/重复游标无护栏；Shopify pullOrderDetail 忽略 orderId 重拉近 7 天首页；Amazon getOrder 无有效订单对象时可能写合成单；ResultVo.success 导致 msg 恒为 SUCCESS
- **模块**：跨境订单分页完整性、endTime 过滤、零订单与指定订单详情（评审复查 P1 漏单/误拉单） ｜ **级别**：L1 ｜ **修复**：`9055b6588e7721734e85cd745360b3ddd53f044a`（2027-01-01）
- **症状**：CrossBorderPullService 原 pullOrders 只调用一次 shopify().orders(toIso(startTime), null, 50) 或 amazon().searchOrders(mp, toIso(startTime), null, 50)，游标硬编码 null 不消费 pageInfo.endCursor / pagination.nextToken，endTime 完全未传入查询；orders.isEmpty() 直接 fail('平台没有返回可识别的订单') 把正常零订单窗口判为失败并写 error: 日志。若只简单补循环，Amazon searchOrders 低限流（约 0.0056 QPS、突发 20）或 Shopify HTTP 429/网络异常/游标重复会导致漏单或死循环。pullOrderDetail 对 Shopify 忽略入参 orderId 改为重拉近 7 天订单首页（可能写入一堆无关订单而找不到目标单），对 Amazon getOrder 未严格校验内层订单号时可能拿入参 orderId 凭空补单。此外 ResultVo.success(String) 把文案放进 data 而 msg 固定 'SUCCESS'，ShopPullApiServiceImpl 用 result.getMsg() 拼 MQ 通知只发 '店铺名：SUCCESS'。
- **触发条件**：时间窗口内订单超过 50 条需要翻页、指定 startTime/endTime 过滤拉单、窗口内合法 0 订单、第 2 页发生 429 限流/超时、平台返回重复 endCursor/nextToken 或 hasNextPage=true 但 endCursor 缺失、endTime 早于 startTime 或 Amazon endTime 距当前不足 2 分钟、调用 pullOrderDetail 指定 Shopify 订单号或 Amazon getOrder 返回 {} / {'order':null} / {'order':{}} 时。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyPaginationConsumesAllCursorsPassesEndTimeAndFailsClosedOnAbnormalPages`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonPaginationConsumesNextTokensPassesEndTimeAndFailsClosedOnAbnormalPages`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#zeroOrdersAcrossAmazonAndShopifyIsSuccessWithZeroCountsAndNormalLog`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#endTimeRangeValidationRejectsInvalidRangeBeforeCallingPlatform`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#shopifyPullOrderDetailFetchesSpecificOrderByIdAndFailsWhenNotFound`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#amazonPullOrderDetailWithoutOrderObjectFailsInsteadOfCreatingSyntheticOrder`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#searchOrdersV2026SendsLastUpdatedBeforeAndPaginationTokenOverHttp`
  - [JUnit] `com.aierp.open.amazon.AmazonSpApiClientContractTest#searchOrdersLegacyFourArgOverloadOmitsLastUpdatedBeforeAndRejectsBeforeWithoutAfter`
  - [JUnit] `com.aierp.open.shopify.ShopifyAdminClientContractTest#orderByIdQueriesSpecificOrderGidWithRefundFields`
- **备注**：1) SDK：AmazonSpApiClient 新增 5 参 searchOrders(marketplaceId, updatedAfter, updatedBefore, paginationToken, maxResults)（提供 lastUpdatedBefore 而无 lastUpdatedAfter 时本地抛 IllegalArgumentException 拒绝发请求；保留 4 参重载向后兼容）；ShopifyAdminClient 新增 4 参 orders(updatedAt, updatedBefore, cursor, first) 拼接 updated_at:>='...' 与 updated_at:<='...' 过滤并传 after 游标（保留 3 参重载），新增 order(String orderId) 通过 query OrderById($id:ID!){order(id:$id){...}} 精确查询（兼容数字尾号与完整 GID，data.order=null 时返回 null），保留订单查询 GraphQL pageInfo 位于 orders 下而非 edges 内。2) CrossBorderPullService.pullOrders 先校验时间范围（endTime 早于 startTime 本地拒绝；Amazon endTime 距 now 不足 2 分钟本地拒绝且报错说明 '2 分钟' 约束），再 fetchAllOrders 拉全所有分页到内存后才逐单落库：Shopify 按 data.orders.pageInfo.endCursor 翻页并传 endTime，Amazon 按 pagination.nextToken（兼容 payload.pagination / NextToken）作为后续 paginationToken 且每页携带一致 lastUpdatedAfter/lastUpdatedBefore；任一页 IO/HTTP 429 异常、游标为空/重复（seenCursors/seenTokens 集合检测，O(1) 立即中止不死循环）、响应缺少 data.orders.edges 或 orders 数组（区别于合法 orders:[]）、超 10000 页安全上限，统一抛出含 '分页中断' 与已拉取数量说明的异常并返回非零 ResultVo，本次零订单落库，绝不把半截数据报全量成功。合法 0 订单返回 code=0、msg 明确含新增0/更新0/失败0，拉取日志写 '{ins:0,upd:0,fail:0}' 不记 error:。3) pullOrderDetail 对 Shopify 调用 client.order(orderId) 精确拉取指定单（null/空则失败且不写任何单），对 Amazon 解包 getOrder 响应并强制校验内层 orderId/AmazonOrderId 非空（空对象/null/缺字段直接失败，绝不拿入参造合成单），两者均复用 saveOrderAndRefunds 同步该单真实退款明细。4) 新增 ok(String message) 同时设置 ResultVo.code=0、msg=可读摘要与 data，修正 pullOrders/pullOrderDetail/pullRefunds/pullGoods 成功时 getMsg() 恒为 'SUCCESS' 导致 MQ 通知无业务摘要的问题。已知边界（后续 P1 断点续传/限流退避专项）：当前采用全页拉取后落库保证单批次原子口径，若超长时间窗因限流中断需缩小时间窗或按游标断点重试，不在本次伪报成功。

### BUG-124 7d3de45 将 OperationsController.invalid 统一改为 HTTP 400 后，乐观锁版本冲突/状态机拒绝/库存不足仍抛泛化 IllegalArgumentException 被一并映射为 HTTP 400(code=400)，破坏业务拒绝 HTTP 200+code=2001 与压测契约的约定
- **模块**：业务工作台并发业务拒绝与参数错误响应契约（补跑最新 L4 发现） ｜ **级别**：L1 ｜ **修复**：`9055b6588e7721734e85cd745360b3ddd53f044a`（2027-01-01）
- **症状**：补跑最新隔离 L4（regression-l4-20270101-064431-348-21364-ba2c390c）时，L4-2 并发压测 S1（同一出库单 100 并发 post）、S2（同一采购单 100 并发 receive）、S3（100 张出库单并发抢 10 件库存）的库存与幂等核心断言全部通过（S1 恰好 1 次成功、库存只扣一次 10→7、流水唯一；S2 恰好 1 次成功、库存只加一次 0→10、流水唯一、采购单完成；S3 恰好 10 次成功、库存归零无负数、出库流水 10 条合计 -10），但 S1/S2 其余 99 次、S3 其余 90 次业务拒绝全部返回 HTTP 400 被脚本归为 code=-1 其他异常（288 次 '其他异常'），L4-2 以 20/23（3 失败）退出码 1。
- **触发条件**：提交版本 7d3de45（BUG-104）之后调用 POST /api/erp-api/operations/documents/{id}/actions 或 /documents 触发乐观锁版本不一致（单据已变化）、状态机当前状态冲突或库存可用量不足时：OperationsService.act 第 136 行与 state()、StockLedgerService.move 第 61 行仍抛普通 IllegalArgumentException，落入 OperationsController.invalid(IllegalArgumentException) 返回 HTTP 400 code=400；而 BUG-104 设计说明与 GlobalExceptionAndBusinessCodeTest 明确约定业务异常拒绝走 HTTP 200+code=2001 供 request.ts 业务分支与 L3/L4 压测契约消费。因 7d3de45 后只跑了 L1/L2/L3/L5 未跑 L4（最新 L4 停在 12-20），该契约断裂未被发现。
- **自动验证**：
  - [JUnit] `com.aierp.erp.operations.OperationsTest#versionAndStockConflictsUseTypedBusinessConflictSubclass`
  - [JUnit] `com.aierp.erp.web.GlobalExceptionAndBusinessCodeTest#operationsBusinessConflictMapsToHttp200Code2001WhilePlainIllegalArgumentStaysHttp400`
- **备注**：新增 BusinessConflictException extends IllegalArgumentException（common 模块），专门表示乐观锁版本冲突（act 版本不一致）、单据状态机当前状态冲突（state(...) 及审批/收货/取消状态冲突文案）与库存可用量/锁定冲突（StockLedgerService.move 可用库存不足）；OperationsController 新增 @ExceptionHandler(BusinessConflictException.class) conflict(...) 返回 ResponseEntity.ok(AjaxResult.error(msg))（HTTP 200 + code=2001 + safeClientMessage 保留友好中文文案），普通 IllegalArgumentException 参数格式/必填/范围错误仍由 invalid 返回 HTTP 400 code=400。兼容性（未修改或弱化任何既有测试断言）：1) JUnit assertThrows(IllegalArgumentException.class) 接受子类，OperationsTest 全部 20 个原有方法原样通过；2) GlobalExceptionAndBusinessCodeTest 原有 operationsLocalExceptionHandlersDoNotSwallow403Into200OrEchoRawException 直接反射调用 invalid(IllegalArgumentException.class) 断言 HTTP 400 原样通过；3) concurrency-stress.ps1 的严格 code=2001 断言一字未改，后端真实返回 2001 后满足契约。权限 AccessDeniedException 仍返回 HTTP 403，鉴权语义不变。有效 RED：.runtime/red-ops-conflict-20270101-065354.log（编译通过，28 测试中 2 个精确业务断言失败）；GREEN：.runtime/green-ops-conflict-20270101-065618.log（58/58 通过）。

### BUG-125 Windows mysql.exe 客户端 stdout 默认 CRT 块缓冲偶发在进程退出时未刷新（exit=0 但 stdout 为空），导致 e2e-closure 审批人 userId=0 连锁失败与百万分页独立 SQL 空列表误报
- **模块**：评测脚本 MySQL 子进程 SQL 传输可靠性（隔离 L4/E2E 偶发假失败根因） ｜ **级别**：L1 ｜ **修复**：`9055b6588e7721734e85cd745360b3ddd53f044a`（2027-01-01）
- **症状**：隔离 L4 数据准备阶段 e2e-closure.ps1 两次必现时序窗口内报 '授予审批人数据范围权限' g1=-1 g2=200（g1 因 userId=0 触发 HTTP 400 授权范围无效），随后 21 项采购/出库断言因无权限连锁失败；单独重跑同一环境 e2e-closure 又 48/48 通过。百万分页基准（pagination-benchmark-20270101-064802-183-28424-114184）200 个随机 OFFSET 页中 199 页通过、性能阈值/索引/无 filesort/清理清零全部达标，唯独 page=32313 报 '独立 SQL 未返回期望订单 ID'（ExpectedIds 为空）但 randomSqlFailures=0（Get-SqlPageIds 自称 ok=true）。
- **触发条件**：Windows mysql 8.4.11 客户端 mysql.exe 的 stdout 在被重定向到管道（PowerShell 捕获 $out 或 ProcessStartInfo 重定向）时默认使用 CRT 块缓冲。实测在约 0.2%~0.4% 调用中出现：MySQL 服务端已正常执行并把全部结果行发给客户端（performance_schema 按 digest 统计 SUM_ROWS_SENT 一条不少），但 mysql.exe 进程退出时用户态缓冲未写入 stdout 管道，表现为 ExitCode=0、stderr 仅有常规密码 warning、stdout 原始长度=0。该现象与原 PowerShell 原生管道 $Sql | & mysql.exe、ProcessStartInfo 显式写 StandardInput、以及完全禁用 stdin 用 -e 参数传纯 ASCII SQL 三种方式都无关（三者均复现）。e2e-closure 的 Invoke-Sql 原先用 2>$null 且不检查退出码，一旦某次 SELECT id 返回空 stdout，Sql-Scalar 返回空串经数值转换变成 0，请求携带 userId=0 被后端以 HTTP 400 拒绝（即此前 L4 偶发 g1=-1 且注入调试行改变时序后就通过的现象）；pagination-benchmark 的 Get-SqlPageIds 在 code=0 且 ids 为空时返回 ok=true，随后 Compare-OrderPageIds 报“独立 SQL 未返回期望订单 ID，无法确认分页数据”。
- **自动验证**：
  - [静态片段] `evaluation/e2e-closure.ps1` 包含「"--batch", "--unbuffered", "--skip-column-names"」
  - [静态片段] `evaluation/concurrency-stress.ps1` 包含「"--batch", "--unbuffered", "--skip-column-names"」
  - [静态片段] `evaluation/pagination-benchmark.ps1` 包含「"--batch", "--unbuffered", "--skip-column-names"」
- **备注**：根因定位证据链（2027-01-01，本机隔离 MySQL 8.4.11 23316、库 qihang_erp_test、1,002,500 行 o_order，全程不触碰日常库 3306）：(1) 在 pagination-benchmark.ps1 内临时注入只读诊断并字节级还原（SHA256 一致），捕获失败现场：Offset=981390 Limit=10 code=0 rawLen=0 rawOut=[] stderr 仅密码警告，而同一时刻 HTTP /order/list 同页返回满 10 行。(2) 最初误判为 stdin 管道提前关闭竞态并改为 ProcessStartInfo 写 stdin；随后严格对照实验推翻该假设：ProcessStartInfo 写 stdin 版跑官方 L4 仍在随机页/游标深页/末页出现 3 次空 ids；在 -e 参数传 SQL 且 RedirectStandardInput=false（完全无 stdin）模式下跑 1000 次深分页，第 998 次仍出现 rawLen=0、exit=0、立即重查同 SQL 返回 10 行。(3) 开启隔离 MySQL general_log 证实异常线程确实收到完整正确 SQL（select id from o_order ... LIMIT 232183,10），期间无任何并发 o_order 写操作。(4) 决定性裁决：用 performance_schema.events_statements_summary_by_digest 对精确 digest（0b4306b6...）统计 1200 次查询，客户端观察到 5 次空 stdout，但服务端 deltaCountStar=1200、deltaRowsSent=12000（=1200×10，missingRows=0），证明服务端每次均完整发送 10 行，丢失发生在 mysql.exe 客户端 stdout 缓冲/退出刷新层。(5) 根因修复验证：加入 --unbuffered 强制 mysql 客户端每次输出立即 fflush 到 OS 管道后，同表同 SQL 分布连续 2000 次测试 0 异常（anomaliesSeen=0），而此前不加 --unbuffered 的同条件对照 3000 次中出现 7 次（5/1200 + 2/1800，若修复无效则 2000 次 0 异常的概率 <1%）。最终落盘改动（不修改任何 Check 名称、期望值、判定条件或业务断言，不触碰 evaluation/regression/ 目录）：三个评测脚本各自的本地 Invoke-Sql 均加 --unbuffered 参数，并保留 ProcessStartInfo 显式 UTF-8 stdin/stdout/stderr 编码与并发异步读取（确保中文 SQL 编码确定、stderr 不污染 stdout）；e2e-closure 与 concurrency-stress 对非零退出/超时显式抛错（比原先静默吞错更严格），pagination-benchmark 保持非抛出式 $script:lastSqlExitCode 记账以走完汇总与 BENCH 清理。

### BUG-126 Shopify 商品行、退款行和退款交易未续页
- **模块**：跨境电商/Shopify ｜ **级别**：L1 ｜ **修复**：`66371762e4e149b3f4f4828b474d031adfee72b8`（2027-01-01）
- **症状**：内层连接有下一页时整单无法同步。
- **触发条件**：仅获取首批节点，未按各自的游标续查。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#followsNestedShopifyPagesForListAndDetail`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#abortsWholeBatchOnBrokenNestedContinuation`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#followsThreePagesForEveryNestedConnection`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsNestedPagesFromDifferentOrdersOrRefunds`
- **备注**：列表和详情按所属订单或退款 ID 续查，校验归属并在落库前合并全部节点。重复游标、超时或元数据缺失时中止整批。三类连接分别连续翻至第三页，核对游标、子单归属和实退金额。续页返回其他订单或退款的 ID 时整批不写入。

### BUG-127 Shopify 退款缺少标识时可能覆盖其他订单退款
- **模块**：跨境电商/Shopify ｜ **级别**：L1 ｜ **修复**：`66371762e4e149b3f4f4828b474d031adfee72b8`（2027-01-01）
- **症状**：同店铺同 SKU 的无标识退款可能共用售后单号。
- **触发条件**：退款 ID 与 legacyResourceId 均缺失时使用固定占位符。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsMissingRefundIdentityBeforeWritingBatch`
- **备注**：保留有效的旧版 ID 回退。两种 ID 均无效时在写入前中止同步。

### BUG-128 Shopify 缺失分页元数据时误报全量成功
- **模块**：跨境电商/Shopify ｜ **级别**：L1 ｜ **修复**：`66371762e4e149b3f4f4828b474d031adfee72b8`（2027-01-01）
- **症状**：残缺订单页可能被当作末页写入。
- **触发条件**：未校验 pageInfo 和 hasNextPage 的存在性与类型。
- **自动验证**：
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsIncompleteShopifyPageMetadata`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#abortsWholeBatchOnBrokenNestedContinuation`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsInvalidNestedEndCursors`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsMissingPageInfoOnSecondOrderPage`
  - [JUnit] `com.aierp.erp.serviceImpl.CrossBorderPullContractTest#rejectsMissingMetadataOnEachRefundConnection`
- **备注**：外层和内层分页都必须返回布尔型 hasNextPage，只有明确为 false 才可结束。内层有下一页时拒绝缺失、空白或非字符串游标。外层第二页、退款行或退款交易缺少 pageInfo 时，整批不写入且不触发下游同步。

</details>

