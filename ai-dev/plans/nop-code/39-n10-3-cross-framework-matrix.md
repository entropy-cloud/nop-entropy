# 39 N10.3 — 跨框架表达力配置测试矩阵

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/platform-semantics-design.md` §四（roadmap N10.3）
> Related: plan `38-n10-2-nop-baseline-semantics-model.md`（completed）、`37-n10-1-code-semantics-dsl.md`
> Review: R1（2026-12-23，reviewer-plan39，fresh session）：NOT EXECUTABLE AS-IS → 2 Blocker + 2 Major + 4 Minor 全部修订（评审已核实引擎证据：`{base}Base` 后缀 pattern 支持；guard 双 false 可折叠；glob context 只 unresolved 不产边；partial 无 superClassName 不可折叠；csharp analyzer 无 partial 处理）。修订后按 plan 37/38 先例以 diff 核对进入执行，不再开第三轮。

## Purpose

落地 roadmap N10.3：为常见外部代码生成/转换框架建立「`code-semantics` 配置 + fixture 源码 + 期望断言」三件套测试矩阵（每框架一组），断言面 = 归一符号 identity、INFERRED 边集合、折叠视图、unresolved 登记；表达力缺口回灌为规则种类扩展的裁定记录（设计 §4.1），不得以 per-framework 硬编码兜底。

## Current Baseline

- 引擎与 DSL 基座（plan 37/38，commit `f5f0d0caa9`）：四类规则形状 = propertyMapping（accessor 前缀+`{name}`+可选后缀）、stringPropPath（context: fileGlob / call+argIndex；call 方法段支持逗号分隔）、classFold（`字面前缀{base}后缀` 双 pattern + 三重佐证）、refactorPolicy（查询面）。引擎能力边界（已核实）：glob+pattern 的 context 不产边只登记 unresolved；无注解属性值上下文形状；无同名类合并形状（C# partial）。
- 语言面：Java（JavaParser 精确）、C#（`nop-code-lang-csharp` tree-sitter）。C# adapter 可在测试中注册并分析 fixture 字符串。
- 断言基建：`TestCodeSemanticsEngineIntegration`/`TestCodeSemanticsEngineHierarchyExclude` 形态（SymbolTable + fileResults 内存态，无 DB）。
- 框架矩阵（roadmap 钉死六组）：Lombok、MyBatis Generator、JPA/Hibernate、MapStruct、protobuf/gRPC、C# partial class。约束：fixture 仅为自写样例源码字符串，不引入外部框架运行时依赖。

## Goals

- 六框架 × 三件套（配置模型 + fixture 源码 + 断言测试）全部落地于 `nop-code-core` 测试（一个参数化/分组测试类族），断言四面：归一符号 identity（PROPERTY 符号 qn/id/key）、INFERRED `REFERENCES_PROPERTY` 边集合、折叠视图（成员归属重定向 + implementation-detail 标记）、unresolved/AMBIGUOUS 登记。
- 表达力裁定记录：每框架一条「可表达/不可表达/需新规则种类」裁定，落 `ai-dev/design/nop-code/platform-semantics-design.md` §四.1 表格更新（或在 `ai-dev/analysis/` 记录并回灌 design）；不可表达形状按设计映射 unresolved，不得硬编码兜底。
- 引擎最小扩展（若裁定需要）：仅限设计 §4.1 预案的规则种类扩展（如 stringPropPath 新增注解属性值 context 形态 `annotation`），xdef + 引擎 + focused tests 一体交付；C# partial 的同名合并若裁定为新规则种类则同路径，否则记录为能力边界并演示 unresolved 路径。

## Non-Goals

- 不实现重构执行（N10.4）。
- 不引入任何外部框架依赖（fixture 为手写字符串）。
- 不做语言解析器增强（C# partial 的 AST 层合并不在本计划）。
- 不改动 plan 37/38 已收口的生产行为（引擎扩展向后兼容：现有测试全绿为准）。

## Scope

### In Scope

- `nop-code-core` 测试：六框架三件套矩阵（配置 + fixture + 断言）。
- 引擎/xdef 最小扩展（仅当裁定需要，含 focused tests 与向后兼容证明）。
- 表达力裁定记录（design §四.1 更新 + 必要时 `ai-dev/analysis/` 详档）。
- C# 跨语言验证：csharp fixture 经 csharp adapter 分析 + 规则消费断言。
- roadmap N10.3 勾选（coordinator）、daily log、closure audit。

### Out Of Scope

- nop-refactor 执行、查询期归一、全仓自索引、平台基线模型扩展（N10.2 已定稿不动）。

## Execution Plan

### Phase 1 - 六框架三件套矩阵

Status: completed
Targets: `nop-code-core` 测试（`io.nop.code.core.semantics.matrix`）

- Item Types: `Feature`

- [x] R1 修订：矩阵骨架——Java 五场景共享驱动 = CodeSemanticsModel 配置 + 手建 SymbolTable/CodeSymbol + 原始 sourceCode 字符串（无解析器、无 adapter）；断言四面统一。
- [x] Lombok：配置 = java-bean propertyMapping；fixture = **已落盘** accessor 的 POJO（可归一）+ **未落盘**（仅字段无 accessor，Lombok @Data 形态）边界 case。断言：落盘形态归一生效；未落盘形态不产出 PROPERTY 符号且按裁定登记（表达力边界：AST 增广属新规则种类，本矩阵裁定为 not-modeled → unresolved/登记）。
- [x] MyBatis Generator：配置 = classFold `Xxx extends XxxBase`（subclassPattern `{base}`、baseNamePattern `{base}Base`——R1 核实后缀形态受支持；guard 双 false（MBG 生成物非 `_gen` 目录、无源模型 glob）→ 折叠按命名佐证进行，**断言 `classesFolded > 0` 防配置失真**，guard 降级权衡记入 §4.1 裁定）。XML `property="..."` 子场景**钉死为 unresolved-only**（引擎无 XML 属性产边形状——R1 Major-3），并差异化于 plan 37 的 glob-unresolved 覆盖：断言框架专用配置（MBG 上下文 role）+ mapper fixture 路径 + unresolved 消息内容含 MBG role；另加 Java mapper 侧 call 上下文产边子场景（真产边路径）。
- [x] JPA/Hibernate：裁定 = 注解属性值形状不可表达，fixture 如实断言 unresolved 登记（无产边）；§4.1 裁定 = 需新规则种类（`annotation` context 预案）。
- [x] MapStruct：同 JPA 决策点；冲突消解断言**不得断言置信度步**（引擎实现 = 特异性→装载序，R1 Minor-7）。
- [x] protobuf/gRPC：propertyMapping builder accessor 归一（`setXxx` 于 Builder 形态类）；`XxxGrpc` 外壳**预裁定 = 不可表达**（R1 核实：classFold 依赖 superClassName，外壳类不 extends 内部类型）→ 能力边界登记 + unresolved 演示。
- [x] R1 修订：C# 场景落位 `nop-code-lang-csharp` 测试（新测试类，`@EnabledIf(TreeSitterNativeAvailableCondition)` 场景下**不可用时报 fail/显式记录**，不允许静默 skip 计绿）。具体期望（R1 核实 csharp analyzer 无 partial 处理）：两段同名 partial → 两个同 QN CLASS 符号（先核 SymbolTable 同 QN 行为再定断言）；无折叠（无 superClassName）→ 能力边界裁定 + 登记断言；跨语言复用面 = csharp fixture 上 propertyMapping 归一（若有 accessor 形态）可复用断言。

Exit Criteria:

- [x] 六框架三件套测试全绿，每框架至少覆盖断言四面之一并如实断言（不得为绿而弱化）
- [x] 每框架表达力裁定初稿落 Matrix 测试注释 + 汇总表（Phase 2 定稿）
- [x] 既有测试无回归（core semantics 包全绿）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 表达力裁定与规则种类扩展决策

Status: completed
Targets: `ai-dev/design/nop-code/platform-semantics-design.md` §四.1、`ai-dev/analysis/2026-12/`（如需详档）、引擎/xdef（如裁定扩展）

- Item Types: `Decision` + `Feature`（仅当裁定扩展）

- [x] 汇总六框架裁定：可表达（现有形状）/ 需新规则种类（设计 §4.1 预案：模型层扩展，非 per-framework 硬编码）/ 能力边界（unresolved 承载）。
- [x] 若裁定需要扩展（预期：JPA/MapStruct 注解属性值 context、C# partial 同名合并至少其一）：实施最小 xdef + 引擎扩展 + focused tests + 向后兼容证明（plan 37/38 全部测试复跑绿）；若裁定为能力边界：design §四.1 表格登记 + unresolved 演示断言即闭环。
- [x] design §四.1 表格与裁定记录定稿。
- [x] roadmap N10.3 勾选（coordinator，audit APPROVED 后执行）。

Exit Criteria:

- [x] 六框架裁定记录定稿且与测试行为一致（无"文档说可表达、测试说不可表达"漂移）
- [x] 扩展路径（若走）：xdef+引擎+tests+向后兼容证明齐全；能力边界路径（若走）：unresolved 断言在档
- [x] design 更新 + doc-links --strict 0
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 收口验证

Status: completed
Targets: 全矩阵回归、closure audit

- Item Types: `Proof`

- [x] 全矩阵 + plan 37/38 全部既有测试复跑绿（引擎扩展向后兼容证明）
- [x] `scan-hollow-implementations --module nop-code/nop-code-core --severity high` 退出码 0
- [x] 独立 closure audit APPROVED；`check-plan-checklist --strict` 退出码 0
- [x] roadmap N10.3 → done（coordinator，audit APPROVED 后执行）

Exit Criteria:

- [x] 回归全绿证据在档
- [x] 独立 audit APPROVED + evidence 写入 Closure（R-audit 条件性通过 → 无条件 APPROVED）
- [x] 工具退出码 0

## Closure Gates

- [x] 六框架三件套全落地且测试真实断言（非恒真）
- [x] 表达力裁定记录定稿并与测试行为一致；无 per-framework 硬编码兜底
- [x] 引擎扩展（若走）向后兼容证明（37/38 既有测试全绿）
- [x] owner docs 同步（design §四.1）
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
- [x] Anti-Hollow：矩阵断言真实消费引擎产出；扫描 0
- [x] `check-plan-checklist --strict` 退出码 0

## Deferred But Adjudicated

### 未落盘生成变体的 AST 增广（Lombok 形态）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属新规则种类（AST 层增广），roadmap 仅要求边界裁定；引擎按字面 AST 工作，未落盘 accessor 无从归一——裁定记录 + 登记面即契约闭环
- Successor Required: `no`
- Successor Path: 设计 §4.1 新规则种类预案承载

## Non-Blocking Follow-ups

- gRPC 外壳折叠的 ownerModel 对应物（proto 源文件 glob）细化

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan39（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan39
- Evidence:
  - Round-1 六门逐条 PASS：矩阵 6/6（Lombok 边界/MBG 后缀折叠+XML unresolved-only 差异化+Java mapper 真产边/JPA unresolved/MapStruct 装载序消断言/gRPC builder 归一+外壳边界）、csharp 2/2（归一跨语言复用 + partial 能力边界 + @EnabledIf 显式跳过）、semantics 包 26/26（plan-37 折叠测试完好）、hollow 0、裁定表与测试行为零漂移、Deferred 两项为能力边界非 in-scope 缺陷。
  - Round-2 条件性通过：预勾选的 roadmap/audit 框修正 → Round-3 无条件 APPROVED（fresh 复读确认文档状态一致、代码无漂移：生产改动仅 `CodeSemanticsEngine.resolveClassSymbol` classFold 基类解析 + 两个新测试类）。
  - 引擎修订记录：classFold 基类解析走 `resolveClassSymbol`（包上下文/QN/简名回退——FQN 形态 superClassName 此前不折叠），由 MBG 后缀折叠测试覆盖。
  - 工具证据：check-plan-checklist --strict 0；hollow 0（76 files）；doc-links --strict 0。
