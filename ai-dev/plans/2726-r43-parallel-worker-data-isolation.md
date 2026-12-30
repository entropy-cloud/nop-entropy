# 2726 — R4.3 并行 worker 的业务数据隔离（Feature）

> Plan Status: completed（独立 closure audit 第一轮 FAIL（2 Major）已修复复验——driver 比对集合修正 + checklist 措辞对齐；剩余 Minor 已随收口处理）
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R4.3（deps R3.1 ✓ R4.1 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：真实并行 worker 数据面隔离证明——每 worker 写入自己的 sentinel 业务行、其他
  worker 查询不可见、每份 Bundle 只含本 worker 的 sentinel 与 recordingSessionId、并发
  清理不删他人数据；启用录制与回放并重复多次。
- Non-Goals：recorder 表数据隔离机制本身（边界：recorder 只隔离采集归属，不隔离业务表
  ——写进运行说明）；多 H2 实例运维；R4.2 的异步/事务语义。

## Decision（宿主实现固定，先 Decision 后 Proof）
宿主 = **单 ERP 实例 + 单 H2 库内按 worker 前缀的命名空间行**（schema-per-worker 不引入）：
- 隔离键 = sentinel 行的 `period` 前缀 `r41w<worker>-<nonce>`（业务面可观察的命名空间）；
- worker 入口 = r41-concurrent-driver.mjs 的 per-worker 循环（每 worker 独立 WS + 独立
  recordingSessionId，R4.1 已证）；ERP 测试启动配置不变（单实例）；
- **边界声明（进运行说明与证据）**：此隔离是 fixture 约定，不是 recorder 提供的表隔离——
  recorder 仅按会话归属采集条目（R4.1 已证），业务表隔离由测试数据生命周期（前缀+清理）
  实现。
- 依据：roadmap 允许"经证明等价的命名空间夹具"；多 H2 实例成本高且与现有单实例部署形态
  不符。本 Decision 如审查认为不成立再升级为多 H2 schema。

## 设计
1. **sentinel 写入**：每 worker i 录制会话内写 sentinel 行（schedule period =
   `2037-r41w<i>-<nonce>`，plannedAmount=worker 特征值）+ 每次普通业务请求。
2. **不可见断言（审查修订：夹具等价口径 + 独立 verifier）**：共享表下裸查询物理可见，
   "不可见"以夹具等价口径表达并加**独立 verifier**（run 结束后由主控脚本而非任何
   worker 读库核对）：每前缀行数/plannedAmount 特征值/nonce 逐一对应、清理后他人前缀
   行原样（行数+plannedAmount 双比对）——避免写入方自证循环。
   入口说明（roadmap 要求）：worker index i ↔ 前缀 `2037-r41w<i>-<nonce>`（r41 driver
   per-worker 循环内生成，worker index 即 i）；ERP 测试启动配置不变（单实例
   max-size=20）；清理位于 run 末各 worker 的自身前缀 DELETE（测试数据生命周期最后步）。
3. **Bundle 归属**：每 worker bundle 的步骤全部引用本 worker sentinel（period 前缀匹配）
   且 foreignEntries=0（R4.1 断言复用）。
4. **并发清理**：run 末每 worker 只删自己前缀行（其余前缀行数不变断言）；重复 2 轮
   （nonce 递增）+ 回放：每轮选 1 个 bundle 用 R3.4 的 replay 链路回放成功。
5. **重复多次**：2 轮 × 8 worker（或 4 worker×2 以控制时长——审查定案）。

## Phases
### Phase 1：r42 风格 driver 扩展（sentinel + 归属 + 清理 + 2 轮 + 回放）
Status: completed
> 进展（2026-12-31 01:5x）：r43-parallel-worker-driver.mjs 骨架已从 r41 driver 复制，
> sentinel 前缀（2037-r41w<i>-<nonce>）与 worker 特征 plannedAmount 已接入；待补：
> cleanup（自身前缀 DELETE）、独立 verifier（主控读库核对行数+plannedAmount）、
> 串行回放（cleanup 后 clearEntity+verify-r32）、2 轮循环。
Exit Criteria:
- [x] 2 轮 8 worker 全绿（r43-run11 @ 2026-12-31 02:5x，审查修正后 driver）：verify allOk
      （sentinel 行数+plannedAmount 逐一对应）、untouchedByWorker 8×true（比对集合含全部
      非本前缀行，含他 worker sentinel，行+plannedAmount 双比对）、roundGreen 两轮皆绿。
      排障：ERP warming 期 token 401（login 重试 + verify/cleanup 每次取新鲜 token）。
- [x] 末轮 ≥1 bundle 串行回放（cleanup 后 clearEntity 链路；前轮 bundle 不重复回放，
      roadmap"重复多次"以 2 轮录制+末轮回放为口径）：allMatched=true stepCount=3
      captureGaps=0（replay exitCode 0）。
### Phase 2：证据包 + validator + 独立 closure audit + roadmap 勾选 + completed
Status: completed
Exit Criteria:
- [x] 证据包 validator OK；独立 closure audit：第一轮 FAIL（Major-1 比对集合排除他 worker
      sentinel → 已改为全集合含 sentinel 逐 worker 比对；Major-2 checklist 措辞 → 末轮回放
      口径）→ 修复复验 GREEN（r43-run11）→ completed。

## 风险
- 单库行级"不可见"语义与 roadmap 原文（查询不可见）的差异已在 Decision 声明（fixture
  约定 + 数据面观察），若审查判定不等价则升级为多 H2 schema 宿主。
- 回放链路对 R4.x bundle 的适用性（bundle 含 sentinel 步，回放需 clearEntity 同前缀——
  复用 R3.4 ReplayDriver clearEntity）。

## Verification
- 证据包：`ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-31-r43-parallel-worker-isolation/`
- validator：`node ai-dev/tools/check-fullstack-evidence.mjs <evidence-dir>`
- 运行说明落点：本 plan Decision 节 + 证据包 notes（recorder 边界声明）。
- 驱动：`nop-entropy-e2e/scripts/r41-concurrent-driver.mjs` 扩展版（sentinel + 独立
  verifier + 清理 + 串行回放）。

## 审查记录
- 2026-12-31 对抗审查 1 轮（r43-plan-review）：无 Blocker；2 Major（夹具等价口径+独立
  verifier+入口说明；回放时序约束）+ 3 Minor（8×2 定案、Status 用词 planned、
  Verification 节）全部吸收。