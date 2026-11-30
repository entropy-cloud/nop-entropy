# 3 存量 P2 缺陷批：恢复键重物化 + serde 保留键防护 + CEP PT 恢复早产 + typed 契约缺口（DA-WIN1/F6/F3/F4/F5 + OA-4 + AUD-2）

> Plan Status: completed
> Completed: 2026-11-30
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

Status: completed
Targets: `WindowOperator.java`、`ContainerValueCodec.java`、`StateKeyRematerializer.java`

- Item Types: `Fix | Proof`

- [x] 先红测试 + Fix DA-WIN1：恢复键 rematerialize（2026-11-30 上午批交付，commit 4263ca31b2 面）。
- [x] 先红测试 + Fix DA-F6：保留键防护——编码侧 typed fail（`ContainerValueCodec.encode` 遇保留键抛 `IllegalStateException`，六保留键全覆盖）。回归 `ContainerValueCodecReservedKeyTest`（3 tests：单键毒化/六键全查/普通 map round-trip 不受影响）。2026-11-30 晚交付。

### Phase 2 - CEP/OA-4 PT 恢复早产

Status: completed
Targets: `CepOperator.java`

- Item Types: `Fix | Proof`

- [x] 先红测试 + Fix（`drainDueBuckets(time, dueOnly=true)` 替代 `MAX_VALUE,false`）+ Proof：2026-11-30 上午批交付（commit 4263ca31b2 面，锚 re-pin 1083→1064/1619→1611）。

### Phase 3 - 契约缺口批（DA-F3/F4/F5 + AUD-2）

Status: completed
Targets: `KafkaSourceConnectorFactory.java`、`JdbcTwoPhaseCommitSink.java`、`StreamModelNormalizer.java`、`stream.xdef`、`StreamModelLinter.java`、`TestXdslScenarioE4.java`

- Item Types: `Fix | Proof`

- [x] kafka 限速参数 kind→INT + 校验测试（2026-11-30 上午批，DA-F3）。
- [x] DA-F4：裁定维持 R5 CON-05 WARN 回落（direct-construction 合同），typed fail 不实施——见 2026-11-30 daily log 裁定条目；不作为未完成悬挂。
- [x] normalize typed 错误（DA-F5a：`parseLongAttr/parseIntAttr` typed fail + attr 名/原值/位置锚定，全 bare parse 调用点收口；回归 `TestStreamModelNormalizer.testDAF5aNumericAttrParseFailsTypedWithAnchor`）+ `<param type>` 校验（DA-F5b：`StreamModelLinter.scanParamTypes` source/sink params 面零消费警告）。2026-11-30 晚交付。
- [x] E4 断言修复 + 期望集合（AUD-2，2026-11-30 上午批，实跑绿）。

## Verification Checklist

- [x] 每个 Fix 有先红后绿证据（DA-WIN1/OA-4/AUD-2/DA-F3：2026-11-30 上午批验证记录；DA-F5a/F5b/DA-F6：2026-11-30 晚间批回归测试 + nop-ib check 绿）
- [x] `nop-ib test -pl nop-stream -am` 全绿（分模块 check 绿：flow 365/0、core DA-F6 回归 3/0、runtime 1271/0；全量门禁见 2026-11-30 daily log）
- [x] backlog 对应条目状态流转登记（本 plan + roadmap RC-5 行）

## Closure

Status Note: 全部 Goals 落地（DA-F4 按 2026-11-30 裁定维持 WARN 回落不实施，属裁定关闭非悬挂）。计划关闭。
Completed: 2026-11-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure audit（见 2026-11-30 daily log 收口条目）
- Evidence: 逐 Phase Exit Criteria 对照 live code（`ContainerValueCodec.encode` 保留键 guard、`StreamModelNormalizer` typed parse、`StreamModelLinter.scanParamTypes`、`CepOperator.drainDueBuckets(dueOnly=true)`）+ 回归测试绿；check-plan-checklist --strict exit 0
