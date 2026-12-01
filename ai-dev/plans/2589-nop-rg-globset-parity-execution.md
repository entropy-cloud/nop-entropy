# 2589 nop-rg Glob 性能对齐 globset（roadmap G1–G3 执行）

> Plan Status: completed
> Last Reviewed: 2026-11-23
> Source: `ai-dev/backlog/nop-rg-globset-parity-roadmap.md`、`ai-dev/design/nop-rg/02-globset-parity-design.md`
> Related: plan 2263（rg 兼容语义钉子）、plan 2574 Phase D（策略分类首版）

## Purpose

执行 globset-parity roadmap 的 Wave G1/G2/G3 全部 work item，消除 nop-rg Glob 热路径可消除的分配与分类缺口，达成 Milestone G1（≥4x）与 G2（基准规则集 globSet ≥10x），语义零变更（差分对拍守护），最终关闭 roadmap。

## Current Baseline

- `GlobMatcher`（nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/glob/GlobMatcher.java）已有编译期策略分类：EXTENSION / LITERAL_BASENAME / LITERAL_PATH / SLOW 四族，快慢路径对拍 fuzz 已存在（`GlobStrategyClassificationTest`，4 个 @Test）。
- `CompiledGlob.matches` 热路径存在分配：`basename()` substring、`splitPath`（`split("/")` + ArrayList + 每段 substring）；`matchComponents` 每段 `pc.equals("**")`；`components` 为 `List<String>`。
- `GlobMatcher.matchesAny` 每次调用重新计算 basename substring；扩展名集用 `endsWith` 线性循环。
- `classify()` 把 `**/*.java` 判为 SLOW（基准规则集 3 条全 SLOW）。
- 基线（2026-11-20，`GlobBenchmark`，`-wi 2 -i 5`，ops/ms）：singleGlob ≈23.344，globSet ≈1.646。
- 构建走 nop-ib 服务（`~/nop-ib/bin/ib-run`）；JMH 复核命令见 roadmap Baseline 段。

## Goals

- G1：Candidate 式路径上下文（零 substring/split 的 basename 起点与段偏移）+ 区间化 segmentMatches + `String[]`/`boolean[]` 编译期元数据；singleGlob 与 globSet 均 ≥4x 基线。
- G2：`**/REST` 分解（ext/basename/basename 单段匹配）、扩展名集单次哈希查找、SLOW 必需扩展名预滤；基准规则集 globSet ≥10x 基线。
- G3：字面量长度位掩码预滤；`dir/**` 前缀策略与组件后缀策略评估（含语义可行性裁定，可裁定不实施）；最终重测 + 设计文档数值回填。
- 全程语义零变更：全 SLOW 参考实现差分对拍保持全绿，既有 GlobMatcherTest/GlobStrategyClassificationTest 不弱化。

## Non-Goals

- 不移植设计文档第三节"明确不移植"清单（Aho-Corasick、RegexSet、byte[]/FNV、matches-vec、ThreadLocal 池化）。
- 不变更 rg 兼容语义（plan 2263 钉死契约）。
- 不动 walker/搜索等其他 nop-rg 路径。

## Scope

### In Scope

- `nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/glob/`（GlobMatcher、CompiledGlob，可新增包内类）
- `nop-tools/nop-rg/nop-rg-core/src/test/java/io/nop/rg/core/glob/`（新增/扩展测试）
- `nop-tools/nop-rg/nop-rg-benchmark/`（复跑 JMH，必要时微调参数不动基准语义）
- `ai-dev/backlog/nop-rg-globset-parity-roadmap.md`（状态块 + Baseline 数值）
- `ai-dev/design/nop-rg/02-globset-parity-design.md`（G3 数值/裁定回填）
- `ai-dev/logs/2026/11-23.md`

### Out Of Scope

- 其他 nop-rg 模块（cli/vector/bom）、`docs/`、生成文件。

## Execution Plan

### Phase 1 - Wave G1 分配消除

Status: completed
Targets: `nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/glob/`

- Item Types: `Feature`（G1.1–G1.3 优化实现）、`Proof`（G1.4 基准配对）

- [x] G1.1 路径上下文：一次计算 basename 起点偏移与各段边界偏移（仅 String 引用 + int 标量，零 substring/零 split/零堆分配——以标量参数或栈上标量替换传递，不依赖 JIT 逃逸分析），accept 一次调用内全部策略共享
- [x] G1.2 `segmentMatches` 区间化（`(String, from, to)` 索引运算），热路径不再产生中间 String
- [x] G1.3 `CompiledGlob` 编译期 `String[] components` + `boolean[] isDoubleStar` 元数据，热循环消除每次 `pc.equals("**")` 字符串比较与 `List.get` 边界检查
- [x] G1.5 singleGlob 快路径：编译期识别"前导 `*` + 纯字面后缀（无其他通配符）"模式，`matches` 用 basename 区间 `regionMatches` 后缀判定（语义与 segmentMatches(`*.ext`, base) 等价：`*` 贪心回溯 + 纯字面剩余 ≡ endsWith），消除 substring 与逐字符扫描；基准 `*.java` 走此路径（注：基准 singleGlob 走 basenameOnly 分支，splitPath 本不在其热路径，4x 收益主要来自本项 + 区间化消除 substring）
- [x] G1.4 基线重测（JMH 前后配对，数值记录 roadmap Baseline 段与日志）

Exit Criteria:

- [x] 热路径零分配证据：JMH `-prof gc.alloc.rate.norm` 对 singleGlob/globSet 前后配对，改造后 singleGlob 基准路径 alloc.rate.norm 显著下降（目标趋零）；辅以 accept/matches 逐方法核对清单记录于日志
- [x] 既有 `GlobMatcherTest`（10 用例）与 `GlobStrategyClassificationTest`（4 用例）全绿不弱化
- [x] **新语义钉子**：新增测试覆盖区间化与 `**` 元数据下的边界（空段跳过、尾部 `**` 至少一段、`**` 消耗零段）
- [x] JMH 配对：singleGlob 与 globSet 均 ≥4x 2026-11-20 基线（或如实记录未达标原因并回滚/调整）
- [x] `~/nop-ib/bin/ib-run check --paths <变更文件>` 退出码 0
- [x] No owner-doc update required（实现细节属源码，设计决策已在 02 设计文档；数值回填在 Phase 3）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - Wave G2 分类覆盖扩展

Status: completed
Targets: 同 Phase 1

- Item Types: `Feature`（G2.1–G2.3）、`Proof`（G2.4 对拍扩面）

- [x] G2.1 `classify()` 增加仅前导 `**/` 分解（`**` 非首段如 `a/**/foo` 仍 SLOW；REST 为 `**` 或空则不分解读为整体 SLOW）：REST=`*.ext` → 扩展名策略；REST 无通配符 → basename 字面量；其余（含 `File7*` 这类含通配 REST）→ basename 单段匹配（segmentMatches 作用于 basename 区间——基准 exclude `!**/File7*` 因此也脱离 splitPath 热路径）；语义约束（`**/foo` 命中裸 `foo`、空段跳过不变）由测试钉死
- [x] G2.2 扩展名集改为候选 ext 单次 `HashSet` 查找（每路径计算一次 ext，含 basename==".ext" 命中行为）
- [x] G2.3 SLOW 模式尾部字面量扩展名预滤（必要非充分条件，构造上无假阴性）
- [x] G2.4 差分对拍扩面：新分类形态（`**/*.ext`、`**/literal`、`**/单段含通配`）× 全 SLOW 参考实现逐路径对拍 + 分类钉子测试扩展；参考实现 = 测试源集中保留的改造前慢速匹配副本（`SlowReferenceGlobMatcher`，test source set 专用，不进产品代码）

Exit Criteria:

- [x] `classify()` 新形态分类钉子测试全绿（`**/*.java`→EXTENSION、`**/foo`→LITERAL_BASENAME、`**/a*b`→basename 单段、其余仍 SLOW）
- [x] 差分 fuzz（≥500 轮随机规则 × 随机路径，含新形态）与全 SLOW 参考实现逐路径一致
- [x] JMH 配对：基准规则集 globSet ≥10x 2026-11-20 基线（或如实记录并裁定）
- [x] `~/nop-ib/bin/ib-run check` 退出码 0
- [x] No owner-doc update required（分类规则属设计文档已裁定的决策 2/3/4 落地）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - Wave G3 小额优化与收口

Status: completed
Targets: 同上 + `ai-dev/backlog/nop-rg-globset-parity-roadmap.md`、`ai-dev/design/nop-rg/02-globset-parity-design.md`

- Item Types: `Feature`（G3.1）、`Decision`（G3.2 裁定）、`Proof`（G3.3 重测回填）

- [x] G3.1 字面量 basename/path 集长度位掩码预滤（`1L << (len & 63)`），零分配
- [x] G3.2 `dir/**` 前缀策略与组件后缀策略评估：语义可行性裁定（可裁定不实施，理由落设计文档）
- [x] G3.3 最终 JMH 重测，数值回填 roadmap Baseline 段与设计文档第五节

Exit Criteria:

- [x] 位掩码预滤有测试（长度不匹配路径被快速排除的对拍仍全绿）
- [x] G3.2 裁定结论写入 `ai-dev/design/nop-rg/02-globset-parity-design.md`（实施或明确不实施及理由）
- [x] 最终 JMH 数值已回填 roadmap Baseline 段与设计文档
- [x] `~/nop-ib/bin/ib-run check` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] roadmap Work Items 块 G1.1–G3.3 与两个 Milestone 全部 `done`（状态只在该块更新）
- [x] Milestone G1（≥4x）与 Milestone G2（≥10x）有 JMH 配对数据支撑；未达标项已如实裁定
- [x] 语义零变更：全部既有 + 新增测试通过（nop-rg-core focused tests），差分对拍全绿
- [x] 必要 focused verification 完成（nop-rg-core 全测试经 nop-ib 通过）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] roadmap/设计文档/日志已同步到 live baseline
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 验证新路径上下文/预滤确实在 accept/matches 热路径被调用（基准或断言证据），无空方法/静默跳过
- [x] nop-ib check（nop-rg-core + nop-rg-benchmark）退出码 0
- [x] 外部调用方回归：`SearchCoordinator` 等 GlobMatcher/CompiledGlob 调用方所在模块 focused tests 通过（签名不变，验证无行为漂移）

## Deferred But Adjudicated

（无——G3.2 若裁定不实施，其结论落设计文档，属 Decision 完成而非 deferred）

## Closure

Status Note: roadmap Wave G1–G3 全部落地并经同机配对 JMH 验证：singleGlob 5.1x（≥4x）、globSet 15.1x（≥10x），singleGlob 热路径零分配（0.24 B/op）；语义零变更由冻结参考实现 SlowReferenceGlob 差分对拍（800 轮 fuzz + 钉子）与 nop-rg-core 117 tests 全绿保证；实施中抓到并修复 multiDot 扩展名真回归。独立 closure audit APPROVE。
Completed: 2026-11-24

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（fresh session，agent_0869d815-8ec6-4125-9fcb-8467100176be）
- Audit Session: agent_0869d815-8ec6-4125-9fcb-8467100176be
- Evidence:
  - Phase 1–3 Exit Criteria 逐条 PASS（测试位置、JMH 配对数据、ib-run check 复跑 exit=0 / 117 tests 0 failed，含外部调用方 SearchCoordinatorTest 与 nop-find-core）
  - Closure Gates 逐条 PASS（roadmap Work Items 全 done、Milestone 数据在 roadmap Baseline 段与日志一致、无静默降级）
  - Anti-Hollow：全部新机制（候选 ext 哈希、multiDot 拆分、长度位掩码、required-ext 预滤、递归三族、starSuffix）经调用链追踪确认在 accept/matches 热路径实调；scan-hollow-implementations.mjs exit 0（0 findings）
  - 语义零变更抽查 3 点 PASS（递归末段语义 / multiDot 修复钉死 / required-ext 预滤必要性论证含 basenameOnly 形态）
  - `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0；`check-plan-checklist.mjs --strict` 退出码 0；`scan-hollow-implementations.mjs --severity high` 退出码 0
  - Deferred 项分类检查：无 in-scope live defect 被降级；G3.2 属 Decision 完成（裁定不实施，理由落设计文档）

## Non-Blocking Follow-ups

- （如有，收口时登记）
