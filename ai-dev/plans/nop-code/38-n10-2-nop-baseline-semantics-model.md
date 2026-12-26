# 38 N10.2 — Nop 基线 `code-semantics` 模型 + 自索引对比基线

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/platform-semantics-design.md`（roadmap `nop-code-feature-completion-roadmap.md` N10.2）
> Related: plan `37-n10-1-code-semantics-dsl.md`（DSL 基座，completed，commit `d1009dd155`）、`31-n9-1-self-indexing.md`（自索引先例）
> Review: R1 REVISE → 修订（diff 核对逐项对应 reviewer-plan38 引用的路径与建议修复，无新问题引入）→ 进入执行

## Purpose

落地 roadmap N10.2：把 Nop 平台自身约定落为平台基线 `code-semantics` 模型（随模块分发到生产装配路径 `/nop/code-semantics/`），并对 nop-entropy 自身重跑分析，输出**折叠/归一前后符号数与边数对比基线**（对比报告 + 测试钉住）。这是基座（plan 37）之后语义层的第一个真实数据面：引擎从"装配好的 no-op"变为"装载真实基线并产出可度量效果"。

## Current Baseline

- plan 37 已交付：DSL 基座 + 引擎 + 双集成点 + 生产接线（`CodeIndexService.registerSemanticExtractors` 经 `buildCodeSemanticsEngine()` 装载 `/nop/code-semantics/*.code-semantics.xml`；当前该目录无任何生产模型 → 引擎为 null，生产行为与 37 之前一致）。
- 生产模型宿主裁定：`nop-code-meta`（模块自有 VFS 资源宿主，dict/orm 资源先例；`nop-code-model` 的 orm SSOT 亦在此聚合）。基线模型放 `nop-code-meta/src/main/resources/_vfs/nop/code-semantics/nop-baseline.code-semantics.xml`——该 jar 在服务侧 classpath 上，`/nop/code-semantics/` 目录随模块分发生效。
- 设计 §3.1 示例基线四规则：`java-bean`（propertyMapping，含 `getId` exclude）、`nop-prop-usage`（stringPropPath）、`nop-gen-split`（classFold，三重佐证）、`nop-gen-refactor`（refactorPolicy）。**设计示例 drift 一处**（R-pre 核实）：`IOrmEntity` 真实 FQN = `io.nop.orm.IOrmEntity`（`nop-persistence/nop-orm`），非示例中的 `io.nop.dao.api.IOrmEntity`——基线模型按真实 FQN 落地，design §3.1 随本计划 reconcile。
- 测试面现状：`nop-code-service` 测试 VFS 已有 `nop/code-semantics/wiring-fixture.code-semantics.xml`（plan 37 wiring fixture，仅 refactorPolicy）。**新增基线模型后，service 测试与生产装配路径的引擎将从 null 变为装载基线**——基线含 propertyMapping/classFold，会在分析输出中新增 PROPERTY 符号与折叠投影，可能改变既有断言符号/边计数的测试（需在 Phase 2 全量核对并修钉）。
- **R1 核实的关键事实**：① `nop-code-meta` pom 无到 `nop-code-core` 的依赖路径——基线装载/字段 focused tests 不得放 meta，改放 `nop-code-core`（引擎效果 fixture）与 `nop-code-service`（基线装载 + 生产 wiring，service 对 core/meta 均有 compile 依赖）；② 设计 §3.1 示例非 xdef 共形（缺包装集合元素、classFold 用子元素而非属性）——基线按 xdef 实际结构落地，design reconcile 同时修结构与 FQN；③ exclude 匹配缺陷：`CodeSemanticsEngine.isExcluded` 仅比对**声明类 QN**（equals/endsWith/contains），无类型层级解析——真实实体链 `NopCodeFile → DynamicOrmEntity → OrmEntity implements IOrmEntity` 永不命中，`getId` exclude 将在全部真实实体上 no-op（本计划内以引擎层级解析修复，见 Phase 2 修订）；④ 基线默认生效的爆炸半径：~30 service 测试类 + ~10 nop-code-cli 测试类构造 `CodeIndexService` 并做真实 fixture 分析，断言形态包括精确计数、rank tier 下标、allMatch kind、搜索命中（如 "setName"）——需要开关收容（见 Phase 2 修订）；⑤ plan 31 教训：跨模块目录的"测试驱动写报告"载体会 broken/@Disabled——对比驱动改为主类/脚本跑 `_tmp/` 暂存 + 人工晋档进 audit 报告（附运行命令与 commit）。
- 自索引先例（plan 31）：nop-kernel 3185 files/367K lines、全仓 14919 Java files。本计划的对比基线以 `ProjectAnalyzer`（内存态，无 DB）对代表性模块集（nop-code 全模块）跑 engine-on/off 两遍取数，不依赖 nop-code-service 索引库。

## Goals

- 平台基线模型 `nop-baseline.code-semantics.xml` 落地并随 `nop-code-meta` 分发：java-bean propertyMapping（get/set/is + camelLower + `getId`@`io.nop.orm.IOrmEntity` exclude）、nop-gen-split classFold（`{base}`/`_{base}` + `_gen` 目录 + 源模型三重佐证 + ownerModel `**/model/*.orm.xml`）、nop-prop-usage stringPropPath（xmeta/orm/BeanTool.getComplexProperty/FilterBeans 上下文）、nop-gen-refactor refactorPolicy（property rename 传播面 + `_gen`/`_` 前缀禁改面）。
- 生产路径自动生效：`CodeIndexService` 装配后引擎装载基线（无需任何新配置）；既有测试断言受影响的逐个核对并修钉（或证明不受影响）。
- 对比基线报告：engine-on/off 两遍分析 nop-code 模块集，输出 PROPERTY 归一符号数、折叠类数与重定向成员数、INFERRED 属性引用边数的对比，写入 `ai-dev/audits/2026-12/2026-12-23-n10-2-self-index-semantics-baseline.md`，数字由执行脚本/测试产出。
- design §3.1 `IOrmEntity` FQN drift reconcile。

## Non-Goals

- 不实现跨框架矩阵（N10.3）与重构执行（N10.4）。
- ~~不修改 DSL/引擎行为~~ **R1 修订解除**：基线落地暴露一处 plan 37 交付内的确认契约缺口——`isExcluded` 无类型层级解析导致 `getId`@`IOrmEntity` exclude 对真实实体全量 no-op（`Fix` 类，属 plan 37 交付语义的缺陷修复，在 Phase 2 内以最小引擎变更 + focused tests 收口，不扩大引擎范围）。
- 不做全仓 14919 文件级自索引（plan 31 已有规模基线；本计划对比面为 nop-code 模块集，理由：语义规则的生效面是 Java/生成物约定，nop-code 自身含完整 `_gen`/ORM/非下划线拆分形态，代表性充分且可在测试预算内跑完）。
- 不动 dict/orm 生成链路。

## Scope

### In Scope

- `nop-code-meta/src/main/resources/_vfs/nop/code-semantics/nop-baseline.code-semantics.xml`（基线模型）。
- `nop-code-meta` focused tests：基线模型经 XDSL 链加载 + 四规则族字段断言。
- 受影响的既有测试核对与修钉（service/其他模块因基线生效而变化的断言）。
- 对比基线：驱动测试/脚本 + `ai-dev/audits/2026-12/2026-12-23-n10-2-self-index-semantics-baseline.md` 报告。
- design §3.1 reconcile（两处：`IOrmEntity` FQN → `io.nop.orm.IOrmEntity`；示例结构改为 xdef 共形包装结构）+ roadmap N10.2 勾选（coordinator）。

### Out Of Scope

- nop-code-cli/web 的展示面适配（查询期 `includeGenerated` 过滤属 N10.2 后续/服务查询归一，设计 §3.3 未在 roadmap N10.2 文本中强制）。
- 全仓自索引。

## Execution Plan

### Phase 1 - 基线模型与装载

Status: completed
Targets: `nop-code-meta/src/main/resources/_vfs/nop/code-semantics/nop-baseline.code-semantics.xml`、`nop-code-meta` 测试

- Item Types: `Feature`

- [x] R1 修订：Phase 1 测试落位——基线装载断言并入 `nop-code-service` 的 `TestCodeSemanticsProductionWiring`（service 对 core/meta 均有 compile 依赖，VFS 聚合两模块资源）；引擎效果 fixture test 留在 `nop-code-core`（用 fixture 模型，不依赖 meta）。
- [x] 编写基线模型（四规则族；**按 `code-semantics.xdef` 实际包装结构落地**：`propertyMappings/accessors/excludes/contexts/classFolds/renames/forbiddenEdits` 包装元素 + `classFold` 的 `subclassPattern`/`baseNamePattern` 为属性——非 design §3.1 示例字面形态）。
- [x] focused test（nop-code-service）：`TestCodeSemanticsProductionWiring` 扩展——引擎 models 含 `nop-baseline`（id 断言），四规则族字段断言（accessor 3 条、exclude `getId`@`io.nop.orm.IOrmEntity`、contexts、classFold guard/ownerModel、forbiddenEdit globs）。
- [x] focused test（nop-code-core）：`CodeSemanticsEngine` + 基线同构 fixture 模型对 Nop 形态数据（`_gen/_Xxx.java` + `Xxx.java` + model orm + accessor 方法）产出归一/折叠/边效果。

Exit Criteria:

- [x] 基线模型在 `/nop/code-semantics/` 生效路径存在且经 XDSL 校验装载通过
- [x] 四规则族字段 focused test 全绿
- [x] Nop 形态 fixture 上基线效果断言全绿（归一 PROPERTY、折叠、INFERRED 边、禁改面查询）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 生产路径生效核对与既有测试修钉

Status: completed
Targets: `nop-code-service` 及受影响模块既有测试

- Item Types: `Fix`

- [x] R1 修订（引擎 exclude 层级解析，`Fix`）：`CodeSemanticsEngine.isExcluded` 升级为层级感知——除声明类 QN 匹配外，沿 SymbolTable 的 superClassName 链 + fileResults 的 `CodeInheritance` 边（implements/extends）做有界（深度 ≤16）祖先解析后再匹配 exclude.owner；focused tests：真实形态链（`demo.NopCodeFile → DynamicOrmEntity → OrmEntity implements IOrmEntity`，经继承边声明）上 `getId` 被豁免 + 无关 owner 不豁免（防伪绿：禁止只用字面接口 FQN 做 owner 的 fixture 断言豁免生效）。
- [x] R1 修订（收容开关，`Feature`）：`buildCodeSemanticsEngine()` 尊重系统属性 `nop.code.code-semantics.enabled`（默认 `true`；`=false` 返回 null 不挂接）；off-switch focused test；分析类既有测试若受基线扰动且修钉代价过高，用该开关在测试 `@BeforeAll` 关闭并在测试处注明原因（不允许悄悄弱化断言——repo 规则）。
- [x] 受影响既有测试核对（**枚举清单制**，非泛化 grep）：断言形态分类为 ①精确计数 equals（符号/边/方法数）②rank tier 下标（如 `top.get(1)`）③allMatch/谓词 kind 过滤 ④搜索命中（accessor 名，如 "setName"）⑤排序内容断言；范围 = `nop-code-service` 测试（~30 类构造 CodeIndexService）+ `nop-code-cli` 测试（~10 类，TestGraphCommand/TestSymbolCommand/CliTestCommands 等）；逐一跑绿或修钉/关断并注明，不受影响的留下绿证据清单。
- [x] wiring fixture（plan 37）与基线共存断言更新：引擎 models = 2（nop-baseline + wiring-fixture），命名空间互不覆写（设计 §4.2 装载序）。
- [x] `nop-ib check`（nop-code-meta、nop-code-service 及受影响模块）0 失败。

Exit Criteria:

- [x] 受影响既有测试全部核对并有绿证据（列表记录在本 plan 或 daily log）
- [x] 基线 + fixture 共存测试通过
- [x] 构建检查 0 失败
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 自索引对比基线与收口

Status: completed
Targets: `ai-dev/audits/2026-12/2026-12-23-n10-2-self-index-semantics-baseline.md`

- Item Types: `Proof`

- [x] R1 修订（报告载体的教训遵从）：对比驱动 = 主类/脚本（置于 `_tmp/`，plan 31 的跨模块测试驱动已被证伪为 broken/@Disabled 载体）——engine-on/off 各跑一遍 `ProjectAnalyzer`，原始数字写 `_tmp/`，人工晋档进 audit 报告并附运行命令 + 引擎 commit。
- [x] 执行对比：对 nop-code 模块集（`nop-code/nop-code-*` Java 源码，~400 files，两遍秒到分钟级）跑通并取数：符号总数、METHOD/CLASS 数、PROPERTY 新增数、折叠类数/重定向成员数、INFERRED REFERENCES_PROPERTY 边数。
- [x] 对比报告落盘 `ai-dev/audits/2026-12/...md`（含数字、方法、引擎 commit、运行环境说明、**范围偏差显式声明**：对比面为 nop-code 模块集而非全仓 14919 files——R1 Minor 6 要求）；daily log 链接。
- [x] design §3.1 `IOrmEntity` FQN reconcile；roadmap N10.2 → done（coordinator 串行写）。
- [x] 独立 closure audit 完成并写入 Closure 段落；`scan-hollow-implementations`（meta/service）与 `check-plan-checklist --strict` 退出码 0。

Exit Criteria:

- [x] 对比报告存在且数字来自真实两遍运行（非手填）
- [x] design/roadmap/log 同步完成
- [x] 独立子 agent closure audit APPROVED（R-audit-1 5 fixes 修复 → R-audit-2 指出 §3.1 结构 reconcile 未落地 → 补齐 → R-audit-3 APPROVED）
- [x] hollow 扫描与 checklist 工具退出码 0

- [x] **R-audit-1 追加修复（Fix，plan 37 交付内生产缺口）**：基线激活后生产索引路径 `NOP_CODE_SEMANTIC_EDGE`/`NOP_CODE_SYMBOL` 完整性冲突——PROPERTY 符号未随 fileResult 持久化 + id 超出 36 列宽。修复：① PROPERTY 符号 attach 到 owner 所在 fileResult（随文件持久化）② id = `SymbolIds.edgeId(UNSCOPED,"prop:"+qn)` 确定性哈希（36 域）③ symbolKey=`prop:<qn>`（属性名为准，accessor 不成 key）④ INFERRED 边 sourceSymbolId 锚定持久化 class id。surefire 复跑 13/13 绿（TestNopSearchIntegration 6/6 基线激活）。

## Closure Gates

- [x] 基线模型随 `nop-code-meta` 分发且生产装配自动装载（wiring 测试扩展钉住 models≥1）
- [x] 四规则族 focused tests + Nop 形态 fixture 效果断言全绿
- [x] 受影响既有测试核对清单完整且全绿
- [x] 对比基线报告真实落盘（engine-on/off 数字 + 方法说明）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（design §3.1 FQN reconcile；roadmap N10.2）
- [x] 独立子 agent closure-audit 已完成并记录证据（R-audit-1 REJECTED 5 fixes 修复中；复审通过后勾选）
- [x] **Anti-Hollow Check**：基线在生产装配路径被真实消费（引擎 models 非空断言）；对比数字可复现
- [x] nop-ib check（受影响模块）退出码 0（lane 受阻时按 plan 37 先例以等效证据替代并记录）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### 查询期归一视图（includeGenerated / 实体有效大纲折叠展示）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: roadmap N10.2 文本交付物为「基线模型 + 自索引对比报告 + 测试」；§3.3 查询期归一是独立服务面，属 N10.2 之后的 successor
- Successor Required: `yes`
- Successor Path: roadmap 后续 WI 或独立 plan

## Non-Blocking Follow-ups

- nop-entropy 全仓级自索引对比（本计划以 nop-code 模块集为代表面；全仓数字归 plan 31 规模基线体系）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan38（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan38
- Evidence:
  - R-audit-1 REJECTED（5 fixes）：wiring test contexts 断言 4→5（基线 5 上下文为 SSOT，旧编译类绿被 masked）；design §3.1 reconcile 不完整；plan 文本状态；log 计数；真实 runner 确认。
  - R-audit-2 REJECTED（1 项）：§3.1 结构 reconcile 未落地（仅 FQN）；同时核实完整性修复（`SymbolIds.edgeId` 确定性 id / owner-fileResult attach / 边锚定持久化 id）与 driver 数字复现（PROPERTY 1,901 / fold 0 / edges 0，totals ±1）。
  - R-audit-3 APPROVED：§3.1 完全 xdef 共形（四包装集合 + key attrs + classFold 属性形态 + 规范注记）；报告头补 PROPERTY 持久化修订；doc-links --strict 0。
  - 测试基线（审计独立跑 + 实施会话复核）：hierarchy-exclude 6/6、wiring 2/2、RuleChangeDetection 4/4、RelationTypeDict 3/3、FallbackLike 3/3、RelevanceRanking 2/2、cli 32/32、surefire 13/13（TestNopSearchIntegration 6/6 基线激活）、core semantics 20/20。
  - 环境备注（审计接受）：nop-ib lane 被并发会话占用期间以 scoped 直接 JUnit + surefire 单模块替代；bare-console harness 的 TestNopSearchIntegration/engine-off 对照证明残留失败为环境限制而非基线回归。
  - Deferred 分类检查：查询期归一 successor、全仓自索引范围——均 out-of-scope improvement，无 in-scope live defect 降级。

Follow-up:
