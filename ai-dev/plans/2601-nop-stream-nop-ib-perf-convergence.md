# 2601 nop-stream / nop-ib 性能收敛 R3：复核保留项收割 + 剩余候选量化裁定至无 ≥2% 低风险可收割项

> Plan Status: completed
> Last Reviewed: 2026-12-03
> Draft Review: 独立子 agent 对抗性审查（含想象性分析）——3 Major（PF-05 预裁定、Phase 3 基准纪律、Phase 4 重打包门）+ 7 Minor 全部折入；全部代码锚点与等价性主张（C9-008/PF-02/PF-03）经 live code 实核确认成立
> Source: R6 审计 `ai-dev/archived/audits/2026-10/2026-10/2026-10-06-0522-deep-audit-nop-stream-quality-r6/08-performance.md`（PF-01..06，复核保留）+ C9 审计 `ai-dev/archived/audits/2026-10/2026-10/2026-10-14-0130-deep-audit-nop-stream-core-runtime-concurrency/C9-concurrent-perf.md`（C9-001/003/004/006/007/008/009，复核保留）+ Wave7 收敛 `ai-dev/analysis/2026-11-16-wave7-experiment-verdicts.md`（nop-ib exit-2 重试 follow-up）
> Related: 360（R1 收敛，completed）、2279（R2 收敛，completed）——本计划延续同一停止判据与方法论

## Purpose

把 2026-10 两轮独立审计（R6 08-performance + C9）复核保留、且 360/2279 未覆盖的已确认热路径候选逐项收割：机械性浪费项直接实施（focused 测试守护），语义敏感项实测留舍（≥2% 纪律），并对 nop-ib 剩余杠杆（exit-2 重试）量化裁定。停止判据与 360/2279 相同：**所有候选经实测/归因后无任何 ≥2% 低风险可收割项**。

## Current Baseline

（2026-12-03 live repo 实核，所有锚点均已重新验证存在）

- **已确认未修复（逐条 live code 实测确认）**：
  - C9-004（P2）：`SourceReaderOperator.run` 空闲分支 `Thread.yield()`（:426）纯自旋烧核；同模块 `InputGate` 已用 `parkNanos(10ms)` 形态。
  - C9-008（P3）：`StreamElementCodec.resolveValueType` 在 CHM 缓存查询**之前**每记录重跑 `ClassNameValidator.validateClassName`（25 项前缀 startsWith，`ALLOWED_PREFIXES` :16-42）；类注释自证"每记录校验"曾是修复目标、修复只覆盖 forName 半边。
  - C9-001（P2）：`KeyedStreamImpl.FieldAggregationReducer.copyBean` 每记录 `getDeclaredConstructor()` 重扫 + 逐 superclass `getDeclaredFields()` 重建 + 每字段 `setAccessible`；仅聚合目标 Field 有缓存。
  - PF-02（P2）：`PerKeyOrderedBuffer.sortedTimestamps` 对本已有序的 TreeMap keySet 复制后再 `sort`（JDK 契约：TreeMap 迭代序即 comparator 序，冗余可机械证明）；调用方 `EquiJoinOperator.emitMatches` 每记录一次且逐 `valueAt` O(log n) 回查。
  - PF-03（P3）：`PerKeyOrderedBuffer.trimToWatermarkWithKeys` 全量 keySet 扫描 + 逐条 remove；同文件 `trimToWatermark` 已是 `headMap().clear()` 高效形态；`trimToCount`/`trimToCountWithKeys` 同款冗余 sort。
  - C9-009（P3）：`WindowOperator.paneKey` 每记录字符串重建 + `registerActiveWindow` 探针对象分配；同文件 `windowNamespace` 已有单槽 memo 先例（:2550 附近），此为漏修同型兄弟。
  - C9-003（P2）：`CachingTableLookup.evictOldestIfNeeded` 每 miss 触发、每次驱逐一次 O(maxEntries) 全表扫描（工作集超限时每 miss 一次完整迭代）。
  - PF-04（P3）：`WindowOperator.removeTriggerAccumulators`（现位于 core 模块，:1331）每窗口清理对全 accumulator map 做 O(W) `startsWith` 前缀扫描，无 (key,window) 反向索引。
  - PF-05（P3）：`CepOperator.drainDueBuckets` due 时间戳循环内**每 timestamp** 调 `advanceTime`（:1444）→ `SharedBuffer.advanceTime`（:278）两段全量扫描（eventsCount 全迭代 + eventsBufferCache 跨 key 横扫），乘性放大仍在。
  - C9-007（P3）：`InMemoryMaterializationPoint.replay/replayAll` 持锁 O(n) 全量拷贝（类 Javadoc 已声明 correctness-first 边界）。
- **nop-ib**：Wave7 实验矩阵 E1–E6 全部裁定（采纳为默认：无）；登记 follow-up：exit-2 重试**全模块重执行**已执行类（spring-batch 实测 549s/818s = 67% wall）——"仅补缺失类"语义重设计未立项。计划 2600 已关闭（303/303 绿）。
- **方法论延续（360/2279 纪律）**：留舍门槛 ≥2% 实测（方差协议：≥3 重复或误差条重叠 + 2-5% 边界重跑 + 未触碰基准 ±3% 噪声带）；机械性冗余（如 PF-02 冗余 sort）属确定性浪费，以 focused 测试守护实施，不需要 2% 门槛；序列化格式/checkpoint 格式/键格式/close 顺序契约不变。
- **基建现成**：`nop-benchmark/nop-benchmark-stream`（17 基准类）；构建验证走 nop-ib 服务（`~/nop-ib/bin/ib-run check/test`）。

## Goals

- Phase 1–2：收割 7 项机械性/低风险候选（C9-004/008/001、PF-02/03、C9-009、C9-003），每项 focused 测试守护，行为等价。
- Phase 3：语义敏感候选（PF-04、PF-05、C9-007）逐项裁定：低风险可实施则实施+实测，否则量化/归因后归 Deferred（诚实台账）。
- Phase 4：nop-ib exit-2 重试"仅补缺失类"语义——设计 + 实施 + 实测（fail-safe：任何不确定路径回退全模块重跑），或以数据裁定为 Deferred。
- Phase 5：收敛裁定书（convergence-r3）落档；`ai-dev/logs/` + owner docs 同步；独立 closure audit。

## Non-Goals

- 不做格式/协议变更（PF-06 双重 JSON 序列化 = Stage 40 Non-Goal wire 演进候选，维持 Deferred 家族）。
- 不做 BufferPool 批量许可记账（PF-01，2279 已量化关闭 + successor 条件，契约重设计家族）。
- 不换 SharedBuffer guava LocalCache（360 Deferred 家族）。
- 不优化 CEP+RocksDB 组合缺陷（正确性 successor 专项，非 perf 范围）。

## Scope

### In Scope

- `nop-stream/nop-stream-core`：SourceReaderOperator、StreamElementCodec、KeyedStreamImpl、PerKeyOrderedBuffer、EquiJoinOperator、WindowOperator、CachingTableLookup、InMemoryMaterializationPoint
- `nop-stream/nop-stream-cep`：CepOperator（drainDueBuckets）、SharedBuffer（advanceTime）
- `nop-benchmark/nop-benchmark-stream`：按需新增/扩展基准（量化前提）
- `nop-tools/nop-ib`：TestCommand exit-2 重试语义（Phase 4，视裁定）
- `ai-dev/audits/evidence/nop-stream-perf-2601/`：baseline / convergence-r3

### Out Of Scope

- 连接器四模块、fraud-example、nop-stream-runtime 状态后端
- wire 格式、BufferPool 契约、LocalCache 替换（见 Non-Goals）

## Execution Plan

### Phase 1 - 机械性收割批 1：core 热路径（C9-004 / C9-008 / C9-001 / PF-02 / PF-03）

Status: completed
Targets: `nop-stream/nop-stream-core/src/main/java`（SourceReaderOperator、StreamElementCodec、KeyedStreamImpl、PerKeyOrderedBuffer、EquiJoinOperator）

- Item Types: `Fix`

- [x] C9-004：`SourceReaderOperator.run` 空闲分支 `Thread.yield()` → `LockSupport.parkNanos`（对齐 `InputGate.IDLE_PARK_NANOS` 形态；checkpoint 邮件时延预算保持）
- [x] C9-008：`resolveValueType` 校验并入 `DECODED_VALUE_TYPES` 缓存语义——仅缓存 miss（新 name）走校验 + forName；被拒 name 不入缓存、失败语义不变
- [x] C9-001：`FieldAggregationReducer` 一次性缓存 `Constructor` 句柄 + 已 `setAccessible` 的 `Field[]` 快照（transient，open/init 时惰性解析）；`copyBean` 只做 `newInstance` + 缓存数组遍历；copy-on-reduce 语义不变；**沿用 `initField` 既有单 accumulator 类型假设**（单 reducer 实例只服务一种 acc 类），不另造 per-class map
- [x] PF-02：`sortedTimestamps` 删除冗余 `keys.sort(...)`；新增 `sortedEntries(key)` 迭代 `entrySet` 视图（或惰性迭代器），`EquiJoinOperator.emitMatches` 改用它消除逐 `valueAt` 回查
- [x] PF-03：`trimToWatermarkWithKeys` 改 headMap 收集（O(d)）+ `headMap().clear()`；`trimToCount`/`trimToCountWithKeys` 前缀迭代替代全量复制 + sort + 逐删
- [x] 每项 focused 测试：行为等价断言（含校验拒绝路径、late 记录路径、反射无构造器异常路径）；变异探针纪律适用（恢复断言 grep 校验）
- [x] C9-004 专项测试面：源循环 cancel 响应、checkpoint 邮件排干时延、idle→record 唤醒相关 focused 测试点名复跑（`TestSourceReaderOperator*` / `StreamTaskInvokable` 相关）——经全模块 run 一并复跑绿

Exit Criteria:

- [x] 五项修复全部落地，行为等价（focused 测试对修复前行为可判别）——`TestPerfR3HotPathEquivalence` 9/9 + `TestFieldAggregationReducerCopySemantics` 3/3
- [x] `~/nop-ib/bin/ib-run check --paths <变更文件>` 全绿 + core 模块测试全绿（含 C9-004 点名测试面）——core 2079/0/0/2 skipped，exit=0
- [x] No owner-doc update required（行为等价、无契约变化）——若实施中发现行为差异，升级为显式裁定并同步 owner doc
- [x] `ai-dev/logs/` 条目已更新
- [x] 本 Phase 产物独立提交（git commit）

### Phase 2 - 机械性收割批 2：window registry 与 lookup 驱逐（C9-009 / C9-003）

Status: completed
Targets: `WindowOperator.java`、`CachingTableLookup.java`

- Item Types: `Fix`

- [x] C9-009：`paneKey` 单槽 memo（`lastPaneKeyOf(lastKey, lastWindow)`，**值比较形态**（lastKey.equals + lastWindow.equals，与 `windowNamespace` memo 同型）——paneKey 是 (key, window) 纯函数，merge/purge/transfer/clear 均不影响其计算，**无失效点需要**；前提假设：K 的 equals 与 toString 一致（paneKey 走字符串拼接，继承既有行为）；`removeActiveWindow` 双拼接复用一次拼接
- [x] C9-003：`evictOldestIfNeeded` 单次扫描批量驱逐——超限 k = size − maxEntries 时一次 O(n) 遍历选出 k 个最老项一次移除，替代逐项 k 次全表扫描；驱逐集合语义不变（仍按 loadNanos 最老优先）；**并列破序钉死：loadNanos 相同时以同一次迭代的遭遇序破并列**（与现行逐项驱逐的迭代序首个最小项集合等价）
- [x] 每项 focused 测试：paneKey memo 正确性（key/window 切换下值比较命中与穿透）；驱逐语义等价（TTL 续期后不被误逐、批量驱逐集合与逐项驱逐一致、**loadNanos 并列用例**）

Exit Criteria:

- [x] 两项修复落地，focused 测试对修复前行为可判别
- [x] `~/nop-ib/bin/ib-run check` 全绿 + core 模块测试全绿——core 2082/0/0，exit=0
- [x] No owner-doc update required
- [x] `ai-dev/logs/` 条目已更新
- [x] 本 Phase 产物独立提交

### Phase 3 - 语义敏感候选裁定：PF-04 / PF-05 / C9-007

Status: completed
Targets: `WindowOperator.java`（triggerAccumulators）、`CepOperator.java` + `SharedBuffer.java`、`InMemoryMaterializationPoint.java`、evidence 目录

- Item Types: `Fix | Proof`

- [x] PF-04 裁定：评估反向索引的每记录成本（getSimpleAccumulator 每记录注册 vs 每窗口 O(W) 清理）——实施分支必须以 `WindowOperatorProcessElementBench` 扩展档（TRIGGER=COUNT @Param + W 规模参数）before/after 实测裁定（raw 数据入 evidence），非估算；净收益 ≥2% 且低风险才实施 + focused 测试；否则量化归 Deferred（写明 W 规模条件）
- [x] PF-05 裁定：**默认走向 Deferred（draft review Major-1 预裁定）**——per-due-timestamp `advanceTime(ts)` 的逐桶次序是语义本体：`NFA.advanceTime` 在中间 ts 会 timeout 部分匹配并释放 SharedBuffer 节点，上提为单次 `advanceTime(maxTs)` 会在处理前一桶事件之前杀死"该桶仍可延展"的匹配（与 2279 钉死的 advanceTime 序列等价约束直接冲突）。仅当给出**逐 ts 排序下的形式化等价论证**（非测试归纳）且显式裁定推翻 2279 序列钉时才可进入实施；否则量化（drain 次数 × 存量曲线，`CepOperatorBench` 档）归 Deferred
- [x] C9-007 裁定：评估 `replay` 持锁快照引用交换的低风险实现——可保持 `write` 稳态成本与恢复语义则实施 + 恢复 e2e 复跑；否则按已声明边界归 Deferred（类 Javadoc 边界维持）
- [x] 每项裁定证据入 evidence（`ai-dev/audits/evidence/nop-stream-perf-2601/`）

Exit Criteria:

- [x] 三项各有显式裁定（PF-04 实施 / PF-05、C9-007 Deferred + 量化或语义论证），无模糊残留
- [x] 实施项：focused 测试全绿（core 2082/0/0 全量，含既有 trigger-accumulator cleanup/checkpoint 回归；cep/runtime 未触及其状态面——PF-04 只动 core WindowOperator）
- [x] `ai-dev/logs/` 条目已更新
- [x] 本 Phase 产物独立提交

### Phase 4 - nop-ib exit-2 重试"仅补缺失类"语义（Wave7 registered follow-up）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/**`（TestCommand 重试路径）

- Item Types: `Feature`

- [x] 设计裁定：exit-2（missing classes 触发 Maven test-compile 重试）后仅重执行缺失类，并**合并**两轮 fork 结果（既有失败保留在合并结果中， verdict 仍由合并失败数裁定；fail-safe：指纹门不通过 / 缺失类仍缺 / retry fork 不可用 / 编译重试失败 → 全列表重跑或 FAILED 回退）；与 `--rerun-failed`/缓存指纹交互不变（重试路径不写缓存指纹新语义）
- [x] 实施：单元钉（gate 局部变更/嵌套类/主类变更/删除/无快照 7+2 条 + partial merge 合并语义直测 2 条——`mergedRetrySummary` 计数相加、失败明细含 stackTrace 按 fork 序保留）；取消传播沿用既有 per-job 令牌路径未改
- [x] 实测裁定：单元钉 7/7 + nop-ib 全量 310/0 + 重打包门（package-ib.sh + 服务重启后复跑）；端到端 organic exit-2 场景本地不可自然复现（ib 预编译自愈删除 / 强制缺失走 DiscoveryIssueException→differential rerun 旧路径）——如实落 evidence §Phase 4，门控 fail-safe 保证仅在真实 exit-2 生效且严格更省
- [x] 若设计裁定为不可低风险实施：不适用（已实施）

Exit Criteria:

- [x] 设计裁定显式（实施），无半实现残留
- [x] 实施时：`~/nop-ib/bin/ib-run test -pl :nop-ib` 全绿（含新增钉 10 条，合并语义经 `mergedRetrySummary` 直测）——310/0/0+
- [x] 实施时：**重打包门**——`package-ib.sh` 重打包 + stop/start 服务重启后复跑（status + TestNopIbEndToEnd 全链路 1/1 绿，新二进制实跑）
- [x] Deferred 时：不适用（已实施）
- [x] owner doc `docs-for-ai/02-core-guides/incremental-build.md`：行为面变化（exit-2 重试仅在指纹对拍门通过时 partial）已同步
- [x] `ai-dev/logs/` 条目已更新
- [x] 本 Phase 产物独立提交

### Phase 5 - 收敛裁定 + 文档收口 + closure audit

Status: in progress
Targets: `ai-dev/audits/evidence/nop-stream-perf-2601/convergence-r3.md`、owner docs、daily log

- Item Types: `Proof`

- [x] convergence-r3.md 落档：各 Phase 留舍台账 + 剩余候选归属表 + 停止判据复核（机械项以确定性论证为准；测量项以实测为准）
- [x] owner docs 同步核对（`docs-for-ai/02-core-guides/incremental-build.md` exit-2 partial retry 契约已同步；core 行为等价项无 owner-doc 变化）
- [x] 全部触及模块测试复跑绿（core 2082/0/0、nop-ib 310/0/0）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：**本计划触及文档 0 error**（全仓残余 9 条均为 deepwiki/nop-task 既有无关项，plan 2600 收口日志已登记；顺手修复了 source-anchors.md STRM-054 的 MAINT-CLI 陈旧锚点）
- [x] 独立子 agent closure audit + evidence 写入本 plan（R1 REJECTED → 修复轮 → R2 APPROVED，见 Closure Audit Evidence）

Exit Criteria:

- [x] convergence-r3.md 在档且与 plan 台账一致
- [x] 全量相关模块测试绿（core 2082/0/1 skipped、nop-ib 313/0，修复轮复跑）
- [x] check-doc-links --strict：触及文档 0 error（全仓残余 9 条 deepwiki 既有无关项，非本计划引入）
- [x] 独立 closure audit APPROVED，evidence 写入本 plan
- [x] `ai-dev/logs/` 收口条目已更新
- [x] 最终提交

## Closure Gates

- [x] 全部 in-scope 复核保留候选（机械项 + 语义项）已收割或有显式裁定（7 实施 + 1 量化关闭 + 3 Deferred，见 convergence-r3）
- [x] 全部保留优化项行为等价（focused 测试 + 模块全量绿：core 2082/0/1 skipped、nop-ib 313/0）
- [x] 全部留舍判定有证据（机械项确定性论证 / PF-04 A/B 基准实测 / Deferred 形式化论证与契约论证）
- [x] 不存在被静默降级的 in-scope live defect（audit R1 逐项核验 Deferred 诚实性 PASS）
- [x] 受影响 owner docs 已同步（incremental-build.md exit-2 契约；source-anchors STRM-054 锚点修复）
- [x] 独立子 agent closure audit APPROVED（R2，evidence 落下方）
- [x] **Anti-Hollow Check**：R2 审计 live code 逐项抽查修复路径真实生效（parkNanos/缓存 miss 校验/反射缓存/索引维护点/partial merge 直测钉），focused 测试对修复前行为可判别
- [x] `~/nop-ib/bin/ib-run test -pl <触及模块>` 全绿（core 2082/0/1 skipped；nop-ib 313/0）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --severity high` 退出 0（nop-stream 与 nop-tools/nop-ib 双 0）
- [x] style 门：三次提交 nop-cli lint 全过（0 gate diagnostics）+ imports 分组空行已修（audit R2 Finding 5 复核 PASS）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出 0（completed 后复验）

## Deferred But Adjudicated

### PF-05 SharedBuffer.advanceTime / drainDueBuckets 乘性放大（Phase 3 默认裁定走向）

- Classification: `optimization candidate`
- Why Not Blocking Closure: per-due-timestamp advanceTime 次序是 NFA timeout/SharedBuffer 释放语义本体，与 2279 序列等价钉冲突；仅形式化等价论证可推翻（见 Phase 3）
- Successor Required: `yes`（按需，需专项等价论证）

### C9-003 lookup 驱逐（量化关闭——2601 closure audit 修正裁定）

- Classification: `watch-only residual`
- Why Not Blocking Closure: closure audit 实核 `putEntry` 每次只加 1 项并立即驱逐 → 超限恒为 1（over==1 不变量），原实现每 miss 恰好一次 O(n) min-scan 已是该契约下的最优形态；批量改写在稳态 k=1 上是纯分配回归且有并发 TOCTOU——已 revert 回原实现，驱逐语义回归钉（TestBatchEvictionEquivalence 3 条）保留。进一步需有序驱逐结构（契约相邻）。
- Successor Required: `no`（量化证据归档后按需）

### C9-007 replay 快照（裁定维持声明边界）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 无锁 replay = epoch 分段契约重设计（R5 确认快照原子切面即并发契约本体），类 Javadoc correctness-first 边界维持
- Successor Required: `no`（量化证据归档后按需）

### PF-06 双重 JSON 序列化 / BufferPool 批量许可 / LocalCache 替换 / 格式 v2 家族

- Classification: `optimization candidate`（360/2279 既有登记延续）
- Why Not Blocking Closure: 均属格式/契约重设计家族，本计划 Non-Goals 明示
- Successor Required: `no`（既有 successor 条件已在 360/2279 登记）

## Non-Blocking Follow-ups

- PF-05：NFA/SharedBuffer 清理协议专项（需形式化等价论证或协议重设计，见 convergence-r3 归属表）
- C9-007：生产级物化实现时一并消除 replay 持锁拷贝
- benchmark 资产：`WindowOperatorProcessElementBench` 增补 TRIGGER @Param + W 规模档（PF-04 本轮以独立微基准隔离清理路径裁定，端到端档留作 successor 测量口径）

## Closure

Status Note: 收敛 R3 收口：R6/C9 两轮审计复核保留的全部候选 7 项实施（PF-04 A/B 基准 -97%/-99.4% 领衔，其余机械项确定性论证 + 行为等价 focused 测试）、1 项量化关闭（C9-003 revert：over==1 不变量，closure audit R1 修正）、3 项 Deferred（PF-05 形式化非等价 / C9-007 契约重设计 / Deferred 家族延续）；nop-ib exit-2 partial retry（Wave7 registered follow-up）落地并过重打包门。停止判据成立：无 ≥2% 低风险可收割项。core 2082/0/1 skipped、nop-ib 313/0 全绿；check-doc-links 触及文档 0 error；scan-hollow 双 0。
Completed: 2026-12-03

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（fresh session；R1 + R2 同一审计会话两轮）
- Audit Session: R1 REJECTED（1 代码 Blocker：C9-003 over==1 不变量下批量改写为稳态回归 + 并发 TOCTOU；1 plan 一致性 Blocker；2 Major：merge 未直测 + 误引 mergeBatches / bench scope 偏差；Minor 若干）→ 修复 commit `bdcf35cbbd` → R2 复核全部 finding PASS
- Evidence (R2, live code 逐项核验):
  - Finding 1-5 修复逐项 PASS（CachingTableLookup revert + adjudication javadoc;plan Deferred 重写;mergedRetrySummary 直测钉;gate 覆盖 outputDir + main: 前缀 + Windows 归一;bench scope 备注;import 分组/close 清 memo/log 重排/计数更正）
  - 回归：job-7.log（core 2082/0/0/1 skipped）、job-8.log（nop-ib 313/0/0）；scan-hollow 双 exit 0
  - 门禁：`check-plan-checklist.mjs --strict` R2 时点 exit 0（14 项未勾均为 closure-gated 项，本审计即其门）；收口提交后复验 exit 0
  - Watch-only minors 4 条（钉数 10 非 11 / 313 非 310 / R1-fix 日志条目位置 / 重打包）——全部随本收口提交处理（重打包 + 服务重启 SERVICE OK）
  - 提交链：`bdc7c8abd5`（P1）→ `e47b91a8aa`（P2/3）→ `5c577fb95f`（P4）→ `ba5b27ac5c`（P5 docs）→ `bdcf35cbbd`（audit 修复）→ 本收口提交
