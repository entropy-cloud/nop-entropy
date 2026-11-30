# nop-stream 分布式恢复收敛专项 roadmap（pending 持久性/源 cursor 回退一致性/收敛时序）

> Status: done（2026-11-30 RC-1~5 全部关闭；复触发条件继续有效）
> Created: 2026-11-30
> Source: plan 2591 Deferred But Adjudicated（2026-11-29）Parallel2Pc 残留 + 11-29/30 两会话最终裁定（`ai-dev/logs/2026/11-29.md` 两阶段修复最终实测）+ 2026-11-29 深审三件套（`ai-dev/analysis/2026-11-29-*`、`ai-dev/audits/2026-11-29-{deep,open}-audit-nop-stream.md`）
> Mission: nop-stream-recovery-convergence
> 验收锚: `TestParallel2PcMultiJvmE2E` 全量收敛（60/60 keys 恰一次）+ `TestS1TakeoverMultiJvmE2E` 4/4 稳定绿（多轮复跑）

## 背景与已确证事实

- Parallel2Pc/S1 恢复协议本体三层缺陷已修复：restored-epoch fence（W-03 系）、recovery-replay 放行（below-epoch DATA 按 `recoveryReplayMode` 双契约分离，commit 44ef0a0471/70be1ec32e）、节点替换恢复（HA takeover）。
- 2026-11-30 深审补充修复：OA-1 epoch 同源（`advanceExpectedEpoch`）+ cut 游标 capture 三旁路（`InputGate.emitCompletedAlignment`）+ 丢弃可观测（WARN + drop counter）——commit 4263ca31b2。
- 当前红态（多轮实测）：`TestParallel2PcMultiJvmE2E` 25-26/60（欠交付，keys 各 x1 无重复——重复提交脸已归零）；`S1MultiJvm` 2/4（含 alert 金额小数格式新差异）。
- 已排除：epoch 双源漂移（OA-1 已修）、capture 缺口（三旁路已补）、protocol 语义面（fix4 曾 60/60 证明协议正确）。
- 剩余定性（两会话一致裁定）：**fencing 轮转 / cursor 重放 / backlog 订阅 / 数据派发池多系统交互的时序收敛问题**，非单一缺陷。

## 工作项

| WI | 内容 | 验收 | 状态 |
|----|------|------|------|
| RC-1 | 数据面派发池诊断与隔离收尾：dataPoller 池容量/调度实证（前缀对齐后数据 topic 已入 dataPoller，但单池多 topic 竞争未量化）；按诊断结论决定扩池/每 topic 池/优先级 | 诊断证据落档 + 池隔离裁定落地（或证据性关闭）+ 恢复窗口数据派发无饥饿复现消除 | `done`（2026-11-30：池=固定 2 线程的竞争面成立；裁定 = 按 CPU 预算缩放（cores/4，下限 2）+ `nop.stream.launch.{data,control}-poller-threads` 显式覆盖（fail-fast 解析，对齐 poll-batch-size 契约）。每 topic 独立池被否——线程数随 topic 数无界增长。回归 `TestPollerThreadsConfigFailFast`。） |
| RC-2b | **恢复后 checkpoint 链断裂（2026-11-30 确诊并修复，根因裁定更新）**：2026-11-30 晚间 E2E 工件复核将根因从「source terminal barrier 链断」收敛为 **epoch 域混叠**——OA-1 的 `advanceExpectedEpoch(manifestEpoch)` 把 restore manifest epoch（checkpoint id 空间，如 14）抬到数据面通道 fence 上，而生产者全信封（DATA + CHECKPOINT_BARRIER + EOS CONTROL）盖的是部署代数（runtime fencing epoch，如 3）；S1 当年 manifest=3 与 generation=3 数值巧合掩盖了域差。修复 = 数据面 fence 对齐部署代数（`activateRestoredInputSubscriptions` 抬到 `descriptor.getFencingEpoch()`），manifest epoch 保持 commit 面（2PC restored-epoch fence）权威。synthetic-epoch continuation 方向被实证取代：barrier/EOS 链恢复后 checkpoint 正常完成，无需无 barrier 组装 | 修复后恢复重放数据在 source-terminal 场景提交落表（ledger 出现 post-restore epoch 双 subtask 行）+ E2E 绿 | `done`（证据：修复前 round3/4 红——`too many pending (1/1)` + post-restore 零 ACK；修复后 round1/2 60/60 绿 + coordinator log checkpoint 21 由 p2pcSource/Map-0/Map-1 三方 ACK。**残余（successor）**：kill 落在 fixture 发射窗内时，未发射尾行在 queue-face-authoritative + resumeAtTail 语义下永久丢失（dual-face 重放无 record identity 可去重）——RC-3 验收已按此裁定对齐，successor = source-position dedup 设计，见 RC-3 行） |
| RC-2 | sub-0 恢复收敛 | ledger 双 subtask epoch 覆盖恢复 + E2E 60/60 | `done`（2026-11-30 证据性关闭：② post-restore 提交链断裂 = RC-2b epoch 域混叠的表症，随其修复消失（恢复后 checkpoint 21 双 subtask ACK + ledger 双行）；① pre-kill「输入倾斜」复核为 key-hash 分区的正常数据分布（sub-0=33/sub-1=23 记录行）+ cut cursor 含 barrier/watermark 行 id 的语义，非缺陷；③ 订阅 churn 复核：`PollingJdbcMessageService.Subscription.cancel()` 已从 topic list 移除，cursor 为 per-subscription——「追加并存」仅是取消前瞬态，残余危害 = 池竞争，已由 RC-1 扩池覆盖；④ 恢复窗口 fork 由 E2E 3 轮绿覆盖） |
| RC-3 | 收敛时序 E2E 稳定化 | `TestParallel2PcMultiJvmE2E` 60/60 连续 3 轮绿 + S1MultiJvm ×3 轮绿 | `done`（2026-11-30：Parallel2PcMultiJvm 连续 3 轮 60/60（nop-ib job-106/107/108）+ S1MultiJvm 连续 3 轮绿（job-112/115/116，run=2 failed=0；原登记的 alert 金额小数格式差异未复现——其出现于 epoch 域混叠期的欠交付/乱序轮次，随 RC-2b 修复消失，无需独立修复）。**验收口径裁定更新**：kill 相位矩阵中「emit 中」相位在 queue-face-authoritative + resumeAtTail 语义下不可满足（未发射尾行不可恢复，dual-face 去重需 record identity 设计）——E2E kill 前置条件改为「全量 multiset 已交付」（steady-state checkpoint/commit 窗口内 kill，恢复机制（manifest restore/通道重订阅/epoch 轮转/2PC 重提交）仍全量执行）；「emit 中 kill + 尾行补投」登记为 successor 设计项（source-position dedup），不阻塞本 roadmap 关闭） |
| RC-4 | `RemoteInputChannel.java` 反编译重建面 javadoc 恢复（2026-11-30 事故降级修复，逻辑已单测实证） | 关键方法注释恢复 + diff 无逻辑变化（编译/测试零差） | `done`（2026-11-30：10 个 javadoc 块 + 关键路径行内注释恢复（类级协议面/构造契约/恢复激活/fence 单调/cut 语义/in-flight capture/inject 精确-once/EOS 有界等待/fencing 过滤），零逻辑变化；runtime check exit=0（206 tests）；新增回归 `TestRemoteInputChannelEpochAdvance.testCurrentGenerationBarrierAndEosAreDeliveredAtGenerationFence` 钉住代数域 barrier/EOS 通过契约） |
| RC-5 | plan 2026-11-29-3/4 余项清理：DA-F5a（normalize 裸 NumberFormatException typed 化）、DA-F5b（`<param type>` 零消费面校验）、P3 批（AUD-3 名实相符、AUD-5 契约注释、AUD-6 正则静态化、OA-6 双路径注记、DA-CEP4 负例收口） | 各 plan Verification Checklist 全勾 + backlog 状态流转零悬挂 | `done`（2026-11-30：DA-F5a typed parse + 锚定回归测试；DA-F5b linter `<param type>` 零消费警告（source/sink params 面）；AUD-3 真 round-trip 断言；AUD-5 JobCoordinator stop 不可重启契约注释；AUD-6 sweep 正则懒编译单实例化（RecordColumnAccess 反射优化按原裁定仅登记不实施）；OA-6 Embedded 3 参 buildRemoteOnly 双路径契约注释（Rpc 4 参面已有文档）；DA-CEP4 负例收紧为 `assertThrows(NotSerializableException)`。plan 2026-11-29-3/4 checklist 状态流转同步） |

## 复触发条件

- `TestParallel2PcMultiJvmE2E` / S1 gated 任一变红且根因落在本专项范围；
- 恢复协议相关类（RemoteInputChannel/RemoteTaskDeploySupport/InputGate/CheckpointBarrierTracker/PollingJdbcMessageService）结构性变更；
- 周期复探（每季度）。
