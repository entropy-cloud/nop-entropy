# Phase 0 独立复核裁定记录（plan 2597）

- 日期: 2026-12-01
- 方式: 9 个独立复核子代理（fresh session，逐条对抗验证 live code，含测试语料与调用链/拓扑可达性核查）
- 作用: plan 2597 Phase 0 输出；Phase 1–5 checklist 已按本裁定对齐

## 裁定总表

| 条目 | 原判 | 裁定 | 关键证据/理由 |
|---|---|---|---|
| AR-1 | P0 | **成立 P0** | 5 子 claim 全实证；`TestChannelStateCapture` 甚至钉死 drain 行为；`restoreChannelState` 生产调用仅在恢复路径 |
| AR-2 | P0 | **成立 P0** | OpsJobManager 共享 rpcTargets + StreamOpsHttpServer 同进程 TM = 生产默认共享拓扑；`deriveHaFencingEpoch` 非 HA 下双作业初始 epoch 相同 |
| AR-3 | P0 | **成立 P0** | 三子 claim 实证；RemoteTaskDeploySupport javadoc 自认 backend 类型统一"under owner adjudication"；恢复侧增量无 store 已 fail-fast（细化：快照侧不依赖 store） |
| AR-4 | P0 | **成立 P0** | 三子 claim 实证；给出 CAST WHERE 的精确非法 XPL；3^14≈478 万次展开 ~2.1GB；测试语料确认 CAST/CASE/UDF+WHERE 与 JOIN+WHERE 均零覆盖 |
| AR-5 | P0 | **成立（分档）**: a1=P0、b=P1、c=P1、a2=P2 | a1 裸 readObject 被 JobCoordinatorMain:134/TaskManagerMain:104 生产使用；b/c 真实但 `backlog.limit` 默认 0 潜伏；a2 JEP 290 仍查数组元素类 → 降 P2 |
| AR-6 | P0 | **降级 P2** | 2PC sink 平行度变更被 `ERR_STREAM_2PC_SINK_PARALLELISM_CHANGE_UNSUPPORTED` 硬拒绝（:1536）；扩容 loud-fail；无运行时 rescale API；残留 = source 顶点缩容静默丢位点 |
| AR-7 | P0 | **(ii) 成立 P0； (i) 降级 P1** | (ii) EOS 顺序倒置全链路实证，BatchConsumerSinkFunction finish 后记录静默丢弃（close 的 if(!flushed)）；(i) 四处分叉事实成立但被链内 TimestampsAndWatermarksOperator.finish() 掩盖 + sourceTasks 无生产调用方 |
| AR-8 | P0 | **降级: b=P1、a=P3、c=P3** | (a) 被 Kafka 事务 TransactionManager 错误态语义反驳（失败在下次 commitTransaction loud 抛，最多延迟一个 barrier）；(b) 缺 isFencedEpoch 与 JDBC/File 兄弟实现分叉确认（重复可见性/记账风险）；(c) recover() 生产零调用 |
| AR-13 | P2 | **降级: a/b/c/d=P3、e=短路面P3+valuesMatch P2** | (b) "定时器重启丢失"被反驳——per-key ledger 已持久化并 re-arm（R5 CEP-7）；(c) 非 record 热路径（job 生命周期频率）；(e) valuesMatch Long→double >2^53 碰撞确认 P2 |

## 复核代理标识

独立复核子代理 ×9（AR-1~8 各一 + AR-13 五子项一），全部为 fresh session，与本轮初审/实现会话不同 task。完整论证见各 agent 输出（已归档于本目录 phase0-adjudication.md 摘要 + 会话记录）。

## 对修复计划的传导

1. Phase 1（数据正确性 P0）: AR-1 全量、AR-7(ii) EOS 顺序；附加 AR-8(b) fence guard（P1，同域小改）。
2. Phase 2（拓扑 P0）: AR-2、AR-3 维持原方向。
3. Phase 3（安全/编译）: AR-4 a/b/c 全量；AR-5 a1（JEP 290）+ b/c（P1，Decision 先行）；追加 AR-13e valuesMatch 精确比较（P2）。
4. Phase 4（P1 批）: 新增 AR-7(i)（SourceHeadOperator 统一，降级自 P0）。
5. Phase 5（P2/P3）: AR-6 缩容 fail-fast 守卫（自 Phase 1 移入）；AR-13 a–d（P3）。
6. AR-5 a2（StreamDeserializationFilter 硬化）随 AR-5a 一并处理（P2）。
