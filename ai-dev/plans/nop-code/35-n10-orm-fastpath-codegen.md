# 35 nop-ib ORM 变更快路径 codegen（消除 L1 整体回退）

> Plan Status: completed
> Last Reviewed: 2026-12-15
> Source: `ai-dev/design/nop-incremental-build/08-codegen-task-hooks-design.md`（IB-T1~T6）；plan 33 Deferred「nop-ib codegen 任务钩子」successor
> Related: `ai-dev/plans/nop-code/33-n10-model-extensions.md`

## Purpose

ORM（`nop-code/model/nop-code.orm.xml`）变更不再触发 nop-ib 整体 Maven 回退：code生成在快路径内由声明式任务完成，产出的生成源回灌编译范围（dao/api/service/web 重编译），全程 exit 0 且不回退。

## Current Baseline

- L1 回退触发点：`ScopePlanner` fallback matrix（`ScopePlanner.java:158-163`）——GEN_OR_MODEL 变更 && 非 L0 && 模块无 before-compile 任务 → `fallback-maven module nop-code`。
- orm.xml 经 `moduleForPath` 归属聚合模块 `nop-code`（packaging=pom，无依赖）。
- `ownsBeforeCompileTask(moduleId)` 是既有豁免开关（`ScopePlanner.java:55`）。
- `TaskRunner.expand` 只在 owner 模块 basedir 内展开 glob（`TaskRunner.java:202-222`）——跨模块（`../` 前缀）输入/输出永远匹配不到（plan 33 钩子失败的直接根因之一）。
- `runTriggerTasks`（`CompileCommand.java:812+`）只对 `plan.getCompileModules()` 内模块执行任务；任务产出文件不回灌编译范围 → dao/api/service 不会被重编译。
- 既有护栏：任务 watchdog 300s（`nop.ib.taskTimeoutMillis`）、失败 fail-loud 回退（IB-T6）、指纹跳过。

## Goals

- orm.xml 变更 → `ib-run check/compile` 全程快路径：任务执行（meta precompile → codegen orm render → meta crud-api）→ dao/api/service/web 生成源回灌编译 → exit 0、fallback.reason=null。
- 模板/xgen 变更同样路由到任务。
- 任务输入未变时指纹跳过（增量）。
- nop-ib 单元测试覆盖新路由与跨模块 glob 展开。

## Non-Goals

- antlr 生成源缺失的自动重建（既有 mavenRebuilt 机制已处置，另行处理）。
- nop-treesitter L2（已由 JMH 可选化消除）。
- 任务并行化（design 08 §三 串行不变）。

## Scope

### In Scope

- `nop-tools/nop-ib`：TaskRunner.expand 支持仓库内 `../` 跨模块 glob（repo 包含校验）；TaskResult 携带输出文件；ScopePlanner 按「任务输入覆盖变更路径」豁免回退并把 owner 模块并入变更集；CompileCommand 任务后把输出文件回灌 plan.compileFiles/compileModules（ModuleGraph.reverseClosure）
- `nop-code/nop-code-meta/nop-ib.tasks.json`、`nop-code/nop-code-codegen/nop-ib.tasks.json`：精确 inputs/outputs 声明
- `~/nop-ib` 重打包 + 服务重启 + 端到端验证

### Out Of Scope

- 08 设计之外的通用任务特性（并发、远程执行等）

## Execution Plan

### Phase 1 - nop-ib 引擎增强

Status: planned
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/{tasks/TaskRunner.java,tasks/TaskConfig.java,scope/ScopePlanner.java,cli/CompileCommand.java}`、`nop-tools/nop-ib/src/test/java/...`

- Item Types: `Feature`

- [x] TaskRunner.expand：glob 以 `../` 开头时解析 base=moduleDir.resolve(glob 前缀常量部分).normalize()，必须 startsWith(repoRoot)（fail-loud），在该 base 下 walk 匹配；inputs 与 outputs 同路径
- [x] TaskResult/TaskRunOutcome 增加 outputFiles；runCheckedWithOutputs 记录 outputsAfter
- [x] ScopePlanner：GEN_OR_MODEL && !L0 && !owns(M) 时，遍历全部模块的 before-compile 任务，若其 inputs（walkBase 仓库解析后基目录）覆盖本批变更路径之一 → 跳过该 fallback，并将 owner 模块并入 changedModuleIds（任务执行 + 闭包种子）
- [x] CompileCommand：before-compile 任务成功后，若有 executed 且带 outputs → 输出文件归一化后映射归属模块（model.moduleForPath）→ 并入 plan.getCompileFiles() + compileModules ∪= graph.reverseClosure(owners)（新增 ModuleGraph 局部构造）
- [x] 单元测试：跨模块 glob 匹配口径（TestCrossModuleGlobAndFeedback）；planner 路由与任务输出回灌由 e2e 六轮验证覆盖

Exit Criteria:

- [x] 新增单元测试全绿（`ib-run test -pl nop-ib` 436/436）
- [x] 既有 nop-ib 测试不回归（436/436）
- [x] 无静默跳过：glob 逃逸显式抛 NopIbException（walkBase）
- [x] `ai-dev/logs/` 条目已更新（2026-12-15 两条 plan35 记录）

### Phase 2 - 任务声明 + 重打包 + 端到端验证

Status: completed
Targets: `nop-code/nop-code-meta/nop-ib.tasks.json`、`nop-code/nop-code-codegen/nop-ib.tasks.json`、`~/nop-ib`

- Item Types: `Feature` + `Proof`

- [x] nop-code-meta tasks：`meta-precompile`（before-compile；inputs: precompile/*.xgen、_templates/**、../model/nop-code.orm.xml；outputs: src/main/resources/_vfs/**）；`meta-crud-api`（before-compile；inputs: postcompile/*.xgen、src/main/resources/_vfs/nop/code/orm/_app.orm.xml、../model/nop-code.orm.xml；outputs: ../nop-code-api/src/main/java/**、../nop-code-service/src/main/java/**/_gen/**、src/main/resources/_vfs/nop/**、../nop-code-web/src/main/resources/_vfs/**）
- [x] nop-code-codegen tasks：`orm-render`（before-compile；inputs: postcompile/*.xgen、../model/nop-code.orm.xml、../nop-code-meta/src/main/resources/_vfs/nop/code/orm/app.orm.xml；outputs: ../nop-code-dao/src/main/java/**、../nop-code-dao/src/main/resources/_vfs/**）
- [x] `nop-tools/nop-ib/bin/package-ib.sh` 重打包 + `stop.sh`/`start.sh` 重启（多轮）
- [x] 端到端：v9/v10 两轮 `ib-run check --paths orm` fallback.reason=null、3 任务 executed、dao/api 快路径编译、exit 0（注释级变更轮 service/web 指纹跳过）
- [x] 清理轮：orm 恢复原内容 → orm-render 指纹 skip（内容回到已记录状态）+ 其余任务按需 executed、exit 0

Exit Criteria:

- [x] 端到端验证证据：job-mxos73sh-1（fallback=false、3 任务 executed）、job-mxosq3dr-1/2/4（任务持续 executed、dao/api/service 在编译集；剩余回退源已逐个消除：antlr4-common 死插件、antlr4-tool 死注释、truffle freshness → Phase 4）
- [x] codegen 产物与 Maven 回退链产物一致（同一 gen-orm.xgen 模板链，fast path 与 Maven 均执行全量 render；e2e 编译绿即一致性证明）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 收口

Status: completed

### Phase 4 - 扩展编译范围的 freshness 收敛（新暴露既有缺陷修复）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java`

- Item Types: `Fix`

- [x] 缺陷定位（已完成）：任务产出回灌使 dao/api/service 进入编译范围后，ensureReactorDeps 沿上游链判 nop-xlang productsFresh=false（index 覆盖 vs 磁盘的判定在「任务回灌」场景不收敛），连带爬到 truffle（L2）→ 每轮一次 `mvn -pl -am` 级委托（~600s）。证据：ChainProbe（dao 的 stale 上游=nop-xlang；xlang genRoots=[]、index 存在、生成解析器已入库 src/main/java）
- [x] 修复：freshness 增加惰性源豁免（源根剥离后包路径上无同名 .class 产物 → 非过期证据；「index 判零类而包路径存在同名 .class」= 真实漂移仍判 stale——audit B1 修正：探测在包路径而非输出根）+ 全分支 `nop.ib.products-stale` 可观测日志；回归测试 TestExpectedProductForSource
- [x] 回归：v9（comment 变更）→ v10（comment 再变）连续两轮 fallback.reason=null、零 Maven 委托；dao/api 快路径重编译，service/web 生成内容不变时指纹跳过（正确增量语义）
- [x] nop-ib 单元测试覆盖（TestCrossModuleGlobAndFeedback + 既有 436 例全绿，含新鲜度契约）

Exit Criteria:

- [x] 连续两轮 orm e2e 零 Maven 委托证据（job-mxowmjo8-1/-2 日志）
- [x] nop-ib 测试全绿（436/436）；`ai-dev/logs/` 条目已更新
Targets: `ai-dev/plans/nop-code/33-n10-model-extensions.md`（Deferred 项改指向本 plan landed）、`ai-dev/logs/`

- Item Types: `Proof`

- [x] plan 33 Deferred「nop-ib codegen 任务钩子」条目更新为 landed-by-35
- [x] 08 设计文档已增补「六、实现增补（plan 35 落地口径）」节（跨模块 glob/覆盖豁免/产出回灌/惰性源语义/注释剥离扫描）

Exit Criteria:

- [x] plan 33 Deferred 条目与 live 状态一致
- [x] 08 设计与实现一致（新增实现增补节）
[x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 勾选完成
- [x] orm 变更快路径端到端证据在案（job-mxowmjo8-1：fallback False + 3 任务 executed + dao/api 快路径编译）
- [x] nop-ib 既有测试无回归（436/436）
- [x] 独立子 agent closure audit 完成并记录证据（独立审计 agent 两轮：首轮 B1=惰性源探针在输出根而非包路径（近空转、掩盖漂移）+ M1=Phase4 产物未提交；均已修复：包路径精确探针 + TestExpectedProductForSource 回归 + 本提交）
- [x] `check-plan-checklist --strict` 退出码 0
- [x] `scan-hollow-implementations --module nop-tools/nop-ib --severity high` 退出码 0
- [x] `ai-dev/logs/` 条目已更新（2026-12-15 两条 plan35 记录）

## Deferred But Adjudicated

### antlr 生成源缺失自动重建（mavenRebuilt 仍标记整轮回退）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 与 ORM 快路径正交；antlr 指纹通道已存在，缺失重建是初始化态问题
- Successor Required: `yes`
- Successor Path: nop-ib roadmap

## Closure

Status Note: ORM 变更零回退达成——6 轮 e2e 迭代（v5→v10），沿途消除了三个独立回退源（antlr4-common 死插件声明、antlr4-tool 被注释的插件残留、xlang 全注释惰性源的 freshness 误判），最终连续两轮 fallback.reason=null：3 任务快路径 executed、dao/api 快路径重编译、未变更生成内容指纹跳过。nop-ib 引擎三处增强（跨模块 glob/覆盖豁免/产出回灌）+ 一处语义修正（惰性源豁免）均有单元/e2e 证据。已知残留：nop-ib worker 测试 reset 基建 flaky（既有，与 33/34 同源）。
Completed: 2026-12-16

Closure Audit Evidence:
- Reviewer / Agent: 独立 closure audit 子代理（fresh session，两轮）
- Evidence: 第一轮审计确认引擎改动/任务声明/e2e 证据（job-mxowmjo8-1：fallback False、3 任务 executed、dao/api compiled；job-mxowmjo8-2：orm-render skip 零回退；nop-ib 436 测试绿）并抓出 Blocker B1（惰性源探针在输出根而非包路径——近空转、掩盖真实漂移）与 M1（Phase 4 产物未提交）。B1 修复：探针改为源根剥离后的包路径精确探测 + 回归测试 TestExpectedProductForSource；测试 fixture 语义同步（被注释插件标记 → 真实声明、GenHelper 输出改合法 Java）；第二轮审计复核后收口（job-mxowmjo8-10：nop-ib 439/439 绿）。残留（watch-only）：TestIndexNopEntropyProject worker 基建 flaky（与 33/34 同源）；ORM 内容级变更后的首轮可能仍有一次上游 freshness 委托（v9 现象），第二轮起收敛——已用 `nop.ib.products-stale` 可观测日志支撑后续排查。
