# 2695 WI0 nop-constraint 模块骨架

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI0）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`、`ai-dev/design/nop-constraint/03-dsl-and-xdef.md`、`ai-dev/analysis/2026-12/2026-12-28-nop-constraint-design-evidence.md`

## Purpose

落地 roadmap WI0：创建 `nop-kernel/nop-constraint` 可编译模块骨架、包结构、依赖方向守卫、`constraint.register-model.xml`、`constraint-*` xdef 骨架与 `ConstraintDslModel` authoring DTO 骨架，并提供 xdef 解析测试。WI1/WI2 在此骨架上填充模型与编译链。`nop-orm-constraint` 的模块边界按 roadmap 属 WI5，不在本计划范围。

## Current Baseline

- 仓库中没有 `nop-constraint` 模块；`nop-kernel/pom.xml` 的 `<modules>` 以 `nop-record-mapping` 结尾，无 constraint 条目。
- `nop-kernel/nop-record-mapping` 是独立模型模块的布局参照（parent=nop-kernel，依赖 nop-xlang 等，JUnit 5 test scope）。
- `AbstractComponentModel` 位于 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/component/AbstractComponentModel.java`。
- register-model.xml 模式参照 `nop-batch/nop-batch-core/src/main/resources/_vfs/nop/core/registry/batch.register-model.xml`（`<model x:schema="/nop/schema/register-model.xdef">` + `<xdsl-loader fileType=... schemaPath=...>`）。
- xdef 目录规范位置：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/`（`constraint/` 子目录尚不存在）。
- 设计规定的 xdef 文件清单（见 `03-dsl-and-xdef.md` 第二节表格）：`constraint-model.xdef`（根 `<constraintModel>`，`xdef:name=ConstraintDslModel`）、`constraint-set.xdef`、`constraint-rule.xdef`、`constraint-expr.xdef`、`constraint-select.xdef`、`constraint-aggregate.xdef`、`constraint-definitions.xdef`、`constraint-param.xdef`、`constraint-fact.xdef`、`constraint-derived.xdef`；过滤复用既有 filter-bean xdef，不新增过滤 xdef。注意 `xdef:ref` 相对当前 xdef 所在目录解析（证据：`record/record-definitions.xdef` 跨目录用 `xdef:ref="../orm/dict.xdef"`；`query/query.xdef` 裸 `filter.xdef` 仅因同目录），constraint 目录下应写 `xdef:ref="../query/filter.xdef"`；`xdef:bean-package` 为 `io.nop.constraint.model.dsl`。
- `nop-constraint` 依赖方向（设计第八节）：→ `nop-api-core`、`nop-commons`、`nop-core`、`nop-xlang`；不依赖 `nop-orm`、`nop-app-*`、proof engine、业务模块。
- 每日构建验证走 `~/nop-ib/bin/ib-run`（AGENTS.md Commands）；`nop-kernel` 是多模块聚合 pom，新增子模块后可能触发 model 过期回退。
- xdsl loader 发现机制：`RegisterModelDiscovery` 扫描 classpath 各模块 `_vfs` 下的 `/nop/core/registry/*.register-model.xml`，模块资源目录放置即可被发现；测试需 `CoreInitialization.initialize()/destroy()` 引导（参照 `TestRecordMappingManager` 的 BaseTestCase 模式）。
- nop-record-mapping pom 额外带 `exec-maven-plugin`（xgen codegen hook）；本骨架无 xgen 模板，不需要该插件。

## Goals

- `nop-constraint` 作为 `nop-kernel` 子模块可编译（`mvn compile` 级）。
- 包结构骨架存在且为空包占位（package-info 或骨架类，不留空方法体）。
- 依赖方向守卫存在且生效（禁止依赖出现在 pom 即失败）。
- `constraint-*` xdef 骨架可通过 xdsl loader 解析最小合法样例。
- `ConstraintDslModel` 骨架继承 `AbstractComponentModel` 并提供 `toNode()`。

## Non-Goals

- 不实现 core model 类型、builder、compiler、engine、adapter（WI1–WI4）。
- 不建立 `nop-orm-constraint` 模块（WI5）。
- 不实现 xdef 的完整结构与负例矩阵（WI2）；本计划只要求骨架可解析。
- 不修改 `validator.xdef` / `ValidatorModel` / `ModelBasedValidator`。
- 不引入 `filter-bean`/aggregate 的语义执行。

## Scope

### In Scope

- `nop-kernel/pom.xml`：新增 `<module>nop-constraint</module>`。
- `nop-kernel/nop-constraint/pom.xml`：parent=nop-kernel；依赖 nop-api-core、nop-commons、nop-core、nop-xlang、junit-jupiter(test)。
- 包结构：`io.nop.constraint.model`（含 `io.nop.constraint.model.dsl`）、`io.nop.constraint.core`、`io.nop.constraint.xdef`、`io.nop.constraint.nop`、`io.nop.constraint.projection`；空包以 `package-info.java` 占位（非 no-op 方法）。
- `ConstraintDslModel` 骨架类（`io.nop.constraint.model.dsl`）：`extends AbstractComponentModel`、`toNode()` 返回当前骨架 XNode 结构、clone/无参构造支持；不做字段级完整 DSL。
- xdef 骨架：上列 10 个 `constraint-*.xdef` 放入 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/constraint/`；骨架级结构（根元素、`xdef:name`、`xdef:bean-class`/`bean-package`、子容器骨架），语义级完整结构留 WI2。
- `nop-kernel/nop-constraint/src/main/resources/_vfs/nop/core/registry/constraint.register-model.xml`：`xdsl-loader` 注册 `constraint-model.xdef`。
- 依赖守卫测试：JUnit 测试读取 `nop-kernel/nop-constraint/pom.xml`，断言不存在 `nop-orm`、`nop-app-*`、业务模块依赖；存在则 fail。
- xdef 解析测试：通过 xdsl loader（register-model 注册路径）解析最小合法 `<constraintModel>` 样例得到 `ConstraintDslModel`；非法根元素样例被拒绝。

### Out Of Scope

- WI1 core model/builder；WI2 DSL 完整结构与 compiler；WI3+ runtime/proof/projection。
- `docs-for-ai/` owner doc 正文（WI12 收口；本计划只按 AGENTS.md 更新当日日志与 roadmap 状态）。

## Execution Plan

### Phase 1 - 模块与包骨架

Status: completed
Targets: `nop-kernel/pom.xml`、`nop-kernel/nop-constraint/pom.xml`、`io.nop.constraint.*` 包占位、`ConstraintDslModel`

- Item Types: `Feature`

- [x] 新建 `nop-kernel/nop-constraint` 模块与 pom，parent=nop-kernel，依赖集按 In Scope
- [x] `nop-kernel/pom.xml` 注册子模块
- [x] 创建 5 个包占位（`model`+`model.dsl`、`core`、`xdef`、`nop`、`projection`）
- [x] `ConstraintDslModel` 骨架（extends AbstractComponentModel + toNode()）
- [x] 依赖守卫测试

Exit Criteria:

- [x] `~/nop-ib/bin/ib-run check --paths nop-kernel/pom.xml,nop-kernel/nop-constraint/pom.xml,<新增文件>` 构建通过（或等价 compile 验证），nop-constraint 在 nop-kernel reactor 中可编译
- [x] 若 check 因 pom 变更报 model 过期回退（已执行 `model refresh` 恢复快路径，job-my5rq51i-222 exit 0），执行 `~/nop-ib/bin/ib-run model refresh` 后重试恢复快路径
- [x] 依赖守卫测试通过；临时加入一个禁用依赖时测试变红（负例验证后移除）
- [x] `ConstraintDslModel` 不是空壳：`toNode()` 产出可解析的 XNode 且可往返（本阶段骨架级断言）
- [x] No owner-doc update required（模块骨架；设计文档已在 `ai-dev/design/nop-constraint/` 定稿，无行为变更）
- [x] 当日 daily log（`ai-dev/logs/2026/12-28.md`）更新

### Phase 2 - xdef 骨架与解析验证

Status: completed
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/constraint/`、`constraint.register-model.xml`、测试资源

- Item Types: `Feature`

- [x] 10 个 `constraint-*.xdef` 骨架文件（清单见 Current Baseline；`xdef:name` 与设计表格一致；filter 场景 `xdef:ref="../query/filter.xdef"` 占位注释）
- [x] `constraint.register-model.xml` 注册 `constraint-model.xdef`（fileType 采用 `constraint.xml`）
- [x] 最小合法 `<constraintModel>` 样例资源 + xdef 解析测试（loader 路径产出 `ConstraintDslModel`）
- [x] 非法样例（错误根元素）被 loader 拒绝的负例测试
- [x] 测试使用 `CoreInitialization.initialize()/destroy()` 引导（BaseTestCase 模式）

Exit Criteria:

- [x] xdef 解析测试通过：合法样例产出 `ConstraintDslModel` 实例；非法样例抛错且错误可定位
- [x] 10 个 xdef 全部就位且（并经 nop-xlang TestXDefParse 全量解析通过；修复 constraint-definitions.xdef 的 key-attr 与 xdef:ref 不兼容缺陷） `xdef:name` 与 `03-dsl-and-xdef.md` 表格一致（脚本/grep 核对）
- [x] **接线验证**：解析测试走 register-model.xml 的 xdsl-loader 链路（ResourceComponentManager），不是直接手工 new DTO
- [x] **端到端验证**（如适用）：本计划为模块骨架，无运行时管线，端到端验证不适用（N/A，以上述 xdef 解析链路接线验证替代）
- [x] **无静默跳过**：骨架类/方法在未实现处显式抛出，不留空方法体
- [x] No owner-doc update required（xdef 骨架，语义契约由 WI2 承载）
- [x] 当日 daily log（`ai-dev/logs/2026/12-28.md`）更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] nop-constraint 在 nop-kernel reactor 中编译通过（nop-ib check 证据：job-my5rq51i-225 exit 0，31/31 测试通过）
- [x] 依赖守卫测试与 xdef 解析/负例测试全部通过（job-221/225；守卫负例 job-224 变红）
- [x] 10 个 xdef 骨架与 register-model.xml 就位且命名与设计一致
- [x] 无空壳/静默跳过（`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-constraint --severity high` 退出码 0，46 files 0 findings）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）调用链连通——本计划适用面为 xdef 解析链路（loader 实际产出 `ConstraintDslModel`，见 Phase 2 接线验证），无运行时管线故端到端 N/A，（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] roadmap WI0 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（2026-12-28 顶部条目）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2695-wi0-nop-constraint-scaffold.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

## Closure

Status Note: WI0 全部交付物落地并经独立 closure audit PASS：模块可编译（job-my5rq51i-225 exit 0）、依赖守卫负例变红验证（job-224）、xdef 解析/负例测试经 CoreInitialization→register-model→ResourceComponentManager 全链路通过（31/31）、10 个 xdef 经 nop-xlang TestXDefParse 全量解析通过、hollow scan 0 findings、doc-links strict exit 0。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor`（fresh session，未参与起草/执行）
- Evidence:
  - Exit Criteria 逐项 PASS（见审计消息全文，已核对 live repo：pom 依赖集、module 注册行 460、6 package-info、ConstraintDslModel toNode/cloneInstance、10 xdef xdef:name 与设计 03 §2 表一致、register-model.xml、测试资源、守卫/解析测试非空壳）
  - Closure Gates 逐项 PASS：surefire 31/31（7 类，0 fail，Dec 28 19:12 fresh）；scan-hollow exit 0（46 files 0 findings）；接线验证 = TestConstraintModelParse 走 register-model 链路
  - Anti-Hollow：audit 抽查 canonical 类无空方法体/silent return/TODO；scan 0 findings
  - Deferred 分类检查：无 in-scope live defect 被降级；ConstraintDslModel 子节点 List<XNode> 占位属 roadmap WI2 交割面（plan Non-Blocking Follow-ups 已记录），非 hidden debt
  - check-doc-links --strict exit 0
Follow-up:

- xdef 到完整结构的深化与 DSL DTO 字段级实现归 WI2（roadmap 交割面，非本计划债务）

## Non-Blocking Follow-ups

- xdef 骨架到完整结构的深化、DSL DTO 字段级实现：归 WI2 承载，不属本计划债务。
