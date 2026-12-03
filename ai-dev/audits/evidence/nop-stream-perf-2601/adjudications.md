# nop-stream-perf-2601 裁定与证据台账（Phase 3 语义敏感候选）

> Date: 2026-12-03
> 方法论：延续 360 / 2279（≥2% 实测门槛 + 方差协议 + 停止判据 = 无 ≥2% 低风险可收割项）
> 机械性修复项（Phase 1/2）的确定性论证与 focused 测试见 plan 2601 各 Phase 台账与 daily log。

## PF-04 — removeTriggerAccumulators 反向索引（实施）

- 修复：`triggerAccumulatorIndex`（pane prefix → stateKeys）反向索引，维护点仅 accumulator 创建（`getSimpleAccumulator` 创建分支）与 restore 重建（`restoreState`）——**每记录路径零变更**（触发器每记录只走 `accums.get(stateKey)` 命中分支，不触索引）。清理从 O(W) 全表 `startsWith` 扫描降为 O(该 pane 条目数) 定向删除；索引缺失条目走原前缀扫描 fail-safe（不静默泄漏）。
- 行为等价性：索引键 = 与旧实现完全相同的 pane prefix 字符串；name 含分隔符的畸形 name 会索引到错误 prefix → `index.remove(prefix)` miss → fail-safe 全扫兜底（同旧行为），stale index 条目只造成幻影删除（no-op），任何情况都不产生错误删除或泄漏。
- focused 回归：既有 `TestWindowOperatorTriggerAccumulatorCleanup`（purge/timer/merge 三路径）+ `TestTriggerAccumulatorsCheckpoint`（snapshot/restore 含 dead-entry 检查）覆盖全部维护点（创建/restore/清理），实施后全绿。
- A/B 基准：`TriggerAccumulatorCleanupBench`（prefix-scan vs indexed，W=100/1000/10000，self-restoring pane entries）——**scope 备注（closure audit Finding 4）**：plan 原文指定扩展 `WindowOperatorProcessElementBench`（TRIGGER=COUNT @Param + W 档），实际落地为独立微基准、不实例化 WindowOperator——理由：该基准隔离清理路径本身的 O(W)→O(pane) 对比（A/B 同构），端到端档无既有参数需新建；plan 已在 Non-Blocking Follow-ups 登记端到端 TRIGGER/W 档为 successor 测量口径。raw 在档 `ai-dev/audits/evidence/nop-stream-perf-2601/bench-pf04-raw.txt`（本文件旁；另有工作副本 `_tmp/nop-stream-perf-2601/`）。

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
| C9-003 批量驱逐 | **量化关闭 + revert**（closure audit 裁定） | over==1 不变量（putEntry 每次仅超限 1 项）；TestBatchEvictionEquivalence 3 条转驱逐语义回归钉 |
| PF-04 反向索引 | 实施（每记录路径零变更 + A/B 基准） | 本文档 + bench-pf04-raw.txt |
| PF-05 advanceTime 上提 | **Deferred**（形式化非等价论证） | 本文档 §PF-05 |
| C9-007 replay 持锁 | **Deferred**（契约重设计，声明边界） | 本文档 §C9-007 |

### PF-04 A/B 基准实测（bench-pf04-raw.txt，JMH 1.33，-f1 -wi3 -w1s -i5 -r1s，2026-12-03）

| W（活窗口条目数） | cleanupPrefixScan（旧） | cleanupIndexed（新） | Δ |
|---|---|---|---|
| 100 | 750±999 ns | 169±210 ns | ≈-77% |
| 1000 | 4225±882 ns | 116±32 ns | **-97%** |
| 10000 | 48108±23855 ns | 281±523 ns | **-99.4%**（O(W) 扫描形态消除，残留为 HashMap 操作） |

旧实现随 W 线性放大（100→10000 增长 64×），新实现为常数级（W 无关）——远超 ≥2% 门槛，实施保留。

## Phase 4 — nop-ib exit-2 重试"仅补缺失类"（实施 + 验证记录）

- 实施：TestCommand exit-2 重试块改为 partial retry——Maven test-compile **前后 test-classes + main-classes 字节码指纹对拍门**（snapshotTestClassHashes 同时覆盖 `testOutputDir` 与 `outputDir`，主类任何变更即回退全列表重跑 = 2601 前行为；closure audit Finding 3 gate-scope-gap 修复）。partial 路径合并两轮 fork 结果（`mergedRetrySummary`：计数相加、失败明细原样保留含 stackTrace）+ 显式 warning（"missing-class partial retry: re-executed only N missing class(es); M tests reused"）。路径分隔符统一归一为 `/`（Windows 对拍一致性）。
- 单元钉：`TestMissingClassPartialRetry` 10 条——gate 8 条（提取/仅缺失变更 true/嵌套类 true/已执行类变更 false/删除 false/**主类变更 false**/无快照或无缺失 false/无目录 null）+ **partial merge 直测 2 条**（`mergedRetrySummary`：计数相加、原始失败条目含 stackTrace 按 fork 序拼接；closure audit Finding 3 修复——原实现为内联合并、误引 `TestWave7ExperimentKnobs.mergeBatches`，已抽出纯函数并直测）。
- 全量：nop-ib 310/0/0 绿；**重打包门已过**：`package-ib.sh` 重打包 + stop/start 服务重启后新二进制生效（job-1 status 正常）。
- 端到端场景记录（诚实台账）：本地无法自然复现 organic exit-2——(a) ib 预编译对外部删除 test-classes 自愈（删除后跑 test 直接重编译，不产生 exit 2）；(b) `--no-compile` 强制缺失时 IbJUnitRunner 的 `launcher.discover` 对不可解析 ClassSelector 抛 DiscoveryIssueException → fork exit 1 → 走既有 differential rerun（fails identically → genuine failure），非 exit-2 路径。exit-2 的真实发生域是外部项目的陈旧 discovery + 生成测试源编译（wave6/wave7 记录）。partial retry 的门控 fail-safe 设计保证任何不确定形态回退旧行为，故该路径只能在 exit-2 真实发生时生效且严格更省（缺失类子集 vs 全模块）。
