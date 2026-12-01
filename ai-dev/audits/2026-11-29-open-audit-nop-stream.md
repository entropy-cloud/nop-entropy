# 2026-11-29 nop-stream 开放式对抗审计报告

> Audit Status: adjudicated（OPEN 发现主 agent 复核定级；S1 根因经日志工件取证）
> Audit Type: open-ended adversarial
> Mission: nop-stream-open-audit-2026-11-29
> 方法: 从「声明了的语义保证，在哪些可构造执行序列下不成立」出发，五组攻击向量（exactly-once/恢复收敛、不变量逐条、水位时间、WIP 边界、S1 取证）；InputGate 级确定性探针实证（用毕删除）；S1 诊断只读既有工件 `_tmp/mini-stream-cluster/1795946763631-1/logs/tm-{0,1}.log`
> 基线去重: DA-*（2026-11-29 分析报告）、WIP-1~8、backlog、AR-02、P2-INV-7

## 按严重程度分布

| 级别 | 数量 | 条目 |
|---|---|---|
| P0 | 0 | — |
| P1 | 1 | OA-1 |
| P2 | 3 | OA-2/3/4 |
| P3 | 2 | OA-5/6 |
| 勘误 | 1 | AR-02 表述过时 |

## OPEN 发现

### [OA-1]【P1·新发现】恢复重部署数据面 epoch 失配 → 现行代数据被静默丢弃（S1 takeover bug 独立根因）

- **位置**: `nop-stream-runtime/.../transport/RemoteInputChannel.java:795-802`（epoch 过滤 `epochId != expectedEpochId && !dataFaceReplay` 丢弃；replay 豁免仅覆盖 `epochId < expected`）× `RemoteGraphExecutionPlanBuilder` 构造 epoch（来自 `descriptor.getFencingEpoch()`）。
- **工件实锤**: 恢复从 `EpochManifest epoch 3` 恢复状态（tm-1.log:782/:1142），但重部署 cep-3 的 channel 以 `expectedEpochId=1` 构造/订阅（tm-1.log:941/:1117）；在产 producer 写 epoch 2/3 信封 → `expected=1, got=2/3 type=STREAM_RECORD/WATERMARK` 全部丢弃（tm-1 共 191 条 drop：43 record + 69 watermark + barrier 级 42/79；tm-0 另 42；**仅 DEBUG 日志**，无 typed 失败）。
- **定性**: got &gt; expected 不属 replay 豁免面，数据按 fencing 方向被"正确地"丢弃——违反 no-silent-loss；状态面用 manifest epoch（3）、数据面用 descriptor epoch（1），**双源漂移**。kill 前正常因全集群同处 epoch 1。
- **与 WIP 关系**: 当前 WIP diff 未触碰 epoch 分配——该缺陷在 WIP 代码中依然存在；**不先修 OA-1，WIP 的游标修复在 S1 场景会继续表现为零输出**。
- **修复方向**: consumer expected 取 restore manifest epoch（与状态面同源）或 data-face 单调取 max；`got > expected` 的 data-face 丢弃升级 typed WARN/计数器。

### [OA-2]【P2】游标缺失面配置级确定性触发（WIP-1 探针实证 + 触发面收窄）

- 探针实证：finished-channel 路径与 aligned→unaligned 回退路径发出的 barrier，`consumePendingChannelCursors()` 返回 **null**。**无需故障注入**：`unalignedCheckpointEnabled=true` 的 STRICT_EXACTLY_ONCE 作业凡走回退路径的 checkpoint 快照必然缺游标 → 恢复即重复 commit。WIP-1 定级维持，证据升级。

### [OA-3]【P2】cursorThroughBarrier trim 魔数可构造反例（WIP-6 攻击性改写）

- 探针实证：同一 channel dispatch 10 个 in-flight barrier 后 `cursorThroughBarrier(1) = -1`（trim `removeIf(k < barrierId - 8)`）。可达条件 = 对齐窗口内存活 ≥9 checkpoint id（周期触发+超时中止循环即可累积）。触发后该 channel 静默排除出 cut → from-start 重放。建议按「已完成最大 barrierId」清理而非固定窗口。

### [OA-4]【P2 候选】CEP PT 模式恢复后 future deadline 定时器被提前击发

- `open()` 重臂只注册每键 `first()+1`（CepOperator.java:571）；`onProcessingTime` STEP 2 以 `drainDueBuckets(nfaState, Long.MAX_VALUE, ...)` 不限时排空该键全部 bucket。宕机窗口后恢复：first 已过期 → 立即 fire → MAX_VALUE 排空同键**未到期**定时器 → 模式 TIMEOUT 早于声明时限触发。仅在恢复后首 fire 显形。代码级论证，未跑 harness。

### [OA-5]【P3】restored-epoch fence 非单调

- `TwoPhaseCommitSinkFunction.restoreFromEpoch:310` 直接 `fence = epochId`（无 max）。从更老 savepoint（S&lt;N，不变量 #6 允许）原地重恢复 → fence 回落 → (S,N] stale barrier 不再被 fence。建议 `fence = max(fence, epochId)` + 低位重恢复裁定重置 pendingCommits。

### [OA-6]【P3】buildRemoteOnly 双路径残余

- `RpcDistributedExecutor.java:354` / `EmbeddedDistributedExecutor.java:295` 仍用 4 参 `buildRemoteOnly`（restoreDeferred=false）——coordinator 侧正确，但 deferral 只闭合 TM descriptor 单一路径，任何绕过 `SubtaskPlanBuilder.buildSubtaskPlan` 的未来部署面静默回退 from-start。（WIP-2 补充）

### [勘误] AR-02 表述过时

- CEP timer ledger 现已入快照（`CEP_EVENT_TIME_TIMERS`，CepOperator.snapshotState:847-880），PT 模式 open 期按 ledger 重臂 + fire 链式重臂均在案。AR-02「CEP PT 定时器不做快照」表述过时，建议复核关闭。

## CLOSED 攻击（防御点确认）

- **A3** STRICT_EXACTLY_ONCE 主路径 aligned 游标语义：per-barrierId 记录 + 单 in-flight + 排他下界订阅，未找到丢/重序列。
- **不变量 #4** barrier source 线程注入：RPC→mailbox 邮件注入（StreamSourceOperator:300-345）；有意豁免 = source finished 后 RPC 直注（EOS 后无交错面，有界）。P3 观察项：已完成任务的迟到 trigger 会再拍快照并 ACK（RunningTask.java:149-163）。
- **不变量 #5** manifest durable 前不 commit：finishCommit 仅由 notifyCheckpointComplete 触发，失败分支只 retain pending。
- **不变量 #9** timer state：窗口 CLOSED；CEP 大体 CLOSED（见 OA-4 恢复边界）。
- **不变量 #12** StreamRequirement：compile 门（StreamExecutionEnvironment:474-482）+ runtime 门 B 双相校验在案；残留 = 恢复重部署不重跑 connector-consistency（指纹校验兜底，低风险）。
- **C3 水位/时间**：idle 回归 `newMin > oldMin` 守卫、全 idle 回落只影响查询面、MAX_WATERMARK/多输入死锁均闭合。

## D 组：WIP 边界复核补充

- `activateRestoredInputSubscriptions` 的 `getInputGate()==null` 静默 return：仅 source 顶点（无 channel），实际无害——**WIP-5 定级下调 P3**。
- S1 bug note 的「Next Steps 1/2（订阅/游标诊断、NFA dump）」可跳过：订阅以 cursor=0 正常启动且轮询推进到队尾（3143 次查询），记录根本未进本地队列，直接核对 OA-1 的 drop 日志即可复核。

## 总体对抗结论

- **声明语义置信度：主路径中高、恢复收敛面中低。** 15 条不变量结构性防御经逐条攻击仍成立，主路径 exactly-once 未找到反例。
- Parallel2Pc 恢复协议在当前工作区状态**不具备声明语义成立的资格**：OA-1（静默丢输出）比 WIP-1（重复输出）更严重；OA-2/OA-3 使重复交付面在配置级可确定性触发。
- **共性模式**：两处 OPEN 均为「恢复时两个本应同源的代数/游标采用了不同来源」（descriptor epoch vs manifest epoch；单点 capture vs 多完成路径）。successor plan 收口原则 = **恢复面单一 epoch/游标权威**。
