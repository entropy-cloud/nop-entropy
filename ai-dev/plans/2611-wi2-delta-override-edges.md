# 2611 WI2 Delta 覆盖关系建模（delta-override 边）

> Plan Status: completed
> Last Reviewed: 2026-12-18
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI2（M1）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §3.2（多 Delta 层建模）§4.1 step3
> Related: 依赖 WI1（plan 2610 completed，commit 71259a8836）；`getDeltaOverrides` 查询面属 WI3

## Purpose

把「哪个 Delta 层资源覆盖哪个 Base 模型」建成图中的 delta-override 边：遍历 WI1
资源依赖索引时，对 `_delta/{layer}/` 下的资源记
`delta资源 → Base资源`（edgeType=DELTA_OVERRIDE，每层一条 + layerPriority），
使覆盖关系可查询、可统计（按层拆分）。

## Current Baseline

（2026-12-18 live repo）

- WI1 已落地：`ResourceDependencyIndexService`（遍历/依赖捕获/落库/增量重建）、`NopResourceDependency` 实体（deltaLayer/layerPriority 一等列，唯一键含 deltaLayer）、`code/edge-type` 字典含 `DELTA_OVERRIDE`（8 值全集已注册）。
- WI1 已产边：LOADER_REF（依赖集路径）+ load-failure self-edge；**尚未产 delta-override 边**（设计 §3.2：「delta-override 语义为每层一条边，同一 (from,to) 多层覆盖时不合并」）。
- 层归属推导已在 WI1 实现：`extractDeltaLayer`（`/_delta/{layer}/` 正则）+ `buildLayerPriorities`（L\d+ 数字序、其余字典序、Base=最大层序+1）。
- x:extends 依赖：xdsl 加载经 `getModelDepends` 已捕获 super 路径（LOADER_REF 形态）；`x:extends="super"` 形态在 delta 链场景的显式覆盖边由本 plan 的路径推导承载（合并产物不含层信息，层归属只能由路径前缀推导——设计 §3.2 层归属推导规则）。
- base 路径还原规则：`_delta/{layer}/X` → base = 去除 `/_delta/{layer}` 段后的路径。若同层资源无对应 base 路径（孤儿 delta 资源），记 resolved=false（诚实信封，不猜）。

## Goals

- `ResourceDependencyIndexService` 在遍历落库时为每个 `_delta/{layer}/` 下的模型资源追加一条 `DELTA_OVERRIDE` 边：fromPath=delta 资源路径、toPath=Base 路径、deltaLayer=layer、layerPriority=层序（唯一键天然支持同 (from,to) 多层并存）。
- 孤儿 delta 资源（Base 不存在）记 DELTA_OVERRIDE 边 + resolved=false。
- 增量重建语义与 WI1 一致（rebuildEdgesForChangedPaths 对新边型同样成立——删除按 from/toPath 命中，重建时随资源重收集产出）。

## Non-Goals

- GraphQL 查询面 `getDeltaOverrides`（WI3）。
- Delta 覆盖矩阵 UI（WI14）。
- x:gen-extends 链的独立边（已裁定并入 X_EXTENDS 字典项，本 plan 不产 X_EXTENDS 边——依赖集已以 LOADER_REF 承载路径事实；类型细分属后续提取器工作项）。

## Scope

### In Scope

- `ResourceDependencyIndexService`：collectAndPersist 内为 `_delta` 资源追加 DELTA_OVERRIDE 边（含孤儿 resolved=false 分支）。
- 单元测试：夹具加 `_delta/L001/child.xmeta`（物理目录内 `_delta` 子目录），断言 delta→base 边（edgeType/layer/layerPriority/resolved）、孤儿 delta → resolved=false、多层覆盖（L001+L002 同名覆盖）各一条边。

### Out Of Scope

- 前端/GraphQL（WI3/WI14）；表达式字面量（WI18）。

## Execution Plan

### Phase 1 - DELTA_OVERRIDE 边产出 + 测试

Status: completed
Targets: `ResourceDependencyIndexService`、`TestResourceDependencyIndex`

- Item Types: `Feature`

- [x] collectAndPersist：fromPath 命中 `/_delta/{layer}/` 时追加 DELTA_OVERRIDE 边（toPath=base 路径；base 不存在 → resolved=false；存在 → resolved=true；layerPriority 用已算层序；moduleId/租户等与 WI1 addEdge 同径）
- [x] 测试夹具（**M2**：全部独立加载、禁止相对 x:extends——相对引用会在 `_delta/L001/` 内自解析导致加载失败）：`resdep-models/_delta/L001/child.xmeta` 与 `_delta/L002/child.xmeta`（无 x:extends 的独立有效 xmeta）、`_delta/L001/orphan.xmeta`（独立有效、无对应 base）
- [x] 断言：(a) L001/L002 各一条 delta child→base child 边（fromPath 不同、deltaLayer/layerPriority 各自正确）；(b) 孤儿 → DELTA_OVERRIDE resolved=false；(c) L001/L002 两条边均落库（**N3**：真实路径下多层覆盖的 fromPath 天然不同，本断言验证两条边并存即可）；(d) 既有 LOADER_REF 断言零回退（含 delta 资源自身的依赖边不受 M1 泛化影响）

Exit Criteria:

- [x] 测试 (a)–(d) 全绿
- [x] **接线验证**：DELTA_OVERRIDE 边来自遍历产物（_delta 资源实际被枚举），非硬编码
- [x] **无静默跳过**：孤儿 delta 记 resolved=false 边，不静默丢弃
- [x] No owner-doc update required（design §3.2 已载明该语义；**N4** prod VFS 的 base 存在性检查按 VFS 合并语义解析内容，resolved=false 语义与诚实信封一致，无代码分支）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects：无
- [x] 所有 in-scope confirmed contract drifts：无
- [x] 端到端：_delta 资源遍历 → DELTA_OVERRIDE 边落库 →（WI3 查询面就绪后可查；本 plan 以 DAO 回读断言为出口验证）
- [x] focused verification：新增测试全绿 + WI1 既有测试零回退
- [x] 无 in-scope live defect / contract drift 被静默降级
- [x] No owner-doc update required（design §3.2 已载明）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：DELTA_OVERRIDE 边确由遍历产物驱动（_delta 夹具→边存在断言）
- [x] nop-ib `test --class` 通过
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- x:extends="super" 形态在 xdsl 运行时的动态 super 链（依赖 DeltaResourceStore 运行时语义）——依赖集捕获已覆盖路径事实，语义级 super 边如后续需要另立工作项。

## Closure

Status Note: DELTA_OVERRIDE 覆盖边落地（addEdge 泛化 + _delta 遍历产边 + 孤儿诚实信封），focused tests 8/8 绿（audit 独立复跑确认）；audit 条件 F1（本日志条目）/F2（提交）已满足。
Completed: 2026-12-18

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-18
- Evidence:
  - addEdge 泛化：edgeType 进去重键（:331）与 setEdgeType（:346），LOADER_REF 调用点行为零变更（audit Gate 1）
  - DELTA_OVERRIDE 由遍历产物驱动（:261-268，layer != null 分支），孤儿 resolved=false 不静默丢弃（Anti-Hollow PASS）
  - 测试 (a)-(d) 断言齐备且有意义；audit 独立复跑 ib-run test --class exit=0（run 8 / failed 0）
  - check-plan-checklist --strict exit 0；scan-hollow exit 0（0 findings）
  - Deferred/follow-up 分类诚实（super 动态链限制如实记录）
  - 全部 Exit Criteria/Closure Gates PASS（audit 报告 Gate 1–6）
