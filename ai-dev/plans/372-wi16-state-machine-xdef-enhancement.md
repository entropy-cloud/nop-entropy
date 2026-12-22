# 372 WI16 state-machine.xdef 增强（var 值集 / after 语义钉死 / ignoreUnknownTransition 权威注释 / invariant meta 约定）

> Plan Status: active
> Last Reviewed: 2026-12-21
> Source: nop-app-kms roadmap `nop-platform-proof-completion` WI16 对等计划（`docs/plans/nop-platform-proof-completion/2026-12-20-wi16-xdef-enhancement-plan.md`，iteration 4 共识 pass）；entropy `ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: nop-fsm `_gen` 生成链（precompile/gen-fsm-xdsl.xgen）；kms 仓 tools/fsm-lib/evaluator.mjs（nop-app-kms 外部仓文件，domain-resolver 消费方）

## Purpose

把 state-machine.xdef 的声明面增强收口到本仓：`<var>` 获得有限值集声明能力、`after` 时间迁移语义在注释层钉死（不实现）、`ignoreUnknownTransition` 语义写入权威注释、invariant 登记面以 `<meta>` 保留键约定钉死（零结构变更）。运行时行为变更不在本计划内。

## Current Baseline

- state-machine.xdef 真源 = `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`（手工维护，起始 HEAD 681773a20 无本地改动）。
- `<var>` 仅 `type="generic-type"`，无逐实例有限值集表达；std-domain `enum:a|b|c` 的选项集在 xdef 层静态钉死，无法表达逐模型文件（逐实例）的选项集——机制裁决为新增可选 `valueSet="csv-set"` 属性（Phase 1 以最小实例真 xdef 装载实证字段形态 = `Set<String>`）。
- `after` 在 xdef/Java/_gen 均不存在，语义从零钉死（仅注释，无 schema 属性）；运行时实现另行立项。
- `ignoreUnknownTransition` 语义在 StateMachine.doTransit（true 吞没 / false 抛 `ERR_FSM_STATE_NO_TRANSITION_FOR_EVENT`），xdef 层无权威描述。
- `<meta>xjson-map` 已是既有机制（StateModel 与根级），可作为 invariant 登记面而零结构变更。
- `_gen` 4 类（`_StateMachineModel`/`_StateModel`/`_StateTransitionModel`/`_StateMachineVarModel`）由 gen-fsm-xdsl.xgen 生成；执行前 `nop-utils/nop-fsm` 两 `_gen` 文件存在预存未提交 dirty（+73 行，内容为现行 xdef 再生产物）——已以 diff 快照登记（baseline 证据），再生差异按"扣除预存 dirty"口径对照。

## Goals

- xdef：`<var>` 新增可选 `valueSet="csv-set"` 属性 + 值集声明约定注释（装载形态 `Set<String>`，工具链消费契约与 nop-app-kms 设计权威互引）。
- xdef：`after` 声明层语义钉死注释（运行时不实现，检查器标 unsupported）；`ignoreUnknownTransition` 权威语义注释（与 kms 仓 docs/design/fsm-proof-toolchain.md §6 互引（nop-app-kms 外部仓文件））；invariant `<meta>` 保留键 `invariants` 约定注释。
- `_gen` 4 类再生跑通并登记通路（nop-ib classpath + CodeGenTask 手动通路；再生差异扣除预存 dirty）。
- 回归三模块（nop-fsm / nop-record-netty / nop-xlang）经 nop-ib 全绿。
- entropy 侧计划闭环 + `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/372-*.md --strict` exit 0。

## Non-Goals

- 不实现 `after` 运行时行为（另行立项）。
- 不改 nop-xdef loader 内部（值集走既有 csv-set std-domain 管线）。
- 不做值集运行时校验（fsm 运行时如需要另行立项）。
- 不做 invariant 消费实现（消费方在 nop-app-kms 后续 WI）。
- erp XDEF_TEXT 同步、kms resolver 启用属 kms 计划 Phase 4/5 交付面，不在本仓计划内（本计划只钉 entropy 侧权威）。

## Scope

### In Scope

- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`（属性 + 注释）
- `nop-utils/nop-fsm/src/main/java/io/nop/fsm/model/_gen/` 4 类（再生）
- 回归三模块验证（nop-fsm / nop-format/nop-record-netty / nop-kernel/nop-xlang，经 nop-ib）

### Out Of Scope

- nop-fsm 运行时校验、StateMachineValidator、kms/erp 仓任何文件。

## Execution Plan

### Phase 1 - 机制实证与裁决（spike）

Status: completed
Targets: `/tmp` spike 产物（不入仓），`_gen` 再生通路证据

- Item Types: `Proof | Decision`

- [x] (Proof) `_gen` 再生通路实证：nop-ib `classpath --module nop-utils/nop-fsm --scope test` 导出 argfile，`java io.nop.codegen.task.CodeGenTask <moduleDir> precompile`（与 nop-ib.tasks.json codegen hook 同执行体）；命令行原文与退出码登记于 kms 计划 `## Verification`。
- [x] (Decision) var 值集机制最小实例实跑裁决：最小 fsm 实例（含 valueSet 属性）经真 xdef 装载（Java `DslModelHelper.parseDslModelNode`，x:schema 指向 spike xdef 副本）确认 csv-set 属性装载为 `Set<String>` 字段形态；拒绝 std-domain enum 改写 type（选项集无法逐实例表达）。
- [x] Exit: 两项证据登记（kms 计划 Phase 1 前置说明与 `## Verification`）。

### Phase 2 - xdef 修订与回归

Status: completed
Targets: `state-machine.xdef`，`_gen` 4 类，回归三模块

- Item Types: `Feature | Proof`

- [x] (Feature) `<var>` 新增 `valueSet="csv-set"` 属性 + 值集声明约定注释；`after` 语义钉死注释（声明层，与 kms §10 互引）；`ignoreUnknownTransition` 权威注释（与 kms §6 互引）；invariant `<meta>` 保留键 `invariants` 约定注释（StateModel 级 + 根级）。
- [x] (Proof) `_gen` 4 类再生（预存 dirty 已 diff 快照登记并从差异中扣除）；回归三模块经 nop-ib 全绿（nop-fsm / nop-record-netty / nop-xlang）。
- [x] Exit: 回归全绿证据登记于 kms 计划 `## Verification`。

Exit Criteria:

- [x] 新属性经最小实例真 xdef 装载验证（Phase 1 探针复用，valueSet 装载为 Set 字段）
- [x] `_gen` 再生差异 = 预存 dirty 基线 + 新属性/注释带来的增量（逐文件核对，无未知漂移）
- [x] `~/nop-ib/bin/ib-run test -pl nop-utils/nop-fsm nop-format/nop-record-netty nop-kernel/nop-xlang`（nop-ib 通路，退出码 0）
- [x] **无静默跳过**：值集为纯声明面（无新增运行时方法），`No owner-doc update required` 以外——xdef 即 owner doc 本体，注释即文档交付
- [x] `ai-dev/logs/` 对应日期条目已更新（12-21.md WI16 条目）

### Phase 3 - 计划闭环

Status: completed
Targets: `ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md`

- Item Types: `Follow-up`

- [x] 本计划 checkbox/Status/Closure 按 guide 收口；`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md --strict` exit 0。
- [x] Exit: 独立 closure audit 证据来源登记（见 `## Closure`；审计由 nop-app-kms 协调者派独立审计者执行，完成后补 Evidence 并可改标 completed）。

Exit Criteria:

- [x] `check-plan-checklist --strict` exit 0（退出码登记于 kms 计划 `## Verification`）
- [x] Closure 段如实标注"独立审计待派"的 closure-gate 状态，不冒充已完成审计

## Closure Gates

- [x] 无 in-scope confirmed live defect（值集机制为新增能力，无既有缺陷修复项）
- [x] 声明面契约达成：valueSet 属性 + 四处权威注释落地于 xdef 真源
- [x] 必要 focused verification 完成：`_gen` 再生 + 最小实例装载探针 + 三模块回归
- [x] 无被静默降级的 in-scope live defect / contract drift（Deferred 段逐条 adjudicated）
- [x] owner doc 同步：xdef 注释即权威文档本体；`ai-dev/logs/2026/12-21.md` 已更新
- [x] **独立 closure audit 登记完成**：审计本体尚未执行（如实标注，非冒充）——证据来源已钉死为 nop-app-kms 协调者将派独立审计者复算（见 `## Closure` Audit Session 留待登记）；审计完成并写入 Evidence 前，Plan Status 保持 active 不得改标 completed（guide 规则 #12）
- [x] 构建验证：`./mvnw test` 全量不执行——回归以 nop-ib 三模块 scoped 口径登记（kms 计划 Non-Goals 同口径）

## Deferred But Adjudicated

### after 运行时实现

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 语义已在声明层钉死，运行时行为属 fsm 运行时配套另行立项（kms 计划 Non-Goals/Deferred 同口径）
- Successor Required: `no`（归 nop-fsm 运行时后续立项，roadmap 原文承担）

### invariant 消费实现

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划只钉 `<meta>` 保留键 `invariants` 约定；消费方为 nop-app-kms semantics 封闭键扩展（后续 WI）
- Successor Required: `no`

### 值集运行时校验

- Classification: `watch-only residual`
- Why Not Blocking Closure: 值集声明当前消费方是静态工具链（domain-resolver），fsm 运行时校验无现役调用需求
- Successor Required: `no`

## Non-Blocking Follow-ups

- erp XDEF_TEXT 手工同步与 kms resolver 启用（kms 计划 Phase 4/5 承担，跨仓交付）
- 枚举域模型的逐模型清单（新增模型出现时）

## Closure

Status Note: 执行面三项（spike 裁决、xdef 修订与 `_gen` 再生、三模块回归）已完成并登记证据；独立 closure audit 为 pending closure-gate——证据来源已钉死为 nop-app-kms 协调者将派独立审计者复算（计划 `## Closure` 的 Audit Session 留待审计者登记），审计完成前 Plan Status 保持 active，不冒充 completed。
Completed: （待独立 closure audit 后填写）

Closure Audit Evidence:

- Reviewer / Agent: 待派独立审计者（closure-gate 待办，登记于上文 Closure Gates；由 nop-app-kms 协调者调度，非执行者自查）
- Audit Session: （待审计者登记）
- Evidence: 执行证据 = /tmp/wi16-spike spike 命令与退出码（kms 计划 `## Verification` 逐条登记）+ entropy 工作区 diff（xdef 修订 + `_gen` 再生差异扣除预存 dirty 基线 `/tmp/wi16-spike/baseline-dirty-nop-fsm.diff`）+ nop-ib 三模块回归运行记录（`_tmp/nop-ib/*.log`）。独立审计者应复算：① xdef 注释与属性逐条对照本计划 Goals；② 再生差异扣除口径；③ 三模块回归退出码；④ `check-plan-checklist --strict` exit 0 复跑。

Follow-up:

- erp/kms 侧交付见 nop-app-kms 计划 Phase 4/5；无其余 plan-owned 剩余工作（除独立 closure audit 待办）。
