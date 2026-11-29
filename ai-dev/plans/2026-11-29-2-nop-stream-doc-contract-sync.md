# 2 文档-代码契约同步：sql owner doc 反向误导 + ADR supersession + 能力边界补条 + AR-02 勘误（DA-F1/F2/CEP2/CEP3/F8 + AR-02 勘误）

> Plan Status: pending
> Created: 2026-11-29
> Mission: nop-stream-deep-audit-2026-11-29
> Source: `ai-dev/audits/2026-11-29-deep-audit-nop-stream.md`（DA-F1 CONFIRM）；`ai-dev/analysis/2026-11-29-nop-stream-deep-design-implementation-analysis.md` DA-F2/DA-CEP2/DA-CEP3/DA-F8；`ai-dev/audits/2026-11-29-open-audit-nop-stream.md` AR-02 勘误

## Purpose

修「文档反向误导/声明缺失」族：代码已正确而文档误导（DA-F1，P1）、裁定翻转无注记（DA-F2）、能力边界声明缺失（DA-CEP2/CEP3/F8）、历史审计条目表述过时（AR-02 勘误）。

## Goals

- `docs-for-ai/03-modules/nop-stream-sql.md` §1（:31）/§6（:80）随 WI9 收口同步：`<sqlTransform>` IR 通路已落地（`SqlIrExpander` 双面扫描 + IR E2E 在案），删除「typed fail / 仅 legacy 路径」声明。
- `ai-dev/design/nop-stream/connector-design.md` §8.4 两行补 supersession 注记（R2/R5-CON-05 翻转：batch-loader→SINGLE_INSTANCE、debezium→PARALLEL）。
- owner doc `nop-stream.md`「能力边界」补两条：bufferedEvents restore 弱化（CEP-2）；CEP elementQueue 单桶同质性假设（CEP-3）。
- `state-encoding-and-restore-design.md` 显式声明「异构容器不保证逐元素类型恢复」（F8）。
- AR-02 勘误：在 invariant-loop roadmap / bug 台账标记「CEP PT timer 已快照（CEP_EVENT_TIME_TIMERS），表述过时，复核关闭」（OA 勘误项）。

## Non-Goals

- 不改任何 main 源码（纯文档/台账）。
- 不处理 WIP 相关 runbook 措辞（归 plan 1 Phase 4）。

## Execution Plan

### Phase 1 - owner doc 与设计档同步

Status: pending
Targets: `docs-for-ai/03-modules/nop-stream-sql.md`、`nop-stream.md`、`ai-dev/design/nop-stream/connector-design.md`、`state-encoding-and-restore-design.md`

- Item Types: `Docs | Proof`

- [ ] sql owner doc §1/§6 改写为 WI9 已收口事实，附 SqlIrExpander/E2E 测试锚点。
- [ ] connector-design §8.4 两行 supersession 注记。
- [ ] nop-stream.md 能力边界 +2 条（bufferedEvents restore 弱化、同质性假设）。
- [ ] state-encoding 设计档异构容器限制声明。
- [ ] AR-02 勘误标记 + 交叉引用 2026-11-29 open-audit。

## Verification Checklist

- [ ] 五处文档改动与代码事实逐条对得上（引用 文件:行 锚点）
- [ ] 不触碰 main 源码（git diff 仅 docs/台账）
