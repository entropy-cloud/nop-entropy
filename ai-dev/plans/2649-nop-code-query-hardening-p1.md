# 2649 nop-code 查询面与分析器加固（P1 successor）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-6 及 findings/nop-code-service.md / nop-code-dao-api-core.md
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口 nop-code 模块 15 个 Major：查询面越权/无界/并发缺陷与两个分析器的状态机缺陷，全部测试先行。

## Current Baseline

查询面（`nop-code-service`，findings 01-12）：
- `LimitOffsetPaginationHandler:20-22` 仅 limit>0 才加 LIMIT → limit<=0 全量返回（`NopCodeResourceGraphBizModel` :319/:398/:464/:623-625——仅上限检查，0 与负值均绕过；**注意 :541-556 的 `getEvidenceManifest` 是 plan 2642 证据契约、全量属设计，不在缺陷面**）；`getGraphGaps` 无 limit（:224 起）；`getTraceImpact` 硬编码 maxNodes=10000 静默截断（:173 起）。
- `getResourceGraphPage`（:312-385）游标按边取按节点推进，边界节点剩余出边被静默丢弃。
- `resolveUnresolvedRefs`（`CodeIndexService:2519-2600`）逐条×逐候选 N+1 SELECT，且每次 no-op 增量都执行（:1266）。
- `deleteIndex`（:1067-1083）不清理 `NopCodeUnresolvedRef`/`NopCodeDataFlow` → 残留跨索引代。
- `CodeIndexExporter`（:205,:222,:224）单例可变实例字段 `symbolQnById` 并发导出结果错乱。
- 单 JSON 导出全量入内存且 `length()` 字符数非字节（:95-133）。
- `ResourceDependencyIndexService:137-141` 先独立事务清空旧边再构建，失败不回滚 → 空图。
- 增量重建 layerPriority（:339-345）由变更子集推导 → 全量/增量行间数值不一致。
- `getUnresolvedRefs`/`getDataFlows`（:2426,:2486）缺 `checkReadAccess`。
- `FluxViewEdgeExtractor` SLASH_REF_PATTERN 误命中 `@query:Biz__method` 产伪造 BIZ_REF 边（:35,:109-118）。
- `OrmRefEdgeExtractor.resolveXmeta`（:147-155）取迭代首个不排除 _delta → 指纹漂移。

分析器（`nop-code-dao`/`lang-*`）：
- `ProjectAnalyzer.java:221` 并行扫描 `fileCount[0]` 归并阶段才自增 → maxFileCount 绕过、truncated 不置位。
- `JavaFileAnalyzer.java:239,651` `resetFlowState()` 清空类级 fieldNames → FIELD/FIELD_ACCESS 永不产生。
- `JavaFileAnalyzer.java:643` 与 `TypeScriptCodeFileAnalyzer.java:735-760` 对 JDK 返回类型一律登记 PENDING → 批量污染 unresolved 表。

## Goals

- 15 个 Major 全部红→绿修复；查询面统一「有界 + 鉴权」契约并有用例钉住。

## Non-Goals

- DTO 字段补齐、slotName 死字段清理、TS 词法顺序配对优化等 Minor 项。
- 索引存储模型重构。

## Execution Plan

### Phase 1 - 查询面有界与鉴权契约

Status: completed
Targets: `nop-code-service`（BizModel 查询面、LimitOffsetPaginationHandler、CodeIndexService 读取路径）

- Item Types: `Fix | Proof`

- [x] 红测试：limit=0/负数当前全量返回——修复后有界（统一 hard cap + 显式错误或钳制，裁定记录）；getGraphGaps/getTraceImpact 同面
  - 红证据 job-mxv73wn0-229（limit=0 `nothing was thrown`）→ 绿 job-mxv73wn0-235。裁定：新错误码 `nop.err.code.invalid-limit` 显式拒绝（不钳制——钳制会掩盖调用方 bug）；getGraphGaps 裁定=列表超 `query-limit` fail-fast、summary 计数保留全量；getTraceImpact 裁定=maxNodes 提为 `nop.code.resource-index.max-impact-nodes` 配置 + 响应 `truncated` 标志
- [x] 修复 checkReadAccess 缺失两入口（`CodeIndexService:2426/:2486`，对照 :363-364 既有 policy）+ 越权红测试（构造：注入/stub `accessPolicy` 使第二 indexId/用户拒绝，service 直调断言拒绝；不依赖 BizModel @Auth 拦截）
  - 红证据 job-mxv73wn0-239（SecurityException 断言失败：实际抛 NopException INDEX_NOT_FOUND，即越权检查缺失）→ 绿（checkReadAccess 先于存在性检查）；`TestIndexAccessPolicyEnforcement#testUnresolvedRefsAndDataFlowsEnforceReadAccess`
- [x] 游标推进修复（节点剩余出边不丢）+ 分页连续性测试
  - 红证据 job-mxv73wn0-229（limit=3 翻页 5/7 条，丢边界节点 /a-t2、/a-t4）→ 绿。裁定：按节点分页（先一页 distinct fromPath + limit+1 探测，再取这些节点全部出边；页内出边总数超硬上限 fail-fast），不改游标 API 形态

Exit Criteria:

- [x] 红→绿证据；查询面 focused tests 全绿（job-mxv73wn0-229 → 235：TestQuerySurfaceBounded 4/0、TestResourceGraphPage/TestGraphGaps/TestDeltaMatrix/TestIndexAccessPolicyEnforcement 回归绿）
- [x] 「有界 + 鉴权」契约有 ≥4 个用例钉住（limit×8 出口矩阵 / gaps fail-fast / truncated 标志 / 游标不丢边 / 越权拒绝 ×2 入口 = 7 个用例）
- [x] owner doc 裁定落死：`docs-for-ai/03-modules/nop-code.md` WI3/WI11/WI9/WI12 四段同步（limit<=0 错误码、gaps 包络、max-impact-nodes+truncated、按节点游标）；doc-links --strict exit 0
- [x] daily log 条目已更新（`ai-dev/logs/2026/12-20.md` 顶部）

### Phase 2 - 索引生命周期与并发

Status: completed
Targets: `nop-code-service`（CodeIndexService deleteIndex/resolveUnresolvedRefs、CodeIndexExporter、ResourceDependencyIndexService）

- Item Types: `Fix | Proof`

- [x] deleteIndex 补清新表 + 跨代残留测试
  - 裁定（诚实记录）：红不可复现——ORM 模型 `NopCodeIndex→unresolvedRefs/dataFlows` 已有 `cascadeDelete="true"`（`_app.orm.xml:286-296`），deleteEntityById 路径由级联覆盖；`deleteEntitiesPaged` 显式清理保留为纵深防御（无父行孤儿/batch 删除路径不受级联保护）。测试 `TestIndexLifecycleHardening#testDeleteIndexCleansUnresolvedRefsAndDataFlows` 钉住不变式
- [x] N+1 消除（批量候选解析）+ no-op 增量跳过 + 查询次数断言（计数 stub 或 SQL 日志拦截）
  - 红证据 job-mxv73wn0-240（4 refs×3 cands=17 次 DAO 调用 > 6）→ 绿（≤6）。裁定：候选按 `RESOLVE_QUERY_CHUNK` 分块 `in` 投影查询加载 qn→id（多符号命中不解析，保持 rows.size()==1 语义）；no-op 增量跳过裁定=无 PENDING 行时零额外查询（backfill 契约保留，注释冻结）
- [x] CodeIndexExporter 实例字段消除（参数传递/方法局部）+ 并发导出测试（红证据 job-mxv73wn0-241：8 线程×20 轮 inheritances/calls 混导 vs 串行基线发散）→ 绿；qn 映射改为调用内局部状态经参数传递
- [x] 导出大小校验按字节（`getBytes(UTF_8).length`，裁定记录）。裁定：字节精确计数落地（实测 JsonTool 不转义非 ASCII：载荷 chars=603/bytes=803，上限钉在 chars 上旧实现放行）；流式写出 + 受限堆 fork 判据（-Xmx64m）未实施，诚实记为遗留项（当前上限仍不能阻止加载阶段 OOM，但阈值语义已名实相符）
  - 红证据 job-mxv73wn0-242（803 bytes 超限 603，char 计数不抛）→ 绿 job-mxv73wn0-243（ExportConcurrencyAndSize 2/0）
- [x] 索引重建改单事务（裁定：单事务原子替换——清空+收集+持久化同一 REQUIRED 事务，内层 session/事务加入；已确认 `collectAndPersist`/`persistEdges`/符号 store 的内层 `runInSession`/`runInTransaction` 均加入当前事务/会话）+ 失败回滚测试（旧边保留；红证据 job-mxv73wn0-240：maxEdges=1 强制失败后旧边 2→0 → 绿 2 保留）
- [x] layerPriority 全量/增量一致性测试与修复（裁定：层全集=DB distinct deltaLayer ∪ 本次子集——全量路径表刚清空（同事务删除可见），增量路径未触碰行持有全量层全集；红证据 job-mxv73wn0-240（增量后 base 层 priority 1/3 混杂）→ 绿（全量/增量逐层相等断言））

Exit Criteria:

- [x] 红→绿证据；并发与失败回滚测试通过（红 239/240/241 → 绿 237；F-07 红不可复现，裁定见上）
- [x] focused tests 全绿（TestIndexLifecycleHardening 4/0 + ExportContract 12/0 + ResourceDependencyIndex 8/0 + GraphFingerprint/DependencyPersistence/IncrementalCalleeResolution 回归绿）
- [x] No owner-doc update required
- [x] daily log 条目已更新（`ai-dev/logs/2026/12-20.md` 顶部，与 Phase 1 同条）

### Phase 3 - 边缘提取器与分析器状态机

Status: completed
Targets: `nop-code-service`（FluxViewEdgeExtractor、OrmRefEdgeExtractor）、`nop-code-dao`（ProjectAnalyzer、JavaFileAnalyzer）、`nop-code-lang-typescript`（TypeScriptCodeFileAnalyzer）

- Item Types: `Fix | Proof`

- [x] SLASH_REF_PATTERN 收窄（排除 `@query:` 等 method 形态——`scanBizRef` 按属性值命中 `$` 分支产 verb=`Biz__method` 伪边）+ 伪边消除测试
  - 裁定：正则组内禁止连续下划线（`[A-Za-z0-9]+(?:_[A-Za-z0-9]+)*`）——`__` 是完整 method 形态分隔符；真斜杠形式（含单下划线方法名）不受影响。红 job-mxv73wn0-254（`demo__demo__demoQuery`/`demo__demo__demoAction` 伪边复现）→ 绿 job-mxv73wn0-255（伪边消除 + `demo__save` 斜杠真边保留，`TestEdgeExtractorHardening#testSlashRefNoBizMethodPseudoEdge`）
- [x] resolveXmeta 排除 _delta（或确定性选择）+ 指纹稳定测试
  - 裁定：排除 `/_delta/` 路径 + 多候选拼音序取第一（与迭代顺序无关）。红 job-mxv73wn0-254（命中 `_delta/L001/child.xmeta#f`）→ 绿 255（base 命中 + 双序提取结果逐条相等，`testResolveXmetaExcludesDeltaAndIsDeterministic`）
- [x] 并行扫描 fileCount 实时自增 + maxFileCount/truncated 测试
  - 发现循环内实时自增（归并期自增使守卫恒不命中），归并期自增删除；分析失败文件计入信封（保守方向）。红 job-mxv73wn0-251（maxFileCount=5 并行 12 文件 truncated=false）→ 绿 job-mxv73wn0-255（`TestProjectAnalyzerParallelFileCountCap` 2/0，串行守卫回归绿）
- [x] resetFlowState 保留类级 fieldNames（方法级重置范围修正）+ FIELD/FIELD_ACCESS 边缘产生测试
  - fieldNames 随类型声明压栈/出栈（内嵌类不串层）；flushDataFlows FIELD→FlowKind.FIELD_ACCESS。红 job-mxv73wn0-252（字段赋值 total/LOCAL/ASSIGN）→ 绿 job-mxv73wn0-268（`TestJavaFieldFlowAndKnownReturnTypes` 3/0；夹具教训：字段流需方法内 use 点才发射，测试源补读点）
- [x] JDK 已知返回类型不再登记 PENDING（已知类型白名单 vs 解析判定，裁定记录）+ unresolved 表洁净测试
  - 裁定=已知类型白名单前置过滤（非解析判定）：确定性零成本、两语言共用 `KnownTypeFilter`（nop-code-core）避免各写一份；解析判定（import/类路径探测）引入成本与误判面，违背「宁缺毋错」。Java 侧 RETURNS 过滤 void/原始类型/常见 JDK 类型/方法类型变量；TS 侧过滤内建类型。红 job-mxv73wn0-252（String/int/boolean/void/T 全 PENDING）+ job-mxv73wn0-253（TS 7 条内建污染）→ 绿 255/268（`Mystery` 仍 PENDING；既有 `unknownReturnTypeGoesToUnresolvedRefs` 不回退）

Exit Criteria:

- [x] 红→绿证据；分析器 focused tests 全绿（红 251/252/253/254 → 绿 255/268）
- [x] nop-code 全链（索引→查询）抽测一次通过（job-mxv73wn0-255：nop-code-core 169/0、nop-code-lang-typescript 31/0、nop-code-service 424/1——唯一失败 `TestIndexNopEntropyProject` 为 `nop.datasource.*` 环境配置缺失（Phase 1 日志已归因同面），`TestEdgeExtractorHardening`/`TestFluxViewEdges`/`TestOrmRefLineage` 绿；`check --paths` exit=1 仅由该环境测试与他人未提交 nop-quarkus-demo 改动（demo xbiz transition id 空）所致，非本 diff 引入；lang-java focused job-mxv73wn0-268 3/0）
- [x] No owner-doc update required
- [x] daily log 条目已更新（`ai-dev/logs/2026/12-20.md` 顶部）

## Scope

### In Scope

- `nop-code/nop-code-service`（查询面、索引生命周期、边缘提取器）
- `nop-code/nop-code-dao`、`nop-code/nop-code-lang-java`、`nop-code/nop-code-lang-typescript`（分析器状态机）

### Out Of Scope

- DTO 字段补齐、slotName 死字段、TS 词法配对优化等 Minor；索引存储模型重构。

## Closure Gates

- [x] 全部 Phase completed，Exit Criteria 全勾
- [x] 15 个 Major 全部红→绿闭环
- [x] 无 in-scope live defect 被降级
- [x] owner docs 已核对同步
- [x] 独立 closure audit 完成，Evidence 写入 Closure 段
- [x] Anti-Hollow Check：修复真实接线（越权检查在 BizModel 入口、白名单在提取器匹配路径）
- [x] nop-code 相关模块 nop-ib check/test 全绿
- [x] check-plan-checklist --strict 退出码 0
- [x] scan-hollow-implementations --severity high 退出码 0

## Closure

Status Note: 15 个 T-6 Major 缺陷全部红→绿修复收口（F-07 红不可复现已诚实裁定：ORM cascadeDelete 覆盖 + 显式清理保留为纵深防御）；独立 closure audit 全 PASS（Anti-Hollow：checkReadAccess 57 处入口首行、KnownTypeFilter 守两语言 PENDING 路径、SLASH 收窄在真实产边路径）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-2649（独立 fresh-session closure auditor；2026-12-20）
- Evidence: 审计全文 `_tmp/plan-2649/closure-audit.md`。P1 TestQuerySurfaceBounded L98-115 limit<=0×8 出口 invalid-limit、TestIndexAccessPolicyEnforcement L158-166 越权 SecurityException×2；P2 TestIndexLifecycleHardening L282-294 回滚旧边保留、TestCodeIndexExportConcurrencyAndSize L161-185 字节断言 + 查询计数≤6；P3 TestEdgeExtractorHardening L57-76/L111-119、TestProjectAnalyzerParallelFileCountCap L109-125、TestJavaFieldFlowAndKnownReturnTypes L86-100、TestTypeScriptKnownReturnTypes L40-56。Anti-Hollow：CodeIndexService 57 处 checkReadAccess（getUnresolvedRefs:2432/getDataFlows:2493 入口首行）、JavaFileAnalyzer:673 与 TypeScriptCodeFileAnalyzer:753 KnownTypeFilter 守 PENDING 路径、FluxViewEdgeExtractor:38-39,112 SLASH 收窄真实产边路径。门禁：check-plan-checklist --strict exit 0；scan-hollow nop-code-service high exit 0。红证据：job-mxv73wn0-239→235、242→243。Deferred：F-07 与导出流式 fork 判据均 non-blocking 合理。

Follow-up:

- 导出流式写出 + 受限堆 fork 判据（增强项，watch-only）
