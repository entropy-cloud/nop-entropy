# 40 N10.4 — 重构影响面执行验证（rename 传播 + forbiddenEdit 路由端到端）

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/platform-semantics-design.md` §3.4（roadmap N10.4）
> Related: plan `39-n10-3-cross-framework-matrix.md`（矩阵配置）、`38-n10-2`（基线模型）、`37-n10-1`（DSL 基座）
> Review: R1（2026-12-23，reviewer-plan40，fresh session）：NOT EXECUTABLE AS-IS → 3 Major（direct_refs 钉死 CodeUsage 禁文本重解析；unresolved 字符串通道契约锚点；逐框架全适用面断言）+ 4 Minor（CONSTANT 词元精确匹配、edges 获取方式裁定、§3.4 计划器定位声明、roadmap Item Type 备注）全部修订（diff 核对对应建议修复），进入执行。
> Review: R1（2026-12-23，reviewer-plan40，fresh session）：NOT EXECUTABLE AS-IS → 3 Major（direct_refs 需钉死 CodeUsage 通道禁文本重解析；unresolved 通道为字符串清单需显式契约；roadmap 要求逐框架六面完整性）+ 4 Minor 全部修订。修订后按 plan 37–39 先例 diff 核对进入执行。

## Purpose

落地 roadmap N10.4：用 N10.3 矩阵配置驱动 rename 传播与 `forbiddenEdit` 路由的端到端执行验证——逐框架断言受影响文件集完整性（Java 直引/accessor/常量/owner 模型/字符串路径边/selection 边各面）与禁改面重定向动作（"改模型 + 重新生成"提示）。这是语义层"实际执行效果"的验收面。

## Current Baseline

- 引擎（plan 37–39，commit `8fd673c48d`）：`refactorPolicy` 已装载为策略模型，查询面 `getForbiddenEditGlobs()`/`getRenamePropagateTargets(target)` 存在（plan 37 Phase 2 交付），**rename 传播与 forbiddenEdit 路由无执行器**（显式 Non-Goal 留给本计划）。
- 可复用执行输入（引擎产出面）：PROPERTY 符号（qn=`owner#prop:<name>`、extData 记录 accessor）、accessor METHOD 符号（parentId=owner）、CONSTANT 符号、INFERRED `REFERENCES_PROPERTY` 边（source/target 符号 id）、`fileResults` 结构化通道：`CodeUsage`（sourceSymbolId/targetQualifiedName/resolvedTargetId——direct_refs 面）、`CodeUnresolvedRef`（fromSymbolId/fileId——承载 file 归属）、glob-context unresolved **字符串清单**（`List<String>`，路径内嵌于消息——R1 MAJOR-2：owner_model/selection 面以此字符串契约承载，匹配锚点 = `matched file '<path>'` 固定前缀，作为裁定契约写入测试）、fileResults filePath 集。
- 设计 §3.4 契约：重构引擎按 `rename.propagate` 清单逐面定位引用，给出完整受影响文件集；`forbiddenEdit` 命中禁改 glob 时重定向为"修改源模型 + 触发重新生成"，不产出对生成物的文本编辑。nop-refactor 模块尚不存在——本计划交付**影响面规划器**（`RefactorImpactPlanner`，nop-code-core semantics 包），产出结构化影响计划；真实文本改写属 nop-refactor（不在本计划）。

## Goals

- `RefactorImpactPlanner`（nop-code-core `io.nop.code.core.semantics`）：输入 = 分析结果（含 fileResults/SymbolTable/semanticEdges）+ rename 规格（target 属性名 + owner 范围）+ refactorPolicy 配置；输出 = 结构化影响计划：① 逐面受影响文件集（`accessors`/`direct_refs`/`constants`/`owner_model`/`string_prop_paths`/`selection_refs` 各面，按 rename.propagate 清单取面）② 每文件处置动作 = `edit` 或 `redirect-to-model`（禁改 glob 命中）+ hint（如 regenerate）③ 命中禁改面的重定向提示文案。
- 逐框架端到端验证（用 N10.3 矩阵配置）：Java 直引（BeanTool 调用点）、accessor 面、PROP_NAME 常量面、owner 模型面（orm.xml 列）、字符串路径边面、selection 面——每面断言受影响文件集完整性（多命中不漏、无关不误报）。
- 禁改路由断言：`**/_gen/**` 等禁改 glob 命中文件 → `redirect-to-model` + hint，非禁改文件 → `edit`。
- 逐框架裁定补记（design §3.4/§四.1 联动）：各面在六框架下的可驱动性（如 selection 面在无 selection 边形状时按 unresolved 文件集承载——如实裁定）。

## Non-Goals

- 不实现文本改写/代码生成（nop-refactor 未来模块职责）。
- 不做受影响符号集细粒度增量失效传播（plan 38 Deferred）。
- 不新增 rename 之外的 refactor 动作。

## Scope

### In Scope

- `RefactorImpactPlanner` + focused tests（nop-code-core `io.nop.code.core.semantics`）。
- 逐框架端到端验证测试（复用 N10.3 矩阵配置与 fixture 形态）。
- design §3.4 增补（影响面计划器契约：输入/输出/各面定位手段 = §3.2 产出的符号与边）+ roadmap N10.4 勾选（coordinator）。

### Out Of Scope

- 文本改写执行、nop-refactor 模块、CLI/GraphQL 暴露。

## Execution Plan

### Phase 1 - 影响面规划器

Status: completed
Targets: `nop-code-core/src/main/java/io/nop/code/core/semantics/RefactorImpactPlanner.java` + tests

- Item Types: `Feature`

- [x] `RefactorImpactPlanner.plan(analysis, fileResults, engine, renameTarget)`（edges/unresolved 由规划器内部调用 `engine.extractStringPropEdges` 一次取得并复用——R1 M-2 裁定）→ `RefactorImpactPlan`（面 → 文件集 + 动作 + hint；禁改 glob 命中重定向）。各面定位手段（仅消费 §3.2 产出）：accessors = owner 的 accessor METHOD 符号所在文件；direct_refs = `fileResults.getUsages()` 匹配 `resolvedTargetId`/`targetQualifiedName` == owner QN（**禁文本重解析**——R1 MAJOR-1 删除 QN 文本选项）；constants = CONSTANT 符号名按**词元精确匹配**（`PROP_<NAME>` 中 `<NAME>` 为整词元，非子串——R1 M-1 防误报，启发式记为 §3.4 契约限制）；owner_model = orm.xml 面 glob 上下文命中的文件（经 unresolved 字符串契约锚点提取，R1 MAJOR-2 裁定）+ ownerModel glob 文件；string_prop_paths = INFERRED `REFERENCES_PROPERTY` 边 source 文件；selection_refs = selection role 未解析登记文件（如实承载，无则空面并在计划中标注 zero-face 原因）。
- [x] focused tests：手工 fixture（多文件：主类 + accessor 同文件 + 常量文件 + orm.xml + mapper 调用点 + `_gen` 文件）→ 断言各面文件集完整、`_gen` 命中重定向、非禁改 edit。

Exit Criteria:

- [x] 各面定位手段仅消费既有符号/边（无二次解析）
- [x] focused tests 全绿：面完整性 + 禁改重定向 + hint
- [x] 无静默跳过：空面在计划中带 zero-face 原因标注
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 逐框架端到端验证

Status: completed
Targets: `nop-code-core` 测试（matrix 包扩展）

- Item Types: `Proof`

- [x] 六框架（沿 N10.3 矩阵配置）各跑一条 rename 端到端：配置驱动 → plan → **逐框架断言全部适用面**（roadmap 文本要求六面完整性；不适用的面以裁定 zero-face 原因标注承载——R1 MAJOR-3 采纳 (a)，不改 roadmap 文本）+ 禁改路由。
- [x] selection 面裁定补记（design §3.4 联动）；roadmap N10.4 勾选（coordinator）。

Exit Criteria:

- [x] 六框架端到端测试全绿（配置真实驱动，非硬编码文件集；逐框架全适用面断言）
- [x] selection 面裁定落 design
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 收口验证

Status: completed
Targets: 回归、closure audit

- Item Types: `Proof`

- [x] plan 37/38/39 全部既有测试复跑绿（core semantics 包全绿）；hollow 扫描 0
- [x] 独立 closure audit APPROVED（R-audit-1 REJECTED → 修复 → 复审 APPROVED）
- [x] roadmap N10.4 → done（coordinator，audit APPROVED 后执行）

Exit Criteria:

- [x] 回归全绿 + hollow 0
- [x] audit APPROVED + evidence 回填 Closure
- [x] 工具退出码 0

## Closure Gates

- [x] 影响面规划器落地且各面定位手段 = §3.2 产出符号/边（无二次解析、无硬编码文件集）
- [x] 六框架端到端测试全绿（逐框架全适用面 + 禁改路由）
- [x] 禁改重定向动作与 hint 断言在档
- [x] owner docs 同步（design §3.4 计划器契约）
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
- [x] Anti-Hollow：规划器真实消费引擎产出；扫描 0
- [x] `check-plan-checklist --strict` 退出码 0

## Deferred But Adjudicated

### 文本改写执行（nop-refactor 模块）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 设计 §3.4 明确 nop-refactor 为未来模块；N10.4 验收面 = 影响面计划与禁改路由的端到端正确性（本计划交付）
- Successor Required: `yes`
- Successor Path: nop-refactor 立项时以本计划 `RefactorImpactPlan` 为输入契约

## Non-Blocking Follow-ups

- selection 面的边通道增强（若后续新增 selection 边形状，规划器面自动升级）
- owner_model 面现取 fileResults 全部 `*.orm.xml`（较 glob 上下文措辞更宽——审计 watch-only：过包包含但有界于分析集）
- unresolved 锚点提取分支（orm/selection）补直接测试覆盖
- 超大 runtime classpath 跑测试需 `-Dnop.datasource.jdbc-url`（环境项）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan40（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan40
- Evidence:
  - R-audit-1 REJECTED（1 Blocker + 2 文档项）：CodeSemanticsEngine 4 处 DBG 调试输出残留（生产污染）——已删除（grep 0）并复跑 semantics 包 34/34；plan L89/L94 预勾选矛盾——已修正。
  - Round-1 六门全 PASS（审计独立 javac + console launcher）：planner 六面行为/无重解析/禁改 DSL 路由/zero-face 标注；globMatches 段级匹配器重写独立验证（`**/gen/**`=true、`**/_gen/**` vs `demo/gen`=false 等 6 例）；RefactorImpactPlannerTest 2/2 + FrameworkRefactorExecutionTest 6/6；semantics 34/34；设计 §3.4 定位声明在档；文档一致性修复后达成。
  - Watch-only（不阻塞）：owner_model 面过包包含；unresolved 锚点分支缺直接测试；jdbc-url 环境项——均转入 Non-Blocking Follow-ups。
  - 工具证据：check-plan-checklist --strict 0；hollow 0；doc-links --strict 0。
