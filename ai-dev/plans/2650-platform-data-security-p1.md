# 2650 平台数据与安全 P1（DLQ / 报表缓存 / nop-git 操作语义 / actuator 白名单）

> Plan Status: active
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-8 及 findings/ai-small-platform.md（F-01）、format-misc.md（F-02）、nop-git.md（F-02~05）、nop-actuator.md（F-01/02）
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口 T-8 与 actuator 遗留的 7 个 Major：DLQ 毒消息、报表缓存泄漏、nop-git 操作语义偏差、actuator 信息暴露白名单化。

## Current Baseline

- `DBMessageService.deadLetter`（`nop-message`? 实际 `nop-message/nop-message-core` 或审查所指 `:965-983`）：DLQ 幂等分支在 PG 不可达（pgjdbc 不映射 SQLIntegrityConstraintViolationException）且事务 aborted 后 UPDATE 必败 → 毒消息永久 PENDING；回归钉跑在 H2 掩盖。
- `NopReportResultCache`（`nop-report` :63,:101）：`keyLocks` computeIfAbsent 后从不移除，键含用户可控参数摘要 → 无界增长。
- nop-git 操作语义（`nop-tools/nop-git`）：`git add '<glob>'`/绝对路径静默不暂存（`AddCommand.java:62` 跳过）；`git mv` 无仓库边界校验且非原子（`Wave4Ops.java:126-136`）；`worktree add` 无 `-b` 挂到主 worktree 当前分支（`WorktreeSupport.java:180-185`）；`GitCompatCli.run` 无兜底 catch 打堆栈（:109）。
- actuator（`nop-dev-tools/nop-actuator`）：`model` 端点黑名单仅挡 `/_`（`ActuatorPathHelper.java:56`）→ classpath 根 `application.yaml`、`*-datasource.beans.xml` 可经 `view=text` 读；`redactText` 对独立值行/PEM/.env 无效（`ActuatorModelCollector.java:252-262`）；`vfs`/`models`/`beans` 返回物理路径未脱敏（`ActuatorVfsCollector.java:44,89`、`ActuatorBeanCollector.java:126`）。

## Goals

- 7 个 Major 全部红→绿修复；DLQ 在 PG 方言下可验证（测试可用兼容 PG 错误语义的模拟或 Testcontainers，裁定记录）。

## Non-Goals

- actuator 整体权限模型重构（Phase 只做白名单与脱敏）。
- nop-git 与原生 git 的全量语义对齐（只修审查列出的 4 条）。

## Execution Plan

### Phase 1 - DLQ 毒消息（PG 幂等）

Status: planned
Targets: `nop-ai/nop-ai-agent`（DBMessageService + test 依赖）

- Item Types: `Fix | Proof`

- [ ] **红测试构造裁定（硬性）**：H2 不可用（上述结构性原因），二选一：(a) Testcontainers PG（仓内有先例与 assume-skip 契约）；(b) 自定义 Connection 代理注入 SQLException(SQLState=23505) 且后续语句按 PG aborted-transaction 语义失败。裁定后红测试：修复前毒消息停留 PENDING
- [ ] 修复：幂等判重改为事务内先 SELECT（或方言化 ON CONFLICT/MERGE/savepoint，裁定记录）
- [ ] PG 语义回归测试入库（代理连接方案需说明与 pgjdbc aborted-transaction 语义等效性；Testcontainers 方案记录 docker assume-skip 契约）
- [ ] 引用现存 H2 钉子作对照证据（executor 落地时定位既有 DLQ 测试并记录）

Exit Criteria:

- [ ] 红→绿证据；毒消息路径测试绿
- [ ] 裁定（测试构造与幂等方案）记录于 plan 备注
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

### Phase 2 - 报表缓存 keyLocks 有界

Status: planned
Targets: `nop-report`（NopReportResultCache）

- Item Types: `Fix | Proof`

- [ ] 红测试：大量不同 key 后锁表无界增长——修复后有界（弱引用/上限淘汰/单锁分段，裁定记录）
- [ ] 修复 + 并发正确性测试（同 key 互斥语义不变）

Exit Criteria:

- [ ] 红→绿证据；并发回归绿
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

### Phase 3 - nop-git 操作语义

Status: planned
Targets: `nop-tools/nop-git`（AddCommand、Wave4Ops、WorktreeSupport、GitCompatCli）

- Item Types: `Fix | Proof`

- [ ] 红测试 ×4：glob pathspec 静默不暂存 / mv 越出仓库 / worktree add 挂当前分支 / 畸形输入打堆栈——修复前全部复现
- [ ] 修复：不支持的 pathspec 形式显式报错（英文消息）；mv 边界校验 + 原子化（索引更新失败回滚）；worktree add 无 `-b` 时显式要求或自动建分支（对齐原生 git 语义，裁定记录）；CLI 兜底 catch 输出错误消息 + 非零退出码
- [ ] 每条修复配绿测试

Exit Criteria:

- [ ] 4 条红→绿证据
- [ ] nop-git check/test 全绿（含 2646 Phase 1 策略测试回归；先例 CliParityTest/Wave4CliTest/RealGitRepoBugTest 可复用）
- [ ] CLI 错误语义为对外契约（design 02 §4）：显式裁定——更新 `ai-dev/design/nop-git` 契约描述或写明不改契约的理由，不得一刀切 No owner-doc
- [ ] daily log 条目已更新

### Phase 4 - actuator 白名单与脱敏

Status: planned
Targets: `nop-dev-tools/nop-actuator`（ActuatorPathHelper、ActuatorModelCollector、ActuatorVfsCollector、ActuatorBeanCollector）

- Item Types: `Fix | Proof`

- [ ] 红测试（端点启用：先例 `TestActuatorModelEndpoint.java:96` 用 `setTestConfig("nop.actuator.endpoint.model.content-enabled", true)`）：`/application.yaml`、`*-datasource.beans.xml` 经 `view=text` 当前可读——修复后拒绝；PEM/.env/独立值行 password 当前不被脱敏——修复后脱敏
- [ ] 修复：黑名单改「已注册模型类型白名单」+ 显式拒绝配置/密钥后缀；redactText 覆盖独立值行、无 `=` 键、PEM/p12/.env 形态
- [ ] 红测试：vfs/models/beans 返回物理路径——修复后默认占位（`<classpath>`/`<jar>`）或子开关控制
- [ ] 修复 resolvedPath 脱敏（默认占位 + 可选详细模式开关，配置键登记 owner doc）

Exit Criteria:

- [ ] 红→绿证据（安全面 ≥5 用例）
- [ ] actuator focused tests 全绿；既有 30 测试类回归
- [ ] owner doc（nop-actuator.md 若有脱敏/路径描述）同步，新配置键登记
- [ ] daily log 条目已更新

## Closure Gates

- [ ] 全部 Phase completed，Exit Criteria 全勾
- [ ] 7 个 Major 全部红→绿闭环
- [ ] 无 in-scope live defect 被降级
- [ ] owner docs 已同步（actuator 脱敏契约）
- [ ] 独立 closure audit 完成，Evidence 写入 Closure 段
- [ ] Anti-Hollow Check：白名单真实在 model 端点入口、幂等判重真实在 DLQ 写入路径
- [ ] 受影响模块 nop-ib check/test 全绿
- [ ] check-plan-checklist --strict 退出码 0
- [ ] scan-hollow-implementations --severity high 退出码 0

## Closure

Status Note: （待关闭时填写）
Completed: （待填写）

Closure Audit Evidence:

- Reviewer / Agent: （待填写）
- Evidence: （待填写）
