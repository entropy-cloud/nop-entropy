# 2707 XDslCleaner 名称变体与属性位置恢复

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-name-and-position-recovery.md`
> Related: `2705-xdsl-cleaner-ai-compatibility.md`（completed；其中 attr→child/大小写 Deferred 由本计划取代，其余 wildcard/body/namespace 边界仍有效）、`ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md`

## Purpose

回应用户对 2705 的复核：属性本应是子节点时要能恢复，大小写/camelCase/hyphen/underscore 等名称格式变体在唯一可判定时应恢复；同时复核并处置上轮 nop-ib broad check 展开过大的问题。保持默认 XDSL parser/validator 契约不变，cleaner 仍是显式 AI 预处理。

## Current Baseline

- 2705 后 `XDslCleaner` 已处理 exact 容器错位、透明 wrapper、child→attr、wildcard/body/namespace 接受；它仍只做 exact 名称匹配，且没有 attr→child。
- 2705 报告曾把 attr→child 与大小写/大小写折叠/hyphen 归一列为“不做”；用户复核否定这两项结论，其理由是把默认 authoring 契约和显式 residue cleaner 的容错能力混为一谈。新分析以可判定性为准重新裁定：唯一、无覆盖、不丢值时恢复；不唯一就绝不猜。
- nop-ib 的 `ScopePlanner.isWidenedModule` 对上游 MAIN_JAVA/资源变更加宽下游 `fullTestModules`；设计 §6.4/§6.5 与 `TestCrossModuleTestImpact.unknownDynamicDependencyCannotExcludeDownstreamTests` 钉住该保守输出（该测试并非专门证明动态依赖推断）。上轮 check 的规模不是待修缺陷，已记录证据并裁定不改 nop-ib。
- 共享工作区有其他会话的未提交改动（含 nop-ib 的两个文件）；只按列出的路径编辑/提交，不 reset/stash，不用 `git add -A`。

## Goals

- 当未声明属性名经 namingKey 唯一命中父 xdef 的一个可接收文本子节点定义，且无竞争目标/已有等价子节点时，把属性值搬成标准 tag 子节点并删属性。
- 当未声明属性名唯一命中一个属性定义时，改名到标准属性名并保留值/location；目标已存在或来源歧义时不覆盖。
- 未声明子节点 tag 唯一命中显式 child 时改名为标准 tag 再递归 clean；唯一命中可回填属性时按既有纯文本叶限制回填标准名。
- namingKey 只折叠大小写并忽略 `-`/`_`；带 namespace 的名字、复数/同义词/近似拼写不处理。exact 优先，候选必须跨属性和 child 合计唯一。
- **accepted-first**：child 来源先 exact child→wildcard→body/ignorable，都没接受才走 canonical；attr 来源先 exact 属性→`unknown-attr`/ignorable，都没接受才走 canonical。body/wildcard 只适用于 child，因此不阻断 attr→child；`unknown-attr` 已接受的属性仍原样保留。
- 同一 canonical 匹配按本层 attributes+children 的总候选唯一复用到透明 wrapper 的直接子定义、容器候选及**可判定的容器实例**；exact 命中另一个显式声明的 sibling 绝不算变体；仍保持单层/0,1,2+ 容器边界。
- nop-ib 宽测试裁定有文档/测试证据，且不修改 nop-ib 或它的未提交文件。

## Non-Goals

- 不修改 `XDslValidator`、`DslNodeLoader`、nop-constraint authoring 规则或默认 parser/validator。
- 不处理单复数、同义词、缩写、拼音、模糊拼写、XML namespace 别名；不自动去重 unique-attr，不补必填/默认值，不做类型/语法转换。
- 不重新打开 2705 的已完成范围，不修改所属包或公开 API。
- 不为 nop-ib 新增摘剪/提示模式；本轮把其行为认定为既有契约并保留。

## Scope

### In Scope

- `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java`
- `nop-kernel/nop-xlang/src/test/java/io/nop/xlang/xdsl/TestXDslCleaner.java`
- 新增 `nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-*.xdef` 夹具（按需）
- `ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-name-and-position-recovery.md`、上一份分析的修订指引、本计划、当日 daily log

### Out Of Scope

- nop-ib 源码/测试/设计契约
- nop-constraint、`XDslValidator`、通用默认 parser 行为

## Draft Review

- Reviewer: plan-reviewer-2707
- Reviewed: 2026-12-29
- Evidence: 2 轮只读复审；最终 PASS，前轮 4 个 Major 与 2 个 Minor 全部关闭，无残余 Blocker/Major。第一轮要求恢复 accepted-first（wildcard/body/unknown-attr 先接受）并保留 body/wildcard 不阻断 attr→child 的 kind 修正。

## Execution Plan

### Phase 1 - 冻结新边界与 nop-ib 证据

Status: completed
Targets: `ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-name-and-position-recovery.md`

- Item Types: `Decision`, `Proof`

- [x] 分析写明命名等价、exact 优先、候选唯一（跨属性/子节点）、以及不处理的复数/同义/namespace
- [x] 分析写明 attr→child 的目标可承载文本、不覆盖已有值、歧义回退与 append 顺序
- [x] 分析恢复 accepted-first：child 的 exact child→wildcard→body/ignorable→canonical，attr 的 exact 属性→unknown-attr/ignorable→canonical；并写明 body/wildcard 不适用 attr、故不阻断 attr→child
- [x] 记录 nop-ib 设计与测试证据，裁定不改 nop-ib，并说明本轮 scoped 验证替代
- [x] 在旧报告加一行修订指引，并明确 2705 的 Deferred attr→child 已由本计划取代（completed 历史正文不改）；旧结论不再作为 live 结论引用

Exit Criteria:

- [x] Source 分析中的类型名/方法名与 live repo 一致
- [x] 2705 之外的既有边界仍明确有效，没有 in-scope live defect 被 deferred
- [x] 明确记录 accepted-first：wildcard/body/unknown-attr 已接受的内容保留原样；body/wildcard 不适用 attr，故唯一 attr→child 不被 `allowsBodyChildren` 阻断，但 `unknown-attr` 先接受时不得转换
- [x] 独立 draft reviewer 无残余 Blocker/Major，plan 改为 active

### Phase 2 - canonical 名称恢复与 attr→child

Status: completed
Targets: `XDslCleaner.java`、`TestXDslCleaner.java`、测试夹具

- Item Types: `Feature`, `Fix`, `Proof`

- [x] 实现 `namingKey`（`Character.toLowerCase`，与 default locale 无关）与跨 attribute/child 的唯一显式候选解析；exact 声明先于 canonical，namespace/多个同键声明不匹配
- [x] clearAttrs 按 exact 属性→`unknown-attr`/ignorable（先接受保留）→唯一 canonical 显式 attr/child 的顺序处理；唯一 variant 属性→标准属性保留值/location、不覆盖；唯一 attr→文本 child 要求 `getXdefValue()!=null`、不覆盖已有等价 child、且属性来源不重复
- [x] clearAttrs 不因父 def 的 body/wildcard 阻断 attr→child；`content=="..."` 时不做 attr→child；`unknown-attr` 已接受的属性不被归一；未命中显式目标时仍按旧规则保留/删除
- [x] child loop 按 check-ns→exact child→wildcard→body/ignorable→exact 纯文本叶 child→attr→唯一 canonical child/attr→wrapper/container 的顺序；canonical 不在 wildcard/body 前改名
- [x] wrapper 直接子定义、容器候选、容器内 child def 只在 exact 缺省、且该 def 没有 wildcard/body 接受该 tag 时用跨 attributes+children 唯一 canonical 匹配；容器实例只接受 exact 标准 tag，或父 def 没有 wildcard/body/ignorable 接受且唯一 canonical 显式目标就是该容器 def、不是另一个 exact 声明的 sibling；不改名 exact 节点，保留 0/1/2+ 与单层 wrapper 边界
- [x] 更新类 Javadoc，明确恢复仅限唯一可判定并仍需 validator 收口
- [x] 新增回归：attr→child 成功且属性删除、文本与 source location 保留；已有 child 不覆盖；复杂目标不转换；body 父 def 下 attr→显式 text child 仍转换；`unknown-attr` 已接受的变体属性保留原样
- [x] 新增回归：大小写/camelCase/hyphen/underscore 的 child 改名、属性改名、child→attr；attr 改名保留 source location；namespaced 与复数/同义不做
- [x] 新增回归：exact/child-child、exact/attr-attr、canonical attr-child 冲突，以及两个来源属性归一到同一 attr/child 时都不改写、不转换（先计数后应用，不按迭代顺序选赢家）
- [x] 新增回归：容器实例 exact 命中另一个显式声明、或 canonical 实例不唯一时绝不改名为容器变体或搬迁；wrapper/容器 canonical 匹配有正向用例且多实例负向不变
- [x] 新增回归：wildcard/body/unknown-attr 已接受的输入保持原样（含 `wi3-clean-value.xdef` 的 body 下 `<Props>` 与 wildcard 下 `<Props>` 不改名、`unknown-attr` 的变体不转换）；check-ns/ignorable 仍按其规则拒绝/保留并跳过 canonical
- [x] 所有 2705 既有 26 个测试保持且通过

Exit Criteria:

- [x] `TestXDslCleaner` 新旧测试全绿，含新增正/负例、source location 断言与精确后置树断言
- [x] attr→child 仅在目标 child `getXdefValue()!=null` 时发生；属性值文本和 source location 均保留；无追加覆盖既有节点
- [x] 匹配冲突（exact 声明冲突、多个 canonical 声明、多个来源属性）时 canonical 解析阶段不改 name/location（随后按既有未知清理回退），没有任意选一个候选
- [x] body/wildcard 不阻断 attr→显式 text child；wildcard/body/unknown-attr 已接受的 child/属性保持原样，accepted-first 不回归
- [x] wrapper/容器 canonical 用法不破坏既有 2+ 实例不搬、带属性/文本不拆等断言

### Phase 3 - scoped 验证、独立 closure 与交付

Status: completed
Targets: `TestXDslCleaner`、本计划、`ai-dev/logs/2026/12-29.md`

- Item Types: `Proof`

- [x] 运行目标测试并记录真实命令、exit code、tests/failures/errors/skipped/job id
- [x] 运行改动源码的 scoped compile；broad check 若运行同样记录实际完成度/取消原因，不冒充绿
- [x] 独立子 agent closure audit 逐条核对 Exit Criteria、实现路径和禁止猜测边界
- [x] 运行 doc-links、plan-checklist、hollow scan；stage 后运行 `git diff --cached --check`
- [x] 更新当日 daily log，记录 nop-ib 裁定与验证边界
- [x] 明确审阅最终 diff 与 staged 清单，用完整显式路径提交：`git commit --only -- nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java nop-kernel/nop-xlang/src/test/java/io/nop/xlang/xdsl/TestXDslCleaner.java nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-recover.xdef nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-recover-body.xdef nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-recover-generic.xdef nop-kernel/nop-xlang/src/test/resources/_vfs/test/wi3-clean-recover-container.xdef ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-name-and-position-recovery.md ai-dev/analysis/2026-12/2026-12-29-xdsl-cleaner-ai-compatibility.md ai-dev/plans/2707-xdsl-cleaner-name-and-position-recovery.md ai-dev/logs/2026/12-29.md` 并记录 commit

Exit Criteria:

- [x] `~/nop-ib/bin/ib-run test --class nop-xlang:io.nop.xlang.xdsl.TestXDslCleaner --json` exit 0，run/failed/errors/skipped 写明
- [x] `~/nop-ib/bin/ib-run compile --paths nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java --json` exit 0（或记录实际 job 证据）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`、`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2707-xdsl-cleaner-name-and-position-recovery.md --strict`、`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-xlang --severity high` 均 exit 0，stage 后 `git diff --cached --check` 无输出
- [x] 独立 closure auditor verdict PASS，证据写入 Closure
- [x] 只提交本计划的源码、测试、夹具、分析与日志文件；未夹带其他会话改动

## Verification

- 最终 scoped test：`~/nop-ib/bin/ib-run test --class nop-xlang:io.nop.xlang.xdsl.TestXDslCleaner --json` → job-my7dlqa8-142，exit=0，state=done；payload test `ok=true`、`module=nop-xlang`、`kind=junit-fork`、`cached=false`、`run=45`、`failed=0`、`errors=0`、`skipped=0`。job-my7dlqa8-140（同一命令）也是 exit=0、同样 45/0/0/0，两者相互印证。
- Scoped compile：`~/nop-ib/bin/ib-run compile --paths nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDslCleaner.java --json` → job-my7dlqa8-141，exit=0，state=done；`ok=true`、`compile.success=true`、`compiledModules=272`、`failedModule=null`、`fallback.required=false`。
- 作废尝试（不计绿）：job-my7dlqa8-137 开始时，我的本地 `mvn` 内环命令恰在写同一 `target/classes`，导致 nop-ib test-compile 报 `NoSuchFileException`（类文件读不到，非测试断言失败），结果作废；随后 job-my7dlqa8-139 因污染状态进入 broad maven-delegate，已取消自己的该 job。最终只以空闲 lane 上的 job-my7dlqa8-140/142 与 job-my7dlqa8-141 为证据。内环另用 `mvn -o -pl nop-kernel/nop-xlang -Dtest=io.nop.xlang.xdsl.TestXDslCleaner -DfailIfNoTests=false -Dcheckstyle.skip=true test -q` exit=0、Surefire tests=45/failures=0/errors=0/skipped=0；最终平台证据以上述 nop-ib job 为准。
- Broad check：本轮未再运行；2705 的 broad check job-my7dlqa8-112 在 74/288 模块左右被取消，仍未算绿；nop-ib 源码未改，裁定见分析及 Deferred But Adjudicated。
- 文档门禁：`node ai-dev/tools/check-doc-links.mjs --strict` exit=0（0 errors；10 个预存无关 warning，位于 2698/2706）；`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2707-xdsl-cleaner-name-and-position-recovery.md --strict` exit=0（Passed 1/Failed 0）；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-xlang --severity high` exit=0（0 findings）。
- Stage 后：`git diff --cached --name-only` 仅列出本计划 10 个显式路径，`git diff --cached --check` 无输出、exit=0。

## Closure Gates

- [x] Phase 1/2/3 的 Exit Criteria 全部 `[x]`，Phase Status 为 `completed`
- [x] 仅 explicit、无歧义的 attr→child / attr→attr / child→attr / child→child 名称恢复；无法唯一判定时不改写
- [x] accepted-first 已写入代码和测试：wildcard/body/unknown-attr 先接受，body/wildcard 不阻断 attr→child；默认 XDSL parser/validator 未改
- [x] **Anti-Hollow Check**：运行时入口调用、正负例、禁止行为均读到代码并由 closure audit 复核
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-xlang --severity high` exit 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2707-xdsl-cleaner-name-and-position-recovery.md --strict` exit 0
- [x] nop-ib 宽测试裁定有 design + test + ScopePlanner 证据，本轮不改 nop-ib，不改动其他会话的 nop-ib 未提交文件
- [x] 独立子 agent closure audit PASS，并已记录 Reviewer / Agent 与 Evidence
- [x] daily log 已记录实现、验证、doc-sync 与 nop-ib 裁定
- [x] 提交前已核对 staged 清单仅为本计划文件，stage 后 `git diff --cached --check` 无输出，未夹带其他会话改动

## Deferred But Adjudicated

### nop-ib 下游 fullTestModules 的覆盖面

- Classification: `accepted-design-boundary`
- Why Not Blocking Closure: design §6.4/§6.5 与 `ScopePlanner.isWidenedModule` 明确选择上游 MAIN_JAVA/RESOURCE 变更时下游全测试；收窄会违反“不可漏跑”并改变已钉住的保守输出。上轮 broad check 因规模取消是验证成本问题，不是本计划代码缺陷。
- Successor Required: `no`
- Successor Path: 若未来产品要提供更细的受影响面提示或显式 opt-in 剪枝，另起 requirement/design；本轮不修改 nop-ib。

## Closure

Status Note: accepted-first 的唯一名称恢复、attr→child 与位置保留已实现；45 个 cleaner 用例、scoped compile、文档门禁和独立 closure audit 均通过，nop-ib 不改。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: closure-auditor-2707（独立只读 subagent，与 plan-reviewer-2707、plan-reviewer、plan-reviewer-2、closure-auditor-2705 均不同）
- Evidence: 逐方法复核 `namingKey`/`findNameMatch` 跨 attr+child 唯一候选、accepted-first 分支、attr→child 两阶段计数及 `ValueWithLocation` 保留、wrapper/容器保守边界；按 observation (b) 补的 `<Label>` 等价 child 断言复核后 addendum 仍 PASS，无 Blocker/Major/Minor。`TestXDslCleaner` 45/0/0/0（job-my7dlqa8-142、140），scoped compile exit 0（job-my7dlqa8-141，compiledModules=272、fallback.required=false）。
- Delivery commit: 13279f3629eddebab19add806d4fa17cec7c018e

Follow-up: none；独立 closure 回填提交只记录状态与 hash，不改变实现。
