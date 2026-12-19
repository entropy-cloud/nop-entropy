# 2633 observability-analysis-fusion WI1 — otel-import-scan 门禁入 CI

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` WI1；Owner 设计 `ai-dev/design/nop-api-core/trace-observability-design.md` §3.2
> Related: `ai-dev/plans/2616-wi1-trace-facade.md`（scanner 落地）、`.github/workflows/compliance.yml`（门禁范式）

## Purpose

把已落地的零依赖门禁脚本 `ai-dev/tools/scan-otel-imports.mjs`（Plan 2616）接入 `.github/workflows/compliance.yml`，成为与 `duplicate-error-codes` 同构的 blocking CI job（`otel-import-scan`），使核心模块出现 OTel import 时 CI 直接红。

## Current Baseline

- `ai-dev/tools/scan-otel-imports.mjs` 已存在（Plan 2616 落地）：扫描 6 个守护模块 `src/main/java` 的 `io.opentelemetry.*` import，exit 0/1；支持 `--json` 与 `--fixture <file> --expect-violation` 负样例自证。
- 本 worktree 实测（2026-12-19）：正样例 PASS exit 0，fixture 负样例正确 flagged。
- `.github/workflows/compliance.yml` 已有同构范式：`duplicate-error-codes` job（setup-node 22 → fixture self-test 写 `_tmp/` → 全量扫描 exit 0 required）；多个 job 均采用 "positive control 先跑，防扫描器静默失效变 vacuous pass" 纪律。
- CI 中该 job 尚不存在——scanner 只有本地手跑，无 blocking 门禁。

## Goals

- `compliance.yml` 新增 `otel-import-scan` job：fixture 负样例自证可红 → 全量扫描 exit 0 required。
- job 命名与注释对齐 roadmap 归属（fusion roadmap WI1 / Plan 2633）。

## Non-Goals

- 不修改 scanner 本身（守护模块清单、正则均已定型于 Plan 2616）。
- 不扩大守护模块清单或新增检查面（如 pom 依赖扫描）——design §3.2 仅裁定 import 扫描。
- 不做其他 workflow 文件的改动。

## Scope

### In Scope

- `.github/workflows/compliance.yml` 新增一个 job。

### Out Of Scope

- scanner 逻辑演进；其他 compliance job；Maven 构建类验证。

## Execution Plan

### Phase 1 - CI job 接入

Status: completed
Targets: `.github/workflows/compliance.yml`

- Item Types: `Feature`

- [x] 新增 `otel-import-scan` job：checkout + setup-node 22；step 1 写 `_tmp/` 负样例 fixture（含 `import io.opentelemetry.api.trace.Tracer;`）跑 `--fixture ... --expect-violation`（scanner 断红即过）；step 2 全量扫描 exit 0 required
- [x] CI runner 上 `_tmp/` 不存在（gitignored，`.gitignore:123`），fixture 写入前必须 `mkdir -p _tmp`；既有 `duplicate-error-codes` job 缺这一步属同类潜在脆弱性，登记 Non-Blocking Follow-ups（本计划 Non-Goals 排除改其他 job）
- [x] job 注释标明 fusion roadmap WI1 / Plan 2633 与 positive-control 纪律，与相邻 job 风格一致

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `node ai-dev/tools/scan-otel-imports.mjs` 本地 exit 0（正样例绿）
- [x] `node ai-dev/tools/scan-otel-imports.mjs --fixture <含 OTel import 的文件> --expect-violation` exit 0（负样例可红，positive control 有效）
- [x] YAML 语法有效：`python3 -c "import yaml,sys; yaml.safe_load(open('.github/workflows/compliance.yml'))"` exit 0（js-yaml 不在 node_modules，2026-12-19 实测；本地 python3+PyYAML 可用）
- [x] 同构性机械可验：grep `otel-import-scan` job 段含 `runs-on: ubuntu-latest`、`timeout-minutes: 10`、`node-version: 22`（与 `duplicate-error-codes` L119-125 取值一致）及注释含 `Plan 2633`（注释块位于 job key 上方 L144，grep `plan 2633` 命中）
- [x] No new test required: 纯 CI 配置变更，无 Java/脚本逻辑变更；新 job 的两条 step 命令已作为 Exit Criteria 在本地 CI 等价顺序实测
- [x] No owner-doc update required（纯 CI wiring，无 live baseline/契约变化；design §3.2 已预言该门禁，落地事实记入 daily log）
- [x] `ai-dev/logs/2026/12-19.md` 已更新

## Closure Gates

> 纯配置/CI 计划：无 Maven 编译测试项（不涉及任何 Java 代码变更）。

- [x] scanner 正样例 exit 0、负样例自证可红（防 vacuous pass）
- [x] compliance.yml YAML 解析通过且新增 job 与范式同构
- [x] 新 job 两条 step 已在本地按 CI 顺序等价执行（`mkdir -p _tmp` → fixture self-test → 全量扫描），证据记入 Closure 段
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2633-wi1-otel-import-scan-ci.md --strict` exit 0
- [x] 不存在被静默降级的 in-scope live defect / contract drift（本计划无此类项）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：fixture 负样例证明门禁真实可红（非空跑）；正样例证明当前仓库干净

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- `duplicate-error-codes` job 的 fixture step 缺 `mkdir -p _tmp`（compliance.yml:130，`_tmp/` 被 gitignore，fresh checkout 首跑会因目录不存在而红）——out-of-scope improvement，属其他 job 的 wiring 修复，不阻塞本计划

## Closure

Status Note: 门禁接线完成并经独立审计：`otel-import-scan` job 与 `duplicate-error-codes` 同构（ubuntu-latest/10m/node22），positive-control 先行；scanner 正样例绿 + 负样例断红证明门禁非空跑。Compliance job 在 GitHub 侧的首跑验证归 CI 基础设施面（本地已按 CI 等价顺序实测两条 step）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2633-closure-auditor`（fresh session，未参与实现与审查）
- Evidence:
  - Phase 1 全部 Exit Criteria PASS：job 存在（compliance.yml:148）且同构（L150-156）；`mkdir -p _tmp` L159；positive-control（L157-167）先于全量扫描（L168-169）；审计者自跑扫描 exit 0 + 自建 fixture 断红 exit 0
  - Closure Gates 全部 PASS：YAML parse exit 0；`check-plan-checklist.mjs --strict` exit 0；Anti-Hollow 确认门禁 fail-closed 可红、仓库当前干净
  - 文本一致性 PASS：plan 状态/checkbox/daily log 顶部条目三方一致；Follow-up 分类诚实（`duplicate-error-codes` 缺 mkdir 的同类脆弱性为真实 out-of-scope 项）
  - `check-doc-links.mjs --strict` exit 0（0 errors / 0 warnings）
  - Deferred 项分类检查：无 in-scope live defect 被降级
