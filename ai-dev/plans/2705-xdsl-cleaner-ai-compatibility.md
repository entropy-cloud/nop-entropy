# 2705 XDslCleaner AI 结构兼容

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-ai-compatibility.md`
> Related: `ai-dev/design/nop-constraint/03-dsl-and-xdef.md`（authoring 形状约束）

## Purpose

在不改变 XDSL 默认解析/校验契约的前提下，增强 `XDslCleaner` 对 XDef 可判定的结构错位的恢复能力，并修正它与 `xdef:unknown-attr`、`xdef:bean-body-prop`、支持 body 的 `xdef:value` 及 validator 忽略的名字空间语义不一致的误删。同步验证它应继续位于 `nop-xlang` 的 `io.nop.xlang.xdsl` 包。

## Current Baseline

- `XDslCleaner.clean` 只做属性白名单清理、未知子节点删除、child→attr 的纯文本回填和 `...` 占位内容清理。
- `cleanForXDef`、`AiCoderHelper.cleanDslNode/cleanAndValidateDslNode`、`ModelBasedPromptTemplate` 的 prompt-output 路径都显式先 clean、再决定是否 validate；没有非 AI 调用方。
- `XDslValidator` 已允许 `xdef:unique-attr` 的同名子节点重复，并继续负责唯一性、必填、重复、类型校验；cleaner 不重做这些判断。
- `XDslCleaner` 当前会删除 `defNode.isAllowUnknownAttr()` 明明允许的属性、`getXdefBeanBodyProp()`（parser 也可能自动补出）或支持 body 的 `xdef:value` 允许的子树，以及 validator 视为可忽略的带名字空间扩展属性/子节点；这些与 validator 语义不一致。`x:` 属性仍按 cleaner 原策略剥离。
- `XDslCleaner` 位于 `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl`，只依赖 XNode/XDef；`nop-ai` 通过正常依赖方向调用它。
- 共享工作区已有大量其他会话的未提交改动（当前 `git status --short` 约 190 行，含 `nop-xdefs` 等上游）；本计划不 reset/stash，不碰无关文件，只按列出的路径 stage。

## Goals

- 当父 def 唯一拥有一个直接子容器，且该容器 def 的 `getChildren()` 直接包含某个 `getChild(tag)==null` 的 tag 时，把该 tag 的节点移入容器：现有实例 0 个时在原槽位创建空容器，1 个时追加；候选 def 不唯一、wildcard/body 已接管的 tag、或现有实例 2 个及以上时不搬。
- 对没有任何属性/非空文本、至少有一个元素子节点、所有元素子节点都是父级 `getChildren()` 直接定义的未知 wrapper，拆包并把子节点按原顺序接回 wrapper 原槽位；不删除、合并或重排子节点，最终唯一性仍由 validator 判断。
- 不删除 `isAllowUnknownAttr()` 允许的未知属性、`getXdefBeanBodyProp()` 与支持 body 的 `getXdefValue()` 子树，或在 `xdef:check-ns` 之外、validator 会忽略的名字空间扩展属性和子节点；对这些已接受子节点不再做搬、拆、回填。
- child→attr 回填只发生在无子元素的纯文本叶节点，避免截断混合内容；只有这类节点才优先于容器搬移。
- 同层修复顺序固定：`check-ns` 与非结构接受分支 → 可回填纯文本叶 → 透明 wrapper 拆包 → 唯一容器搬移 → 未知子节点回退；重叠形状有唯一可断言的输出。
- 结论明确记录：`XDslCleaner` 继续位于 `nop-xlang`，且仍为显式工具，不进入默认解析/校验路径；AI 概率猜测不进入默认 cleaner。
- 新行为有正/负回归测试，旧测试不弱化；验证目标源码文件通过 `nop-ib` scoped compile 与目标测试（原定 broad check 的替代及证据见 Verification）。

## Non-Goals

- 不修改 `XDslValidator`、`DslNodeLoader`、`DslModelParser` 或默认 XDSL 加载行为。
- 不做 attr→child、标签别名/大小写映射、unique-attr 自动去重、补必填/默认值、类型转换或 XML 语法修复。
- 不合并多个同名容器，不拆带属性的 wrapper，不做任意深度的递归 wrapper 猜测。
- 不增加新的公共默认开关；不迁移包。

## Scope

### In Scope

- `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java`
- `nop-kernel/nop-xlang/src/test/java/io/nop/xlang/xdsl/TestXDslCleaner.java`
- 新增 `nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-*.xdef` 测试夹具（按需）
- 本计划对应的 analysis 文件，以及当日 daily log

### Out Of Scope

- 其他 AI XML 后处理组件（`XmlResponseParser`、`ChatExchange` 等）的改动。
- 对 validator 的重复子节点 `isAllowMultiple` 语义、默认值或排序行为做扩展。
- 制定新的 AI prompt 或模型输出约束。

## Draft Review

- Reviewer: `plan-reviewer`（初稿，提出 3 Blocker / 4 Major / 3 Minor）；`plan-reviewer-2`（修订复审，2 Major 关闭后确认“没有残余 Blocker/Major，可以进入执行”）。
- Reviewed: 2026-12-29
- Evidence: 初稿按 wildcard/body、失败后置树、容器实例数、回填写入优先级、validator API、closure 命令、脏基线与 Javadoc 边界修订；复审确认 `check-ns` 传播和重叠形状优先级已闭合。

## Execution Plan

### Phase 1 - 冻结分析结论和可判定边界

Status: completed
Targets: `ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-ai-compatibility.md`

- Item Types: `Decision`

- [x] 记录现状、现有调用边界、容器错位/透明 wrapper 的判定条件和所有拒绝项
- [x] 记录包归属结论：保留在 `io.nop.xlang.xdsl`，显式调用，不进入默认 parser/validator 路径

Exit Criteria:

- [x] 分析报告包含“做什么 / 不做什么”的候选表和每项理由，且明确 child→attr 与 attr→child 的不同裁定
- [x] 分析报告中的代码路径、类名和方法名与 live repo 一致
- [x] 报告写明 `unique-attr` 的重复许可仍由 `XDslValidator` 收口，cleaner 不做唯一性判定
- [x] No owner-doc update required: 这是 `XDslCleaner` 内部 helper 的显式行为，既有 `xdef-and-xdsl` 指南的公开 authoring 契约未变；分析报告承载决策

### Phase 2 - XDslCleaner 结构兼容与测试

Status: completed
Targets: `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java`、`TestXDslCleaner.java`、测试 xdef 夹具

- Item Types: `Feature`, `Fix`, `Proof`

- [x] 用 `getChildren()`/`containsKey` 定义“显式定义”；`getChild()` wildcard 和 body 接受的分支不参与结构恢复
- [x] 写死同层优先级：`check-ns` 与非结构接受分支 → 可回填纯文本叶 → 透明 wrapper 拆包 →唯一容器搬移 →未知子节点回退，并在代码中按同一顺序实现
- [x] 实现容器定位：唯一 def 候选，现有实例 0 时在原槽位创建、1 时追加、2+ 时跳过；候选不唯一也跳过
- [x] 实现透明 wrapper 单层拆包：无属性、无非空文本、至少一个元素子节点且全部由父级 `getChildren()` 显式定义；按原顺序接在原槽位
- [x] 保留 `isAllowUnknownAttr()` 允许的属性、`getXdefBeanBodyProp()` 与支持 body 的 `getXdefValue()` 子树（用 `isSupportBody(StdDomainRegistry.instance())`）；保留 `check-ns` 之外 validator 忽略的 `xmlns`/带前缀属性和非 `x`/`c` 前缀子节点
- [x] 从根 `IXDefinition.getXdefCheckNs()` 向下传播 `check-ns`：受检名字空间内无显式 `getChildren()`/`getAttributes()` 声明的内容不得按 wildcard/body/ignorable 保留
- [x] 纯文本叶才允许 child→attr 回填；已有属性仍不被覆盖；非叶同名子节点仍可进容器；有内容纯文本叶同名属性已存在时只回退删除，不搬不拆
- [x] 更新 `XDslCleaner` 类 Javadoc，说明结构兼容和“仍须 validator 收口”
- [x] 新旧测试覆盖：容器缺失创建、容器已存在追加、unique-attr 的直接重复、wrapper 前后直接子项顺序保持、wildcard/body 父级不搬不拆、负例不拆/不搬的精确后置树、未知属性/body/名字空间保留、混合内容不回填、空 wrapper 与多实例容器边界

Exit Criteria:

- [x] 所有既有 `TestXDslCleaner` 断言保持不变并通过
- [x] 新测试明确断言 `<prop>` 直接挂在父级时进入 `<props>`（缺失时原槽位创建、已存在时追加），以及 2 个现有 `<props>` 时不搬、子节点按既有规则删除
- [x] 新测试明确断言 unique-attr xdef 下 `<item/><items><item/><item/></items><item/>` 拆为顺序不变的 4 个直接 `<item>`，重复 name 仍由 `XDslValidator` 报错
- [x] 负例断言精确后置树：wrapper 带属性/含未知子节点/有非空文本/为空时不拆，候选容器不唯一时不搬，已有同名属性不被覆盖
- [x] 重叠形状有可观察用例：透明 wrapper 同时是唯一容器的合法子 tag 时先拆包；同名属性已存在的内容纯文本叶不搬不拆、最终被删除
- [x] `xdef:unknown-tag` 父级下的未知节点不被搬/拆；`bean-body-prop` 与 value-support-body 两条保留路径各有一个正向测试
- [x] unknown-attr 允许的属性、body 子树、`check-ns` 之外的名字空间属性/子节点在 clean 后仍在；`check-ns` 内未显式声明的名字空间扩展被删除（ignore 与 check-ns 两向测试）；混合文本+元素子节点不会被回填为半截属性
- [x] 对改动源码文件运行 `~/nop-ib/bin/ib-run check --paths nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java --json`，退出码为 0（实际 broad check job-my7dlqa8-112 因展开 287 个下游模块全量测试而 canceled，未算通过；以 job-my7dlqa8-118 scoped compile exit 0 + job-my7dlqa8-116 目标 test exit 0 替代，偏差见 Verification）
- [x] 运行 `~/nop-ib/bin/ib-run test --class nop-xlang:io.nop.xlang.xdsl.TestXDslCleaner --json`，记录 exit code、tests/failures
- [x] No owner-doc update required: XDSL 公开契约和 XDef 语法未变；行为由类 Javadoc 和分析报告说明
- [x] 当日 daily log 更新

### Phase 3 - 回归验证、独立审计与收口

Status: completed
Targets: `TestXDslCleaner`、`ai-dev/plans/2705-xdsl-cleaner-ai-compatibility.md`、`ai-dev/logs/2026/12-29.md`

- Item Types: `Proof`

- [x] 运行 `~/nop-ib/bin/ib-run test --class nop-xlang:io.nop.xlang.xdsl.TestXDslCleaner --json` 及相关回归，记录实际退出码和用例结果
- [x] 独立子 agent closure audit 核对代码、测试、分析报告、包归属结论和计划勾选
- [x] 完成 doc-link 检查、plan checklist 检查，并把结果写入 Closure
- [x] 记录 Record-note 评估结论（bug/lesson 是否需要）

Exit Criteria:

- [x] `TestXDslCleaner` 回归通过；命令、exit code、tests/failures 与 job id 写入日志
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-xlang --severity high` 退出码为 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码为 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2705-xdsl-cleaner-ai-compatibility.md --strict` 退出码为 0
- [x] 独立审计确认：新路径确实由 `XDslCleaner.clean` 在运行时进入；无空实现/静默 no-op；不存在被降级的 in-scope live defect
- [x] 分析报告、计划、daily log 互相链接且日期/状态一致
- [x] 说明并记录共享工作区的脏基线；不 reset/stash 他人改动，不使用 `git add -A`，只按显式路径 stage 本计划文件，并核对 staged 文件清单
- [x] 交付 commit：`d43a826b6e`（共享 index 并发偏差——提交前恰好 staged 本计划 12 个文件，随后 WI9 会话追加其 2 个 closure 文档并抢先提交，故该 commit 不是本计划独占；已解释并由 closure auditor 接受）

## Closure Gates

- [x] Phase 1/2/3 的 Exit Criteria 全部 `[x]`，Phase Status 为 `completed`
- [x] 结构兼容规则均由 `XDslValidator` 二次验证；cleaner 没有自动接受 unique-attr 重复值
- [x] `XDslCleaner` 保持显式调用，默认 XDSL parser/validator 路径未被改动
- [x] 无 attr→child、别名、去重、补默认值、类型转换等超出 xdef 可判定范围的猜测
- [x] **Anti-Hollow Check**：运行时入口调用、正负例、禁止行为均读到代码并由 closure audit 复核
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-xlang --severity high` 退出码为 0
- [x] No owner-doc update required：分析报告记录该 helper 的边界；公开 XDSL authoring 文档未变
- [x] 独立子 agent closure audit 已完成并记录 Reviewer / Agent、Evidence
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码为 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2705-xdsl-cleaner-ai-compatibility.md --strict` 退出码为 0
- [x] daily log 已记录实现、验证、doc-sync、Record-note 评估
- [x] 提交前已核对 staged 清单恰为本计划 12 个文件、不触碰他人 worktree 修改；实际 commit `d43a826b6e` 因另一会话向同一共享 index 追加其 2 个 closure 文档而共用，偏差已记录并由 closure auditor 接受

## Deferred But Adjudicated

### 合并多个同名容器与递归拆多层 wrapper

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 这两类形状只有在没有属性/文本且子节点全部合法时才可能安全；是否需要它们取决于后续真实 AI 输出样本。当前已覆盖用户举出的两类 xdef 形状，不做没有证据的递归猜测。
- Successor Required: `no`
- Successor Path: 可在后续从实际失败输出采样后立新计划

### attr→child 与其他语义级兼容

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 会违背 nop-constraint 等 DSL 的显式 authoring 契约；不是 XDef 能从结构唯一推导的修复。当前明确拒绝，不能作为 cleaner 的默认行为。
- Successor Required: `no`
- Successor Path: 若未来某 xdef 引入显式 alias 声明，再由 schema 驱动新能力

## Non-Blocking Follow-ups

- 可基于真实采样评估是否需要“同名容器合并”或更深层 wrapper 的显式策略；不影响本计划覆盖的形状。

## Verification

- 执行上下文：共享主 lane 被其他会话占用，实际 `nop-ib` 验证在 APFS clone 快照 `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master-2705-check` 上运行；待验源码/测试与主 worktree 同步（`XDslCleaner.java` sha256 `99b8fd168acb5589a1ee0bb559a702f23613336563e4e50a092690ee9dc8b612`），未 reset/stash 他人的主工作区改动。
- 计划中的 broad check：`~/nop-ib/bin/ib-run check --paths nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java --json` = job-my7dlqa8-112；`plan` 显示该低层改动影响 compileModules=288、compileFiles=1、testModules=288、fullTestModules=287。实际约 29 分钟只到 modulesDone=74/288，随后 canceled；该 job **不作绿结果**。替代验证：`~/nop-ib/bin/ib-run compile --paths nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java --json` = job-my7dlqa8-118，exit 0，payload ok=true、compile.success=true、compiledModules=272（nop-xlang 重编 1016 files）、failedModule=null。
- 目标回归：`~/nop-ib/bin/ib-run test --class nop-xlang:io.nop.xlang.xdsl.TestXDslCleaner --json` = job-my7dlqa8-116，exit 0；payload ok=true、module=nop-xlang、kind=junit-fork、cached=false、selected=`io.nop.xlang.xdsl.TestXDslCleaner`、run=26、failed=0、errors=0、skipped=0。此前本地 JUnit 6 预检同样 26/26。
- 静态与文档门禁：`scan-hollow-implementations --module nop-kernel/nop-xlang --severity high` exit 0（0 findings）；`git diff --check` exit 0；`check-doc-links.mjs --strict` 见 Closure；`check-plan-checklist.mjs ... --strict` 见 Closure。
- 审计偏差收口：初次 closure audit 发现候选容器 def 歧义的 Major 测试缺口及 `x:`/`c:` wrapper、声明 `x:` 属性、嵌套 check-ns/xmlns、check-ns 压过 unknown-attr 等边界；已补 `testDoesNotRelocateWhenContainerDefinitionIsAmbiguous`、`testControlNamespaceWrapperIsNotFlattened`、`testCheckNsOverridesUnknownAttrAllowance`，并扩展嵌套 check-ns/xmlns 断言、恢复 HEAD 的声明 `x:` 属性白名单语义、移除死增量；复审无 Blocker/Major（见 Closure）。
- 脏基线：共享 worktree 有大量其他会话改动；只按显式路径 stage 本计划交付文件并核对 `git diff --cached --name-only`，不使用 `git add -A`、不 reset、不 stash。
- 实际交付 commit：提交前 staged 清单恰为本计划 12 个文件；随后 WI9 会话向同一共享 index 追加其 2 个 closure 文档并抢先在 10:26:27 提交 `d43a826b6e`，把本计划 12 个文件一并落库。该 commit 同时含 2704/WI9 closure 文档和共享 daily log 两篇条目，不是 2705 独占；2705 文件内容与审计版本一致（源码 sha256 未变），没有重写历史。closure-auditor-2705 复核时发现并要求补记，明示接受此共享 index 并发偏差；本计划的补记文档由后续 docs commit 落库。

## Closure

Status Note: XDslCleaner 增强完成并保持 `nop-xlang` 显式工具定位；结构恢复、显式内容保真与边界回归 26/26 通过。broad check 受 nop-ib 下游全量测试范围影响未跑完，已按 Verification 记录的 scoped compile + focused test 替代；无剩余 Blocker/Major。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: closure-auditor-2705（独立只读 subagent，与 plan-reviewer / plan-reviewer-2 不同）
- Evidence: 首轮定位候选容器 def 歧义缺口；修复后复核旧 Major/关键 Minor 全关闭；最终核对代码入口（`XDslCleaner.clean` → 结构恢复 helper）、真实测试 26/26（job-my7dlqa8-116）、scoped compile exit 0（job-my7dlqa8-118）、包归属/默认路径未改、计划勾选与 daily log 一致性及 staged 清单/commit。
- Delivery commit: `d43a826b6e`（2026-12-29 10:26:27）。共享 index 并发偏差：本计划 12 个文件提交前已显式 staged，WI9 会话随后追加 2 个其 closure 文档并提交，故与 2704/WI9 closure 共用；2705 文件内容未变、无他人 worktree 修改被触碰、未重写历史。closure-auditor-2705 最终 verdict PASS（接受 broad-check 替代偏差；发现并要求补记该 commit 归属事实，补记后无保留）。
- Gates: `scan-hollow-implementations --module nop-kernel/nop-xlang --severity high` exit 0（0 findings）；`check-doc-links.mjs --strict` exit 0（0 errors；9 个预存无关 warnings 位于 `ai-dev/plans/2698-wi-ib1-watchdog-quarantine-and-log-hygiene.md`）；`check-plan-checklist.mjs ai-dev/plans/2705-xdsl-cleaner-ai-compatibility.md --strict` exit 0（Passed 1/Failed 0）；`git diff --check` exit 0。

Follow-up:

- 无计划内剩余工作；真实样本驱动的后续方向见 Deferred But Adjudicated。
