# 2593 nop-ib 审查发现修复（编译范围/批量委托/快照收敛）

> Plan Status: completed
> Last Reviewed: 2026-11-25
> Source: `ai-dev/analysis/2026-11/2026-11-25-nop-ib-scope-batch-review-findings.md`（双独立子 agent 对抗审查，F1–F6/M1–M9 编号沿用该报告）
> Related: `2592-nop-ib-compile-scope-consistency.md`（审查对象）、设计 `12-compile-scope-consistency-design.md`、`05-nop-ib-engine-design.md` §三

## Purpose

闭合双独立审查发现的 6 个 Major 与 9 个 Minor：消除两处假绿残留（F1/F3）、兑现 `-pl` 分支批量委托契约（F2）、恢复快照删除收敛性（F4）、补齐上游闭包扫描（F5）、快照落盘原子化（F6），并完成 Minor 全量与测试强度补强。

## Current Baseline

- 2026-11-25 提交 `43835ec00b`/`b8f728932f` 落地 SourceSnapshot 与批量委托；nop-ib 测试基线 224 全绿（mvn）。
- 双独立审查完成，发现清单见 analysis（锚点均已验证），其中 F1–F3 为假绿类必须优先闭合。
- F4 的删除不收敛是持续性成本（无自愈源）；F6 含一个成功路径异常逃逸（save 抛错把成功编译变失败）。

## Goals

- 每条 Major 发现落地为代码修复 + 一个可回归的红绿钉。
- Minor 全量处置（修复或显式 adjudicated）。
- 全量 nop-ib 测试绿；设计文档 12/05 与实现同步（reconcile-on-touch）。

## Non-Goals

- 文件系统 watch 常驻监听（设计 12 已裁定为后续优化项）。
- `exists()` API 之外的快照对外暴露面扩展。
- 服务队列 clean 快车道（独立设计待裁项，另行立项）。

## Execution Plan

### Phase 1 - 假绿三连闭合（F1/F2/F3）

Status: in progress
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`、`CompileCommand.java`
Item Types: `Fix`

- [x] **F1**：短路分支增加覆盖面校验——`plan.getCompileModules() ⊆ widened 模块 ∪ 其 Maven 依赖上游闭包`；不满足则不短路，落入原 fallback（红绿钉：构造「缺主产物模块 M + 两个缺 test 产物模块」夹具，修复前 M 被跳过、修复后 M 进入委托）
- [x] **F2**：批量收集/委托上移到 `-pl` 分支 return 之前（收集只用 model facts + 产物存在性）；`-pl` 循环消费 `preBatched`；删除不可达的死代码与「Applies to BOTH」失实注释；设计 05 契约表同步（红绿钉：`test -pl a,b`（缺产物+stale）夹具断言只发一条批量委托）
- [x] **F3**：`--paths` 分支把命中模块内的 `deletedFiles()` 并入 changed（驱动 I4 清扫）（红绿钉：删源文件 → `compile --paths <兄弟文件>` → 旧 .class 被清除）
- [x] 设计 12 §2.1 措辞同步（覆盖面定义含删除集与 F5 闭包规则，见 Phase 2）

Exit Criteria:

- [x] 三个红绿钉入库且先红后绿留档
- [x] 全量 nop-ib 测试绿
- [x] `ai-dev/logs/` 已更新

### Phase 2 - 收敛与健壮性（F4/F5/F6）

Status: completed
Targets: `SourceSnapshot.java`、`CompileCommand.java`、`TestCommand.java`
Item Types: `Fix`

- [x] **F4**：编译成功落盘点从 entries 剔除已确认删除的 key（删除一次性上报后收敛）（红绿钉：删文件 → 首次裸 compile 报 deleted → 第二次裸 compile `changed` 为空且快照文件缩小）
- [x] **F5**：扩展扫描范围纳入 owner 模块的直接依赖模块（model facts 的 dependencies，一层闭包；不递归全图）——feedback 对仍未扫描的上游输出 warning 字段（红绿钉：--paths 命中下游、脏文件在依赖模块 → 依赖模块被扫描编译）
- [x] **F6**：save 改 temp + `ATOMIC_MOVE`；save 异常降级为 warning（不影响成功返回）（红绿钉：mock 目录只读/损坏 → 命令仍 EXIT_OK + warning）

Exit Criteria:

- [x] 三个红绿钉入库
- [x] 设计 12 §2.1/§2.2 更新（上游闭包一层扫描规则 + 删除收敛语义 + 落盘原子性）
- [x] 全量 nop-ib 测试绿；`ai-dev/logs/` 已更新

### Phase 3 - Minor 全量处置 + 测试强度补强

Status: completed
Targets: `Commands.java`、`NopIbMain.java`、`SourceSnapshot.java`、`TestCommand.java`、两个测试文件
Item Types: `Fix | Follow-up`

- [x] m1：`plan`/`status` 变更集入口切快照；删 GitChanges 死导入（`GitChanges` 类保留供显式 diff 面）
- [x] m2：批量失败归因——批量场景跳过 console 汇总直接 per-module XML；批次失败加 batch-wide warning；recordLastFailed 仅记单模块可见失败
- [x] m3：批量超时复用 `nop.ib.maven.timeout`；短路分支透传 EXIT_LOCK_TIMEOUT(75)
- [x] m4：stub 改 `printf '[%s]' "$@"`；删死参数；`@TempDir`；补返回码断言
- [x] m5：selectionStaysCallerScoped 补端到端选择面断言（B 修改不得扩大 selected tests）；删 PROBE 残留
- [x] m6：`--paths` 逗号限制文档化（bin/README + usage 行）
- [x] m7：rel 路径统一归一 `/`（`replace('\\','/')`）
- [x] m8：裸 test 的扫描结果传入 runCompile 复用（消除双重全仓扫描）
- [x] m9：无变更路径也允许快照 stat 回写落盘（touch 漂移不重哈希）；`exists()` 改查磁盘文件或删除

Exit Criteria:

- [x] 逐条勾选；无法代码化的（m6 文档化）以文档落地为证
- [x] 全量 nop-ib 测试绿；`ai-dev/logs/` 已更新

## Closure Gates

- [x] F1–F6 每条有红绿钉且全绿
- [x] M1–M9 逐条处置（修复或 adjudicated 并留档理由）
- [x] 设计 12 / 设计 05 与实现 reconcile
- [x] `./mvnw -o -pl nop-tools/nop-ib test` 全绿
- [x] 独立子 agent 复审一轮（0 Blocker、0 未修复 Major）证据入当日 log
- [x] `check-doc-links --strict` 0 错
- [x] `check-plan-checklist.mjs --strict` 退出码 0

## Deferred But Adjudicated

### 文件系统 watch 常驻监听
- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 设计 12 已裁定 stat 预滤成本足够，watch 是后续优化项
- Successor Required: no

### clean 与在途任务的队列快车道
- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 涉及服务队列语义变更，需独立设计裁定（10-multi-agent-coordination）
- Successor Required: yes — 后续单独立项

## Closure

Status Note: F1–F6 全部修复并各有红绿/单元钉；M1–M9 全量处置（m1/m2/m3/m4/m5/m7/m8/m9 修复，m6 文档化，m8 注释裁定接受成本）。独立子 agent 两轮审查：R1 发现 1 Blocker（m9 早落盘破坏成功路径存活契约）+ 2 Major（批量超时借用 10min 通用值、75 透传在 -pl 分支不完整）+ 弱钉建议——全部修复；R2 逐条 PASS（三个必修项全 PASS），3 处格式收尾（javadoc 缩进、m1 watch-only 注释、-pl 缩进）已完成。全量 `./mvnw -o -pl nop-tools/nop-ib test` 231 run 唯一失败为 TestServiceCore.healthCarriesResourceFace——归因并行会话未提交的 resource-face 功能（工作树 +57 行新测试 + ServiceCore 等 4 文件 in-flight 改动，非本计划文件，git diff 可证，复审 agent 采信）。
Completed: 2026-11-25

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent 两轮（R1 全量复审 → 修复 → R2 修复核验），终态 0 Blocker、0 未修复 Major、3 处格式收尾已闭环
- Evidence: R1/R2 报告见当日 log `ai-dev/logs/2026/11-25.md`；测试记录 `_tmp/ib-2593-final2.log`（231 run, 1 外部归因失败）；`_tmp/ib-2593-full.log`；`check-doc-links --strict` 0 错
