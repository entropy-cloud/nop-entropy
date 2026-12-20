# 2649 nop-code 查询面与分析器加固（P1 successor）

> Plan Status: active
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

Status: planned
Targets: `nop-code-service`（BizModel 查询面、LimitOffsetPaginationHandler、CodeIndexService 读取路径）

- Item Types: `Fix | Proof`

- [ ] 红测试：limit=0/负数当前全量返回——修复后有界（统一 hard cap + 显式错误或钳制，裁定记录）；getGraphGaps/getTraceImpact 同面
- [ ] 修复 checkReadAccess 缺失两入口（`CodeIndexService:2426/:2486`，对照 :363-364 既有 policy）+ 越权红测试（构造：注入/stub `accessPolicy` 使第二 indexId/用户拒绝，service 直调断言拒绝；不依赖 BizModel @Auth 拦截）
- [ ] 游标推进修复（节点剩余出边不丢）+ 分页连续性测试

Exit Criteria:

- [ ] 红→绿证据；查询面 focused tests 全绿
- [ ] 「有界 + 鉴权」契约有 ≥4 个用例钉住
- [ ] owner doc 裁定落死：grep `docs-for-ai/03-modules/nop-code*.md` 查询面/limit/鉴权描述并同步，结论记录
- [ ] daily log 条目已更新

### Phase 2 - 索引生命周期与并发

Status: planned
Targets: `nop-code-service`（CodeIndexService deleteIndex/resolveUnresolvedRefs、CodeIndexExporter、ResourceDependencyIndexService）

- Item Types: `Fix | Proof`

- [ ] deleteIndex 补清新表 + 跨代残留测试
- [ ] N+1 消除（批量候选解析）+ no-op 增量跳过 + 查询次数断言（计数 stub 或 SQL 日志拦截）
- [ ] CodeIndexExporter 实例字段消除（参数传递/方法局部）+ 并发导出测试（策略：N 线程×M 轮导出两个 symbolQn 不同的 indexId，逐份对比串行基线；红证据允许一次性红记录，不要求必红重放）
- [ ] 导出大小校验按字节（`getBytes(UTF_8).length` 或流式估算，裁定记录）+ 可观测判据：超阈值索引导出在受限堆（如 -Xmx64m 的 fork）内完成不 OOM
- [ ] 索引重建改单事务（或构建成功后原子替换，先确认 `collectAndPersist` 自身事务/session 边界后裁定落死）+ 失败回滚测试（旧边保留）
- [ ] layerPriority 全量/增量一致性测试与修复

Exit Criteria:

- [ ] 红→绿证据；并发与失败回滚测试通过
- [ ] focused tests 全绿
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

### Phase 3 - 边缘提取器与分析器状态机

Status: planned
Targets: `nop-code-service`（FluxViewEdgeExtractor、OrmRefEdgeExtractor）、`nop-code-dao`（ProjectAnalyzer、JavaFileAnalyzer）、`nop-code-lang-typescript`（TypeScriptCodeFileAnalyzer）

- Item Types: `Fix | Proof`

- [ ] SLASH_REF_PATTERN 收窄（排除 `@query:` 等 method 形态——`scanBizRef` 按属性值命中 `$` 分支产 verb=`Biz__method` 伪边）+ 伪边消除测试
- [ ] resolveXmeta 排除 _delta（或确定性选择）+ 指纹稳定测试
- [ ] 并行扫描 fileCount 实时自增 + maxFileCount/truncated 测试
- [ ] resetFlowState 保留类级 fieldNames（方法级重置范围修正）+ FIELD/FIELD_ACCESS 边缘产生测试
- [ ] JDK 已知返回类型不再登记 PENDING（已知类型白名单 vs 解析判定，裁定记录）+ unresolved 表洁净测试

Exit Criteria:

- [ ] 红→绿证据；分析器 focused tests 全绿
- [ ] nop-code 全链（索引→查询）抽测一次通过
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

## Scope

### In Scope

- `nop-code/nop-code-service`（查询面、索引生命周期、边缘提取器）
- `nop-code/nop-code-dao`、`nop-code/nop-code-lang-java`、`nop-code/nop-code-lang-typescript`（分析器状态机）

### Out Of Scope

- DTO 字段补齐、slotName 死字段、TS 词法配对优化等 Minor；索引存储模型重构。

## Closure Gates

- [ ] 全部 Phase completed，Exit Criteria 全勾
- [ ] 15 个 Major 全部红→绿闭环
- [ ] 无 in-scope live defect 被降级
- [ ] owner docs 已核对同步
- [ ] 独立 closure audit 完成，Evidence 写入 Closure 段
- [ ] Anti-Hollow Check：修复真实接线（越权检查在 BizModel 入口、白名单在提取器匹配路径）
- [ ] nop-code 相关模块 nop-ib check/test 全绿
- [ ] check-plan-checklist --strict 退出码 0
- [ ] scan-hollow-implementations --severity high 退出码 0

## Closure

Status Note: （待关闭时填写）
Completed: （待填写）

Closure Audit Evidence:

- Reviewer / Agent: （待填写）
- Evidence: （待填写）
