# 决策：DB 消息队列消费协议（AR-5b/c）

> Status: decided（实现待 successor plan）
> Decided: 2026-12-01
> Source: plan 2597 Phase 3 Decision 项；审计 `ai-dev/audits/2026-12-01-0436-adversarial-review-nop-stream/01-open-findings.md` AR-5(b)(c)（Phase 0 复核裁定 P1，`backlog.limit` 默认 0 时潜伏）

## 决策

`PollingJdbcMessageService`（共享 DB 表 `nop_stream_msg_queue` 作为跨 JVM 传输）的游标与消费协议按以下方向重构：

1. **消费游标持久化到 DB**：每 `(topic, consumerId)` 一行消费位点表（`nop_stream_msg_cursor`），poller 推进位点时持久化（同事务或幂等 UPDATE）。`backlog(topic)` 与 `runRetentionCleanupOnce` 均改为查询**全局最小持久化消费位点**（DB 端 `SELECT MIN(cursor) ...` 或维护聚合行），不再读本地 JVM 内存 `subscriptions` map。
2. **消除 AUTO_INCREMENT 空洞跳读**：轮询消费协议改为事务可见性安全形态——首选 `consumed` 标志行级状态（UPDATE ... WHERE id = ? AND consumed = false 原子认领），或在保留自增 id 前提下改为"水位提交序"（poller 只消费 `commit_watermark` 之前已提交的连续区间）。拒绝的替代方案：`SELECT ... FOR UPDATE SKIP LOCKED`（依赖 DB 方言，H2/MySQL/PG 兼容矩阵成本高）；换 Kafka 传输（属于传输后端选型，不属于本缺陷修复面）。

## 拒绝的替代方案（留存理由）

- 仅在发送侧串行化写事务（消除空洞但不解决 backlog 语义）——被拒：两缺陷独立，b 不依赖 c。
- 本地游标 + 显式配置声明"单 JVM 部署"——被拒：OpsJobManager 共享 TM 多作业已是生产默认拓扑（AR-2 复核确认），文档级限制不可靠。

## 为什么不在 plan 2597 内实现

AR-5b/c 是跨表 schema + 轮询协议重设计（涉及 `PollingJdbcMessageService` 全部 poller/retention/backlog 路径与其在 `JobCoordinatorMain`/`TaskManagerMain` 的消费端接线），回归面与 AR-2 同级。2597 会话预算内仅落地了复核裁定为 P0 的 (a) 反序列化信任边界（commit 8352ed6cea）。(b)(c) 为 P1 且默认潜伏（`nop.stream.data.db.backlog.limit` 默认 0 = 门控关闭；空洞跳读仅在多写者并发窗口丢控制面消息）——按 Deferred But Adjudicated 收敛，successor plan 按本决策实施。

## Successor 要求

- 新 plan 引用本决策文档与 plan 2597；
- Exit Criteria 必须包含跨 JVM backlog 断言（两服务实例分属不同 JVM/订阅面）与并发写空洞注入测试（两事务交错提交）；
- 保留 AR-5(a) 的反序列化白名单行为不变。
