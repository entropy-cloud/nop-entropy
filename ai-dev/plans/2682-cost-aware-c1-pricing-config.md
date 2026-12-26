# 2682 Cost-Aware C1 — ai-pricing 定价配置面与解析 helper

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D1/D3/D10）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C1）

## Purpose

落地 roadmap C1：`ai-pricing.xdef` 定价配置面（(provider, model) → 输入/输出单价 + priceUnit + 时段 slot 倍率表）+ VFS 解析 helper（落 nop-ai-core，逐字复制 model-class/LlmConfigHelper 先例的守卫结构）+ 热更新（走 `loadComponentModel` 自带的 check-changed 直连门，无独立刷新通道）+ 缺表候选零回归直通。

## Current Baseline

（以下事实由独立调研 subagent 于 2026-12-26 以 file:line 核实，见 daily log 2026-12-26）

- 无任何 pricing 雏形：`nop-ai/nop-ai-core/src`、`nop-ai/nop-ai-gateway/src`、`nop-kernel/nop-xdefs/src` 中 grep -ri pricing 均 0 命中。C1 从零新增。
- model-class 先例：xdef 在 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/model-class.xdef`（`xdef:name="ModelClassConfig"`、`xdef:bean-package="io.nop.ai.core.model"`）；fileType 注册在 `nop-ai/nop-ai-core/src/main/resources/_vfs/nop/core/registry/llm.register-model.xml`（`<xdsl-loader fileType="model-class.xml" schemaPath=.../>`）。
- 解析 helper 先例：`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/LlmConfigHelper.java` —— 常量路径 `MODEL_CLASS_CONFIG_PATH = "/nop/ai/llm/_default.model-class.xml"`（L288）+ 可覆盖配置键（L293）+ 三重守卫（VFS 未初始化 → null L317；文件不存在 → null L322；否则 `ResourceComponentManager.instance().loadComponentModel(path)` L325-326）。
- 热更新机制：`ResourceCacheEntry.getObject(boolean checkChanged, ...)`（`nop-kernel/nop-core/.../cache/ResourceCacheEntry.java:288`）+ `ResourceComponentManager.checkChanged(...)`（L194）——`loadComponentModel` 调用即自动获得 check-changed 热更新，无需额外代码。
- xdef codegen 产物落在 `io.nop.ai.core.model` 包（`ModelClassConfig.java` / `ModelClassModel.java` / `_gen/_ModelClassConfig.java` 同构）。
- 依赖方向：nop-ai-gateway 依赖 nop-ai-core（`ModelClassCandidate` 是 core 类型）；本 plan 只改 nop-xdefs + nop-ai-core，不触碰 gateway。
- 前置 roadmap（multi-user routing WI1-WI7）已全部 done。

## Goals

- `<ai-pricing>` 配置面：provider 级缺省价 + (provider, model) 覆盖价；每价含 inputPrice/outputPrice/priceUnit + 有序 slot 表（`begin`/`end` HH:mm、可选 `days`、`multiplier`）。
- 解析 helper（nop-ai-core 静态方法，LlmConfigHelper 同构）：`resolvePricing(provider, model)` 返回命中价（model 级覆盖优先，provider 级缺省兜底，无则 null = 无成本视图）；`resolveSlotMultiplier(pricing, LocalDateTime)` 返回当前时段倍率（无命中 = 1.0；时区由调用方按 `nop.ai.gateway.cost.timezone` 折算后传入 LocalDateTime，或 helper 提供 with-timezone 变体——执行时按最简实现裁定并在代码注释说明）。
- xdef 注册 + 配置文件可被 `loadComponentModel` 加载并随 check-changed 热更新。
- 缺表/未配置/未初始化 VFS 全部直通（null/1.0），零回归。

## Non-Goals

- credit 折算与记账（C2）、钱包（C3）、预算闸（C4）、CostAwareSelectionStrategy（C5）、规则视图（C6）、管理面（C7）、全链回归矩阵（C8）。
- 总开关 `nop.ai.gateway.cost.enabled` 的接线（C5 范围）；本 plan 只消费 timezone 等已定义配置键。
- 动态拉价、流中重估（设计 §五 拒绝项）。

## Scope

### In Scope

- `nop-kernel/nop-xdefs`：新增 `ai-pricing.xdef`（`_vfs/nop/schema/ai/`）。
- `nop-ai/nop-ai-core`：`llm.register-model.xml` 注册 `pricing.xml` loader；新增解析 helper（静态，`io.nop.ai.core` 下与 LlmConfigHelper 相邻包）；新增对应 xdoc 注释。
- 单元测试：xdef 校验（合法/非法 slot：重叠/负倍率 fail-fast）、helper 解析（覆盖优先/缺省兜底/缺表直通）、slot 命中语义（边界含头不含尾、days 过滤、跨日区间、无命中 1.0）。

### Out Of Scope

- gateway 侧任何消费接线（后续 plan）。
- 价格表校验管理页（C7）。

## Execution Plan

### Phase 1 — xdef 配置面与 codegen

Status: completed（2026-12-26：构建验证已收口——nop-ib check job-my3m41rz-14 中 nop-ai-gateway 46/46 PASS、TestAiPricingConfigLoad PASS（tests=2）。nop-ai-core 的 `TestOpenAiDialect` 2 例失败与本 plan 无关，两轮证据：job-14 轮为 ib fork 环境重置失败（empty-config-var，12-25 fork 日志已复现）；job-84 轮为 2 例语义断言失败（malformed tool args / wakeup form，dialect 域）——本 plan 两 commit 纯加性（新文件 + NopAiCoreErrors 追加常量），零触碰 dialect/*，失败测试最后改动来自无关 commit 19c4a349de，独立 closure audit 复核裁定「与本 plan 无关」成立，归 dialect owner（plan 2674 面）跟进。早期全 reactor Maven 回退（job-6/-10/-11 exit 75）经 `model refresh`（job-12，modules=470）恢复快路径后消除。）
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/ai-pricing.xdef`、`nop-ai/nop-ai-core`（`precompile/gen-ai-xdsl.xgen` + register-model + 生成模型类 + `nop-ib.tasks.json`）

- Item Types: `Feature`

- [x] 编写 `ai-pricing.xdef`：根 `aiPricing`（`xdef:name="AiPricingConfig"`、`xdef:bean-package="io.nop.ai.core.model"`），结构 `<providers>/<provider name>`（inputPrice/outputPrice/priceUnit + slots）与 `<models>/<model provider model>`（同构，model 覆盖 provider 缺省）；slot 为有序 list（begin/end HH:mm、days 可选 csv 星期、multiplier double）。multiplier >= 0 不依赖 xdef 数值约束（仓内无 `xdef:validate` 数值先例，机制未证实）：xdef 只做结构校验，负值/非法由 Phase 2 helper 加载时 fail-fast 统一兜底
- [x] `llm.register-model.xml` 注册 `<xdsl-loader fileType="pricing.xml" schemaPath="/nop/schema/ai/ai-pricing.xdef"/>`
- [x] 在 `nop-ai/nop-ai-core/precompile/gen-ai-xdsl.xgen` 的 `codeGenerator.renderModel(...)` 序列追加 ai-pricing 一行（先例：model-class/llm/llm-failover 已在列）
- [x] 新增 `nop-ai/nop-ai-core/nop-ib.tasks.json` precompile codegen 任务（先例 `nop-wf/nop-wf-meta/nop-ib.tasks.json`；inputs 覆盖 gen-ai-xdsl.xgen 与 ai-pricing.xdef，outputs 必须覆盖生成模型类落在 `src/main/java` 的目录，否则增量会跳过）；此后改模板/xdef 经 nop-ib `check --paths <模板|registry>` 触发生成；若服务对 src 输出的增量校验不生效，回退说明记录进 daily log 并改走服务 `mvn` 白名单命令完成一次 precompile
- [x] 生成 `AiPricingConfig`/`AiPricingProviderModel`/`AiPricingModelModel`/`AiPricingSlotModel`（+ `_gen/` 基类）到 `io.nop.ai.core.model`
- [x] xdef 注释写明默认文件路径与字段语义（设计 D1「文件名以 ai-pricing.xdef 注释为准」）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `ai-pricing.xdef` 与注册行存在于上述路径，且 `AiPricingConfig` 等生成类出现在 `io.nop.ai.core.model`（commit ce72f26b64；slot 结构经 `pricing-slot.xdef` 以 `xdef:ref` 复用，类名与预期一致）
- [x] 合法 pricing.xml fixture 能被 `loadComponentModel` 加载为 `AiPricingConfig`（`TestAiPricingConfigLoad` PASS，tests=2）
- [x] 非法结构 fixture（缺必填属性/未知元素）经 xdef 校验失败且错误信息可读（`TestAiPricingConfigLoad` 第 2 用例断言）
- [x] **无静默跳过**：不适用（纯配置面，无分支逻辑）
- [x] No owner-doc update required（C8 统一回填 owner doc；xdef 注释即本 phase 文档面）
- [x] `ai-dev/logs/` 对应日期条目已更新（`ai-dev/logs/2026/12-26.md`）

### Phase 2 — 解析 helper 与 slot 倍率语义

Status: completed（2026-12-26：ib check job-my3m41rz-84 run=545 failed=2，仅 TestOpenAiDialect 2 例既有环境失败（coordinator 已裁定与本 plan 无关）；TestPricingConfigHelper 14/14 PASS、TestAiPricingConfigLoad PASS。热更新测试裁定见 daily log 与测试注释。）
Targets: `nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/`（helper）、`src/test/java/io/nop/ai/core/`

- Item Types: `Feature`

- [x] 新增静态解析 helper（LlmConfigHelper 同构）：配置路径常量 `/nop/ai/pricing/_default.pricing.xml` + 可覆盖配置键；三重守卫逐字复制（VFS 未初始化 → null；文件不存在 → null；空 providers → null）；`resolvePricing(provider, model)` model 级覆盖优先
- [x] `resolveSlotMultiplier`：HH:mm 区间命中（含 begin 不含 end）、days 过滤（缺省全周）、无命中 1.0。模块归属裁定（review #5）：helper 只收 `LocalDateTime` 与 with-timezone 变体；`nop.ai.gateway.cost.timezone` 配置键的读取留给 gateway 侧（C4/C5 plan 承接），nop-ai-core 不消费 `nop.ai.gateway.*` 命名空间
- [x] slot 表完整性校验（重叠区间 fail-fast）在加载后首问时执行并缓存结论（或加载时执行——按最简实现裁定并注释）
- [x] 单元测试：覆盖优先/缺省兜底/缺表 null 直通 ×3；slot 命中边界（begin 命中、end 不命中）、days 过滤、跨午夜区间、无命中 1.0；重叠 slot 抛错；时区键生效
- [x] 热更新冒烟：按先例 `TestLlmConfigHelperModelClass` 手法（rename aside/restore `target/test-classes` 下 VFS 文件，而非 src）修改文件后再次 resolve 返回新值；注意 `cacheRefreshMinInterval` 节流可能吞掉紧邻的第二次检查——测试需规避该节流（如间隔或关闭节流配置），并在注释说明，避免 flaky 误判

Exit Criteria:

- [x] 全部新测试通过（nop-ib check 快路径绿）
- [x] 缺配置环境下 helper 返回 null / multiplier 1.0（零回归直通测试钉子）
- [x] **接线验证**：测试证明 helper 确经 `ResourceComponentManager.loadComponentModel` 读取 VFS（修改文件内容断言值变化）
- [x] **无静默跳过**：slot 重叠等非法配置显式抛 `NopException`（错误码按 `ERR_AI_*` 先例登记进 nop-ai-core 的 errors 常量类与 errors 模型文件，命名执行时按最近先例裁定），不静默忽略
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 — 回归验证与 roadmap 状态推进

Status: completed
Targets: nop-ai-core、nop-xdefs 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口（job-my3m41rz-84 快路径）：nop-ai-core run=545 failed=2（仅 `TestOpenAiDialect` 2 例，裁定无关见 Phase 1 Status 括注）；nop-ai-gateway run=46 failed=0；nop-xdefs 无测试模块 compile 过。同轮 nop-task-app 5 失败系并发他人改动面，不属本 plan 影响面
- [x] 既有 model-class/llm 配置相关测试零回归（全量 nop-ai-core 545 用例中除上述裁定无关 2 例外全 PASS，含 `TestLlmConfigHelperModelClass` / 模型类解析族）
- [x] roadmap `Work Item Status` C1 → `planned`（draft review 于 2026-12-26 由独立 subagent review-plan-2682 完成 2 轮，第 2 轮无 Blocker/Major）；独立 closure audit（subagent audit-c1-closure，2026-12-26）结论 APPROVED 后 → `done`
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

- [x] 上述验证证据记录在 daily log（job-84 结果 + 裁定；见 2026/12-26.md 收口条目）
- [x] roadmap 状态块与 plan 文本一致（C1 = `done`，owner plan 2682 completed）

## Closure Gates

- [x] C1 全部 in-scope 项落地且语义（非仅接口）有 focused tests 证明（TestAiPricingConfigLoad + TestPricingConfigHelper 14 用例，断言具体值非恒真）
- [x] 缺表直通零回归钉子存在且绿（缺 provider/model→null、空 slots/null time→1.0、配置键指向不存在路径→null）
- [x] 无被静默降级的 in-scope defect / contract drift（TestOpenAiDialect 2 例与本 plan 无关已独立复核，登记 Non-Blocking Follow-ups watch-only）
- [x] No owner-doc update required（C8 收口裁定）成立（本 plan 未改使用契约面，owner doc 成本节由 C8 统一回填）
- [x] 独立子 agent closure audit 完成并记录证据（audit-c1-closure，APPROVED，见 Closure 段）
- [x] **Anti-Hollow Check**：helper 真调 `ResourceComponentManager.instance().loadComponentModel`（PricingConfigHelper L279-280）+ 热更新接线测试改文件断言值变化；无空方法/no-op/TODO 实现
- [x] nop-ib check（compile+test，受影响模块）job-my3m41rz-84：受影响面全绿（排除裁定无关的 dialect 2 例与并发面 nop-task-app 5 例，裁定已记录）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2682-cost-aware-c1-pricing-config.md --strict` 退出码 0（closure audit 已运行确认；收口勾选后复跑记录于 daily log）

## Deferred But Adjudicated

（无——演进项均已记录在设计 §六，不属本 plan scope）

## Non-Blocking Follow-ups

- 价格表推送面、用户组折扣倍率：设计 §六 演进项，owner 为设计文档。
- `TestOpenAiDialect` 2 例语义断言失败（malformed tool args 区分度 / wakeup form tool messages）：watch-only residual，与本 plan 加性 diff 无共享代码路径（独立 audit 复核），Why Not Blocking Closure：非本 plan 引入、非本 plan 影响面，归 dialect owner（plan 2674 面）跟进。

## Closure

Status Note: C1（定价配置面 ai-pricing.xdef + VFS 解析 helper + check-changed 热更新 + 缺表直通）全部落地并有 focused tests 证明语义；两个实现 commit（c2dcc348aa / aed43e6057）；独立 closure audit APPROVED。roadmap C1 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c1-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line 核对：ai-pricing.xdef/pricing-slot.xdef xdef:ref、register-model L18、gen-ai-xdsl.xgen L7-8、nop-ib.tasks.json、8 个生成类、PricingConfigHelper 三重守卫 L271/276/281 与 slot 语义 L217-239、错误码 NopAiCoreErrors L16-19）
  - Closure Gates：全部 PASS（见上勾选，审计输出逐条带证据）
  - `check-plan-checklist.mjs --strict` 退出码 0（审计时运行；收口后复跑见 daily log）
  - Anti-Hollow：loadComponentModel 接线为真行为验证（改 fixture inputPrice 1.0→9.5 断言 resolve 返回 9.5）；无空方法/no-op
  - Deferred 项分类检查：无 in-scope defect 被降级；TestOpenAiDialect 2 例 + nop-task-app 5 例均为 out-of-scope（前者 dialect owner 跟进，后者并发改动面），登记 watch-only
