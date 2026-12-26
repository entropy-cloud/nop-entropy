# Issue Writing Guide

## 定位

`ai-dev/issues/` 是 nop-entropy 平台开发的**未决问题来件**：外部 tracker、监控、客户报告，以及 AI 在审计/测试/日志分析中自动发现且尚未被 roadmap work item 或 fixing plan 承载的问题。每份可独立分诊的问题一个 Markdown 文件。

`docs-for-ai/` 是平台使用者的权威文档，不用于登记平台自身的开发问题。`ai-dev/bugs/` 只收已完成的复杂 bug 修复知识（根因/诊断/修复/回归证据，无 live status）；未修复问题不写入 `bugs/`。

## 文件与 ID 契约

- 文件路径：`ai-dev/issues/ISS-NNNN-<slug>.md`（四位数、小写 slug）。
- 不设 `open/`、`closed/` 子目录；不建滚动汇总表或第二份状态台账；不按年份分区。
- ID 在本仓按顺序分配，永不复用。一个问题文件是该 ID 唯一可编辑登记。

## Frontmatter 必填字段

```yaml
---
id: ISS-0001
title: Short problem statement
status: open
severity: major          # optional: critical | major | minor | low
source:
  kind: external         # external | auto-discovered
  via: monitor           # tracker / monitor / customer / audit / test / log
  ref: LINK-123          # external ref, audit/plan/test/log path
  captured_at: 2026-01-01T00:00:00+08:00
observed: What actually happens, with anchor and evidence.
expected: What should happen, or the contract violated.
evidence: Quoted output, reproduction steps, file/test anchors, or links.
links: []
---
```

`links` 列出相关 issue、roadmap work item、plan、bug note、audit、test 或外部 URL。缺失的样例路径不要写成可解析的假链接。

## 生命周期与状态

`open → triaged → deferred → exited`

- `open`：已登记，尚未裁定。
- `triaged`：已选定处置并写明 carrier。
- `deferred`：明确延期；必须写明重开触发条件（事件、阈值或日期）。
- `exited`：唯一终态。一次性写入处置和证据后冻结：
  - `fixed`：直接修复，附 commit 与测试/验证证据；
  - `routed → <roadmap work item | fixing plan>`：由命名的 carrier 承接进度；
  - `duplicate → ISS-NNNN`：指向规范 issue；
  - `rejected`：写明拒绝理由。

`in-progress`、`fixed` 不是状态；不存在“rotated to history”副本。路由后进度只存在于 carrier（roadmap checkbox、plan receipt 或目标文档），不回写到 issue 的进度字段。

## Carrier 规则

- 一条 finding 只有一个 carrier。审计发现只有在没有 roadmap work item 或 fixing plan 承载时，才登记为 `ai-dev/issues/` 的一条 issue；已有 carrier 时只写指针，不重复开 issue。
- 每个 open/triaged/deferred issue 必须写明下一步动作或 carrier；exited issue 必须写明唯一终态与证据。
- 外部 tracker 仍是其自身状态的权威；本仓最多保留只读指针或 `ai-dev/generated/` 下的派生索引，不复制上游 status。

## 与 Bugs / Analysis / Registries 的边界

- 修复达到 `ai-dev/bugs/00-bug-fix-note-writing-guide.md` 的门槛时，另写 bug note 并互链；issue 不自动搬入 `bugs/`。
- 调查/对比写入 `ai-dev/analysis/`；多轮澄清过程写入 `ai-dev/discussions/`。
- 带 schema + validator 的权威机器可读数据放 `ai-dev/registries/`，不放进 `issues/`；派生的只读报告放 `ai-dev/generated/`。
