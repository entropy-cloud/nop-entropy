# nop-stream-perf-2601 裁定与证据台账（Phase 3 语义敏感候选）

> Date: 2026-12-03
> 方法论：延续 360 / 2279（≥2% 实测门槛 + 方差协议 + 停止判据 = 无 ≥2% 低风险可收割项）
> 机械性修复项（Phase 1/2）的确定性论证与 focused 测试见 plan 2601 各 Phase 台账与 daily log。

## PF-04 — removeTriggerAccumulators 反向索引（实施）

- 修复：`triggerAccumulatorIndex`（pane prefix → stateKeys）反向索引，维护点仅 accumulator 创建（`getSimpleAccumulator` 创建分支）与 restore 重建（`restoreState`）——**每记录路径零变更**（触发器每记录只走 `accums.get(stateKey)` 命中分支，不触索引）。清理从 O(W) 全表 `startsWith` 扫描降为 O(该 pane 条目数) 定向删除；索引缺失条目走原前缀扫描 fail-safe（不静默泄漏）。
- 行为等价性：索引键 = 与旧实现完全相同的 pane prefix 字符串；name 含分隔符的畸形 name 会索引到错误 prefix → `index.remove(prefix)` miss → fail-safe 全扫兜底（同旧行为），stale index 条目只造成幻影删除（no-op），任何情况都不产生错误删除或泄漏。
- focused 回归：既有 `TestWindowOperatorTriggerAccumulatorCleanup`（purge/timer/merge 三路径）+ `TestTriggerAccumulatorsCheckpoint`（snapshot/restore 含 dead-entry 检查）覆盖全部维护点（创建/restore/清理），实施后全绿。
- A/B 基准：`TriggerAccumulatorCleanupBench`（prefix-scan vs indexed，W=100/1000/10000，self-restoring pane entries）——raw 数据见本目录 `bench-pf04-raw.txt`。

## PF-05 — drainDueBuckets per-due-timestamp advanceTime 上提（Deferred，形式化非等价论证）

**裁定：Deferred（按 plan 预裁定，形式化论证成立，无等价实现路径）。**

论证（live code：`NFA.advanceTime` `nfa/NFA.java:266-294`、`SharedBuffer.advanceTime` `:274-290`、`CepOperator.drainDueBuckets` `:1422-1465`）：

1. 现语义为 per-due-timestamp 严格次序：对升序的每个 due ts 先 `advanceTime(nfaState, ts)` 再 `processEvent` 该桶事件。`NFA.advanceTime(T)` 做两件事：(a) `timeoutPartialMatches`——把到期点 < T 的部分匹配置为 timed-out 并**释放其 SharedBuffer 节点**；(b) `advanceComputationStates` 把存活匹配推进到 T。
2. 若上提为单次 `advanceTime(maxTs)`：在 ts1 桶事件处理**之前**，所有到期点 ∈ [ts1, maxTs) 的部分匹配已被 timeout 并释放——而这些匹配本可被 ts1 桶事件延展（pattern 的中间 continue 边）。匹配结果集合改变（减少 timed-out 结果 / 减少 match），非行为保持。
3. `SharedBuffer.advanceTime(T)`（`eventsCount` 全迭代 + `eventsBufferCache` 跨 key 横扫）会提前剪除 timestamp ∈ [ts1, maxTs) 的 buffer 条目，ts1 的 `processEvent → materializeMatch` 引用这些条目构造完整匹配——提前剪除导致匹配构造失败。
4. 与 2279 钉死的 advanceTime 序列等价约束直接冲突（2279 Phase 2 (b)：仅对有桶 ts 逐个 advanceTime 是行为保持边界的一部分）。逐 ts 中间态有可观测输出差异（timed-out matches 是 CEP 输出流的一部分），无法以等价方式合并扫描；`eventsCount` 有序化 / cache 定向删除需状态格式或缓存键结构变更（MapState 键无序），属 Deferred 家族。

量化形态（已有证据，无需重测）：R6 审计 PF-05 的乘性放大论证（O(due × (E_k + C)) 每水印每 key）成立；单点收益需上述不可行等价改造才能收割 → 归 Deferred，successor 条件 = NFA/SharedBuffer 清理协议专项设计（与 CEP 状态增量化 Deferred 家族同域）。

## C9-007 — InMemoryMaterializationPoint replay 持锁 O(n) 拷贝（Deferred，声明边界维持）

**裁定：Deferred（类 Javadoc 声明的 correctness-first 边界维持）。**

论证：消除"恢复窗口生产者停摆"需把写路径改为无锁结构（volatile 不可变段 / 按 epoch 分段 List / 写时复制）——`replay(fromEpoch)` 的 epoch 过滤语义 + `write` 的 epoch 单调守卫（`:141` recovery plane >= in-flight uncommitted 约束）+ 快照原子切面（R5 复核确认 "write/replay 全 synchronized，T3 快照是原子切面"）构成并发契约，无锁化是数据结构契约重设计而非低风险单点；且类文档明示生产级物化为后续优化候选（correctness-first）。写路径稳态成本 <1% 单核（C9 审计量化），风险集中在恢复窗口——归入生产级物化实现 successor 一并处理。

## 留舍台账汇总（Phase 1–3）

| 候选 | 裁定 | 证据 |
|---|---|---|
| C9-004 yield→parkNanos | 实施（机械） | focused + 全模块绿；空闲 CPU 占空比论证（C9 审计） |
| C9-008 校验入缓存 | 实施（机械，等价已审查确认） | TestPerfR3HotPathEquivalence 9/9 |
| C9-001 反射元数据缓存 | 实施（机械，单类型假设沿用） | TestFieldAggregationReducerCopySemantics 3/3 |
| PF-02 冗余 sort 删除 | 实施（机械，JDK 契约可证明） | 排序契约 focused 测试 |
| PF-03 headMap/前缀迭代 | 实施（机械，同文件高效形态对齐） | trim 变体 dropped 集合测试 |
| C9-009 paneKey memo | 实施（机械，纯函数无失效点） | TestWindowPaneKeyMemo |
| C9-003 批量驱逐 | 实施（机械，驱逐集合等价钉死并列破序） | TestBatchEvictionEquivalence |
| PF-04 反向索引 | 实施（每记录路径零变更 + A/B 基准） | 本文档 + bench-pf04-raw.txt |
| PF-05 advanceTime 上提 | **Deferred**（形式化非等价论证） | 本文档 §PF-05 |
| C9-007 replay 持锁 | **Deferred**（契约重设计，声明边界） | 本文档 §C9-007 |
