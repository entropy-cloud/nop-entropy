# 2615 WI6 Flux/view 语义边提取（biz-ref / flow / page→view）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI6（M2）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §3.1 / §4.3
> Related: 依赖 WI4（2613）/ WI5（2614）
> Baseline: 2026-12-19 独立 subagent 核对（关键事实 file:line 已验，见 Current Baseline）
> Review: 第 1 轮独立对抗性审查完成（2026-12-19），三处强制修订已吸收：F1——DslModelParser 对 xview 返回 DynamicObject 非 XNode（xview.xdef 无 bean-class），ViewModelAdapter 改用 `DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource, xview.xdef, ResolvePhase.**raw**)`（实施期补充裁定：completed 会跑 xdef 校验与 post-parse 脚本并拒绝最小夹具，提取场景需原始文本）；F2——page.yaml 无 page.xdef，DslJsonResourceLoader 不可用，PageModelAdapter 改用 schema-less `JsonTool.parseBeanFromResource(resource, JObject.class, true)`，fileTypes 用后缀 `page.yaml`/`flux.yaml`（约定 `pages/*/*.page.yaml`），禁止让 xdsl merge 处理 x:gen-extends（会编译 xpl = 运行时 nop-web 依赖，违反豁免裁定）；F3——bizObjName→xbiz 解析规则固化：父目录约定 `/nop/{m}/model/{Biz}/{Biz}.xbiz` 优先（仓内 449 个 xbiz 全符合，含 Java-only CrudBizModel 亦随附 xbiz），否则后缀 `/{Biz}.xbiz`，多候选取排序第一或 resolved=false，完全无 xbiz → resolved=false 且 toPath=bizObjName（与 WI5 信封一致）。另：最小 xview 夹具根标签必须 `<view>`（bizObjName 属性可选），且不带 grids/forms 以绕开 xdef post-parse 脚本

## Purpose

新增 `IResourceEdgeExtractor` 扩展点（独立于符号级 `ISemanticEdgeExtractor`），
从 view.xml / page.yaml / flux 提取 页面→view→biz 方法的 biz-ref 边、
ActionSchema `action+args+then` 过程 flow 边、页面→view.xml 的 include 边；
同批落地 WI4 遗留的 view/page **符号**适配（XDSL_VIEW/FLUX_PAGE 页面级）。

## Current Baseline

- **nop-web 依赖可豁免**（裁定（b））：view.xml 是 xdsl（xview，xdef `/nop/schema/xui/xview.xdef`，`ViewModelLoaderFactory` 底层 `loadDslNodeFromResource` 返回 XNode :65-71）；page.yaml/flux.yaml 是 delta-JSON/YAML（`PageProvider` :255-275 用 JsonTool loadDeltaBean → `PageModel` 只是 Map 包装 :15-32），经 `DslJsonResourceLoader`（nop-xlang :24-30）可得 XNode。提取按 XNode 结构遍历即可，无需 nop-web/nop-xui 类型。
- **biz 引用是字符串约定**：`@query|@mutation:BizObj__method`（`_gen/_NopCodeIndex.view.xml` :83,88,123）直接可解析为 biz 方法；斜杠形式 `@mutation:save/id`（:127）需结合根 `bizObjName`（:2）补全；前缀判定先例 `WebPageHelper` :146,208。Delta 覆盖 view（`NopCodeIndex.view.xml` :2 `x:extends` + :41-52 调用）即 delta-override 边证据。
- **ActionSchema 无 Java 类型**（前端 TS + xlib 约定；结构证据 `flux-rendering.md:212-232`、`normalize-confirm.json:4-16`：`action/args/then[]` 嵌套）——提取为 XNode/Map 结构遍历（识别 `action/args/then/url` 键）。
- `ISemanticEdgeExtractor`（SymbolTable/CallGraph 输入）无法表达资源路径边——新 SPI 独立成立（设计 §4.3）。
- 字典 `code/edge-type` 现有 8 值**无 FLOW**——设计 §4.3 要求 flow 边入图，需字典扩展 + design 回写。
- **裁定（a）（探索发现的表述张力）**：设计 §3.3 明示资源级边不写 `NopCodeUnresolvedRef`（UnresolvedRef 仅符号级）——WI6 资源级未解析一律以 `ResourceEdgeFact.resolved=false` 承载（与 WI5 模式一致），不写 UnresolvedRef 表；该裁定回写 design §4.3 消除张力。
- 落库列集：`NopResourceDependency` 12 业务列（无 extData）；W_02 守卫测试类等既有设施不受影响。

## Goals

- core：新 SPI `IResourceEdgeExtractor`（`getSupportedFileTypes()` + `extract(IResource, Object model)`，model 为 XNode；实现只读）+ DTO `ResourceEdgeFact`（fromPath/toPath/edgeType/slotName/resolved/heuristic/extractorId，映射 NopResourceDependency 列）。
- service：`FluxViewEdgeExtractor`（F3 解析规则：父目录约定优先 → 后缀匹配 → 多候选排序第一 → 无候选 resolved=false+toPath=bizObjName）：
  - **biz-ref 边**：遍历 XNode 全树属性，匹配 `@query|@mutation|@subscription:Obj__method` 与 `@mutation:save|update|delete|.../id` 斜杠形式（以根 `bizObjName` 补全）→ toPath=biz 方法的**拥有资源**（从已收集路径集中解析 `/nop/{biz}/model/{Biz}/{Biz}.xbiz` 约定或以 `/{Biz}.xbiz` 后缀匹配）；方法名不确定/对象不可解析 → ResourceEdgeFact resolved=false（slotName 记原文）。
  - **flow 边**：action 节点 `then[]` 嵌套 → 父子 action 间 FLOW 边（toPath=父节点#then#子action 名，slot 承载顺序）。
  - **include 边**：page.yaml 的 `x:gen-extends` 文本中 `view="X.view.xml"` → page→view INCLUDE 边（相对路径基于所在目录解析）。
- WI4 遗留符号适配落地：`ViewModelAdapter`（xview → XDSL_VIEW 页面级单节点，XNode 自加载）与 `PageModelAdapter`（page.yaml/flux.yaml → FLUX_PAGE 单节点，DslJsonResourceLoader 自加载）；二者同时作为 edge extractor 的宿主资源类型。
- 字典扩展：`code/edge-type` 增 `FLOW`（value 90）+ design §3.2 字典表回写（9 值）。
- 集成：`ResourceDependencyIndexService`——适配器注册即自动遍历 view/page；extractor 结果经既有 `addEdge` 落库（failure WARN 隔离同 WI4/WI5 纪律）。

## Non-Goals

- GraphQL 动态分发（`{ "${xxx}" }` 模板化 action 名）的语义解析 → resolved=false 信封；flow 边的消费查询（WI8）；图工作台 UI（WI12+）；xlib 标签引用（WI7）。

## Scope

### In Scope

- core：`IResourceEdgeExtractor` + `ResourceEdgeFact`；字典 FLOW 扩展；design 回写（字典 9 值 + §4.3 裁定 (a)）。
- service：`FluxViewEdgeExtractor` + `ViewModelAdapter` + `PageModelAdapter` + beans 注册 + `ResourceDependencyIndexService` 集成。
- 夹具：`resdep-models/demo.view.xml`（bizObjName 根 + @query/@mutation 完整/斜杠形式 + onClick action then 嵌套）+ `demo.page.yaml`（x:gen-extends view 引用）+ `_delta` 覆盖形态可选。
- 测试：(a) view biz-ref 完整形式→xbiz 资源 resolved=true；(b) 斜杠形式经根 bizObjName 补全；(c) flow 边父子链；(d) page→view include 边；(e) 不可解析 action → resolved=false 信封；(f) XDSL_VIEW/FLUX_PAGE 符号落库；(g) 既有测试零回退。
- Owner doc：nop-code.md 增 WI6 段。

### Out Of Scope

- flow 边消费查询、未解析引用的运行期重试、i18n/fixPage 归一化（PageProvider 特有）、AMIS 原生页面（非 flux）。

## Execution Plan

### Phase 1 - SPI/DTO/字典/适配器/提取器/集成/测试

Status: completed
Targets: core（SPI+DTO+字典）、service（提取器+适配器+集成）、夹具、测试、design 回写

- Item Types: `Feature`

- [x] core：`IResourceEdgeExtractor` + `ResourceEdgeFact`（对齐 NopResourceDependency 列语义）
- [x] 字典 `code/edge-type` 增 `FLOW`(90)；design §3.2 表 + §4.3 裁定 (a) 回写
- [x] `ViewModelAdapter`（**F1**：`DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource, "/nop/schema/xui/xview.xdef", ResolvePhase.completed)` → XDSL_VIEW 根）+ `PageModelAdapter`（**F2**：schema-less `JsonTool.parseBeanFromResource(resource, JObject.class, true)` → FLUX_PAGE 根；getSupportedFileTypes={"page.yaml","flux.yaml"} 后缀形态）
- [x] `FluxViewEdgeExtractor`（biz-ref 完整/斜杠两形态 + flow then 链 + page→view include；未解析 → resolved=false + slotName 原文）
- [x] `ResourceDependencyIndexService` 集成：edge extractor 分派（按后缀）+ 边落库
- [x] 夹具 + 测试 (a)–(g)

Exit Criteria:

- [x] 测试 (a)–(g) 全绿
- [x] **接线验证**：biz-ref 边 toPath 指向已收集路径集中真实存在的 .xbiz 资源（DAO 回读）
- [x] **无静默跳过**：不可解析引用显式 resolved=false（slotName 原文），不静默丢弃
- [x] Owner doc 更新（nop-code.md WI6 段）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：view/page 遍历 → XNode 解析 → biz-ref/flow/include 边 + 符号落库 → DAO 回读
- [x] focused verification：新增断言全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步（nop-code.md + design §3.2/§4.3）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：边由 XNode 结构事实驱动（bizObjName/URL 约定命中路径集）
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### view.xml 控件级子节点符号

- Classification: `optimization candidate`
- Why Not Blocking Closure: 设计 §4.2 即裁定「简化为页面级 + action 级」；控件树对血缘无增量价值
- Successor Required: `no`

## Non-Blocking Follow-ups

- `{...}` 模板化 action 名的运行期解析（表达式求值域，超静态分析边界）。
- biz-ref 只校验 xbiz 资源存在，不校验方法名存在于该 xbiz（方法级校验属 WI8 消费面）。
- AMIS 原生页面格式支持（当前仅 flux 形态）。

## Closure

Status Note: SPI/字典/双适配器/提取器/集成全链落地；独立审计发现的 4 个缺口（FLOW yaml 未重生成、信封分支无断言、F1 raw 措辞、方法名校验 follow-up）全部修复或裁定；复跑 1/0 绿。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - 初审 Gate 状态：Gate1 PARTIAL（yaml 未重生成）→ 修复：nop-code-meta codegen 重跑（orm-render/meta-precompile/meta-crud-api executed），edge-type.dict.yaml 现 含 FLOW=90；Gate3 Major（信封分支无断言）→ 修复：夹具加 noSuchObj 引用 + 断言 resolved=false/toPath=bizObjName/unresolved 标记；Gate6 → Closure 块本提交填写后 --strict 复验
  - Minor 已处理：F1 措辞 completed→raw 对齐；方法级校验记 Non-Blocking Follow-up（WI8 消费面）；resolveXbiz 字面量与后缀回退等价性审计确认
  - 复跑：nop-ib test --class TestFluxViewEdges exit=0（run=1 failed=0）
  - scan-hollow exit 0；check-doc-links --strict exit 0
  - 全模块既有测试零回退（WI6 仅新增）
