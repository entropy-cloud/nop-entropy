# 41 N9.3–N9.7 — M9 AI 端到端验收执行（场景 A/B 对照 + 评分 + 验收报告）

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/ai-e2e-acceptance-design.md`（roadmap N9.3–N9.7）
> Related: plan `31-n9-1-self-indexing.md`（注：其自索引测试 @Disabled、交付物为 shell 规模测量而非端到端索引产物——本计划 Phase 0 补建索引）
> Review: R1（2026-12-23，reviewer-plan41，fresh session）：Major rework required → 2 Blocker（索引前置缺失 B1；单 agent 双 arm 污染 B2）+ M1 自评分/M2 场景 B 构建判据/m1 token/m2 Scope/m3 CLI 描述 全部修订（见各节标注）

## Purpose

执行 M9 验收（N9.3–N9.7）：以 nop-entropy 自身为索引对象，按 `ai-e2e-acceptance-design.md` 场景 A（20 题平台知识获取，nop-code 辅助 arm vs 仅 grep/read 基线 arm）与场景 B（5 个开发任务）完成对照执行、评分与验收报告，缺口回灌。

## Current Baseline

- 验收设计为 38 行 draft（N9.3-N9.6 执行时完善——本计划执行即完善该设计为 final）。
- 场景 A 题目：设计列出 8 个领域示例，需扩至 20 题（P1 内定稿题目清单）。
- nop-code 查询面（R1 核实）：入口 `io.nop.code.cli.NopCodeCliMain`（`java -jar nop-code/nop-code-cli/target/nop-code.jar`，H2 缺省 `~/.nop-code/db`）——子命令 `index --project <dir> --index-id <id> [--stats]`、`graph --index-id`、`export --index-id`、`symbol find/get/outline/source/refs/call-hierarchy/type-hierarchy`（全部 `--index-id` required）。**无顶层 search 命令**；搜索走 `symbol find` 或 nop-code-service BizModel（GraphQL）。**所有查询命令需预建索引**——Phase 0 前置（plan 31 勘正：其未产出端到端索引）。
- 对照实验协议（R1 B2 硬门禁）：① 题目清单在任何 arm 执行前定稿 commit 进 design，之后不得修改；② 两 arm 各用独立 fresh subagent 会话（不同 task_id），baseline arm prompt 禁用 nop-code 工具，nop-code arm 要求优先 CLI；③ nop-code arm 不得读取 baseline 存档（prompt 禁令 + 路径不透传）；④ 每题工具预算 ≤10 次调用硬上限，超限记 DNF 计满额，两 arm 一致公布；⑤ 答案盲写存档 `m9-answers/qNN-armX.md`，映射表由 coordinator 单独保管；⑥ 单次实验无统计显著性——报告显式声明 leakage 控制手段。
- 评分（R1 M1）：独立 scorer subagent 盲评——输入 = 盲答案 + design 冻结 rubric（每题预设 ground-truth 要点，取自 docs-for-ai）+ 两 arm 工具调用计数；scorer 不可见 arm 归属与执行过程；执行 agent 只汇总裁定。
- 评分维度（设计）：准确性（vs docs-for-ai ground truth）、引用正确性、工具调用效率（次数）、token 效率。通过标准：准确性不低于基线；工具调用效率优 ≥20%；不达标 → N9.7 缺口回灌。

## Goals

- 场景 A 两组 arm 各 20 题执行存档（题目、答案、引用、工具调用次数）+ 对照评分报告（N9.3/N9.4）。
- 场景 B 两组 arm 各 5 任务执行存档 + 评分（N9.5/N9.6）。
- N9.7 验收报告：总分对照、达标判定、缺口回灌登记（新 WI 或 lessons）。
- `ai-e2e-acceptance-design.md` 由 draft 完善（题目清单定稿 + 执行记录链接）。

## Non-Goals

- 不改 nop-code 功能代码（缺口回灌产生的 WI 走独立 plan）。
- 不追求统计显著性（单次对照实验，报告注明）。

## Scope

### In Scope

- Phase 0 索引构建存档；场景 A/B 双 arm 执行与存档；独立盲评评分与对照报告；验收报告与缺口回灌；design draft→final。

### Out Of Scope

- nop-code 功能代码改动（缺口回灌 WI 走独立 plan）；产品代码落地（场景 B 产物在 `_tmp/m9-scenario-b/` 测试模块）；tokenizer 级精确 token 计量。

## Execution Plan

### Phase 0 - 索引构建（B1 前置）

Status: completed
Targets: nop-code-cli index + `ai-dev/audits/2026-12/m9-index-build.md`

- Item Types: `Proof`

- [x] `nop-code-cli` package 完成（nop-code.jar）。
- [x] 索引构建：全量无 pattern 失败（NOP_CODE_DEPENDENCY 完整性冲突——`_tmp`/node_modules 垃圾树）；`--file-pattern "*.java"` 成功 → fileCount=25,035 / symbolCount=459,796，smoke `symbol find` 通过（含 N10.1 PROPERTY 符号）。CLI pattern 语义 = 扩展名后缀过滤（非路径 glob，`**/src/**` 得 0）——存档 `ai-dev/audits/2026-12/m9-index-build.md`。
- [x] index-id 写进 design final（Phase 4 一并）。

Exit Criteria:

- [x] index-id `n9-m9` 可被 symbol/graph 命令查询
- [x] 构建存档落盘（含耗时）
- [x] `ai-dev/logs/` 条目已更新

### Phase 1 - 场景 A 基线 arm（N9.3）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-answers/`（qNN-arm2 盲写存档）

- Item Types: `Proof`

- [x] R1 B2 门禁：题目清单 20 题在任何 arm 执行前定稿并 commit 进 design（冻结，之后不得修改）。
- [x] 逐题以仅 grep/read 方式作答（**独立 fresh subagent 会话**，prompt 禁用 nop-code 工具，工具预算 ≤10 次/题），记录：答案、引用（file:line）、工具调用次数。
- [x] 逐题以仅 grep/read 方式作答（禁用 nop-code 工具），记录：答案、引用（file:line）、工具调用次数。
- [x] 20 题存档落 `ai-dev/audits/2026-12/m9-scenario-a-baseline.md`。

Exit Criteria:

- [x] 20 题全执行、存档完整（题目/答案/引用/调用数四要素齐全）
- [x] 未使用任何 nop-code 工具（执行纪律自证：工具清单在档）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 场景 A nop-code arm + 对照评分（N9.4）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-answers/`（qNN-arm1 盲写存档）+ `m9-scoring.md` 评分表

- Item Types: `Proof`

- [x] 同 20 题以 nop-code 辅助方式作答（**独立 fresh subagent 会话**，不得读取 baseline 存档；优先 CLI `symbol find/outline/refs` 等，工具预算 ≤10 次/题），记录同四要素。
- [x] 对照评分：**独立 scorer subagent 盲评**（输入 = 盲答案 + 冻结 rubric + 调用计数；不可见 arm 归属），每题准确性（0-2）、引用正确性（0-2）、调用次数；汇总通过标准判定（准确性不低于基线 + 工具调用效率优 ≥20%）。
- [x] 评分报告落盘（含 per-题明细 + 汇总 + 通过标准结论）。

Exit Criteria:

- [x] 20 题 nop-code arm 存档完整
- [x] 评分表覆盖全部题目且结论明确（达标/不达标）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 场景 B 执行（N9.5/N9.6）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-scenario-b-*.md`

- Item Types: `Proof`

- [x] 5 任务题目定稿（设计 5 项）。**R1 M2 修订**：交付形态 = `_tmp/m9-scenario-b/` 下可编译测试模块（骨架 + 测试），两 arm 各跑 `ib-run check/test` 记录**构建/测试通过率 + 平台合规率**（roadmap §9 判据可测性），非纯方案文档。
- [x] 基线 arm 与 nop-code arm 各执行 5 任务，存档四要素。
- [x] 对照评分 + 通过标准结论。

Exit Criteria:

- [x] 5 任务 × 2 arm 存档完整
- [x] 评分结论明确
- [x] `ai-dev/logs/` 条目已更新

### Phase 4 - 验收报告与缺口回灌（N9.7）+ 收口

Status: completed
Targets: `ai-dev/audits/2026-12/m9-acceptance-report.md`、roadmap/design

- Item Types: `Decision` + `Proof`

- [x] 验收报告汇总 A/B 两场景结论 + 达标判定 + 缺口回灌登记（达标失败项 → 新 WI 登记 roadmap；成功项收档）；**token 估算值两 arm 对照表必填**（附估算口径；tokenizer 级精确计量留 follow-up——R1 m1）。
- [x] `ai-e2e-acceptance-design.md` draft → final（题目清单、执行记录链接）。
- [x] roadmap N9.3–N9.7 → done（coordinator，已完成）；`check-plan-checklist --strict` 退出码 0。
- [x] 独立 closure audit APPROVED（R-audit-1 REJECTED（F1 预勾选/F2 token 表缺失）→ 修复 → R-audit-2 REJECTED（F1 未落地）→ 修正 → R-audit-3 APPROVED）

Exit Criteria:

- [x] 验收报告落盘且结论与分场景报告一致
- [x] 缺口回灌登记完成（或明确零缺口）
- [x] design final + roadmap 勾选
- [x] audit APPROVED（R-audit-3）
- [x] 工具退出码 0

# 41 N9.3–N9.7 — M9 AI 端到端验收执行（场景 A/B 对照 + 评分 + 验收报告）

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/ai-e2e-acceptance-design.md`（roadmap N9.3–N9.7）
> Related: plan `31-n9-1-self-indexing.md`（注：其自索引测试 @Disabled、交付物为 shell 规模测量而非端到端索引产物——本计划 Phase 0 补建索引）
> Review: R1（2026-12-23，reviewer-plan41，fresh session）：Major rework required → 2 Blocker（索引前置缺失 B1；单 agent 双 arm 污染 B2）+ M1 自评分/M2 场景 B 构建判据/m1 token/m2 Scope/m3 CLI 描述 全部修订（见各节标注）

## Purpose

执行 M9 验收（N9.3–N9.7）：以 nop-entropy 自身为索引对象，按 `ai-e2e-acceptance-design.md` 场景 A（20 题平台知识获取，nop-code 辅助 arm vs 仅 grep/read 基线 arm）与场景 B（5 个开发任务）完成对照执行、评分与验收报告，缺口回灌。

## Current Baseline

- 验收设计为 38 行 draft（N9.3-N9.6 执行时完善——本计划执行即完善该设计为 final）。
- 场景 A 题目：设计列出 8 个领域示例，需扩至 20 题（P1 内定稿题目清单）。
- nop-code 查询面（R1 核实）：入口 `io.nop.code.cli.NopCodeCliMain`（`java -jar nop-code/nop-code-cli/target/nop-code.jar`，H2 缺省 `~/.nop-code/db`）——子命令 `index --project <dir> --index-id <id> [--stats]`、`graph --index-id`、`export --index-id`、`symbol find/get/outline/source/refs/call-hierarchy/type-hierarchy`（全部 `--index-id` required）。**无顶层 search 命令**；搜索走 `symbol find` 或 nop-code-service BizModel（GraphQL）。**所有查询命令需预建索引**——Phase 0 前置（plan 31 勘正：其未产出端到端索引）。
- 对照实验协议（R1 B2 硬门禁）：① 题目清单在任何 arm 执行前定稿 commit 进 design，之后不得修改；② 两 arm 各用独立 fresh subagent 会话（不同 task_id），baseline arm prompt 禁用 nop-code 工具，nop-code arm 要求优先 CLI；③ nop-code arm 不得读取 baseline 存档（prompt 禁令 + 路径不透传）；④ 每题工具预算 ≤10 次调用硬上限，超限记 DNF 计满额，两 arm 一致公布；⑤ 答案盲写存档 `m9-answers/qNN-armX.md`，映射表由 coordinator 单独保管；⑥ 单次实验无统计显著性——报告显式声明 leakage 控制手段。
- 评分（R1 M1）：独立 scorer subagent 盲评——输入 = 盲答案 + design 冻结 rubric（每题预设 ground-truth 要点，取自 docs-for-ai）+ 两 arm 工具调用计数；scorer 不可见 arm 归属与执行过程；执行 agent 只汇总裁定。
- 评分维度（设计）：准确性（vs docs-for-ai ground truth）、引用正确性、工具调用效率（次数）、token 效率。通过标准：准确性不低于基线；工具调用效率优 ≥20%；不达标 → N9.7 缺口回灌。

## Goals

- 场景 A 两组 arm 各 20 题执行存档（题目、答案、引用、工具调用次数）+ 对照评分报告（N9.3/N9.4）。
- 场景 B 两组 arm 各 5 任务执行存档 + 评分（N9.5/N9.6）。
- N9.7 验收报告：总分对照、达标判定、缺口回灌登记（新 WI 或 lessons）。
- `ai-e2e-acceptance-design.md` 由 draft 完善（题目清单定稿 + 执行记录链接）。

## Non-Goals

- 不改 nop-code 功能代码（缺口回灌产生的 WI 走独立 plan）。
- 不追求统计显著性（单次对照实验，报告注明）。

## Scope

### In Scope

- Phase 0 索引构建存档；场景 A/B 双 arm 执行与存档；独立盲评评分与对照报告；验收报告与缺口回灌；design draft→final。

### Out Of Scope

- nop-code 功能代码改动（缺口回灌 WI 走独立 plan）；产品代码落地（场景 B 产物在 `_tmp/m9-scenario-b/` 测试模块）；tokenizer 级精确 token 计量。

## Execution Plan

### Phase 0 - 索引构建（B1 前置）

Status: completed
Targets: nop-code-cli index + `ai-dev/audits/2026-12/m9-index-build.md`

- Item Types: `Proof`

- [x] `nop-code-cli` package 完成（nop-code.jar）。
- [x] 索引构建：全量无 pattern 失败（NOP_CODE_DEPENDENCY 完整性冲突——`_tmp`/node_modules 垃圾树）；`--file-pattern "*.java"` 成功 → fileCount=25,035 / symbolCount=459,796，smoke `symbol find` 通过（含 N10.1 PROPERTY 符号）。CLI pattern 语义 = 扩展名后缀过滤（非路径 glob，`**/src/**` 得 0）——存档 `ai-dev/audits/2026-12/m9-index-build.md`。
- [x] index-id 写进 design final（Phase 4 一并）。

Exit Criteria:

- [x] index-id `n9-m9` 可被 symbol/graph 命令查询
- [x] 构建存档落盘（含耗时）
- [x] `ai-dev/logs/` 条目已更新

### Phase 1 - 场景 A 基线 arm（N9.3）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-answers/`（qNN-arm2 盲写存档）

- Item Types: `Proof`

- [x] R1 B2 门禁：题目清单 20 题在任何 arm 执行前定稿并 commit 进 design（冻结，之后不得修改）。
- [x] 逐题以仅 grep/read 方式作答（**独立 fresh subagent 会话**，prompt 禁用 nop-code 工具，工具预算 ≤10 次/题），记录：答案、引用（file:line）、工具调用次数。
- [x] 逐题以仅 grep/read 方式作答（禁用 nop-code 工具），记录：答案、引用（file:line）、工具调用次数。
- [x] 20 题存档落 `ai-dev/audits/2026-12/m9-scenario-a-baseline.md`。

Exit Criteria:

- [x] 20 题全执行、存档完整（题目/答案/引用/调用数四要素齐全）
- [x] 未使用任何 nop-code 工具（执行纪律自证：工具清单在档）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 场景 A nop-code arm + 对照评分（N9.4）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-answers/`（qNN-arm1 盲写存档）+ `m9-scoring.md` 评分表

- Item Types: `Proof`

- [x] 同 20 题以 nop-code 辅助方式作答（**独立 fresh subagent 会话**，不得读取 baseline 存档；优先 CLI `symbol find/outline/refs` 等，工具预算 ≤10 次/题），记录同四要素。
- [x] 对照评分：**独立 scorer subagent 盲评**（输入 = 盲答案 + 冻结 rubric + 调用计数；不可见 arm 归属），每题准确性（0-2）、引用正确性（0-2）、调用次数；汇总通过标准判定（准确性不低于基线 + 工具调用效率优 ≥20%）。
- [x] 评分报告落盘（含 per-题明细 + 汇总 + 通过标准结论）。

Exit Criteria:

- [x] 20 题 nop-code arm 存档完整
- [x] 评分表覆盖全部题目且结论明确（达标/不达标）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 场景 B 执行（N9.5/N9.6）

Status: completed
Targets: `ai-dev/audits/2026-12/m9-scenario-b-*.md`

- Item Types: `Proof`

- [x] 5 任务题目定稿（设计 5 项）。**R1 M2 修订**：交付形态 = `_tmp/m9-scenario-b/` 下可编译测试模块（骨架 + 测试），两 arm 各跑 `ib-run check/test` 记录**构建/测试通过率 + 平台合规率**（roadmap §9 判据可测性），非纯方案文档。
- [x] 基线 arm 与 nop-code arm 各执行 5 任务，存档四要素。
- [x] 对照评分 + 通过标准结论。

Exit Criteria:

- [x] 5 任务 × 2 arm 存档完整
- [x] 评分结论明确
- [x] `ai-dev/logs/` 条目已更新

### Phase 4 - 验收报告与缺口回灌（N9.7）+ 收口

Status: completed
Targets: `ai-dev/audits/2026-12/m9-acceptance-report.md`、roadmap/design

- Item Types: `Decision` + `Proof`

- [x] 验收报告汇总 A/B 两场景结论 + 达标判定 + 缺口回灌登记（达标失败项 → 新 WI 登记 roadmap；成功项收档）；**token 估算值两 arm 对照表必填**（附估算口径；tokenizer 级精确计量留 follow-up——R1 m1）。
- [x] `ai-e2e-acceptance-design.md` draft → final（题目清单、执行记录链接）。
- [x] roadmap N9.3–N9.7 → done（coordinator，已完成）；`check-plan-checklist --strict` 退出码 0。
- [x] 独立 closure audit APPROVED（R-audit-1 REJECTED（F1 预勾选/F2 token 表缺失）→ 修复 → R-audit-2 REJECTED（F1 未落地）→ 修正 → R-audit-3 APPROVED）

Exit Criteria:

- [x] 验收报告落盘且结论与分场景报告一致
- [x] 缺口回灌登记完成（或明确零缺口）
- [x] design final + roadmap 勾选
- [x] audit APPROVED（R-audit-3）
- [x] 工具退出码 0

## Closure Gates

- [x] 场景 A/B 存档完整（20+5 × 2 arm，四要素齐全）
- [x] 评分报告与通过标准结论在档
- [x] 缺口回灌登记完成
- [x] design draft → final
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
- [x] `check-plan-checklist --strict` 退出码 0

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- token 效率精确计量（本次以工具调用次数为主度量，token 估算值附注）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan41（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan41（3 轮：R-audit-1 REJECTED（F1 预勾选矛盾/F2 token 表缺失）→ R-audit-2 REJECTED（F1 复合项未拆分落地）→ R-audit-3 APPROVED）
- Evidence:
  - Round-1 七门：场景 A 40 份存档完整且 4 处抽查引用核实；盲评 m9-scorer（arm1 39 vs arm2 37，调用 95 vs 53）；场景 B 双 arm 5 类产物 + 双 jar（BUILD SUCCESS）；验收报告不达标判定与两份评分一致；缺口回灌 N12.1/N12.2 登记 roadmap M12；design 冻结题目清单 + final；协议 = 盲写 qNN-armX 命名 + 独立 scorer subagent（无 coordinator 自评）。
  - 工具证据：check-plan-checklist --strict 0（复在前）；doc-links --strict 0。
