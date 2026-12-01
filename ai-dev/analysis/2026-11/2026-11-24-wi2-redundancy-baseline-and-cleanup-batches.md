# WI2 冗余基线扫描与清理批次清单

> Status: resolved
> Date: 2026-11-24
> Scope: docs-for-ai/、ai-dev/design/、各模块 README（规范性文档域）
> Method: 机械模式命中（无推断）。扫描器：`ai-dev/tools/scan-doc-redundancy.mjs`（可复跑）。
> Baseline: `wi2-redundancy-baseline.json`（机器可读，WI7 门禁比对用）+ `wi2-redundancy-baseline-report.txt`（全文命中明细）

## 扫描口径

规范性文档域（767 个文档）：`docs-for-ai/**`、`ai-dev/design/**`、`ai-dev/*/00-*.md`、各模块目录 `README.md`。
排除：`_` 前缀、`node_modules`、`target/`、AI 开发记录区时效性子目录（analysis/logs/plans/audits/bugs/testing/backlog/discussions/archived/archive/articles/inputs/references/lessons/skills）。

命中类型（机械判据）：

| 类型 | 判据 | 命中数 | SSOT 规则出处 |
|---|---|---|---|
| plan-ref | 规范性文档出现 `plan \d{3,4}` | 1851 | 状态只住状态块（truth-and-precedence Single-Source Rules #2/#3） |
| wi-ref | 出现 `WI\d+` | 1077 | 同上 |
| time-marker | `Last updated/更新于/Created/变更记录/历史版本` 等 | 152 | 规范性不写历史（Document Classes 硬规则 #1） |
| status-token | `Status/状态: done/todo/planned...` 状态行 | 9 | 同 wi-ref |
| module-row-too-long | module-groups.md 表行 >500 字符 | 11 | WI4 阈值 |

逐字重复长行（≥180 字符出现于 ≥2 个文档）：0（排除 target/ 构建产物后）。说明：现存冗余主要是"改写式副本"而非逐字复制，机械逐行比对不能覆盖，需按 WI3–WI6 的语义批次处理。

## 高发文件 Top 10

1. `docs-for-ai/02-core-guides/eql-and-database-compatibility.md` — 94
2. `docs-for-ai/03-modules/nop-stream-user-guide.md` — 91
3. `ai-dev/design/nop-ai-agent/nop-ai-agent-reliability.md` — 69
4. `docs-for-ai/04-reference/source-anchors.md` — 62
5. `ai-dev/design/nop-metadata/01-architecture-baseline.md` — 60
6. `ai-dev/design/nop-ai-agent/nop-ai-agent-actor-runtime-vision.md` — 47
7. `ai-dev/design/nop-stream/multi-engine-gap-adjudication.md` — 45
8. `docs-for-ai/03-modules/nop-ai.md` — 44
9. `docs-for-ai/03-modules/nop-stream.md` — 44
10. `ai-dev/design/nop-metadata/nop-metadata-roadmap.md` — 43

## 清理批次排序（对应 roadmap WI）

| 批次 | 范围 | 处理方式 | roadmap 归属 |
|---|---|---|---|
| B1 | nop-stream 全家族（module-groups 行、nop-stream/README、03-modules/nop-stream*.md、design/nop-stream/） | 试点收敛：状态/编号改链接、模块表单一出处、README 事实修正（模块数 11→13、入口类 test-scope） | WI3 |
| B2 | `docs-for-ai/01-repo-map/module-groups.md` 全表（11 个超长行、17 处 plan/WI 引用） | 按模块分批：内部实现细节/plan 编号/benchmark 迁 owner doc，总表只留稳定事实 | WI4 |
| B3 | owner doc（nop-stream/nop-ai/nop-job 优先）+ 对应 design 目录 | owner doc 去设计理由/历史/roadmap 状态；design 去实现状态/测试计数/plan 编号 | WI5 |
| B4 | docs-for-ai 内部（INDEX、各 README、02-core-guides 互抄） | INDEX 只留路由；规则单 owner；导航加「派生视图」标记 | WI6 |
| B5 | nop-stream design 全目录 + 2 个其他子系统（nop-ai、nop-metadata）规范性文档 | 去历史化：日期/演进叙事迁时效性文档或删除，原地改写为当前结论 | WI9 |
| B6 | 其余 2900+ 存量命中 | **不逐条清**：WI7 以基线 allowlist 落门禁（防新增），存量按 reconcile-on-touch 随任务收敛 | WI7 |

## 复跑与门禁

```bash
node ai-dev/tools/scan-doc-redundancy.mjs                                  # 人类可读
node ai-dev/tools/scan-doc-redundancy.mjs --json                           # JSON
node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/analysis/2026-11/wi2-redundancy-baseline.json --strict
```

基线 owner：本文件 + JSON 快照；allowlist 到期条件：B1–B5 完成后，按模块逐批清空（WI7 落地时冻结为 `check-doc-ssot.mjs` 的基线输入）。

## Conclusion

- 冗余结构性与 2026-10-18 分析一致：交付状态（plan/WI 编号）泄漏占 98%（2928/2992），时间标记 152 处，超长模块行 11 条。
- 机械逐字重复为 0；冗余治理必须靠语义批次（链接化改写），不能用 diff 类工具自动收敛。
- 后续批次按上表推进；每批完成后重跑扫描并更新基线。
