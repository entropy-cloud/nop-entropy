# nop-stream 分布式恢复收敛专项 roadmap（pending 持久性/源 cursor 回退一致性/收敛时序）

> Status: active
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
| RC-1 | 数据面派发池诊断与隔离收尾：dataPoller 池容量/调度实证（前缀对齐后数据 topic 已入 dataPoller，但单池多 topic 竞争未量化）；按诊断结论决定扩池/每 topic 池/优先级 | 诊断证据落档 + 池隔离裁定落地（或证据性关闭）+ 恢复窗口数据派发无饥饿复现消除 | `todo`（初步：池=固定 2 线程 vs 恢复窗口 ~4 数据 topic × 50ms 固定延迟 JDBC 轮询，竞争面成立；未量化到延迟分布） |
| RC-2b | **恢复后 checkpoint 链断裂（2026-11-30 深夜确诊为欠交付主根因，待修复）**：kill 时 source fixture 已耗尽 → source terminal → barrier 链断 → 恢复后新 checkpoint 永不完成 → 每次 in-flight pending 占满 `maxConcurrent=1`（实测 `too many pending checkpoints (1/1)` ×446 次）→ sink 的 pendingCommits（恢复重放的 40 键）永不提交。修复方向 = finished-source checkpoint continuation：source terminal 后周期触发改为无 barrier 的 synthetic epoch（ACK 集排除 terminal source，直接从存活参与者快照组装——机制骨架已存在于显式 savepoint 的 terminal tombstones 组装路径 `tryTriggerCheckpointWithReason`，需扩展到 periodic 触发 + JobTerminationMode 兼容裁定） | 修复后恢复重放数据在 source-terminal 场景提交落表（ledger 出现 post-restore epoch 双 subtask 行）+ E2E 绿 | `diagnosed`（证据：`too many pending (1/1)` ×446 + `commit(N) no pending batch` + ledger 无 14+ 提交 + 20/60 全部为 sub-1 域） |
| RC-2 | sub-0 恢复收敛（**2026-11-30 诊断已收敛到证据链，待修复**）：① **pre-kill 输入饥饿**——ledger 实证 epochs 1-13 仅 sink sub-1 提交（epoch 0 后 sink sub-0 零提交），map sub-0 cut cursor=10 vs map sub-1=179，输入倾斜发生**在 kill 之前**；② **post-restore 提交链断裂**——kill 后 epochs 14+ 双 subtask 均零提交（`commit(N) no pending batch`），恢复轮次内 59 条 stale CHECKPOINT_BARRIER 被合法 fencing 丢弃（数据行未被丢）；③ **订阅churn**——`PollingJdbcMessageService.subscriptions` 每 topic List 每次 activate 追加，多轮 redeploy 产生同 topic 多订阅并行消费/取消竞态（实测同 topic 尾部 poll cursor 已推到 1732 而新订阅仍应从 10 起播）；④ 恢复多轮 redeploy（07:08:01-03 三轮）叠加 tm-1 进程重启窗口 | ledger 双 subtask epoch 覆盖恢复 + E2E 60/60 | `diagnosed`（证据：`_tmp/mini-stream-cluster/1795993653139-1/` + H2 dump；修复方向：a. pre-kill 输入倾斜独立诊断（poller 线程 2 vs topic 数 or 激活前订阅窗口）；b. 恢复期 stale-barrier 对恢复后首轮 checkpoint 的阻断路径；c. 订阅生命周期收敛——按 topic 幂等替换而非追加） |
| RC-3 | 收敛时序 E2E 稳定化：kill 时点/检查点时序矩阵（kill 发生在 emit 中的不同相位）多轮复跑；S1 alert 金额小数格式差异修复 | `TestParallel2PcMultiJvmE2E` 60/60 连续 3 轮绿 + S1MultiJvm 4/4 ×3 轮 | `todo` |
| RC-4 | `RemoteInputChannel.java` 反编译重建面 javadoc 恢复（2026-11-30 事故降级修复，逻辑已单测实证） | 关键方法注释恢复 + diff 无逻辑变化（编译/测试零差） | `todo` |
| RC-5 | plan 2026-11-29-3/4 余项清理：DA-F5a（normalize 裸 NumberFormatException typed 化）、DA-F5b（`<param type>` 零消费面校验）、P3 批（AUD-3 名实相符、AUD-5 契约注释、AUD-6 正则静态化、OA-6 双路径注记、DA-CEP4 负例收口） | 各 plan Verification Checklist 全勾 + backlog 状态流转零悬挂 | `todo` |

## 复触发条件

- `TestParallel2PcMultiJvmE2E` / S1 gated 任一变红且根因落在本专项范围；
- 恢复协议相关类（RemoteInputChannel/RemoteTaskDeploySupport/InputGate/CheckpointBarrierTracker/PollingJdbcMessageService）结构性变更；
- 周期复探（每季度）。
