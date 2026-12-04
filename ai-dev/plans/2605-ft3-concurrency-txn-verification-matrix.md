# 2605 FT3 并发与事务专项验证矩阵（Phase 5 deferred 验证）

> Plan Status: active
> Last Reviewed: 2026-12-05（独立对抗审查 R1 通过：0 Blocker/0 Major，4 Minor 已修——字段名、MR1 判据可观测化、FT3.1 载体、owner doc 确定项）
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

Status: planned
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`（暴露缺陷时 `Fix`）

- [ ] FT3.1：`REQUIRES_NEW` 独立事务录制测试——**载体：复用 `TestRecordingFullChainE2E` 基建（真实 H2 + ITransactionTemplate 事务栈，stub 环境写不出真实事务边界）**。外层事务内服务开启 `REQUIRES_NEW` 内层事务，内层提交 + 外层回滚 → 断言（**钉在 live 语义上**：机制无 `committedWriteSet` 查询 API，实际产出为提交 `orm-change` vs 回滚 `orm-change-discarded` 条目）内层写入产出 `orm-change` 条目、外层写入产出 `orm-change-discarded`；导出 expected 只含内层净效果；回放按事务边界分组重放成功
- [ ] FT3.2：事务回滚路径 E2E——业务方法抛异常触发回滚 → 断言 Before-Image 不落 expected/tables（readSet 仍保留用于夹具）、API 失败帧与回滚标记保留在因果条目、expected CSV 反映净效果（无该事务写入）
- [ ] 每条测试先红后绿记录（若直接绿，记录"实现已满足"的证据行）

Exit Criteria:

- [ ] FT3.1/FT3.2 测试绿且断言"正确结果"而非仅"无异常"
- [ ] 若暴露缺陷：Fix + 回归测试同 Phase 落地，`ai-dev/logs/` 记录根因
- [ ] `ai-dev/logs/` 条目已更新

### Phase 2 — 读集与盲区矩阵（FT3.3 + FT3.4 + FT3.6）

Status: planned
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`、必要时 `src/main` 最小修复

- Item Types: `Proof`（暴露缺陷时 `Fix`）

- [ ] FT3.3：懒加载专项——触发 `onPostLoad` 懒加载列补载的实体，断言懒加载 SQL 不重复计数进 readSet 行数、Before-Image 按列 putIfAbsent 不被懒加载值污染（首触原始值优先）
- [ ] FT3.4：`partial-before-image` 告警——构造会话内已修改且存在未加载必填列的行，断言封存期登记 `partial-before-image` gap；序列表过滤回归：含 `NopSysSequence` 取号的业务流导出后 expected/夹具均无序列表行
- [ ] FT3.6：裸 JDBC 联动——**已知主侧前置 Fix**：`RecordingDaoMetricsWrapper` 的 gap 现不含 `requestId`/`tableHint` 字段（实测确认），本 Phase 先补该最小主侧修复（gap 结构加性扩字段）再写断言。业务流混用 `IJdbcTemplate` 直写（不经 ORM）→ 断言 `raw-jdbc-write`/`raw-jdbc-read` captureGap 在真实导出清单中出现且 requestId/tableHint 归属正确
- [ ] captureGap 字面量现状核实：若测试间字符串漂移造成脆弱断言，收口为 recorder 内常量类（最小改动，不改公共契约）

Exit Criteria:

- [ ] FT3.3/FT3.4/FT3.6 测试绿
- [ ] 缺陷（如有）已 Fix + 回归测试
- [ ] `ai-dev/logs/` 条目已更新

### Phase 3 — 并发干扰矩阵（FT3.5）

Status: planned
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`

- [ ] 同会话并发 10 请求：断言 serverSeq 全局单调（无重复、无回退）、各请求条目归属正确（无串线）
- [ ] 跨会话并发录制：两个独立录制会话并发注入流量，断言条目/读写集互不串入（隔离键验证）
- [ ] 与既有并发测试（TestRecordingSessionManager 等）合并跑，确认无 flake（重复 3 次全绿）

Exit Criteria:

- [ ] 并发矩阵测试绿且 3 次重复稳定
- [ ] 本计划新增测试 ≥9 条（FT3.1–FT3.6 六组场景 + 并发隔离 + 回归），并在 MR1 收口时与 2603/2604 联合核对一次：recorder 测试用例总数 ≥120（roadmap MR1 判据，联合核对记录于 `ai-dev/logs/`）
- [ ] `ai-dev/logs/` 条目已更新

## Closure Gates

- [ ] 所有 Phase Exit Criteria 全部勾选
- [ ] 无 in-scope live defect 被降级（测试暴露的缺陷全部 Fix 或显式升级为独立决策项并移出 scope）
- [ ] owner docs：`docs-for-ai/03-modules/nop-devtools-recorder.md` 已存在——若 captureGap 常量化或修复改变行为契约则同步该文件；否则写明 No owner-doc update required
- [ ] 独立子代理 closure-audit 完成并记录证据
- [ ] **Anti-Hollow Check**：验证矩阵断言的是运行时真实行为（查询 committedWriteSet/导出清单内容），非 mock 自证
- [ ] `~/nop-ib/bin/ib-run check --paths <全部变更文件> --json` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-devtools-recorder --severity high` 退出码 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期。）

## Non-Blocking Follow-ups

- captureGap 常量类若本计划未做（无漂移证据则不做）。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:

Follow-up:
