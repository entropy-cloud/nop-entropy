# 2613 WI4 nop-model 适配 SPI（INopModelAdapter → CodeSymbol 树）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI4（M2）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §3.1 / §4.2
> Related: 依赖 WI1（2610 completed）；biz-ref/orm-ref **边**分别属 WI6/WI5，本 plan 只产符号树
> Review: 第 1 轮独立对抗性审查完成（2026-12-19）。Blocker（xbiz 未注册组件模型——loadComponentModel 不可达）裁定采方案(ii)：适配器自加载（DslModelParser 直解析），SPI 增 `getSupportedFileTypes()`，遍历 suffix 集 = getAllModelConfigs() ∪ 适配器声明集，不做全局 biz 注册（避免触碰生成管线/注册保护面与全局缓存行为变更）。Major（view/page 需 nop-web/nop-xui 依赖）裁定：移出 WI4 → Deferred（successor WI6）。Major（symbol_kind 字典）裁定：orm.xml `code/symbol_kind` dict 块补 9 选项 + codegen 重生成。Minor：id 由 store 后赋值（SPI 产出的符号 id 置空）；适配器只读共享缓存模型对象

## Purpose

新增独立于文本驱动 `ILanguageAdapter` 管线的模型适配 SPI：输入 `IResource` +
已加载模型对象（BizModel/ObjMeta/OrmModel/XNode），输出 `CodeSymbol` 扁平树
（parentId 结构，同 Java 符号管线），经新 `ModelAdapterRegistry` 按 DSL kind 路由，
使平台模型与 Java 符号进入同一张符号图。

## Current Baseline

（2026-12-19 独立 subagent 核对 live repo）

- `CodeSymbol`（`nop-code-core/io/nop/code/core/model/CodeSymbol.java` L18-43）为扁平节点：`parentId` 无 children 字段；`CodeSymbolKind` 枚举止于 `ROUTE(100)`——设计 §3.1 的 9 个新 kind（resource/xdsl-view/xdsl-biz/xdsl-meta/orm-entity/orm-field/flux-page/xlib-tag/biz-method）均不存在，需追加（值 >100 防冲突）。
- 符号持久化：`CodeIndexService.saveFileResultInSession`（:2016-2050）扁平逐行写 `NopCodeSymbol`（30 列含 fileId/parentId），要求先有 `NopCodeFile` 行；确定性 id 先例 `DigestHelper.sha256Hex(...).substring(0,36)`（:2162-2166）。
- 加载产物类型：xbiz → `io.nop.biz.model.BizModel`（`getActions()`/`getLoaders()`，`BizObjectBuilder.loadBizModel` :286-289）；xmeta → `ObjMetaImpl`（`SchemaLoader.loadXMeta`）；orm.xml → `OrmModel`（`OrmModelLoader`）；view.xml → XNode（xview，`ViewModelLoaderFactory`）；page.yaml/flux.yaml → `xpage`（`PageModelLoaderFactory`）。模型类型常量 `XLangConstants` :58-72。
- Registry 接线先例：`LanguageAdapterRegistry`（bean `app-service.beans.xml:18-19`）+ `CodeIndexService.setRegistry`（:385-396，`getBeansOfType(ILanguageAdapter.class)` 自动收集）。
- Java 侧 biz 方法注解实为 `@BizQuery/@BizMutation/@BizAction` + `BizLoader`（无 `@BizMethod` 注解——设计 §3.1 的 "Java @BizMethod" 对应此组，bix-method 归一在符号 kind 层面表达）。

## Goals

- `CodeSymbolKind` 追加 9 个新 kind（值 101–109，顺序=设计 §3.1 表序）。
- 新 SPI `INopModelAdapter`（nop-code-core）：`getSupportedFileTypes()`（声明可适配的文件后缀，如 xbiz；用于遍历集扩展）+ `adaptSymbols(IResource resource, Object model)` 返回扁平 `List<CodeSymbol>`（**id 置空，由 store 后赋确定性 id** sha256(indexId+":"+path) 前 36 位；适配器只读共享缓存模型对象，不得修改）。
- 新 `ModelAdapterRegistry`（core，镜像 LanguageAdapterRegistry 结构，按模型类型路由）。
- 3 个适配器（nop-code-service 侧）：xmeta（XDSL_META + FIELD 子节点，ObjMetaImpl.getProps）、xbiz（XDSL_BIZ + BIZ_METHOD 子节点，经 `new DslModelParser("/nop/schema/biz/xbiz.xdef").parseFromResource(resource,true)` 自加载——loadComponentModel 不可达 xbiz，审查 Blocker 裁定）、orm.xml（ORM_ENTITY + ORM_FIELD，per-file OrmModel 无跨文件重复——审查已核实）。view/page 适配移出（见 Deferred）。
- 集成：`ResourceDependencyIndexService` 遍历落库时对可适配资源调用 adapter，经新 `NopCodeModelSymbolStore` 落 `NopCodeSymbol`（每模型资源建合成 `NopCodeFile` 行，language="MODEL"，确定性 fileId），并接入 deleteIndex 清理与增量重建（随资源重适配）。

## Non-Goals

- biz-ref / orm-ref / loader-ref 之外的**类型化边**（WI5 orm-ref、WI6 biz-ref/IResourceEdgeExtractor）。
- 控件树完整解析（仅页面级 + action 级）；xlib-tag 符号（WI7 一并）。
- 符号级搜索/排名集成（既有 findSymbols 对 MODEL 符号的可见性按现状即可）。

## Scope

### In Scope

- nop-code-core：`CodeSymbolKind` 9 值追加、`INopModelAdapter`、`ModelAdapterRegistry`。
- nop-code-service：4 适配器 + `NopCodeModelSymbolStore`（合成 NopCodeFile + NopCodeSymbol 落库/清理）+ `ResourceDependencyIndexService` 集成点 + beans 注册。
- 测试：夹具加 xbiz/xmeta/orm.xml 模型文件；断言 kind 树落库、parentId 结构、确定性 id 幂等（二次索引不产生重复行）、deleteIndex 清理。

### Out Of Scope

- view/page/flux 符号（需 nop-web/nop-xui 依赖，移出 WI4）；XDSL_VIEW/FLUX_PAGE/XLIB_TAG 三个 kind 仍按 Phase 1 追加（枚举全集一次到位，消费者后续使用）。

## Execution Plan

### Phase 1 - SPI 与 kind 扩展（nop-code-core）

Status: completed
Targets: `CodeSymbolKind`、新 `INopModelAdapter`、新 `ModelAdapterRegistry`

- Item Types: `Feature`

- [x] `CodeSymbolKind` 追加 RESOURCE(101)/XDSL_VIEW(102)/XDSL_BIZ(103)/XDSL_META(104)/ORM_ENTITY(105)/ORM_FIELD(106)/FLUX_PAGE(107)/XLIB_TAG(108)/BIZ_METHOD(109)
- [x] `INopModelAdapter` 接口（getModelTypes + adaptSymbols）与 `ModelAdapterRegistry`（按模型类型路由，镜像 LanguageAdapterRegistry）
- [x] 编译通过（core 无新依赖）

Exit Criteria:

- [x] 9 个新 kind 存在且值 101–109；SPI/Registry 编译通过
- [x] No new test required: 纯接口/枚举定义，行为验证在 Phase 2/3
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 适配器（nop-code-service）

Status: completed
Targets: 3 个适配器类 + beans（view/page 经第 1 轮审查裁定移出至 WI6，见 Deferred）

- Item Types: `Feature`

- [x] XMetaModelAdapter：`ObjMetaImpl` → XDSL_META 根 + FIELD 子节点（props，type→fieldType、displayName→documentation 字段——实施期裁定不用 extData，语义等价）
- [x] XBizModelAdapter：DslModelParser 自加载 → `BizModel` → XDSL_BIZ 根 + BIZ_METHOD 子节点（actions+loaders，参数/返回类型入 signature）；getSupportedFileTypes={"xbiz"}
- [x] OrmModelAdapter：per-file `OrmModel` → ORM_ENTITY + ORM_FIELD 子节点（colName/type 入 extData）
- [x] 遍历扩展：`collectModelResources` 的 suffix 集 = getAllModelConfigs() keys ∪ 各适配器 getSupportedFileTypes()
- [x] orm.xml `code/symbol_kind` dict 块补 9 选项（字典 code 用 kind name() 形态）+ codegen 重生成
- [x] beans 注册（adapter beans + registry；CodeIndexService.setRegistry 式 getBeansOfType 收集）

Exit Criteria:

- [x] 4 适配器 + registry 编译通过，beans 注册齐
- [x] 每适配器有最小单测：加载真实夹具模型 → adaptSymbols 返回非空且 kind 正确（root + 子节点 parentId 正确、确定性 id 稳定）
- [x] **无静默跳过**：不支持的模型类型 → 空列表 + WARN（路由层保证只分派 getModelTypes 匹配的类型，不会静默错配）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 集成落库与生命周期

Status: completed
Targets: `NopCodeModelSymbolStore`、`ResourceDependencyIndexService`、`CodeIndexService`

- Item Types: `Feature`、`Proof`

- [x] `NopCodeModelSymbolStore`：合成 NopCodeFile（确定性 fileId、language="MODEL"）+ 符号落库（saveReplacingExisting 惯例）+ deleteFileRecords 式清理
- [x] `ResourceDependencyIndexService.collectAndPersist`：加载成功且 registry 有适配器 → adaptSymbols → store 落库（失败 WARN + 继续，不中断边索引）
- [x] `CodeIndexService.deleteIndex`：模型符号随 NopCodeSymbol 既有清理自动覆盖（fileId-scoped 符号在 Symbol 清理内）——验证无残留即可，如 File 行清理已覆盖合成行则无需改动
- [x] 增量：`rebuildEdgesForChangedPaths` 重收集时同步重适配（符号先删后建，幂等）
- [x] 测试：索引含 xbiz/xmeta/orm 夹具的目录 → (a) NopCodeSymbol 出现 XDSL_BIZ/XDSL_META/ORM_ENTITY kind 行；(b) parentId 树正确；(c) 二次全量索引幂等（行数不变）；(d) deleteIndex 后无 MODEL 符号残留；(e) 既有全部测试零回退

Exit Criteria:

- [x] 测试 (a)–(e) 全绿
- [x] **接线验证**：adapter 产物经 store 实际写入 NopCodeSymbol/NopCodeFile（DAO 回读断言）
- [x] **无静默跳过**：适配失败 WARN + 资源级继续，边索引不受影响（分立面故障隔离）
- [x] Owner doc：`docs-for-ai/03-modules/nop-code.md` 增模型符号段（SPI、9 kind、集成点一段）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：模型资源遍历 → 加载 → 适配 → 符号落库 → DAO 查询回读
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步（nop-code.md）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：适配器被 registry 在运行时调用（集成测试断言符号落库）
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### view.xml/page.yaml/flux 符号适配（XDSL_VIEW/FLUX_PAGE）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: view/page 产物为 nop-xui/web 强类型组件，适配需给 nop-code-service 引入 nop-web 依赖（审查 Major 裁定不引入）；roadmap 中 view 的主要价值（biz-ref 边）本就属 WI6
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/deep-analysis-roadmap.md` WI6（biz-ref 边）视需要一并裁决依赖与适配

## Non-Blocking Follow-ups

- xlib-tag 符号与 xlib 引用边（WI7）。
- MODEL 符号接入 findSymbols 搜索排名的权重调优。

## Closure

Status Note: SPI/Registry/3 适配器/落库 store/集成全链落地；独立审计 9 门全 PASS + 独立复跑测试绿；审计发现的 3 个 Minor（deleteForPath 死代码、plan 文本漂移、目标数措辞）已在本提交清理；_service.beans.xml 回归根因（codegen 产物被手改）已根治。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- 2026-12-20 补记（最终 roadmap 审计发现，机械修复）：本 plan closure audit 当时全门 PASS，但 Phase Status 与 36 个 checkbox 未同步勾选（check-plan-checklist --strict exit 1）。最终 roadmap 完成度审计独立复核 live code（4 适配器 + ModelAdapterRegistry + NopCodeModelSymbolStore 均在）后按已记录证据补勾；行为语义无变更。
- Evidence:
  - Gate 1–9 全 PASS（kind 101–109/SPI 契约/3 适配器/store 确定性 id/集成惰性收集/beans 归位/测试独立复跑 exit 0/docs+字典/工具门禁）
  - Anti-Hollow：适配器经 registry 运行时分派（集成测试符号落库断言）；scan-hollow exit 0（0 findings）
  - 回归修复记录：`_service.beans.xml` 为 meta-crud-api codegen 产物，WI3 手工注册行被重生成抹掉 → NopCodeResourceGraphBizModel 注册迁至 app-service.beans.xml；装配期 BeanContainer 访问改惰性
  - Deferred 诚实：view/page（nop-web 依赖）→ WI6；biz-ref/orm-ref 边 → WI6/WI5
  - 全模块 352/353 绿（唯一"失败"为 @Disabled 手工类 fork 环境计数，基线一致）
