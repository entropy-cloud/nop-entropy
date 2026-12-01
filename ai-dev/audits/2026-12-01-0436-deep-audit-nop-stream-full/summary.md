# 深度审核汇总报告：nop-stream

## 基本信息

- **审核模块**: nop-stream（13 个子模块，1942 java 文件 / ~35.6 万行）
- **审核日期**: 2026-12-01
- **执行维度**: 维度 01（依赖图）、02（模块职责）、09（错误处理）、15（类型安全）、C1–C10（并发·异步·资源）、16（测试覆盖）、21（测试有效性）+ 独立开放式对抗审查（AR）
- **审计方式**: 5 个独立盲审子代理并行初审（禁读历史审计记录），主 agent 跨报告合并裁定。按 timebox 规则（AGENTS.md 大型审计任务第 7 条）本轮执行 1 轮初审 + 主 agent 合并，未派发第 2 轮深挖与独立复核轮；**所有条目复核状态为"未复核"**，修复计划执行前对每条 P0 必须先做单条独立复核（已写入计划 Phase 0）。

## 执行统计

| 报告 | 深挖轮次 | 初审发现数 | P0 | P1 | P2 | P3 |
|---|---|---|---|---|---|---|
| 01+02 依赖图/模块职责 | 1 | 6 | 0 | 1 | 5 | 0 |
| 09+15 错误处理/类型安全 | 1 | 9 | 0 | 0 | 3 | 6 |
| C1–C10 并发资源 | 1 | 9 | 0 | 0 | 6 | 3 |
| 16+21 测试覆盖/有效性 | 1 | 9 | 0 | 1 | 4 | 4 |
| AR 对抗审查（另目录） | 1 | 13 | 8 | 4 | 1 | 0 |

## 跨报告合并裁定（根因 + 失效层口径）

| 判定 | 条目 | 说明 |
|---|---|---|
| **同族相邻**（合并为缺陷族 AR-1-C） | AR-1（unaligned 破坏性 drain/滞后 barrier 死锁/恢复重复）× C4-006（unaligned ChannelState 无水位）× C10-010a（该面无回归钉） | 同根因（`switchToUnalignedAndEmit` 快照语义），三个失效面：数据正确性 / 内存水位 / 测试保护。单一修复工单，验证须覆盖三面 |
| **同族相邻**（合并为缺陷族 CLOCK-C） | C6-001（对齐超时墙钟）× C6-002（liveness 心跳墙钟）× AR-12 部分（选主租约跨节点墙钟） | 同根因（相对时长测量误用墙钟），失效层不同（任务失败误判 / 僵死误杀 / 脑裂）。AR-12 的 epoch CAS 与 counter 缺口独立立案 |
| **同族相邻**（合并为缺陷族 MAINT-CLI-C） | 维度01-01（runtime→flow 反向依赖）× 维度02-04（maintain 3 类错位） | 同根因，一个修复动作（迁移 3 个 CLI 类 + 剔除 pom 依赖） |
| **同族相邻**（合并为缺陷族 E2E-INV-C） | 维度16-06 × 维度21-02（invariant 门测试与 ai-dev registry 耦合 + 分类驱动断言） | 同一现象两面，一个修复工单 |
| **同族相邻** | AR-4（SQL 编译拼接缺陷）× AR-13e（StreamSqlExprCompiler 短路/精度） | 同模块不同文件不同根因（文本代码生成范式 vs 求值器细节），保留各自立案但同一修复阶段 |
| **不同** | 其余全部 | 各自立案（逐条见分报告） |

## 按严重程度分布（合并后缺陷族计数）

| 严重程度 | 数量 | 主要类别 |
|---|---|---|
| P0 | 8 | 全部来自 AR 对抗审查：跨模块接线缝隙（RocksDB 部署链、多作业 fencing、DB 队列 RCE、SQL 编译、rescale 缩容、EOS 顺序、unaligned drain、Kafka 2PC） |
| P1 | 7 | AR-9~12 + 维度01-01 + 维度16-01 |
| P2 | 15 | 时钟源（CLOCK-C）、abort/emit 竞态、shutdown 竞态、CheckpointBarrierTracker 遗留构造器、God Class 治理、测试缺口、错误处理漂移 |
| P3 | 13 | 错误处理一致性、类型安全残余、测试命名/结构 |

## 关键发现摘要

### P0（合并后 8 项，均须先单条复核再修复）

1. **AR-1**（含 C4-006/C10-010a）：unaligned 切换破坏性清空在线队列——常态静默丢数 + 滞后 barrier 死锁 + 恢复重复。
2. **AR-2**：TaskManager 进程级单一 fencingEpoch 且 RPC 无 jobId——多作业托管下跨作业误提交 2PC / 误杀。
3. **AR-3**：RocksDB 生产部署链三层断链——共享 dbPath 锁冲突、远程部署静默退回 Memory、增量快照 ISegmentStore 零接线。
4. **AR-4**：SQL→XPL 编译三重缺陷——`return import` 非法语法、JOIN WHERE 恒失败、3^N 膨胀编译期 OOM/DoS。
5. **AR-5**：PollingJdbcMessageService——裸 ObjectInputStream RCE + 跨 JVM backlog 死锁 + MVCC 空洞丢消息。
6. **AR-6**：rescale 缩容静默丢弃被裁减 subtask 的 OperatorState（2PC pending-commits / 源位点）。
7. **AR-7**：SourceReaderOperator 四处边界分叉 + finish()/MAX_WATERMARK 顺序倒置——有界流尾部窗口结果丢失。
8. **AR-8**：Kafka 2PC——异步 send 异常吞没 + isFencedEpoch 缺失 + recover 不重建毒化 producer。

### P1

AR-9（DRAIN 空壳/failJob 泄漏）、AR-10（restore 异常静默冷启动/远程 2PC 失败不可见）、AR-11（channel cursors 错配 epoch）、AR-12（选主 epoch CAS/时钟）、维度01-01（runtime→flow 反向依赖）、维度16-01（CheckpointAckSender 零测试）。

## 总评

nop-stream 的**单类内部质量是强项**：错误处理体系（79% ErrorCode、1700 处 param、补偿机制完备）、热路径并发硬化（多轮 CRA 加固）、测试广度（1054 个测试文件、真实多 JVM failover 演练、2PC crash-restore 行为断言）均显著高于一般工程，深度审计各维度（依赖 DAG、错误处理、并发主链）在局部层面基本干净。

但对抗审查揭示的系统性盲区非常清晰：**P0 几乎全部是跨模块/跨角色接线缝隙**——每个组件有自己的单测（绿），但拼进真实拓扑（多 JVM、多作业、并行 RocksDB、FLIP-27 源、DB 共享队列）后即断链。这与计划指南记录的历史教训（CheckpointCoordinator 曾是空壳）同构：**组件级验证通过 ≠ 系统级功能可用**。当前最优先的不是继续局部加固，而是（1）先独立复核 8 条 P0 确认真伪，（2）建立真实拓扑端到端验收基线，（3）按缺陷族逐条修复并以不变量回归钉锁死。

## 优先修复建议（详见修复计划）

1. Phase 0：8 条 P0 单条独立复核（确认/驳回/降级）——修复前提。
2. Phase 1：数据正确性 P0（AR-1 族、AR-6、AR-7、AR-8）+ 回归钉。
3. Phase 2：部署/集群拓扑 P0（AR-2、AR-3）+ 多 JVM 多作业 E2E 基线。
4. Phase 3：安全与编译面（AR-5 JEP 290、AR-4 SQL 编译收口）。
5. Phase 4：P1 批次（AR-9~12、维度01-01、维度16-01 等）。
6. Phase 5：P2/P3 批次与治理项（God Class 拆分、时钟源统一、测试 registry 解耦）。

## 本次审核盲区自评

- flow 层双构建路径（DslBuilder vs Normalizer+GraphIR）15+ 算子语义漂移未逐分支比对；
- WindowOperator 合并窗口 / NFA AfterMatchSkipStrategy + SharedBuffer 引用计数未逐行推演；
- format-avro、FileTwoPhaseCommitSink ATOMIC_MOVE 回退、SupervisionLoop 物化点一致性未深入；
- 纯静态分析，未运行动态压测；维度深挖仅 1 轮（timebox 限制）；
- 文档-代码一致性（维度 18）与 XDSL 语义（维度 10/11）未单列执行。
