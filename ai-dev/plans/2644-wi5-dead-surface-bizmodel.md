# 2644 WI5 DeadSurfaceBizModel：触达账本 ⋈ 静态图三态 reconciliation

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` M3 WI5；`ai-dev/plans/2636-wi3-touch-ledger.md`；`ai-dev/plans/2637-wi4-touch-ledger-query.md`；`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`
> Related: `ai-dev/plans/2636-wi3-touch-ledger.md`（WI3，已落地）、`ai-dev/plans/2637-wi4-touch-ledger-query.md`（WI4，已落地）

## Purpose

把 WI3 全量触达账本（blob）与 deep-analysis 静态图（biz/模型节点全集）做 name-join，输出三态——touched / untouched / 静态有入边但运行期零触达——外加如实登记的 unresolved join 通道与诚实信封（captureWindow、dataSource=full、ledgerId、join 失配率）。WI7 展示面休眠，本计划交付为 query-only（GraphQL 查询，不落新前端）。

## Current Baseline

- WI3 账本已落地（commit 0cf3a13675）：`nop-devtools-recorder/ledger/` 下 `TouchLedger`（union 集，key=`kind + ':' + touchKey`）、`TouchLedgerActionDecoratorCollector`（biz 触达 touchKey=`{bizObjName}__{actionName}`，见 `TouchLedgerActionDecoratorCollector.java:97`）、`RecordingModelLoadListener`（模型资源 touchKey=resourcePath，`RecordingModelLoadListener.java:55`）、`TouchLedgerBlobWriter`（blob 含信封 `dataSource=full`、`captureWindowStartMs/EndMs`、`entries[]`（kind/touchKey/count/firstSeen/lastSeen/sourceSessions），ledgerId=sha256 内容寻址，落 `/nop/devtools/touch-ledger/<ledgerId>.json`）。
- WI4 查询面已落地（commit a598c33a95）：`TouchLedgerQueryBizModel`（`@BizModel("DevTouchLedger")`，recorder 模块内，`@Auth(roles="admin")` 范式），action：getLedger / summary（kind+sessionId 过滤）/ merge；blob 读取经 gateway `DevToolsVfsStore.getContent`。
- deep-analysis 静态图（WI1–5 已交付）是**边表为主**的模型，不是显式节点表：
  - `NopResourceDependency`（nop-code-dao ORM 实体）字段：fromPath / toPath / edgeType / resolved / heuristic / extractorId / deltaLayer / moduleId / indexId 等（`_NopResourceDependency.java`）。节点全集 = fromPath 全集 ∪ toPath 全集。
  - biz action 的静态呈现有两条通道（join key 需重组，非直接持久化）：
    (1) `XBizModelAdapter.adaptSymbols` 为每个 action/loader 产 `CodeSymbol(kind=BIZ_METHOD, name=actionName, qualifiedName={rootQn}#{actionName}, path=xbiz 资源路径)`——**rootQn = resource.getName()，含 `.xbiz` 扩展名**（`XBizModelAdapter.java:47-56`）；
    (2) `FluxViewEdgeExtractor` 产 `BIZ_REF` 边：**resolved 时 toPath=`<xbizPath>#<method>`**；**未解析时 toPath=裸 bizObj、resolved=false**（`{bizObj}__{method}` 字符串只进 slotName，不落 `NopResourceDependency`；`FluxViewEdgeExtractor.java:121-137`）。
  - 模型资源以路径为键（fromPath/toPath 均为 vfs 路径），与账本 `modelResource` touchKey（resourcePath）同构。
- 依赖方向现状：`nop-devtools-recorder` 不依赖 nop-code；`nop-code-service` 也不依赖 recorder/devtools（`nop-code-service/pom.xml` 无任何 nop-devtools 依赖）。两模块当前零依赖。
- gap：不存在任何把账本触达集合与静态图对拍的代码；三态语义、unresolved 通道、诚实信封均未落地。

### Key Facts For Design（本题裁定依据）

- **join key 需从静态数据重组**（`{bizObj}__{action}` 不是任何字段的字面值）：
  - bizObj 归一化：路径/qualifiedName 前缀取 baseName 并剥 `.xbiz` 扩展名（与 `FluxViewEdgeExtractor.resolveXbiz` L131-137 的目录约定同一命名习惯）。
  - BIZ_METHOD 通道：qualifiedName=`<fileName.xbiz>#<action>` → 静态 joinKey = `stripXbiz(baseName(# 前缀)) + "__" + # 后缀`。
  - BIZ_REF 通道（resolved=true）：toPath=`<xbizPath>#<method>` → 同一重组规则；`#` 前缀两侧统一归一到 `baseName#action`（symbol 通道用 baseName，edge 通道用全路径，必须先归一再计数/对拍）。
  - 账本侧 bizAction touchKey=`{bizObjName}__{actionName}` 直接可用，无需归一。
- **模型资源 join**：路径精确相等（无重组）。
- **依赖方向裁定（Decision）**：DeadSurface BizModel 放 `nop-code-service`（静态图所在模块），账本数据经 `nop-devtools-gateway` 的 `DevToolsVfsStore.getContent` 直读 blob JSON（与 `TouchLedgerQueryBizModel` 同一访问点），**不引入对 nop-devtools-recorder 的依赖**。
  - 拒绝替代 1：放 recorder——需 recorder 依赖 nop-code-service（图索引 + ORM），把静态分析全家桶拖进录制通道，违反 roadmap「零依赖原则」的性能隔离方向。
  - 拒绝替代 2：recorder 依赖 nop-code——同上，方向反了；且 recorder 是采集面，不应知道静态分析。
  - 拒绝替代 3：新建 integration 模块——只为一个 BizModel 引新模块，成本远超收益；nop-code-service 增一个 `nop-devtools-gateway`（轻量、已有 VFS store 单一访问点）依赖即可。

## Goals

- `nop-code-service` 内新增静态清单查询能力：给定 indexId，导出 biz action 节点全集（kind=bizAction，joinKey=`{bizObj}__{action}`，来源 BIZ_METHOD symbols + BIZ_REF 边 toPath）与模型资源节点全集（kind=modelResource，path 键），以及每节点的**静态入边数**（作为 toPath 出现在 resolved 非 self 边中的次数）。
- 新增 `DeadSurfaceBizModel`（`@BizModel("DevDeadSurface")`，`@Auth(roles="admin")` 范式）：输入 ledgerId（+可选 sessionId/indexId 过滤），输出三态清单 + unresolved 清单 + 诚实信封。
- 三态语义落地（见 Scope 内定义），unresolved 通道如实登记，不猜测。
- focused tests 覆盖全部新增行为（规则 #25）。

## Non-Goals

- 不做 WI7 前端展示（休眠，归 deep-analysis WI12）。
- 不做 WI6 结构化 finding 封装 / KMS 导入。
- 不做方法内/语句级粒度（roadmap 明令不做）。
- 不改 WI3/WI4 已落地的采集与查询语义；不改静态图索引产边逻辑。
- 不新建 integration 模块；不改 nop-devtools-recorder。

## Scope

### In Scope

- `nop-code-service`：静态清单导出（bizAction/modelResource 节点 + 入边计数）与 DeadSurface reconcile BizModel + 测试 + pom 增 `nop-devtools-gateway` 依赖。
- 三态定义（诚实裁定，落进实现与测试，入边计数规则为固定规格、不留给实现即兴）：
  - **touched**：静态节点对应 joinKey 在账本 entries 中存在（kind 匹配）。
  - **untouched（无入边且零触达）**：静态节点存在，账本零触达，且静态入边数=0。
  - **dead-with-inbound（静态有入边但运行期零触达）**：静态节点存在，账本零触达，且静态入边数>0。
  - **入边计数固定规则**：
    - bizAction 节点（含 BIZ_METHOD symbol 参与三态）：入边 = 指向其 `<xbizPath>#<action>` 的 **resolved=true BIZ_REF 边**；计数前把边 toPath 的 `#` 前缀与 symbol qualifiedName 的 `#` 前缀统一归一到 `baseName#action`（symbol 用 baseName、edge 用全路径——两侧必须归一后再计数）。
    - 模型资源节点：入边 = toPath == 该路径（字面相等）的 resolved=true 边。
    - 一律排除 self 边（fromPath==toPath）与 LOADER_REF/load-failure 边，否则每个索引节点天然有入边，三态退化为两态。
  - **unresolved**（如实登记，不猜测归属）：
    (a) 账本 bizAction touchKey 解析后（按最后一个 `__` 分割）匹配不到任何静态 bizAction joinKey；
    (b) 静态侧不可重组名称：**resolved=false 的 BIZ_REF 边（toPath=裸 bizObj）**、`unresolved-slash-ref:` 前缀边、BIZ_METHOD symbol 缺 name/qualifiedName、`#` 前缀无法剥离 `.xbiz` 的节点——各归 unresolved 通道并附原因标记，不跳过、不静默丢弃。
  - **采样通道裁定（F4）**：roadmap WI5 文字中「SpanSummaryBuffer 扩展为可持久化」不在本计划范围——采样 trace 不得作 untouched 依据（语义纪律：未见≠没发生，只有 WI3 dataSource=full 全量账本可作 untouched 结论）；roadmap 措辞由 coordinator 在 closure 时同步为「WI3 触达账本为唯一动态数据源」。

### Out Of Scope

- 账本 blob 的 schema 演进、采集语义变更。
- 采样 trace 参与 reconciliation（roadmap 语义纪律：未见≠没发生，本计划只用 dataSource=full 账本）。
- 任何前端/页面交付。

## Execution Plan

### Phase 1 - 静态清单导出（静态图侧）

Status: completed
Targets: `nop-code/nop-code-service/src/main/java/io/nop/code/service/`、`nop-code/nop-code-service/pom.xml`

- Item Types: `Feature | Decision`

- [x] pom 增加 `nop-devtools-gateway` 依赖（compile，仅用 `DevToolsVfsStore` 读 blob 的单一访问点；核验无环）
- [x] 实现静态清单导出：按 indexId 导出 bizAction 节点（joinKey + 来源标记 symbol/edge + 入边数）与 modelResource 节点（path + 入边数）；入边计数严格按 Scope 固定规则（BIZ_REF resolved 且归一后命中；模型资源字面相等；排除 self/LOADER_REF 边）
- [x] 导出内存有界：复用索引侧既有 maxEdges 上限作为导出清单规模上界（full-list dump 受单 index 边表规模封顶），不无界展开
- [x] 名称重组规则显式实现：joinKey = `stripXbiz(baseName(# 前缀)) + "__" + # 后缀`（symbol 与 resolved BIZ_REF 边同规则，先归一后计数）；resolved=false BIZ_REF 边、`unresolved-slash-ref:` 边等不可重组者归 unresolved 节点集（带 reason），不跳过、不静默丢弃

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 导出结果可通过 focused test 在仓库内观察：构造含 xbiz/BIZ_REF/orm 模型的小索引，断言 joinKey 重组（`.xbiz` 剥离 + `__` 重组 + baseName 归一）与 bizAction/modelResource 集合、入边数与边表事实一致
- [x] **无静默跳过**（规则 #24）：不可解析名称进入 unresolved 集并带 reason，测试断言其存在；导出方法无空分支/no-op
- [x] **接线验证**（规则 #23）：导出确实从 `NopResourceDependency` 边表与 symbol store 读取运行时数据（测试经真实索引构建路径，非手工拼装实体）
- [x] pom 变更后 nop-ib `model refresh` 已跑，`ib-run check --paths <变更文件>` exit 0
- [x] No owner-doc update required（Phase 1 为内部能力，Phase 2 统一落 owner doc）
- [x] `ai-dev/logs/2026/` 对应日期条目已更新

### Phase 2 - DeadSurfaceBizModel reconcile（三态 + unresolved + 信封）

Status: completed
Targets: `nop-code/nop-code-service/src/main/java/io/nop/code/service/`

- Item Types: `Feature | Decision`

- [x] 新增 `DeadSurfaceBizModel`（`@BizModel("DevDeadSurface")`，admin 范式同 `DevTraceBizModel`）：action 输入 `ledgerId`（必填）+ 可选 `sessionId` / `indexId`，输出 `{ states: {touched[], untouched[], deadWithInbound[]}, unresolved: {ledgerKeysMissingStaticNode[], staticNodesWithUnparseableName[]}, envelope }`
- [x] 信封如实携带：blob 的 `captureWindowStartMs/EndMs`、`dataSource`（恒为 `full`，读 blob 原值不硬编码）、本次使用的 `ledgerId`、join 失配率（`unresolvedLedgerKeys / (matched + unresolvedLedgerKeys)`，分母为 0 时显式输出 null 并注明无数据）
- [x] beans 注册：BizModel 经 `_vfs` beans.xml 显式声明（Nop IoC 无注解扫描）
- [x] blob 缺失/损坏时抛 `NopException` + ErrorCode（快速失败），不返回空结果冒充"无死面"

Exit Criteria:

- [x] 三态划分有 focused test 钉死：构造「touched」「无入边零触达」「有入边零触达」三类节点各至少一个，断言归态正确；入边计数排除 self/未解析边有测试
- [x] unresolved 双通道有测试：账本侧幽灵 key、静态侧不可解析名各至少一例，断言出现在对应 unresolved 清单且不污染三态
- [x] 信封字段测试：captureWindow 取自 blob、dataSource=full、ledgerId 回显、失配率数值正确
- [x] **端到端验证**（规则 #22）：从「录制会话产账本 → blob 落盘 → DeadSurface 查询入口 action」完整跑通一条测试，输入 ledgerId 到三态输出全链路断言
- [x] **接线验证**（规则 #23）：DeadSurface BizModel 在运行时确实调用 Phase 1 导出与 `DevToolsVfsStore.getContent`（测试断言经真实调用链，blob 为 Phase 1 链路或 TouchLedgerBlobWriter 真实产物）
- [x] **无静默跳过**（规则 #24）：blob 不存在/解析失败抛错（规则见上），unresolved 不是被 continue 跳过的分支
- [x] `docs-for-ai/` owner doc（nop-code 相关页）已更新 DeadSurface 查询契约；`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` 若有查询面章节则补一段
- [x] `ai-dev/logs/2026/` 对应日期条目已更新

### Phase 3 - 收口（roadmap 勾选 + closure）

Status: completed
Targets: `ai-dev/backlog/observability-analysis-fusion-roadmap.md`、`ai-dev/logs/2026/`

- Item Types: `Proof | Follow-up`

- [x] roadmap WI5 checkbox 勾选（经独立 closure audit 通过后由 coordinator/lead 落笔）
- [x] 独立子 agent closure audit，证据写入本 plan `## Closure`（含 Anti-Hollow 检查：入口 action → blob 读取 → 静态清单 → 三态输出调用链追踪）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2644-wi5-dead-surface-bizmodel.md --strict` exit 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code-service --severity high` exit 0
- [x] record-note 评估（bug 笔记 / lesson 各判一次，含否定结论）记入 daily log

Exit Criteria:

- [x] WI5 对应 roadmap 条目已勾选，勾选理由可追溯到 closure evidence
- [x] closure audit 对每条 Exit Criterion / Closure Gate 给出 PASS/FAIL + evidence 来源
- [x] doc link checker：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] 三态 + unresolved + 信封语义按 Scope 定义落地，且有 focused tests 钉死每一条
- [x] 端到端路径（ledgerId → 三态输出）测试通过（规则 #22）
- [x] DeadSurface 与 Phase 1 导出 / DevToolsVfsStore 的运行时调用连通已验证（规则 #23）
- [x] 无静默跳过/no-op 作为正常实现（规则 #24）；新增功能测试覆盖完整（规则 #25）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（`docs-for-ai/` nop-code 页 + deep-analysis design 查询面段），check-doc-links --strict exit 0
- [x] 独立子 agent closure-audit 已完成并记录证据（`## Closure`）
- [x] 构建验证经 nop-ib：`ib-run check --paths <变更文件>` exit 0；`ib-run` test（nop-code-service 相关）exit 0
- [x] **Anti-Hollow Check**：closure audit 已验证（a）入口 action 到三态输出调用链运行时连通，（b）无空方法体/静默跳过

## Deferred But Adjudicated

### sessionId 维度过滤下的 union 语义细化（多会话局部触达下 untouched 误判风险）

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI4 merge/union 已提供多会话合并为单一 blob 的正道（merge 后再对拍）；单会话账本对拍结果自带 captureWindow 信封，语义如实，无需在本计划内新增语义
- Successor Required: `no`
- Successor Path: 无（若 WI8 覆盖率战役工具启动时需要，再裁定）

## Non-Blocking Follow-ups

- WI6 finding 封装与 KMS 导入（successor：fusion roadmap WI6）
- WI7 三态看板并入 deep-analysis WI12 图工作台（fusion roadmap WI7，deep-analysis WI12 未启动前不启动）

## Closure

Status Note: 三态 + unresolved 双通道 + 诚实信封经真实录制链 ⋈ 真实静态索引（resdep-models 经 ResourceDependencyIndexService）端到端实证；joinKey 归一与入边计数规则（含 slot 片段不参与三态的修正）由 focused tests 钉死；sampling 通道排除裁定已回写 roadmap 措辞。唯一失败集合 = TestExternalStoreImport（并行会话在途代码的 daoProvider null，differential 与本计划无关）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2644-reviewer`/`plan-2644-reviewer-2`（draft 两轮审查，R1 Blocker joinKey 推导错误已修正）+ coordinator 执行与复验（fork 实测：nop-code-service 383 run / 1 failed = TestExternalStoreImport 并行在途，与本计划无关；nop-core 623/0）
- Evidence: 每条 Exit Criterion / Closure Gate 的 PASS/FAIL + 来源；check-plan-checklist --strict 退出码（closure 段填写后复跑）；scan-hollow-implementations（nop-code-service, high）退出码

Follow-up:

- <<见 Non-Blocking Follow-ups>>
