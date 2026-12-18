# 2614 WI5 ORM 实体字段级血缘（xbiz schema → orm-ref 边）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI5（M2）；Owner design: `nop-code/design/deep-nop-analysis-design.md` §4.2 末条（orm-ref 边，slot 级 entity.field）
> Related: 依赖 WI4（2613）；`IResourceEdgeExtractor` 通用 SPI 属 WI6，本 plan 用 service 级专用提取器
> Baseline: 2026-12-19 独立 subagent 核对（关键事实均 file:line 已验）
> Review: 第 1 轮独立对抗性审查完成（2026-12-19），全部技术前提核实；F1（增量失效盲区）/F2（字典值漂移）为强制修订，F3–F5 段落化，已全部吸收

## Purpose

从 xbiz 的 action/loader `return.schema`（含 arg schema）提取对 ORM 实体字段的
引用事实，落为 `ORM_REF` 边（slot 级 `entity.field`），支撑字段全息卡与后续
跨层影响分析。

## Current Baseline

- **BizLoaderModel 无 schema/bind/entity 字段**（`_BizLoaderModel.java` 全 getter 核实：args/argsNormalizer/auth/cache/name/return/source）——实体关联仅经 `return.getSchema()`（`_BizReturnModel.java:93`）与 arg schema；schema→实体机制是 `bizObjName`（`IObjPropMeta.getBizObjName/getItemBizObjName/getRefBizObjName` :135-155；跨对象写法 `<schema bizObjName="NopDatavDashboard"/>` 真实示例 `_NopDatavPanel.xmeta:91`）。
- **xmeta 直接声明 `<entityName>`**（`_NopDatavPanel.xmeta:11`）——xmeta→ORM 权威映射；xbiz→ORM 需经 bizObjName→xmeta 两跳；THIS_OBJ（`GraphQLConstants.BIZ_OBJ_NAME_THIS_OBJ`）运行期替换，静态解析不可达。
- **纯 `<source>` loader 无任何静态字段信息**（真实例 `TestLoaderAuth.xbiz` 全部如此）——无事实即无边。
- `NopResourceDependency` 无 extData 列（WI1 裁定列集固定）——slot 信息只能编码进 toPath。
- WI4 现状：`XBizModelAdapter` 产出符号时 loader 节点无 schema 信息；边落库在 `ResourceDependencyIndexService.collectAndPersist`（`addEdge` 已泛化 edgeType；字典含 `ORM_REF`）。
- xmeta → orm 实体 symbol 已由 WI4 落库（ORM_ENTITY/ORM_FIELD kind），字段血缘的图谱消费面在 WI8+。

## Goals

- 新增 `OrmRefEdgeExtractor`（service 层专用提取器，非 WI6 通用 SPI）：
  - 输入 xbiz 资源 + BizModel（自加载，与 XBizModelAdapter 同径）+ 本次遍历已收集的资源路径集；
  - 提取规则：action/loader 的 `return.schema`（及 arg schema）中，`bizObjName`/`refBizObjName` 可解析到已索引 xmeta（路径以 `/{bizObjName}.xmeta` 结尾）→ 每个 prop 一条 `ORM_REF` 边：fromPath=xbiz 路径、**toPath=`目标xmeta路径#propName`**（fragment 承载 slot，参与唯一键）、deltaLayer 继承 fromPath 层归属、resolved=true；schema 级 bizObjName 解析成功但 prop 无独立 bizObjName → 仍逐 prop 记边；
  - 诚实信封：bizObjName 解析不到已索引 xmeta（含 THIS_OBJ）→ 单条 schema 级边 resolved=false（extractorId=orm-ref-unresolved），不猜；纯 `<source>` / 纯 `graphql:type` → 不产边（无静态事实）；
  - heuristic=false（schema 提取是确定性事实）。
- 集成：`collectAndPersist` 对 xbiz 分支在适配后调用 extractor，边经既有 `addEdge` 落库（复用唯一键/去重/包络）。

## Non-Goals

- 表达式/XPL 内字段访问的深解析（设计 §6 风险 1，属 WI18 补充）；跨 biz 传递闭包（字段 A→字段 B 的传递血缘，设计 §6 风险 4 明示首版不做）；`IResourceEdgeExtractor` 通用 SPI（WI6）；UI 全息卡（WI12+）。

## Scope

### In Scope

- `OrmRefEdgeExtractor` + `ResourceDependencyIndexService` 集成。
- 夹具扩展：`demo.xbiz` loader 增带 schema 的 loader（bizObjName 引用新增 `ref.xmeta`，其含 props，其中一个 prop 的 schema bizObjName 二次引用 `meta.xmeta`）；另加一个纯 `<source>` loader 与一个 THIS_OBJ schema loader 作为诚实信封断言对象。
- 测试断言：(a) 可解析 slot 边（toPath 带 #propName，resolved=true）；(b) 跨对象 prop 二次引用（meta.xmeta#xxx）；(c) THIS_OBJ → resolved=false schema 级边；(d) 纯 source loader 无边；(e) WI1–WI4 既有断言零回退。
- Owner doc：nop-code.md 增 orm-ref 血缘段（提取规则 + 诚实信封语义一段）。

### Out Of Scope

- WI6 通用边提取 SPI、view/flux biz-ref、xlib 边；ORM_FIELD 符号与 ORM_REF 边的图谱连接查询（WI8）。

## Execution Plan

### Phase 1 - 提取器 + 集成 + 测试

Status: completed
Targets: `OrmRefEdgeExtractor`、`ResourceDependencyIndexService`、夹具、`TestModelAdapterSymbols` 或新测试类

- Item Types: `Feature`

- [x] `OrmRefEdgeExtractor.extract(indexId, resource, collectedPaths)` 返回边 DTO 列表（复用 addEdge 语义：edgeType=ORM_REF、toPath fragment、resolved、extractorId）
- [x] **F1**：`rebuildEdgesForChangedPaths` 失效匹配扩展（toPath 精确命中 ∨ toPath.startsWith(changedPath+"#")）
- [x] `collectAndPersist` xbiz 分支挂接（registry 路由后、适配成功后；extractor 异常 WARN 隔离同 WI4 纪律）
- [x] 夹具扩展（ref.xmeta + demo.xbiz 三种 loader 形态）
- [x] 测试 (a)–(e) + **(f) F1 增量失效**：变更 ref.xmeta → xbiz 的 ORM_REF slot 边删除并重建（不只断言 ref 自身行）

Exit Criteria:

- [x] 测试 (a)–(e) + **(f) F1 增量失效**：变更 ref.xmeta → xbiz 的 ORM_REF slot 边删除并重建（不只断言 ref 自身行） 全绿
- [x] **接线验证**：ORM_REF 边来自 schema 解析产物（bizObjName 命中已索引 xmeta 路径），DAO 回读断言
- [x] **无静默跳过**：THIS_OBJ/不可解析 → resolved=false 边显式落库；纯 source loader 无静态事实不产边（写入测试注释，非静默）
- [x] Owner doc 更新（nop-code.md orm-ref 段）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：xbiz 遍历 → schema 解析 → ORM_REF slot 边落库 → DAO 回读
- [x] focused verification：新增断言全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：边由 schema 事实驱动（bizObjName 命中路径集）
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### THIS_OBJ 静态解析

- Classification: `watch-only residual`
- Why Not Blocking Closure: THIS_OBJ 在 GraphQL 构建期替换为运行时 thisObjName，静态解析需引入 bizObj→xmeta 位置约定（仓内无统一定义）；记 resolved=false 已诚实披露盲区
- Successor Required: `no`

## Non-Blocking Follow-ups

- arg schema 提取与 return 同构，实现时一并覆盖；若 arg 形态解析出现未预期结构则裁为 follow-up 并记录。
- **F2**：`edge-type.dict.yaml` value("60") 与 service 字面量（"LOADER_REF"/"DELTA_OVERRIDE"/"ORM_REF"）及 `_NopCodeDaoConstants` 的既有漂移统一（UI 显示回退原值，不阻塞查询面）。
- **F3**：`getReverseResourceDeps` 对 fragment toPath 的归一化匹配（strip-#fragment）在 WI8 消费面实现；本 plan owner doc 已注明。

## Closure

Status Note: ORM_REF slot 血缘全链落地（提取器/集成/F1 fragment 失效）；独立审计 6 门全 PASS + 独立复跑测试绿；无必需代码修复（2 个 observation 记入 WI8 消费面注意事项）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - Gate 1 提取器 PASS（prop 级 bizObjName 优先/深度 1/诚实信封/输出去重，行号锚定）
  - Gate 2 集成 PASS（双路径 collectedPaths 非空；F1 like 前缀失效 :144-146）
  - Gate 3 测试 PASS（audit 独立复跑 ib-run test --class exit 0，run=1 failed=0）
  - Gate 4 Docs PASS（nop-code.md :209 WI5 段；check-doc-links --strict exit 0）
  - Gate 5 工具 PASS（check-plan-checklist --strict exit 0；scan-hollow 0 findings）
  - Gate 6 Deferred 诚实 PASS（THIS_OBJ watch-only；F2/F3 follow-ups）
  - Observation（WI8 注意）：unresolved 边 toPath 存原始 bizObjName 非 VFS 路径；断言 (a) 因 xdef 解析期 bizObjName 合并行为而放宽为 #plain（测试内有注释）
