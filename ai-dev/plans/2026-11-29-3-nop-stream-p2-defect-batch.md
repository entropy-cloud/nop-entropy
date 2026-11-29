# 3 存量 P2 缺陷批：恢复键重物化 + serde 保留键防护 + CEP PT 恢复早产 + typed 契约缺口（DA-WIN1/F6/F3/F4/F5 + OA-4 + AUD-2）

> Plan Status: pending
> Created: 2026-11-29
> Mission: nop-stream-deep-audit-2026-11-29
> Source: `ai-dev/audits/2026-11-29-open-audit-nop-stream.md` OA-4；深度审计 AUD-2；基线分析 DA-WIN1/DA-F6/DA-F3/DA-F4/DA-F5a/DA-F5b
> Related: 「打过地鼠风险区」#1 serde 重物化族——DA-WIN1 为同族第四变体实证，修复模式复用 `StateKeyRematerializer`

## Purpose

收口 2026-11-29 两轮审计登记的存量 P2 缺陷批，按族组织防打地鼠。

## Goals

- **DA-WIN1**：`WindowOperator.applyRestoredActiveWindowSnapshot`（:766-775）恢复键按 keyType 重物化（复用 `StateKeyRematerializer`），先红后绿（Integer/Long 漂移 → equals 失配序列）。
- **OA-4**：CEP PT 恢复后 `drainDueBuckets(MAX_VALUE)` 排空未到期定时器——改按当前时间上界 drain（或重臂保留 future buckets），先红后绿（恢复后首 fire 不提前 TIMEOUT）。
- **DA-F6**：`ContainerValueCodec` wrapper 保留键防护——编码侧拒存含 `nopContainerType`/`nopItems` 保留键的用户 map（typed fail）或转义；decode 侧碰撞时 fail-loud 替代 warn-and-keep。
- **AUD-2**：`TestXdslScenarioE4.java:66` 恒真断言改 `assertFalse(PAIRS.isEmpty())` + 期望集合断言。
- **DA-F3**：kafka 限速参数 kind 统一为 INT（声明面字段级校验生效），工厂内手工 parse 退役。
- **DA-F4**：JDBC 2PC 台账 namespace fallback 由 WARN-回落 改 typed fail（强制显式 namespace 或部署身份注入）。
- **DA-F5a/F5b**：`StreamModelNormalizer.java:620-621` 裸 NumberFormatException → typed 错误 + 位置锚定；`<param type>` 零消费面补 linter/validator 校验（对齐 outputType/inputType 纪律）。

## Non-Goals

- 不处理 P3 批（plan 4）；不动 checkpoint 协议（plan 1 专属）；DA-F7 语义不对称仅复查裁决不改行为。

## Execution Plan

### Phase 1 - serde/恢复族（DA-WIN1 + DA-F6）

Status: pending
Targets: `WindowOperator.java`、`ContainerValueCodec.java`、`StateKeyRematerializer.java`

- Item Types: `Fix | Proof`

- [ ] 先红测试：activeWindows 快照 JSON round-trip 键漂移 → 生命周期事件失配（现红）。
- [ ] Fix DA-WIN1：恢复键 rematerialize。
- [ ] 先红测试：用户 map 含保留键 → 编码拒绝/解码 fail-loud（现 warn 静默）。
- [ ] Fix DA-F6：保留键防护（编码侧 typed fail 优先）。

### Phase 2 - CEP/OA-4 PT 恢复早产

Status: pending
Targets: `CepOperator.java`

- Item Types: `Fix | Proof`

- [ ] 先红测试：模拟宕机窗口后恢复，future deadline 定时器不应在 first fire 时被排空（现红）。
- [ ] Fix：STEP 2 drain 上界改为当前处理时间。
- [ ] Proof：恢复序列单测绿。

### Phase 3 - 契约缺口批（DA-F3/F4/F5 + AUD-2）

Status: pending
Targets: `KafkaSourceConnectorFactory.java`、`JdbcTwoPhaseCommitSink.java`、`StreamModelNormalizer.java`、`stream.xdef`、`StreamModelLinter.java`、`TestXdslScenarioE4.java`

- Item Types: `Fix | Proof`

- [ ] kafka 限速参数 kind→INT + 校验测试。
- [ ] JDBC namespace fallback typed fail + 测试更新（`TestJdbcTwoPhaseCommitLedgerNamespace` 补 fallback 负例）。
- [ ] normalize typed 错误 + `<param type>` 校验 + 测试。
- [ ] E4 断言修复 + 期望集合。

## Verification Checklist

- [ ] 每个 Fix 有先红后绿证据
- [ ] `nop-ib test -pl nop-stream -am` 全绿
- [ ] backlog 对应条目状态流转登记
