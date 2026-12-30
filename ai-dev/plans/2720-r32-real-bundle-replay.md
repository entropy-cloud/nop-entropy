# 2720 — R3.2 真实业务 Bundle 的确定性回放

> Plan Status: draft
> Plan ID: 2720
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.2（deps R3.1 ✓ closed）
> Owner doc: nop-app-erp ReplayDriverBizModel + nop-entropy-e2e verify-record-replay-roundtrip.mjs

## Purpose

用 R3.1 真实业务场景（ErpAstAsset-main，plan 2719）导出的 Bundle 做确定性回放：从空 schema
（fresh-but-seeded，前置数据来自 Bundle 自带 fixture 快照）开始，逐条回放 backend/steps 的
request/response，验证响应与写入结果 allMatched；不允许仅用合成 RecMaster/RecChild 样本。

## Baseline（已核验事实）

- R3.1 bundle `4ae17efe-0ce8-4f0d-a0e6-778ce768d926`（plan 2719 证据包 in-repo）内容完备：
  `backend/fixture/snapshots/*.csv`（前置数据快照）、`backend/steps/00N__*.request/response.json5`
  （4 组真实请求响应对：PageProvider__getPage / DictProvider__getDict / ErpAstAsset__findPage /
  rpc-proxy）、`backend/expected/sql-trace.jsonl`、`causality.json`（4 apiCalls/3 edges）。
- 回放驱动已存在：nop-app-erp `app-erp-all/src/main/java/app/erp/all/replay/ReplayDriverBizModel.java`
  （GraphQL `ReplayDriver__replay(bundleDir)` → {allMatched, stepCount, captureGaps}；
  `ReplayDriver__clearEntity(entity)`）——R2.3 回合 trip drill 已验证（合成样本）。
- drill 脚本范式：nop-entropy-e2e `scripts/verify-record-replay-roundtrip.mjs`
  （record→export→clearEntity→replay→assert allMatched）。
- ERP 宿主：18119 dev profile（_tmp/r22-erp-run），runner/jar 流水线同 plan 2719。

## Goals（Item Types: `Feature`/`Proof`）

- [ ] G1（Proof）：R3.1 真实 bundle 回放 allMatched=true、stepCount=4、无 blocking captureGaps。
- [ ] G2（Feature）：可重复入口脚本 `verify-r32-real-bundle-replay.mjs`（empty-schema 起点：
  clearEntity 相关实体 + bundle fixture 快照 seed 应用；一条命令完成）。
- [ ] G3（Proof）：证据包 `2026-12-30-r32-real-bundle-replay`（validator exit 0）。

## Scope / Phases

### Phase 1 - 可行性探针（Proof）
- [ ] 对运行中的 ERP 手工 GraphQL 调 `ReplayDriver__replay(bundleDir=<R3.1 bundle>)`，
      记录 allMatched/captureGaps/失败步；确认 fixture 快照是否被回放器自动应用，
      若否确定 seed 应用路径（clearEntity 后由 replay 内部装 fixture？或需新增装载步）。
- [ ] 已知风险：rpc-proxy 步（泛名 operation）的匹配语义；findPage 分页/排序非确定性字段；
      dict 数据对 fixture 的依赖。

### Phase 2 - 修复/补齐（Feature，视 Phase 1 结果）
- [ ] 按探针结果修 replay 驱动或 recorder 侧缺口（如 fixture 快照装载、rpc-proxy 命名）。
- [ ] 空会话/空数据边界：bundle 为空时快速失败（承接 plan 2719 遗留观察）。

### Phase 3 - 收口
- [ ] G2 脚本 GREEN 可重复；证据包 + validator exit 0；独立 closure audit；roadmap R3.2 勾选。

## Exit Criteria

- G1/G2/G3 全部满足；plan 2719 的 known-gap「causality 流入」不在本计划范围（已闭环于 2719）。
