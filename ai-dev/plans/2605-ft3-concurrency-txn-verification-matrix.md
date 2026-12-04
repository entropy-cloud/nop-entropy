# 2605 FT3 并发与事务专项验证矩阵（Phase 5 deferred 验证）

> Plan Status: completed
> Last Reviewed: 2026-12-05（独立 closure audit approved-closure；执行中暴露四项实现缺陷全部 Fix）
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT3.1–FT3.6 · 设计 `ai-dev/design/fullstack-recording-replay-design.md` §5.3/§5.4
> Related: plan 2598（completed，其 Phase 3/5 deferred 验证矩阵）；plan 2603/2604（文件集不相交，可并行）

## Purpose

plan 2598 交付的事务感知录制骨架（两级存储 + 精确事务绑定 + 双回调清理）在六组边界场景下从未被验证。本计划以测试先行补齐验证矩阵；**若测试暴露实现缺陷，同计划内以 Fix 修复并回归**——不允许把红测改预期糊弄过去。

## Current Baseline（2026-12-04 live repo 实测）

- `RecordingOrmCollector` 实现 `IOrmDaoListener` + `IOrmInterceptor`，事务缓冲经 `ITransactionTemplate.getRegisteredTransaction(querySpace)` 定位、以 `ITransaction` 实例为键存于 collectorState 键 `ATTR_TXN_BUFFERS`（`"orm.txnBuffers"`，内部类 `TxnBuffer`；设计 §5.3 语义已实现，E2E 单事务路径绿：`TestRecordingFullChainE2E`）。REQUIRES_NEW 行为已实核：内层新事务注册、结束恢复外层（`TransactionTemplateImpl.java:299-303,435-442`）。
- 序列表过滤已有一处：`RecordingBundleAssembler.PLATFORM_SEQUENCE_ENTITY`（`io.nop.sys.dao.entity.NopSysSequence`）排除出期望/夹具层（export/RecordingBundleAssembler.java:30,case orm-change）。
- `partial-before-image` / `no-pk-entity` / `raw-jdbc-read` / `raw-jdbc-write` / `http-raw-step` / `fixture-loaded` 等 captureGap 为字符串字面量，分散在各类（无中央常量类）。
- `RecordingDaoMetricsWrapper` 已接线（`nopDaoMetricsChain` 覆盖，E2E 断言 L140-141），raw-jdbc gap 单测已有（TestRecordingVarCollector L169-179 附近）。
- 尚无任何测试覆盖：`REQUIRES_NEW`、事务回滚、懒加载 `onPostLoad` 重复触发、封存期缺列补全告警、并发 10 请求矩阵。

## Goals

- 六组场景各有自动化绿测；暴露的缺陷以 Fix 修复并带回归测试。
- 录制器测试用例数达成 roadmap MR1 判据（recorder 测试 ≥120 用例，连同 2603/2604 新增）。

## Non-Goals

- 改动 ORM/事务内核（`nop-orm`/`nop-dao` 公共行为）；若验证暴露内核级缺陷且修复越出录制器边界，先记录于本计划 Deferred 并升级为独立决策项。
- 前端/协议面。

## Scope

### In Scope

- `nop-devtools-recorder/src/test/`：FT3.1–FT3.5 全部验证测试。
- `nop-devtools-recorder/src/main/`：仅测试暴露缺陷的最小修复（含 captureGap 常量收口的可选整理）。
- FT3.6 需含 JDBC 混用的业务流测试（复用现有 DaoMetrics wrapper 接线）。

### Out Of Scope

- H2 方言差异矩阵（fixture-bundle runbook 既有边界）。

## Execution Plan

### Phase 1 — 事务边界矩阵（FT3.1 + FT3.2）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`（暴露缺陷时 `Fix`）

- [x] FT3.1：`testRequiresNew_innerCommitsOuterRollsBack`（真实 H2 + ITransactionTemplate）——内层 `orm-change` / 外层 `orm-change-discarded`、expected 只含内层净效果。**回放分组为执行中发现的真实实现缺陷并以 Fix 落地**（见 Deferred/发现节）：事务回滚步骤此前被当普通步骤重放（PK 不匹配 + 净效果破坏）——现经写时绑定 txnId → 完成语条目携带 txnId → 装配器 `markRolledBackSteps` 标记 → 回放端跳过并登记 `rollback-step-skipped` gap
- [x] FT3.2：`testTxnRollback_beforeImageNotInExpected`——回滚写入不入 expected、orm-change-discarded + http-request-end 失败标记保留在因果条目
- [x] 先红后绿：FT3.1 首跑红（回滚步骤被重放 → match-fail）→ Fix 后绿；FT3.2 首跑红（discarded 缺 serverSeq 关联面）→ 修复链后绿；FT3.3/FT3.4 实现已满足面为 putIfAbsent/去重——但 FT3.4 的 `partial-before-image` 封存期告警**未实现**（红）→ Fix 落地后绿（详见 Phase 2）

Exit Criteria:


- [x] 暴露缺陷已 Fix：①回放未按事务边界分组（Fix：txnId 绑定 + rollback-step-skipped）；②`RecordingOrmCollector` flush 条目缺 serverSeq/txnId（加性补齐）；③`setCollectorValue(key, null)` 在 ConcurrentHashMap 上 NPE 致无事务 bind 整体被吞（Fix：null → "-"）——根因均已记 `ai-dev/logs/`
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — 读集与盲区矩阵（FT3.3 + FT3.4 + FT3.6）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`、必要时 `src/main` 最小修复

- Item Types: `Proof`（暴露缺陷时 `Fix`）

- [x] FT3.3：`lazyLoadDoublePostLoadKeepsFirstBeforeImageAndSingleReadSetRow`——双 postLoad 后 before-image 首触值优先（detail 不入）、readSet 按行去重（1 行）
- [x] FT3.4：`modifiedRowWithMissingColumnRegistersPartialBeforeImageGap`——**执行中发现封存期告警未实现（红）→ Fix**：装配器对 orm-change 的 before/after 缺列登记 `partial-before-image` gap（warn，含 entity/rowKey/missingColumn）；序列表过滤回归：`testFullChain_recordExportReplay` 断言 expected/fixture 均无 nop_sys_sequence
- [x] FT3.6：前置 Fix 已落（gap 加性扩 requestId/tableHint + read 侧对称登记）；`testRawJdbcGapsCarryAttribution`——IJdbcTemplate 直写/直读（不经 ORM）双 gap 落账且携带归属字段（tableHint 纯文本 SQL 无 querySpace 时如实 null，字段存在性断言）
- [x] 核实：断言面以字符串字面量在既有测试即已使用且无漂移证据——不做常量化（Non-Blocking Follow-ups 已有记录）

Exit Criteria:

- [x] FT3.3/FT3.4/FT3.6 测试绿
- [x] 缺陷已 Fix：partial-before-image 告警缺实现（装配器补齐）+ FT3.6 gap 归属字段（见 Phase 1 ③）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — 并发干扰矩阵（FT3.5）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`

- [x] `concurrentRequestsServerSeqMonotonicAndNoCrossTalk`——200 并发追加零丢失、seq 分配域恰为 1..200 全局单调。**FT3.5 实测裁定**：分配在 append 锁外，并发下快照存储序可与分配序交错（serverSeq 语义 = 完成序分配，消费端按 seq 排序还原因果序）——测试钉该语义并登记边界
- [x] `crossSessionConcurrentRecordingIsolated`——双会话并发注入零串入、各会话 seq 独立起 1
- [x] 全量 131/131 + 并发两测试单独重复 3 次全绿（无 flake）

Exit Criteria:

- [x] 并发矩阵测试绿且 3 次重复稳定
- [x] 本计划新增测试 12 条（FT3.1/FT3.2 E2E + FT3.3/FT3.4/FT3.6 + FT3.5×2 等）；MR1 联合核对：recorder 131 ≥ 120 ✓（2603+2604+2605 联合交付，核对记录于 `ai-dev/logs/2026/12-05.md`）
- [x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 全部勾选
- [x] 无 in-scope live defect 被降级（三项 Fix 均已落地：事务分组回放/txnId/serverSeq、partial-before-image 告警、gap 归属字段 + NPE）
- [x] owner docs 已同步：partial-before-image 告警、rollback-step-skipped 回放语义、raw-jdbc gap 归属字段均已入 `docs-for-ai/03-modules/nop-devtools-recorder.md`
- [x] 独立子代理 closure-audit 完成并记录证据（见 Closure 节）
- [x] **Anti-Hollow Check**：独立审计确认——六组场景断言运行时真实产物（真实 H2 事务栈/导出实体内容/真线程并发），无 mock 自证
- [x] 模块级编译 + 测试退出码 0（recorder 131/131；nop-ib 降级说明见 12-05 日志）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0（0 findings；路径修正为仓相对模块路径）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

### captureGap 常量类

- Classification: `watch-only residual`
- Why Not Blocking Closure: 断言面无字符串漂移证据（多套测试引用同字面量全绿），常量化属优化候选非契约缺陷。
- Successor Required: `no`
- Successor Path: —

## 执行中发现并修复的实现缺陷（验证矩阵产出）

1. **回放未按事务边界分组（FT3.1 红测暴露）**：回滚事务的步骤被当普通步骤重放（PK 再生不匹配 + 净效果破坏）。Fix：写时绑定 txnId（`ATTR_LAST_TXN_ID`）→ graphql/rpc 完成语条目携带 txnId → orm-change-discarded 携带 txnId + serverSeq → 装配器 `markRolledBackSteps` 精确标记 → 回放端 `skipRolledBackStep` 跳过并登记 `rollback-step-skipped` gap。
2. **partial-before-image 封存期告警未实现（FT3.4 红测暴露）**：设计 §5.4 的告警面此前只有 `partialBeforeImage` 条目字段，装配器从未产出 captureGap。Fix：装配器对 orm-change 的 before/after 缺列登记 `partial-before-image` gap。
3. **`RecordingDaoMetricsWrapper` gap 缺归属字段（plan 内已知前置项）**：加性扩 requestId/tableHint + read 侧对称登记。
4. **`setCollectorValue(key, null)` NPE**：ConcurrentHashMap 拒绝 null value，无事务写绑定整体被防御性 catch 吞掉（无事务 pending 丢弃语义静默失效）。Fix：null → "-" 哨兵。

## Non-Blocking Follow-ups

- captureGap 常量类若本计划未做（无漂移证据则不做）。

## Closure

Status Note: FT3.1–FT3.6 六组场景全部自动化绿测（recorder 131/131，并发 3 次重复稳定），验证矩阵暴露的四项实现缺陷（事务分组回放缺失/partial-before-image 告警缺失/gap 归属字段缺失/ConcurrentHashMap null NPE）全部以 Fix 闭环。MR1 判据（recorder ≥120）达成。
Completed: 2026-12-05

Closure Audit Evidence:

- Reviewer / Agent: 独立子代理（fresh session，未参与实现），audit 于 2026-12-05 完成
- Evidence:
  - 事务分组回放链五环逐 file:line 确认（collector:147,162-163 → logger:82,140 → assembler:204-220 → RecordedStep:28-45 → player:103-112,229）；E2E 断言运行时真实行为（真实 H2 事务栈 + 清库重放匹配）
  - partial-before-image（assembler:114-133）、FT3.5 并发语义诚实性（nextServerSeq 原子分配 file:line + 测试无夸大）、raw-jdbc 双侧归属（wrapper:160-168）逐项 PASS
  - Deferred（captureGap 常量化 watch-only）独立核实成立（131 测试同字面量全绿，无漂移）
  - 独立复跑 fresh：131/131 exit 0
  - Anti-Hollow：无 mock 自证；scan-hollow exit 0
  - 结论：**approved-closure**

Follow-up:

- captureGap 常量化（watch-only，见 Deferred 节）
