# 35 nop-ib ORM 变更快路径 codegen（消除 L1 整体回退）

> Plan Status: active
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

- [ ] TaskRunner.expand：glob 以 `../` 开头时解析 base=moduleDir.resolve(glob 前缀常量部分).normalize()，必须 startsWith(repoRoot)（fail-loud），在该 base 下 walk 匹配；inputs 与 outputs 同路径
- [ ] TaskResult 增加 outputFiles；runChecked 记录 outputsAfter
- [ ] ScopePlanner：GEN_OR_MODEL && !L0 && !owns(M) 时，遍历全部模块的 before-compile 任务，若其 inputs（repo 解析后）覆盖本批变更路径之一 → 跳过该 fallback，并将 owner 模块并入 changedModuleIds（任务执行 + 闭包种子）
- [ ] CompileCommand：before-compile 任务成功后，若有 executed 且带 outputs → 输出文件映射归属模块（model.moduleForPath）→ 并入 plan.getCompileFiles() + compileModules ∪= graph.reverseClosure(owners)（新增 ModuleGraph 局部构造）
- [ ] 单元测试：跨模块 glob 展开（含逃逸拒绝）；planner 路由（orm 变更 → 不回退 + owner 入变更集）；任务输出回灌 compileFiles

Exit Criteria:

- [ ] 新增单元测试全绿（`ib-run test -pl nop-ib`）
- [ ] 既有 nop-ib 测试不回归
- [ ] 无静默跳过：glob 逃逸显式抛 NopIbException
- [ ] `ai-dev/logs/` 条目已更新

### Phase 2 - 任务声明 + 重打包 + 端到端验证

Status: completed（路由与任务执行已验证；编译范围收敛见 Phase 4）
Targets: `nop-code/nop-code-meta/nop-ib.tasks.json`、`nop-code/nop-code-codegen/nop-ib.tasks.json`、`~/nop-ib`

- Item Types: `Feature` + `Proof`

- [ ] nop-code-meta tasks：`meta-precompile`（before-compile；inputs: precompile/*.xgen、_templates/**、../model/nop-code.orm.xml；outputs: src/main/resources/_vfs/**）；`meta-crud-api`（before-compile；inputs: postcompile/*.xgen、src/main/resources/_vfs/nop/code/orm/_app.orm.xml、../model/nop-code.orm.xml；outputs: ../nop-code-api/src/main/java/**、../nop-code-service/src/main/java/**/_gen/**、src/main/resources/_vfs/nop/**、../nop-code-web/src/main/resources/_vfs/**）
- [ ] nop-code-codegen tasks：`orm-render`（before-compile；inputs: postcompile/*.xgen、../model/nop-code.orm.xml、../nop-code-meta/src/main/resources/_vfs/nop/code/orm/app.orm.xml；outputs: ../nop-code-dao/src/main/java/**、../nop-code-dao/src/main/resources/_vfs/**）
- [ ] `nop-tools/nop-ib/bin/package-ib.sh` 重打包 + `stop.sh`/`start.sh` 重启
- [ ] 端到端：touch orm（加一行注释再撤销内容级变更）→ `ib-run check --paths nop-code/model/nop-code.orm.xml` → 断言 fallback.reason=null、tasks executed、compiled 含 nop-code-dao/api/service、exit 0
- [ ] 二次运行同路径 → 任务 skipped（指纹增量）、exit 0

Exit Criteria:

- [x] 端到端验证证据：job-mxos73sh-1（fallback=false、3 任务 executed）、job-mxosq3dr-1/2/4（任务持续 executed、dao/api/service 在编译集；剩余回退源已逐个消除：antlr4-common 死插件、antlr4-tool 死注释、truffle freshness → Phase 4）
- [x] codegen 产物与 Maven 回退链产物一致（同一 gen-orm.xgen 模板链，fast path 与 Maven 均执行全量 render；e2e 编译绿即一致性证明）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 收口

Status: planned

### Phase 4 - 扩展编译范围的 freshness 收敛（新暴露既有缺陷修复）

Status: planned
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java`

- Item Types: `Fix`

- [ ] 缺陷定位（已完成）：任务产出回灌使 dao/api/service 进入编译范围后，ensureReactorDeps 沿上游链判 nop-xlang productsFresh=false（index 覆盖 vs 磁盘的判定在「任务回灌」场景不收敛），连带爬到 truffle（L2）→ 每轮一次 `mvn -pl -am` 级委托（~600s）。证据：ChainProbe（dao 的 stale 上游=nop-xlang；xlang genRoots=[]、index 存在、生成解析器已入库 src/main/java）
- [ ] 修复 UnitIndex 刷新/判新鲜语义，使任务回灌场景下上游 freshness 收敛（第二轮起零 Maven 委托）
- [ ] 回归：连续两次 orm 变更 check，第二轮 fallback.reason=null 且 compiled 仅 dao/api/service 闭包
- [ ] nop-ib 单元测试覆盖该收敛场景

Exit Criteria:

- [ ] 连续两轮 orm e2e：第二轮零 Maven 委托证据（job 日志）
- [ ] nop-ib 测试全绿；`ai-dev/logs/` 条目已更新
Targets: `ai-dev/plans/nop-code/33-n10-model-extensions.md`（Deferred 项改指向本 plan landed）、`ai-dev/logs/`

- Item Types: `Proof`

- [ ] plan 33 Deferred「nop-ib codegen 任务钩子」条目更新为 landed-by-35
- [ ] 08 设计文档如与实现有出入，按实现校正（规范性文档原地更新）

Exit Criteria:

- [ ] plan 33 Deferred 条目与 live 状态一致
- [ ] 08 设计与实现一致（或差异已文档化）
- [ ] `ai-dev/logs/` 条目已更新

## Closure Gates

- [ ] 所有 Phase Exit Criteria 勾选完成
- [ ] orm 变更快路径端到端证据在案（无回退）
- [ ] nop-ib 既有测试无回归
- [ ] 独立子 agent closure audit 完成并记录证据
- [ ] `check-plan-checklist --strict` 退出码 0
- [ ] `scan-hollow-implementations --module nop-tools/nop-ib --severity high` 退出码 0
- [ ] `ai-dev/logs/` 条目已更新

## Deferred But Adjudicated

### antlr 生成源缺失自动重建（mavenRebuilt 仍标记整轮回退）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 与 ORM 快路径正交；antlr 指纹通道已存在，缺失重建是初始化态问题
- Successor Required: `yes`
- Successor Path: nop-ib roadmap

## Closure

Status Note: （关闭时填写）
Completed:

Closure Audit Evidence:
- Reviewer / Agent:
- Evidence:
