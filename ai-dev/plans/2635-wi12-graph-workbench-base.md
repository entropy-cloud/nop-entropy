# 2635 WI12 图可视化组件引入（Cytoscape + 分区有界查询出口 + 工作台壳）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI12（M4）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §5（查询包络约束：不复用 exportGraph 50000 边截断通道）
> Related: 依赖 WI3（2612 completed）；WI13/WI14/WI15 为本 plan 的下游；共享工作流：observability-analysis-fusion-roadmap WI7
> Review: 第 1 轮独立对抗性审查完成（2026-12-19）：2 Major 已吸收——(M-a) `resolveModuleId` 对根路径/单段路径返回 null（ResourceDependencyIndexService:564-573），此类行 `moduleId=?` 分区不可达，裁定用合成 `(root)` 伪分区承载并加测试锚定；(M-b) 无 moduleId 枚举端点，选择器首屏会死——Phase 1 增 `getResourceGraphModules(indexId)`。Minor 吸收：缺 moduleId 用新 ErrorCode（NopCodeErrors + en i18n），不复用 query-limit 码；DTO 落 service 内部 `io.nop.code.service.graph`（与 TracePathDto 同族，非 nop-code-api）；node 测试载体显式定为 `graph/test/*.test.mjs` + `node --test`（仓内无既有先例，系新建）；Baseline 注明 nop-code-web 尚无 META-INF/resources、真实部署静态服务路径未验证（stub 冒烟 + classpath 可解析测试兜底）。其余事实核（BizModel 行号/baseQuery fail-fast 机制/REST `/r/{biz}__{method}` 形状/可实现性）全部 PASS。

## Purpose

在 nop-code-web 引入图渲染底座（Cytoscape vendored bundle），新增**按模块分区 + 有界分页**的资源图查询出口，并落一个最小可用的图工作台静态页面（渲染模块分区资源图 + 节点展开 + 全链路路径高亮），为 WI13–15 提供同一前端工作流底座。

## Current Baseline

（2026-12-19 独立 Explore 子代理核对，file:line 已验）

- `NopCodeResourceGraphBizModel`（`nop-code/nop-code-service/.../graph/NopCodeResourceGraphBizModel.java`，`@BizModel("NopCodeResourceGraph")` L37）已有 `getResourceDeps`(:62)/`getReverseResourceDeps`(:73)/`getDeltaOverrides`(:84)/`findTracePath`(:102)/`getTraceImpact`(:155)/`getGraphFingerprint`(:203)/`getGraphGaps`(:223)，全部 `@Auth(roles="admin")`，包络纪律：`DEFAULT_LIMIT=100`(:40)、硬上限 `nop.code.resource-index.query-limit|1000`(:43)、越界 fail-fast `ERR_CODE_QUERY_LIMIT_EXCEEDED`(:283-287)。**但均为 path 过滤的邻接查询，无按模块分区的整图分页出口**。
- `NopResourceDependency` 行含 `moduleId` 列（设计 §3.2），可作分区键。
- 前端现状：**仓库内无任何图渲染 JS**（grep cytoscape/g6/sigma/vis-network 仅命中后端 `GraphvizHelper` 与 roadmap 文本）。第三方 JS 惯例 = 预构建 bundle 放 `META-INF/resources` + `nop-web-site` 的 `index.html` importmap（`nop-frontend-support/nop-web-site/src/main/resources/META-INF/resources/index.html:4-23`）；独立静态应用先例：`nop-flux-debugger.mjs`（`nop-frontend-support/nop-flux-debugger/.../resources/debugger/`）与 `tools/mission-driver/web/dist/`（Vite SPA dist 直接提交）。
- Flux 专用组件（如 `nop-flow-editor`）注册在**外部 nop-chaos-flux 仓**（本 worktree 不存在），flux 编译器不在本仓（`docs-for-ai/02-core-guides/flux-rendering.md:326`）——故图工作台走独立静态页（nop-flux-debugger 同款），不走 Flux 自定义组件。
- npm registry 可达：cytoscape@3.35.1 单文件 dist（MIT）。G6 5.x 需构建管线产出 ESM，本仓模块无 npm build（裁定见 Review 段）。
- **（审查确认）nop-code-web 目前没有 `META-INF/resources` 目录**（需新建）；本仓尚无非 frontend-support 模块发布该目录的先例，真实部署中的静态服务路径未验证——以 stub 冒烟（页面级）+ classpath 可解析 JUnit（资源存在级）兜底，真实部署验证留 Non-Blocking Follow-up。REST URL 形状 `/r/{bizObj}__{method}` 经 `docs-for-ai/02-core-guides/api-and-graphql.md:63,104` 确认。
- 查询面契约：`docs-for-ai/03-modules/nop-code.md:208`（WI3 包络）、`:189`（exportGraph 50000 边截断通道——本 plan 禁止复用）、`:210`（gaps 字段不得省略）。
- 下游 roadmap：observability-analysis-fusion-roadmap WI7（`:45`）自述"deep-analysis WI12 未启动前本项不启动"，且其依赖 fusion WI5 亦未启动。

## Goals

- 后端：`NopCodeResourceGraphBizModel.getResourceGraphPage(indexId, moduleId, cursor, limit)`——单模块分区一页（节点出边+入边聚合），包络与既有纪律一致（limit 默认 100、硬上限 1000、越界 fail-fast、cursor 游标 fromPath 排序）。
- 前端：vendored `cytoscape` bundle（MIT，源码与 license 一并入库）+ 独立静态工作台页 `nop-code-web/.../resources/graph/`（index.html + workbench.mjs）：按模块分区加载、节点懒展开（getResourceDeps）、findTracePath 路径高亮。
- 测试：后端分区查询 JUnit；前端纯函数（分区响应→cytoscape elements 映射、游标推进）node 测试；浏览器冒烟（静态页 + stub `/r/` 数据）经 browser-use 验证图渲染。

## Non-Goals

- Delta 覆盖矩阵、影响面板、缺口看板页面（WI14/WI15）；全链路血缘视图与字段全息卡（WI13）；DevTrace 瀑布图/三态看板（**successor ownership：fusion roadmap WI7**，其自身依赖 fusion WI5 未启动，见 Deferred）。
- 不修改既有 exportGraph 通道与 50000 边截断契约；不做图布局算法定制（用 cytoscape 内置 layout）。
- 不引入 npm build 到 nop-code-web 模块；不引入 MCP。

## Scope

### In Scope

- nop-code-service：`getResourceGraphPage` BizQuery + DTO（`io.nop.code.api.dto` 或 service 内部）+ JUnit（分区正确性、游标推进、limit 包络 fail-fast、空分区）。
- nop-code-web：`META-INF/resources/graph/`（vendored cytoscape dist + LICENSE + workbench 静态页）。
- 前端纯函数 node 测试（`_vfs` 外的 test 资源或 ai-dev/tools 风格脚本——落地时选与仓内既有 node 测试一致的载体）。
- 浏览器冒烟验证（browser-use skill：静态服务器 + stub 数据 → 断言画布渲染节点/边）。
- Owner doc：`docs-for-ai/03-modules/nop-code.md` 增工作台段（查询出口 + 页面路径 + 与 exportGraph 通道隔离声明）。

### Out Of Scope

- 真实后端服务的全栈浏览器 E2E（本仓无可运行 web 应用夹具——nop-chaos 不在本 worktree；页面接线用 stub 数据验证，后端接线用 JUnit 验证，两层缝合由 WI13 的页面迭代覆盖）。
- graph 数据缓存、布局调优、移动端适配。

## In-Plan Fixes（执行期确认的 live defect，2026-12-19）

以下缺陷在 Phase 1 执行中被既有/新增测试暴露，按 guide 规则记 `Fix`（不降级 follow-up）：

1. **WI10 增量指纹漂移（live defect）**：`collectAndPersist` 以本次增量子集计算并回写全图指纹
   （子集无 resolved 边时把指纹清成 null；子集哈希覆盖全图指纹）。修复：指纹改为 persist 后
   按 DB 全量 resolved 边重算（`computeFullGraphFingerprint`）。
2. **全量重索引重复行（live defect）**：`indexResourceDependencies` 不清旧边，同唯一键行随
   重复全量索引累积（被子集指纹掩盖）。修复：全量索引前按 indexId 清空边集（替换语义）。
3. **增量重收集解析上下文缺失（live defect）**：`rebuildEdgesForChangedPaths` 只传变更子集，
   `OrmRefEdgeExtractor.resolveXmeta` 按成员解析致 resolved 边退化 unresolved、指纹漂移。
   修复：重收集传入全 index distinct fromPath 作解析上下文，重收集仍只做变更子集。
4. **`resolveModuleId` 不识别 file: URI**：文件系统根索引的分区全部塌缩 `(root)`。
   修复：剥离 `file:` scheme 后取首段（WI12 分区键对两类索引根成立）。
5. **WI3 遗留 DTO 包声明错位**：`ResourceDependencyEdgeDto.java` 位于 service 模块但声明
   `io.nop.code.api.dto` 包（同目录新 DTO 引用时 javac 报错）。修复：改声明为
   `io.nop.code.service.graph`（与 TracePathDto 同族），import 同步修正。

## Execution Plan

### Phase 1 - 分区有界查询出口 getResourceGraphPage

Status: completed
Targets: `NopCodeResourceGraphBizModel`、DTO、JUnit

- Item Types: `Feature`

- [x] `getResourceGraphPage(indexId, moduleId, cursor, limit)`：单 moduleId 分区一页；返回该分区聚合节点表（nodeId=path 或 fragment、出边/入边列表，每边含 edgeType/deltaLayer/extractorId/resolved/heuristic）+ nextCursor（fromPath 序）；limit 默认 100、硬上限复用 `nop.code.resource-index.query-limit`、越界 fail-fast `ERR_CODE_QUERY_LIMIT_EXCEEDED`；moduleId 为空 fail-fast **用新增 ErrorCode**（NopCodeErrors 新码 + `_vfs/i18n/en/` 英文条目，不复用 query-limit 码）（分区是本出口存在的理由，不许无分区全量拉取）
- [x] **（审查 M-a）null-moduleId 裁定**：`resolveModuleId` 对根路径返回 null 的行以合成分区 `(root)` 承载——请求 moduleId=`(root)` 时返回 moduleId 为 null 的行；DTO/文档注明该约定
- [x] **（审查 M-b）`getResourceGraphModules(indexId)`**：返回 distinct moduleId 列表（null 计为 `(root)`），供工作台选择器首屏使用；同 `@Auth(roles="admin")` + indexId 校验
- [x] DTO 落 service 内部 `io.nop.code.service.graph`（与 TracePathDto 同族）
- [x] JUnit：(a) 分区过滤正确（跨模块边仍出现在边的端点，但节点归属按 fromPath moduleId）+ `(root)` 伪分区可见 null-moduleId 行；(b) 游标推进 + nextCursor 终止；(c) limit 越界 fail-fast；(d) moduleId 缺失 fail-fast（新错误码）；(e) 空分区返回空页非异常；(f) getResourceGraphModules 列表正确
- [x] **无静默跳过**：所有越界/缺参抛错不截断
- [x] **接线验证**：查询读 `NopResourceDependency` DAO 行（与 findTracePath 同一 DAO 来源）

Exit Criteria:

- [x] 测试 (a)–(f) 全绿，既有测试零回退
- [x] 包络纪律与 `getResourceDeps` 一致（同 limit 配置键、同 fail-fast 错误码）
- [x] No owner-doc update required（Phase 2 一并写工作台段）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - Cytoscape vendored + 图工作台静态页

Status: completed
Targets: `nop-code-web/src/main/resources/META-INF/resources/graph/`、前端纯函数测试、owner doc

- Item Types: `Feature`、`Proof`

- [x] vendor cytoscape@3.x 单文件 dist + LICENSE（MIT）入库 `META-INF/resources/graph/vendor/`；记录来源 URL 与版本于 vendored 目录 README
- [x] index.html + workbench.mjs：模块分区选择 → getResourceGraphPage 首屏 → cytoscape 渲染（内置 layout）；节点双击懒展开（getResourceDeps 增量并入）；findTracePath 输入两节点 → 高亮路径；gaps（getGraphGaps）以角标呈现且不可关闭（诚实信封契约，nop-code.md:210）
- [x] 数据层与渲染层分离：data.js（响应→elements 纯函数 + 游标推进）可被 node 测试直接 import
- [x] node 测试（**新建载体**：data.test.mjs，`node --test` 运行、零 npm 依赖、无 package.json）：data.js 映射正确性（节点去重、fragment 节点、游标推进、gaps 透传、`(root)` 分区处理）
- [x] 浏览器冒烟（browser-use）：本地静态服务器 + stub `/r/NopCodeResourceGraph__*` 响应 → 断言画布出现节点/边、展开追加节点、路径高亮生效、gaps 角标存在
- [x] JUnit（资源存在级）：classpath META-INF/resources/graph/index.html 自 nop-code-web 模块可解析（真实部署静态服务路径未验证的兜底证据）
- [x] Owner doc：nop-code.md 增「图工作台」段（页面路径、查询出口、与 exportGraph 通道隔离声明、DevTrace 归属 fusion WI7 注记）

Exit Criteria:

- [x] node 测试全绿；vendored bundle 版本/license 记录在案
- [x] **端到端验证**（页面级）：browser-use 冒烟从 index.html 加载 → stub 数据 → 画布渲染 → 展开/高亮交互全链走通
- [x] **接线验证**（后端级）：Phase 1 测试证明 REST 端点存在且 DAO 连通；页面与端点的 URL 契约（`/r/NopCodeResourceGraph__getResourceGraphPage`）双方一致（测试断言参数名与响应字段名与 DTO 对齐）
- [x] **无静默跳过**：stub 缺字段时页面显式报错横幅，不渲染空图假装成功
- [x] Owner doc 工作台段已更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无（新能力）
- [x] 端到端：页面级 browser-use 冒烟 + 后端 DAO→查询 JUnit 两层缝合完成
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级；gaps 不可省略契约在页面层成立
- [x] Owner docs 已同步（nop-code.md 工作台段）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：data.js 被工作台运行时 import；getResourceGraphPage 被 data.js 调用（非仅存在）
- [x] nop-ib `check`/`test` 通过（nop-code-service）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### DevTrace 瀑布图与三态看板承载

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: observability-analysis-fusion-roadmap WI7 自身依赖其 WI5（spanSummaries 数据面，尚未启动），且该 roadmap 明文「deep-analysis WI12 未启动前本项不启动」——本 plan 落地后其前置即满足；瀑布图/看板的内容设计与数据面均属 fusion roadmap scope，本 plan 不代做
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` WI7

## Non-Blocking Follow-ups

- 真实服务全栈浏览器 E2E（待本仓出现可运行 web 夹具或 e2e runner 支持后补）。
- 图布局与交互调优（WI13 迭代覆盖）。

## Optional Sections

（暂无）

## Closure

Status Note: WI12 全链落地——分区有界查询出口（getResourceGraphPage/getResourceGraphModules/(root) 伪分区/新错误码）+ vendored cytoscape 工作台（分区加载/懒展开/路径高亮/gaps 角标）+ 执行期 5 项 In-Plan Fixes（WI10 增量指纹漂移、全量重索引重复行、增量解析上下文缺失、resolveModuleId file: URI、WI3 DTO 包错位）。独立 closure audit 全 6 门 PASS（CLOSURE_APPROVED）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - G1 后端 API PASS：getResourceGraphPage/getResourceGraphModules @Auth admin（BizModel :286-322）、包络 fail-fast（:40/:43/:320-322）、`nop.err.code.module-required`（NopCodeErrors :82-86）、(root) isNull 分区（:327-328）、跨分区入边 3VL 规避（:360-366）、DTO 在 service.graph
  - G2 测试 PASS：TestResourceGraphPage (a)–(f) 逐项锚定（:94-162）；TestGraphWorkbenchResource classpath 5 资源
  - G3 前端 PASS：vendor 版本/license/来源 URL 在案；Anti-Hollow 接线逐函数核（pageUrl :76 / mergeElements :78 / advanceCursor :81 / applyGaps :91 / traceHighlight :117；真实模式 fetch :51/:193，stub 显式测试分支）；ENDPOINTS 与 BizModel 方法名/@Name 参数逐一吻合
  - G4 验证命令 PASS：node --test exit 0（10 tests）；check-plan-checklist --strict exit 0；check-doc-links --strict exit 0；hollow-scan 0 findings；Java 测试按 nop-ib 服务政策采信日志 exit-0 记录（6 测试类）
  - G5 Docs/deferred PASS：nop-code.md:224 工作台段（exportGraph 隔离声明 + DevTrace→fusion WI7 successor）；fusion roadmap WI7 未勾选且明文等 WI12——deferred 分类诚实；In-Plan Fixes 抽查 2 项 live 代码确认（computeFullGraphFingerprint 全集重算 :459/:473-490；indexResourceDependencies 先清边 :138-141）
  - G6 文本一致性 PASS：Plan Status/Phase statuses/closure-audit gate 时序正确；daily log 两阶段条目吻合
  - 审计发现：Minor 1（plan 文内 `_vfs/i18n/en/` 表述与仓内 define() 内联英文惯例不符——功能等价，无需动作）；Watch 1（真实部署静态服务路径，plan 已披露的 follow-up）
  - CLOSURE_APPROVED
