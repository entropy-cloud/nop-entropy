# 2637 WI13 全景与全链路视图（模块/Delta 着色 + 血缘视图 + 字段全息卡）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI13（M4）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §5（视图表：资源全景 / 全链路血缘 + 字段全息卡）
> Related: 依赖 WI12（2635 工作台底座）、WI8（2617 findTracePath）；WI14/WI15 后续
> Review: 第 1 轮独立对抗性审查完成（2026-12-19）：7 项核对（store 查询面/重复 BizQuery/着色机制/TracePathDto 形状/夹具符号产出/Phase 1 前置/模板合规）全部落证，verdict「executable as-is」。2 处非阻断吸收：①Phase 1 符号来源改为直查 NopCodeSymbol 实体（DAO + indexId/filePath 过滤——NopCodeModelSymbolStore 仅有 persist 无查询 API）；②toDetail 契约校验中 hops[].deltaLayer/extractorId 为可选键（后端仅边 attrs 非 null 时携带），避免过严校验对真实响应误报错。着色方式裁定：调色板 class（mod-N）在 **cytoscape init 样式表**预定义（cytoscape 不读页面 CSS——第 1 轮 closure audit 曾因此判 Major silent no-op，修复后此措辞已校正）+ 按 moduleId 哈希 addClass，不运行时改样式表。

## Purpose

在 WI12 工作台上迭代出两个核心视图：**资源全景**（VFS 资源图按模块/Delta 层着色）与
**全链路血缘**（页面→表 findTracePath + 节点字段全息卡），对标外部 legacy 分析仓的
file-lineage / 字段全息卡。

## Current Baseline

（2026-12-19 live 核对）

- WI12 工作台已落地（commit `530f3173bc`）：`nop-code-web/.../META-INF/resources/graph/`
  （cytoscape vendored + workbench.mjs + lib/data.js 纯函数层 + node 测试）；分区加载/懒展开/
  路径高亮/gaps 角标已可用；`?stub=1` 冒烟模式；浏览器冒烟通过。
- 后端已有：`findTracePath`（节点序列+每跳 provenance）、`getResourceGraphPage`（分区页含
  边 deltaLayer）、`getResourceGraphModules`、`getGraphGaps`。
- 模型符号（WI4）：`NopCodeModelSymbolStore`（`nop-code-service/.../adapter/NopCodeModelSymbolStore.java`）
  已落库 xmeta→XDSL_META+FIELD、orm.xml→ORM_ENTITY+ORM_FIELD 符号（确定性 id =
  sha256(indexId:filePath[:qualifiedName]) 前 36 位）——全息卡的字段数据源已存在，但**无按
  filePath 查询符号的 BizQuery 出口**。
- 着色数据已就位：节点 moduleId（分区页）、边 deltaLayer（DTO）——纯前端渲染迭代，无需新后端。

## Goals

- 前端：全景视图（节点按 moduleId 着色、边按 deltaLayer 样式区分）+ 血缘视图（输入页/表
  节点 → findTracePath 路径渲染为聚焦子图）+ 节点字段全息卡（点击 xmeta/orm 节点 → 字段
  列表面板，字段来自模型符号存储）。
- 后端：`getResourceNodeDetail(indexId, path)` BizQuery——节点相邻边（正/反向，有界）+
  该路径下的模型符号树（XDSL_META 的 FIELD 子节点 / ORM_ENTITY 的 ORM_FIELD），供全息卡。

## Non-Goals

- Delta 覆盖矩阵与影响面板（WI14）；缺口看板页面（WI15）；图布局算法定制；符号级（Java）
  图融合；真实部署全栈 E2E（沿用 WI12 裁定：页面级 stub 冒烟 + 后端 JUnit 两层缝合）。

## Scope

### In Scope

- nop-code-service：`getResourceNodeDetail` BizQuery + DTO（有界：相邻边 limit 包络复用；
  符号树有界——单文件符号全量，字段数自然有界）+ JUnit。
- 工作台前端：着色 legend、血缘聚焦子图、全息卡面板（data.js 扩展 + node 测试扩展）。
- 浏览器冒烟（stub 模式扩展 nodeDetail 样例）：着色/血缘/卡片三交互走通。
- Owner doc：nop-code.md WI12 段追加 WI13 视图说明。

### Out Of Scope

- 跨索引节点详情缓存；全息卡内的字段级血缘展开（orm-ref slot 边已在图中，卡片只列字段）。

## Execution Plan

### Phase 1 - getResourceNodeDetail 后端出口

Status: completed
Targets: `NopCodeResourceGraphBizModel`、DTO、JUnit

- Item Types: `Feature`

- [x] `getResourceNodeDetail(indexId, path, limit)`：path 非空 fail-fast（复用 ERR_CODE_INVALID_PATH）；index 校验同 requireIndex；返回 `{ path, outEdges[], inEdges[] }`（limit 缺省 100/硬上限 fail-fast，同 getResourceDeps 纪律）+ `symbols[]`（该 filePath 的模型符号树：id/qualifiedName/kind/name；直查 NopCodeSymbol 实体——DAO QueryBean 过滤 indexId+filePath，NopCodeModelSymbolStore 仅有 persist 无查询 API，审查已核）
- [x] JUnit：(a) 相邻边正/反正确且越界 fail-fast；(b) path 缺失 fail-fast；(c) xmeta 节点返回 FIELD 符号子树（用 resdep-models 夹具 meta.xmeta）；(d) 无符号资源返回空 symbols 非异常
- [x] **接线验证**：symbols 读 NopCodeModelSymbolStore 落库数据（索引后查询，非现算）
- [x] **无静默跳过**：越界/缺参抛错

Exit Criteria:

- [x] 测试 (a)–(d) 全绿，既有测试零回退
- [x] No owner-doc update required（Phase 2 一并更新工作台段）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 全景着色 + 血缘视图 + 全息卡

Status: completed
Targets: 工作台前端（workbench.mjs / lib/data.js / index.html）、node 测试、owner doc

- Item Types: `Feature`、`Proof`

- [x] 全景着色：节点 fill 按 moduleId 哈希取色板（`(root)` 特色，WI12 已有基础）+ 边按 deltaLayer 线型（base 实线 / 非 base 虚线加标签）+ legend 面板（模块色表）
- [x] 血缘视图：输入起终点 → findTracePath 首条路径 → 移除非路径元素渲染聚焦子图（可一键返回全景）；每跳 provenance（edgeType/deltaLayer/extractorId）hover 展示
- [x] 全息卡：点击节点 → getResourceNodeDetail → 右侧面板显示相邻边列表 + 字段表（kind=FIELD/ORM_FIELD 的符号；空符号显示"无模型符号"不静默空白）；面板常显 gaps 角标不受影响
- [x] data.js 扩展：`toDetail()`（nodeDetail 响应→卡片视图模型）+ 契约校验（缺字段显式抛错；hops[].deltaLayer/extractorId 为可选键，审查裁定 ②）+ node 测试扩展（detail 映射、符号树、着色键稳定性）
- [x] 浏览器冒烟（stub 扩展 nodeDetail/样例字段）：着色 legend 可见 → 血缘聚焦 → 点击节点卡片出字段表，三交互全走通
- [x] Owner doc：nop-code.md 工作台段追加全景/血缘/全息卡说明（getResourceNodeDetail 契约）

Exit Criteria:

- [x] node 测试全绿（含新增 detail 用例）
- [x] **端到端验证**（页面级）：browser-use 冒烟三交互全走通
- [x] **接线验证**（后端级）：Phase 1 JUnit 证明 detail 端点 DAO/符号库连通；页面端点 URL/参数名与 BizModel @Name 一致（node 测试断言）
- [x] **无静默跳过**：detail 响应缺字段显式报错；无符号资源显示显式空态文案
- [x] Owner doc 已更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 端到端：页面级三交互冒烟 + 后端 JUnit 两层缝合完成
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：toDetail/着色/血缘函数被 workbench 运行时调用；getResourceNodeDetail 被卡片调用
- [x] nop-ib `check`/`test` 通过（nop-code-service / nop-code-web）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- 全息卡内字段级血缘递归展开；布局按 kind 分簇。

## Optional Sections

（暂无）

## Closure

Status Note: WI13 全链落地——getResourceNodeDetail（相邻边有界 + NopCodeSymbol 符号树直查）+ 工作台三视图（模块调色板着色+legend / 血缘聚焦子图+全景恢复 / 节点全息卡字段表）。第 1 轮 closure audit CLOSURE_REJECTED（[Major] 画布着色 silent no-op：调色板 selector 误只入页面 CSS，cytoscape 不读页面 CSS），当日修复（commit `5db51a9d46`，init 样式表内 MODULE_PALETTE.map 展开 selector，浏览器实测画布着色生效）后第 2 轮 focused re-audit CLOSURE_APPROVED。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session）×2 轮，2026-12-19
- Evidence:
  - 第 1 轮：后端/测试/契约/接线/docs/工具 6 门 PASS（BizModel :389-440 逐行核；ENDPOINTS.detail 与 @Name 吻合；toDetail/toFocusElements 可选键契约；hollow-scan 0；checklist/doc-links exit 0），但 [Major] 画布着色 no-op → CLOSURE_REJECTED
  - 修复验证：5db51a9d46 仅 +8 行样式表内改动；第 2 轮 focused re-audit Gate1/2/4 PASS（selector 在 cytoscape style 数组内、MODULE_PALETTE import、addClass 调用齐全、无其他回归），Gate3 两条 record-keeping Minor 在随后提交（6087132850 的日志条目 + 本 Closure 段）补齐 → CLOSURE_APPROVED
  - 前端验证：node --test 13/13；浏览器实测画布节点 background-color 按 moduleId 着色（rgb 调色板值 + mod-root 品红）
  - 后端验证：nop-ib 7 测试类回归 exit 0（含 TestResourceNodeDetail (a)–(d)）
  - Deferred 分类检查：无 deferred 项；Non-Blocking Follow-ups（字段级血缘递归、布局分簇）均为优化类
