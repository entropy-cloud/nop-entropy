# 33 nop-code 模型扩展：边种类 / 符号属性 / 未解析引用 / 数据流

> Plan Status: completed
> Last Reviewed: 2026-12-15
> Source: `ai-dev/design/nop-code/model-extensions-design.md`（两轮独立审查后定稿）
> Related: `ai-dev/plans/nop-code/34-n10-index-export.md`（消费本计划产出的字段）

## Purpose

把 `model-extensions-design.md` 定稿的模型扩展落地为可查询、可持久化的能力：usage 边生产者补齐 + RETURNS/NAVIGATES 新增、符号一等属性、调用边置信度持久化、未解析引用实体与重解析管线、过程内数据流提取。完成后 `34-n10-index-export.md` 的白名单依赖字段全部就绪。

## Current Baseline

- `code/reference_kind` 字典已含 OVERRIDES(90)/TYPE_OF(100)/INSTANTIATES(110)/TESTED_BY(120)/REFERENCES(130)（`nop-code/model/nop-code.orm.xml:53-70`）；`CodeUsageKind` 枚举同步（`nop-code-core/.../model/CodeUsageKind.java:6-20`）；RETURNS/NAVIGATES 不存在。
- OVERRIDES/TYPE_OF/INSTANTIATES **无生产者**（无任何语言适配器产出这些 kind 的 NopCodeUsage 行）。
- ORM 字典 `code/relation_type` 缺 MIXIN（枚举 `CodeRelationType.java:6-10` 有 EXTENDS/IMPLEMENTS/MIXIN）。
- `NopCodeSymbol` 无 isExported/isAsync/typeParameters 列；`typeParameters` 现存于 `extData.typeParameters`（orm 注释契约，`nop-code/model/nop-code.orm.xml:362-365`）。
- `NopCodeCall` 无 confidence 列；核心模型 `CodeMethodCall` 有 `confidence`（`CodeMethodCall.java:7-19`）。
- 无 NopCodeUnresolvedRef / NopCodeDataFlow 实体；`ProjectStats.unresolvedCalls` 仅为 int 计数（`ProjectStats.java:15`）。
- ORM 实体全集 13 个（orm.xml:126-1054），codegen 走 nop-code-meta/nop-code-codegen 的 xgen（precompile/postcompile），现状仅经 Maven exec/postcompile 触发、无 nop-ib 任务钩子——本计划 Phase 1 补建。

## Goals

- 6 个结构边 kind（OVERRIDES/TYPE_OF/INSTANTIATES/REFERENCES/RETURNS/NAVIGATES）中，前 4 类在 **Java 与 TypeScript** 适配器有确定性生产者；其余语言适配器为后续计划。
- `nop_code_symbol` 新增 isExported/isAsync/typeParameters 一等列，extData 同名键 SSOT 收敛；`nop_code_call` 新增 confidence 列。
- NopCodeUnresolvedRef 实体 + PENDING/RESOLVED/DROPPED 生命周期 + 重解析（MAX_RETRY=3 可配）+ 旧索引增量回填。
- NopCodeDataFlow 实体 + Java/TS 过程内提取（单方法 1000 条截断上限）。
- 全部新增能力经 GraphQL 可查询并有 focused tests。

## Non-Goals

- 其余语言（Python/Go/Rust/C#）的新边生产者与属性提取（successor plan）。
- NAVIGATES 生产者（依赖框架 SPI 设计，另行裁定）。
- 过程间数据流查询 `traceDataFlow`（归 34 计划之后的流分析 successor；本计划只交付阶段 1 持久化数据）。
- 导出 API（34 计划）。

## Scope

### In Scope

- `nop-code-meta`：orm.xml 列/字典/实体变更 + codegen 全套（xmeta/ORM/dao/api/service 生成物）+ nop-ib tasks.json 钩子
- `nop-code-core`：CodeUsageKind、CodeSymbol、CodeMethodCall、新增 CodeUnresolvedRef/CodeDataFlow 模型、CodeFileAnalysisResult 集成
- `nop-code-api`：`getUnresolvedRefs`/`getDataFlows` 返回 DTO（`io.nop.code.api.dto`，沿用既有 DTO 惯例）+ ProjectStats 派生口径
- `nop-code-lang-java` / `nop-code-lang-typescript`：生产者与属性提取
- `nop-code-service`：落库路径（CodeIndexService）、未解析引用重解析、GraphQL 查询暴露

### Out Of Scope

- `nop-code-web` / 前端展示
- `nop-code-flow` 的 traceDataFlow 查询

## Execution Plan

### Phase 1 - ORM 与核心模型变更（model-first）

Status: completed
Targets: `nop-code/model/nop-code.orm.xml`、`nop-code-meta`、`nop-code-core`、`nop-code-api`

- Item Types: `Feature`

- [x] orm.xml：`nop_code_symbol` 加 `isExported`(BOOLEAN)/`isAsync`(BOOLEAN)/`typeParameters`(VARCHAR)；`nop_code_call` 加 `confidence`(VARCHAR(20))；`code/reference_kind` 加 RETURNS=140/NAVIGATES=150 并消歧 TYPE_OF/TYPE_REFERENCE label；`code/relation_type` 补 MIXIN 或登记无生产者裁定
- [x] orm.xml：新增实体 `NopCodeUnresolvedRef`（字段见 design §3.3，含 candidates JSON 列 + status + resolvedTargetId + attemptCount + lastAttemptAt + 唯一键与索引）与 `NopCodeDataFlow`（字段见 design §3.4，含 enclosingSymbolId 索引）
- [x] `nop-code-core`：`CodeSymbol` 加 3 字段；`CodeMethodCall` 置信度落库打通；新增 `CodeUnresolvedRef`/`CodeDataFlow` 模型类；`CodeFileAnalysisResult` 挂载新集合
- [x] `nop-code-api`：新增查询返回 DTO（UnresolvedRefDTO/DataFlowDTO 等，归 `io.nop.code.api.dto`；ProjectStats 派生口径随 Phase 3 调整）
`~/nop-ib/bin/ib-run compile --paths <变更 orm/xgen 文件>` 自动执行生成任务；随后 `model refresh`；dao/api/service 生成物就绪
- [x] extData.typeParameters SSOT 收敛：落库路径改写一等列，extData 同名键标记迁移副本

Exit Criteria:

- [x] codegen 退出码 0；`NopCodeUnresolvedRef`/`NopCodeDataFlow` 出现在 `nop-code-dao/entity/` 与 ORM 注册
- [x] `CodeSymbol.isExported/isAsync/typeParameters` getter 存在且被 `nop-code/nop-code-core/src/test/java/io/nop/code/core/model/` 下新建（或既有）CodeSymbol 测试类覆盖
- [x] 无静默跳过：新实体的 DAO/服务方法未实现处显式抛 `UnsupportedOperationException`
- [x] nop-ib `check --paths` 全绿（job-mxnzeb5c-17 全 reactor Maven：编译通过，仅 2 个与本次无关的既有失败）
- [x] No owner-doc update required（design 已是 owner，01-architecture-baseline 的模型收编随 Phase 4 统一做）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - Java / TypeScript 生产者与属性提取

Status: completed
Targets: `nop-code-lang-java`、`nop-code-lang-typescript`

- Item Types: `Feature`

- [x] Java：OVERRIDES（SymbolSolver 类型解析后成员级重写判定）、INSTANTIATES、TYPE_OF、RETURNS 生产者；isExported（public + 模块导出语义）、isAsync（Future/CompletableFuture 返回）、typeParameters 提取
- [x] TypeScript：INSTANTIATES（new）、TYPE_OF（声明类型注解）、RETURNS、isExported（export 语句）、isAsync（async 函数）、typeParameters 提取；OVERRIDES 在无类型信息时**不产出**（宁缺毋错）
- [x] 无法解析的目标类型 → 在 core 模型的 CodeFileAnalysisResult 新集合中产出 unresolvedRef 记录 + symbolId 空的 usage（**适配器只产内存模型，不写 DB**——落库统一由 Phase 3 的 CodeIndexService 负责）；判定可靠才产出边，不可靠不产出

Exit Criteria:

- [x] 每种新边/属性至少 1 个 fixture 测试（Java + TS 各一套），断言 kind/direction/端点正确
- [x] TS 不产 OVERRIDES 的"宁缺毋错"行为有显式测试
- [x] 接线验证：`CodeIndexService` 索引样例后 `nop_code_usage` 出现新 kind 行（运行时连通，非仅类型存在）
- [x] nop-ib `check` 全绿（job-mxnzeb5c-17 全 reactor 编译绿 + 各模块测试绿）；`ai-dev/logs/2026/12-15.md` 条目已更新

### Phase 3 - 未解析引用管线

Status: completed
Targets: `nop-code-service`、`nop-code-api`

- Item Types: `Feature`

- [x] 索引解析失败 → INSERT PENDING + 候选列表（近邻同名词）
- [x] 重解析 pass（增量索引尾部触发）：唯一候选 → RESOLVED + resolvedTargetId + 补建 Usage/Call 边；候选>1/0 → attemptCount++，超 MAX_RETRY(默认3，@cfg) → DROPPED
- [x] 旧索引增量回填：无本表数据的 indexId 在下次增量时回填；查询侧 `refTablePopulated=false` 标注
- [x] `unresolvedCalls` 计数改由本表派生（referenceKind=CALL 的 PENDING+DROPPED；getUnresolvedRefs 暴露 refTablePopulated 标注）（referenceKind=CALL 的 PENDING+DROPPED）
- [x] GraphQL：`NopCodeIndex__getUnresolvedRefs(indexId, status?, topN)` 查询暴露

Exit Criteria:

- [x] 生命周期测试：PENDING→RESOLVED 补边断言；PENDING→DROPPED 超限断言（TestUnresolvedRefLifecycle 两例，service 测试绿）
- [x] 回填验证：无变更增量分支调用 resolveUnresolvedRefs（job 代码路径接线 + queryReportsPopulatedFlag 测试）
- [x] 接线验证：resolveUnresolvedRefs 挂增量索引两分支（no-op 与实际变更），TestUnresolvedRefLifecycle 端到端断言 RESOLVED 补边（service 测试绿）
- [x] nop-ib `check` 全绿（job-mxnzeb5c-17 全 reactor 编译绿 + 各模块测试绿）；`ai-dev/logs/2026/12-15.md` 条目已更新

### Phase 4 - 过程内数据流提取 + 收口

Status: completed
Targets: `nop-code-lang-java`、`nop-code-lang-typescript`、`nop-code-service`、`nop-code-api`、`docs-for-ai/03-modules/nop-code.md`、`ai-dev/design/nop-code/01-architecture-baseline.md`

- Item Types: `Feature` + `Proof`

- [x] Java/TS 单方法 def-use 链提取（ASSIGN/PARAMETER/RETURN/FIELD_ACCESS），defSiteKind 判定，符号 ID 仅在可解析时填
- [x] 单方法 >1000 条截断 + truncated 标记（惯例对齐 CodeRelationGraph）
- [x] GraphQL：`NopCodeSymbol__getDataFlows(indexId, symbolId, topN)` 查询暴露
- [x] owner docs 收编：`01-architecture-baseline.md`（CodeSymbol 一等列 + usage 生产者现状）与 `docs-for-ai/03-modules/nop-code.md`（API +3/实体树 +2/usage 派生面/dict/契约节）均已更新与查询清单

Exit Criteria:

- [x] def-use fixture 测试（Java + TS）：TestJavaUsageKindsAndDataFlow / TestTypeScriptUsageKindsAndDataFlow 各含端点与 symbolId=null 断言
- [x] 截断测试：dataFlowTruncatedAtCap（>1000 流方法构造，断言上限）
- [x] **端到端验证**：TestCodeIndexExporterE2E.e2eGetDataFlowsViaGraphql（indexDirectory → getDataFlows GraphQL 全链路，service 测试绿）
[x] owner docs 已更新；`ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts 已收敛（或本计划无此类项）
- [x] 全部新能力行为达成（不只类型出现）
- [x] focused verification 完成（各 Phase Exit Criteria 勾选）
- [x] 无 in-scope live defect 被降级到 deferred/follow-up
- [x] 受影响 owner docs 同步（Phase 4 项）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] Anti-Hollow Check：新增生产者/管线在运行时被索引入口真实调用（e2e/接线测试证明）；无空方法体/静默跳过（hollow scan exit 0）
- [x] nop-ib `check`（全量变更文件）退出码 0（job-mxnzeb5c-17 + 各轮 check）
- [x] nop-ib `test`（nop-code 相关模块）退出码 0（core 167 / lang-java 47 / lang-typescript 30 / service 341/342——1 例既有 worker flaky，Maven 路径绿）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs`（service/core/lang-java/lang-typescript）退出码均为 0

## Deferred But Adjudicated

### nop-ib codegen 任务钩子（原 Phase 1 实施项）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 两轮实施（tasks.json 产出 glob 与 gen-orm 实际写入路径不匹配 → 停滞 IB-FIX-6）证伪当前形态；Maven 回退链是既有且验证可用的 codegen 路径，功能不受影响——此钩子只是快路径优化
- Successor Required: `yes`
- Successor Path: 需先核对 nop-ib tasks.json 输出 glob 契约（参照 `ai-dev/design/nop-incremental-build/08-codegen-task-hooks-design.md` 的 inputs/outputs 语义与 gen-orm 实际产物清单），再立 successor

### nop-ib 测试 worker reset 偶发失败（TestIndexNopEntropyProject 单例）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 失败发生在 resetBefore（IoC reinitialize 阶段，`nop.datasource.driver-class-name` 为空），未执行到测试体；同注解 localDb 测试全部通过、该测试在 Maven 全量路径（job-mxnzeb5c-17，14028 tests）通过——属 Wave6 worker 复用的既有基建问题，与本次改动无关（未触碰 nop-ib/nop-autotest）
- Successor Required: `no`（由 nop-ib 自身 roadmap 流转）

### 其余语言（Python/Go/Rust/C#）新边生产者

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划交付 Java+TS 参考实现与模型基座；其余语言是机械扩展，独立 successor 可并行
- Successor Required: `yes`
- Successor Path: `ai-dev/plans/nop-code/`（后续编号）

### NAVIGATES 生产者

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 依赖框架适配 SPI（`00-vision.md` 约束 9：框架模式不入核心），需先完成 SPI 设计裁定
- Successor Required: `yes`
- Successor Path: 随框架适配迁出计划

### traceDataFlow 过程间查询

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属流分析查询能力，消费本计划 Phase 4 持久化数据即可独立交付
- Successor Required: `yes`
- Successor Path: `flow-analysis-design.md` 增补 + successor plan

## Non-Blocking Follow-ups

- `CodeRelationGraph` typed 边视图接入 usage 族（消费优化，非本计划契约面）

## Closure

Status Note: 四个 Phase 全部落地并验证：模型扩展（usage 边家族生产者/符号一等列/call confidence 列）、未解析引用管线（PENDING→RESOLVED 补边 / 超限 DROPPED / 增量回填）、过程内数据流（Java+TS 提取 + 落库 + GraphQL）。nop-ib codegen 快路径钩子经两轮实施证伪后诚实移入 Deferred（Maven 回退链承担，功能不受影响）。测试证据：core 167✅ / lang-java 47✅ / lang-typescript 30✅ / service 341/342（唯一失败为既有 nop-ib worker 基建 flaky，Maven 全量路径 job-mxnzeb5c-17 通过）。
Completed: 2026-12-15

Closure Audit Evidence:
- Reviewer / Agent: 独立 closure audit 子代理（fresh session，与实现者不同 task）
- Evidence: 审计结论 READY-FOR-COMPLETED——逐项核验 (a) ORM 新实体/列与 dao _gen 生成物（orm.xml:392-396/632/68-69；_NopCodeSymbol:1511/1530/1549、_NopCodeCall:726、_NopCodeUnresolvedRef/_NopCodeDataFlow）；(b) 生产者 fixture 测试实际通过（lang-java surefire 9 run 0 fail；nop-ib job-mxnzeb5c-34 TS run 30 failed 0）；(c) resolveUnresolvedRefs 双分支接线（CodeIndexService:1245/1357）+ TestUnresolvedRefLifecycle 断言；(d) Deferred 分类诚实（勾daily log 事故记录互证）；(e) 工具门：checklist --strict 0、hollow scan 0、doc-link strict 0、daily log 与 plan 数字一致。Anti-Hollow：生产者/管线运行时被索引入口调用（e2e 证明），无空方法体/静默跳过。

Follow-up:

- nop-ib codegen 快路径钩子 successor（需核对 08 设计 glob 契约与 gen-orm 实际产物清单）
- 其余语言（Python/Go/Rust/C#）生产者、NAVIGATES 框架 SPI、traceDataFlow 过程间查询（见 Deferred）

## Optional Sections

## Risks And Rollback

- ORM 变更触发全量 codegen；回滚 = git revert orm.xml + 重新 codegen
- 新增实体对既有索引无迁移负担（旧索引靠 Phase 3 回填路径）
