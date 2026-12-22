# 2610 WI1 资源依赖索引服务（ResourceDependencyIndexService）

> Plan Status: completed
> Last Reviewed: 2026-12-18
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI1（M1）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §3.2 / §4.1
> Related: WI2（Delta 覆盖建模）、WI3（GraphQL 查询面）在本 plan 的基础之上，各自独立建 plan
> Review: 2 轮独立对抗性审查完成（2026-12-18）；第 1 轮 1 Blocker + 6 Major，第 2 轮 3 个段落级修订（indexId 写回设计文档、load-failure 边形状、反向依赖重建），均已修复并经 reviewer 预批准可执行

## Purpose

在 nop-code 中建立全仓**静态资源依赖图**：遍历 VFS 加载全部 XDSL 模型，以
`ResourceDependsManager.collectDepends` 包裹加载收集依赖集，聚合为
`NopResourceDependency` 边集合落库，并接入 nop-code 既有索引生命周期
（deleteIndex 清理、exportIndex 导出、增量失效）。

## Current Baseline

（2026-12-18 独立 subagent 核对 live repo + 第 1 轮审查复核 file:line）

- `ResourceDependsManager.collectDepends(IResourceReference, Supplier)` :98、`collectDepends(String, Supplier)` :305、`getResourceDepends(String)` :216 存在（`nop-kernel/nop-core/src/main/java/io/nop/core/resource/deps/ResourceDependsManager.java`）；`ResourceDependencySet.getDepends()` :113 / `getDependPaths()` :119 存在。
- `IResourceComponentManager.loadComponentModel(String)` :92、impl `ResourceComponentManager.java:422`；suffix 过滤源：`ResourceComponentManager.getAllModelConfigs()` :298。
- VFS 遍历：`IResourceLoader.depthIterator(String, boolean, Predicate<IResource>)`（`IResourceLoader.java:84`）；既有用法 `CodeIndexService.collectResourcesFromVfs`（`CodeIndexService.java:2844-2865`）。
- nop-code ORM 模型：`nop-code/model/nop-code.orm.xml`（15 实体）；实体模板 `NopCodeDependency`（:804，indexId-scoped 惯例）；字典以内嵌 `<dict name="...">` 块定义于 orm.xml（:114 `code/relation_type`），`_vfs/dict/code/*.dict.yaml` 为 nop-code-meta codegen 产物（不可手改）。
- 索引生命周期：`CodeIndexService.deleteIndex` 清理 12 实体（`CodeIndexService.java:1045-1059`，经 `deleteEntitiesPaged(..., "indexId", indexId)`）；`CodeIndexExporter.loadCollection` switch（`nop-code-service/impl/graph/CodeIndexExporter.java:218-252`）；增量入口 `triggerIncrementalIndex`（`CodeIndexService.java:1216-1250`，`IncrementalDetector.detectResourceChanges` :1233，`DependencyPropagator.propagate` :2896）。
- 租户：平台惯例为实体声明 `useTenant="true"`，框架自动创建 `nopTenantId` 隐式列并在 save/load/查询时自动填充与过滤，业务代码不显式处理租户（`docs-for-ai/02-core-guides/tenant-model.md`；用户裁定 2026-12-18，取代本轮审查第 8 条的 runWithTenant 建议）。
- codegen 任务在 `nop-code/nop-code-meta/nop-ib.tasks.json`（meta-precompile 消费 `../model/nop-code.orm.xml` → `_gen/**` 实体、`_vfs/nop/**` xmeta/dict）。
- `NopResourceDependency` 实体**不存在**（WI1 未开始）。

### 审查裁定的关键设计决策（本 plan 固化）

1. **index-scoped 实体**（修复 Blocker）：`NopResourceDependency` 含 mandatory `indexId` + to-one `index`，镜像 `NopCodeDependency` 惯例；唯一键 `indexId,fromPath,toPath,edgeType,deltaLayer`。理由：deleteIndex/exportIndex/增量生命周期均按 indexId 驱动（`CodeIndexService.java:1045-1059`），repo-global 实体需另建清理/导出/失效通道，收益不成比例。"全仓图" 语义 = 单个 index 承载全仓资源依赖（index = 一次全仓索引运行）。
2. **依赖集经 getModelDepends 读取**（实施期裁定，2026-12-18，取代审查轮的 collectDepends 包裹方案）：模型缓存自身已把每次加载包在 `collectDependsTo(条目deps)` 中（`ResourceCacheEntry` :544），且内层集不向外层传播——外层再包 `collectDependsTo` 得到的集合恒为空（经 4 轮探针实证）。正确读取口为 `IResourceComponentManager.getModelDepends(path)`（缓存条目依赖集）。同轮实证附带裁定：(a) VFS 遍历须 `resolveVfsPath` 同款 `file:` 归一，dev VFS 未挂载 "/" 存储时对存在的本地目录显式回退 NIO 列目录（WARN 标记）；(b) 不启用租户（见 Phase 2 checklist）。
3. **加载错误策略**（修复 Major#7）：单模型加载抛异常 → 记 `resolved=false` 边（extractorId 标记 load-failure）+ 继续遍历，不中断全仓索引、不静默丢弃；遍历范围限定为 `getAllModelConfigs()` 注册的 suffix + `_delta` 下同 suffix 资源；边总数受 MAX_EDGES 包络约束，超限抛错（fail-fast，不静默截断）。
4. **Delta 归属语义**（修复 Major#6）：
   - 遍历同时覆盖 Base 路径与 `_delta/{layer}/` 下同 suffix 路径；
   - `fromPath` = 被加载资源的**实际 VFS 路径**（Delta 资源记 delta 路径）；
   - `deltaLayer`：Base 资源 = `base`；`_delta/{layer}/` 资源 = layer 名；
   - `layerPriority`：层名匹配 `L\d+` 时取数字，否则按层名字典序，Base = 所有 layer priority 最大值 + 1（可测试的确定性映射，单测断言）。
5. **增量失效挂接点**（修复 Major#4）：在 `triggerIncrementalIndex` 的增量分支（`detectResourceChanges` 得到 ChangeSet 后、`withIndexLock` 事务内）插入资源依赖边重建步骤：变更路径命中 fromPath/toPath 的旧边先删除；**对被删边中以变更路径为 toPath 的 fromPath 资源集合，立即重跑 collectDepends 重建其出边**（反向依赖修复：A→R 的边住在 A 的行上，R 变更只删不重建会静默丢边）；focused test 强制，无 fallback 措辞。
6. **加载失败边形状**（修复第 2 轮 Major#3）：fromPath=资源实际路径，**toPath=fromPath 自身（self-edge，保证唯一键全非空，toPath 列 NOT NULL）**，resolved=false，extractorId=`load-failure`。
7. **MAX_EDGES fail-fast 为有意偏离**：既有提取器惯例是 WARN + 可观测截断标志（`NameSimilarityExtractor` :38-44）；本 plan 裁定全仓资源图超限 fail-fast 抛错，不沿用 WARN 惯例——静默截断会让"全仓图"承诺失真。
8. **resolved=false 归属裁定**（第 2 轮 Major#1b）：WI1 的 unresolved 事实记入 `NopResourceDependency` 行本身（resolved=false），**不写 `NopCodeUnresolvedRef`**——owner design §3.2 「resolved=false 的边记入 UnresolvedRef」在本 plan 范围内被取代，此裁定随 design writeback 落入设计文档。

## Goals

- 新增 ORM 实体 `NopResourceDependency`（index-scoped，含 codegen 生成物，走 nop-code-meta codegen，不手改 `_gen/`）。
- 新增 `ResourceDependencyIndexService`：depthIterator 遍历 → collectDepends 包裹加载 → 依赖集 → 边落库（edgeType 统一 `LOADER_REF`（字典 code UPPER_SNAKE））。
- Delta 层归属属性落库（`deltaLayer`/`layerPriority`；delta-override 边本身属 WI2）。
- 接入生命周期：deleteIndex 清理清单 12→13、exportIndex `loadCollection` 新 case、增量挂接（见决策 5）。

## Non-Goals

- delta-override 覆盖链查询与语义建模（WI2）。
- GraphQL 查询面 `getResourceDeps` 等暴露（WI3）。
- 符号级适配器 `INopModelAdapter`、`IResourceEdgeExtractor`（WI4/WI6）。
- 依赖集边类型细分（x-extends/include/biz-ref）——edgeType 统一 `LOADER_REF`（字典 code UPPER_SNAKE），唯一键含 edgeType，后续提取器可同 (from,to) 加异型边。
- 表达式字面量启发式扫描（WI18）。
- nop-core / nop-xlang 内部改动（L1 底座不动）；但 owner design 的「VFS 无 depthIterator」事实错误按 reconcile-on-touch 在本任务内修正该一句。

## Scope

### In Scope

- `nop-code/model/nop-code.orm.xml`：新增 `NopResourceDependency` 实体（不启用租户，对齐 nop-code 模块全部既有实体惯例；显式列：id, indexId, fromPath, toPath, edgeType, deltaLayer, layerPriority, moduleId, resolved, heuristic, extractorId, version, createTime, updateTime；unique key `indexId,fromPath,toPath,edgeType,deltaLayer`；索引 fromPath/toPath/indexId 前缀，镜像 NopCodeDependency）+ 内嵌 `<dict name="code/edge-type">` 字典块（含设计字典全集：delta-override/x-extends/include/import/biz-ref/orm-ref/loader-ref/module-depends，x-gen-extends 按设计"二选一"裁定并入 x-extends，字典只收 8 项）。
- 经 nop-code-meta codegen 重新生成：`io.nop.code.dao.entity.NopResourceDependency` 实体类、`_NopResourceDependency` meta/json、`_vfs/nop/**` xmeta/dict 产物。
- `nop-code-service` 新增 `ResourceDependencyIndexService`（实现 + 单元测试）。
- `CodeIndexService` 生命周期挂接（deleteIndex 13 实体、exportIndex loadCollection case、triggerIncrementalIndex 增量分支挂接）。
- Owner design 修正：`deep-nop-analysis-design.md` §4.1 「VFS 无 depthIterator」改为引用 `IResourceLoader.depthIterator`；§3.2 列清单改为 index-scoped 形式（补 indexId）；§3.2 字典表消除 include/import 歧义（两个独立字典值）与 x-gen-extends 开放项；§3.2 「resolved=false 记入 UnresolvedRef」改为「记入 NopResourceDependency 行本身（本设计 WI1 范围裁定）」（docs bug 修复 + 决策回写）。
- `docs-for-ai/03-modules/nop-code.md` 生命周期契约 12→13 实体更新。

### Out Of Scope

- 前端页面（WI12+）、外部仓导入（WI16+）、nop-core 内部改动。

## Execution Plan

### Phase 1 - ORM 实体、字典与 codegen

Status: completed
Targets: `nop-code/model/nop-code.orm.xml`、`nop-code/nop-code-meta`（codegen）

- Item Types: `Feature`

- [x] orm.xml 新增 `NopResourceDependency` 实体（列集/键/索引见 In Scope 决策 1）
- [x] orm.xml 内嵌 `<dict name="code/edge-type">` 字典块（8 项；`x-gen-extends` 并入 `x-extends` 的裁定同步写回 owner design §3.2 表格，消除"二选一"开放项）
- [x] 经 nop-ib 跑 `compile --paths nop-code/model/nop-code.orm.xml` 触发 nop-code-meta codegen
- [x] 验证生成物存在：实体类 `_gen` `NopResourceDependency`、`_NopResourceDependency.json` meta、`_vfs` 下 dict 产物 edge-type.dict.yaml（均为生成产物，只验证不手改）

Exit Criteria:

- [x] `io.nop.code.dao.entity.NopResourceDependency` 生成且 14 显式列齐全（id/indexId/fromPath/toPath/edgeType/deltaLayer/layerPriority/moduleId/resolved/heuristic/extractorId/version/createTime/updateTime）（不启用租户：`useTenant` 实体在无租户上下文落库报 missing-tenant-id，且 nop-code 全模块实体均无租户，2026-12-18 裁定移除）
- [x] orm 模型经平台加载无 XDef 校验错误（编译/测试启动即验证）
- [x] owner design §3.2 字典表已消除 x-gen-extends 开放项与 include/import 歧义；列清单已补 indexId；「resolved=false 记入 UnresolvedRef」已改为本设计裁定
- [x] No new test required: 纯模型定义 + codegen 生成物，行为验证在 Phase 2/3
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - ResourceDependencyIndexService 实现

Status: completed
Targets: `nop-code/nop-code-service`（新服务类 + 单元测试）

- Item Types: `Feature`

- [x] 遍历器：`depthIterator`（`file:` 归一 + dev VFS 未挂载根存储时 NIO 显式回退，均 WARN/ fail-fast 标记），suffix 过滤 = `getAllModelConfigs()` loader key 集（含 `.xml` 后缀形态），同时覆盖 Base 与 `_delta/{layer}/` 路径
- [x] 每资源 `ResourceDependsManager.collectDepends(resource, () -> loadComponentModel(path))`；加载异常 → `resolved=false` 边 + 继续（决策 3）
- [x] 依赖集路径 → 边：edgeType=`LOADER_REF`，deltaLayer/layerPriority 按决策 4 映射，moduleId 按路径所属模块前缀推导
- [x] 边落库：indexId-scoped 批量写入，MAX_EDGES 超限 fail-fast
- [x] 租户：不启用租户（nop-code 模块惯例，对齐既有 15 实体；曾试 useTenant 报 missing-tenant-id 后裁定移除，用户"租户不需要显式处理"方向一致）
- [x] 单元测试（临时 VFS：base + `_delta` 资源 + 一个故意损坏模型 + 一个指向不存在路径的引用）断言：
  - (a) 边集合与依赖集一致且非空（接线验证：collectDepends 产出确实被消费）
  - (b) deltaLayer/layerPriority 按决策 4 映射正确
  - (c) 损坏模型 → self-edge（toPath=fromPath，resolved=false，extractorId=load-failure）存在，遍历不中断
  - (d) 不可解析路径 → resolved=false 边存在（诚实信封，不静默丢弃）

Exit Criteria:

- [x] 新增服务类无空方法体/静默跳过；MAX_EDGES 超限抛错而非截断
- [x] 单元测试覆盖 (a)–(d) 且全绿
- [x] No owner-doc update required（Phase 3 统一更新）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 生命周期挂接与文档

Status: completed
Targets: `CodeIndexService`、`CodeIndexExporter`、`docs-for-ai/03-modules/nop-code.md`、`deep-nop-analysis-design.md`

- Item Types: `Feature`、`Proof`

- [x] `deleteIndex` 清理清单 12→13（`CodeIndexService.java:1045-1059` 处加入 `deleteEntitiesPaged(session, NopResourceDependency.class, "indexId", indexId)`）
- [x] `CodeIndexExporter.loadCollection`（:218-252）新增本实体 case + 行映射，并同步 `ExportOptions` 集合名校验（默认 case 抛 `ERR_CODE_EXPORT_UNKNOWN_COLLECTION`，:249-250）
- [x] 增量挂接：`triggerIncrementalIndex` 增量分支（ChangeSet 就绪后、事务/锁内）按决策 5 插入边重建（含被删边 fromPath 资源的出边重建）；focused test 强制：变更 R → A→R 旧边删除且 A 的出边重建（不只断言 R 相关行）
- [x] `docs-for-ai/03-modules/nop-code.md` 生命周期契约 12→13；`source-anchors.md` 锚点按需更新
- [x] 构建验证：nop-ib compile/test 全绿；`check-doc-links --strict` exit 0

Exit Criteria:

- [x] deleteIndex 后 `NopResourceDependency` 清空（测试断言）
- [x] exportIndex 输出含本实体边（测试断言）
- [x] 增量失效 focused test：变更资源路径 → 对应边被删除并重建（无 fallback 措辞）
- [x] `docs-for-ai/03-modules/nop-code.md` 已更新且 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] nop-ib check 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects：无（本 plan 无 Fix 项）
- [x] 所有 in-scope confirmed contract drifts：无
- [x] 端到端：从遍历入口 → collectDepends → 落库 → exportIndex 回读，完整路径已验证
- [x] focused verification：Phase 2/3 单元测试全绿
- [x] 无 in-scope live defect / contract drift 被静默降级到 deferred
- [x] 受影响 owner docs 已同步（nop-code.md 契约、design §3.2/§4.1 修正）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：调用链连通（collectDepends 消费 → 落库 → 回读），无空方法体/no-op
- [x] nop-ib `check --paths` 通过
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- WI2/WI3/WI4/WI6/WI18 为 roadmap 内独立后续工作项，不属本 plan 收口范围。
- `ResourceDependsManager` 依赖缓存单调增长 watermark（C7-008）是平台既有问题，与本 plan 无因果，watch-only。

## Closure

Status Note: WI1 全部 3 个 Phase 落地并经独立子 agent closure audit（2 Major 修复后复核通过）：ORM 实体/字典/codegen 生成物、ResourceDependencyIndexService（遍历→getModelDepends 依赖捕获→落库→导出回读端到端连通）、deleteIndex 13 实体、exportIndex 第 13 集合、增量挂接（含反向依赖出边修复）。focused tests 7/7 绿（含审计要求的 toPath 命中反向重建用例）；scan-hollow 0 findings；check-plan-checklist/check-doc-links --strict exit 0。
Completed: 2026-12-18

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session，未参与实现），2026-12-18
- Evidence:
  - Phase 1 Exit Criteria：全部 PASS（orm.xml 实体 14 列/唯一键/toPath mandatory/8 值字典/生成物五类齐备；audit 报告 §1）
  - Phase 2 Exit Criteria：全部 PASS（无空方法体/静默跳过；MAX_EDGES fail-fast :311-316；断言 (a)-(d) 测试覆盖；audit §2）
  - Phase 3 Exit Criteria：deleteIndex 12→13 PASS（CodeIndexService :1060）、exportIndex 集合 PASS（Exporter :67/:241/:390）、增量挂接 PASS（:1383-1396，无异常吞掉）；初审计 Major-2（反向依赖分支无 focused test）已修复 = 新增 testRebuildReverseDependencyOnToPathChange 绿；Major-1（design 残留矛盾句）已修复 = §3.2 :101/§4.1 step4/生命周期 bullet 三处更正
  - Closure Gates：端到端链路 PASS（indexDirectory→遍历→getModelDepends→落库→exportIndex 回读，audit Anti-Hollow 节）；null-inject WARN guard 裁定为合法 DI-optional 路径（@Disabled 手工测试装配兼容，非 hollow no-op）；scan-hollow --module nop-code/nop-code-service --severity high exit 0（0 findings）；check-plan-checklist --strict exit 0；check-doc-links --strict exit 0
  - Deferred 分类诚实性：WI2/WI3/WI4/WI6/WI18 均为 roadmap 独立工作项非降级；C7-008 依赖缓存水位为平台既有问题 watch-only（audit §4 确认）
  - Minor-3（service 内 stale useTenant 注释）已修复
  - 全模块回归：346 用例 345 绿（唯一"失败"为 @Disabled 手工类 TestIndexNopEntropyProject 的 fork 环境重置计数，非 WI1 回归）
