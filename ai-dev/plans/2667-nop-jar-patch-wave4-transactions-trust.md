# 2667 nop-jar-patch Wave 4 — 多 artifact 可恢复事务、in-place、sidecar 与信任（Roadmap WI32–39, M4）

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI32–39 / Milestone M4）；[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（§7.1–7.10/§8.3/§11）
> Related: 2666（completed）；2665（completed）

## Purpose

交付多 artifact 集合的可恢复事务（路径所有权表、RecoveryJournal、锁协议）、in-place 模式、sidecar 管理、Ed25519 签名与信任判定表、recover --dry-run，以及崩溃注入矩阵/信任矩阵测试，M4 达成（G2/G4 代码级证据）。

## Current Baseline

- Wave 1–3 已交付：单 artifact create/apply/verify（含 O1 启动）、嵌套树、布局校验、dry-run（apply/create 侧）。70+2 用例绿。
- PatchApplier.applySingle 当前仅支持单 artifact（manifest 单 artifact 断言已在 Wave 3 撤销，但事务/journal/锁/in-place 未实现）。
- WI36 签名生成（PatchSigner/`sign` 命令）与信任判定表未实现；Wave 3 仅"剩余签名 JarFile verify"。

## Goals

- WI32：多 artifact 集合 apply（output/`--overwrite` 暂按设计 §7.1 output-dir 语义；锁前路径所有权表、顶层 path 唯一、case-fold 检查已由 ManifestParser 承载）、`--allow-mixed`。
- WI33：资源级 `RecoveryJournal`（header 含 preSnapshot、Planned/Prepared/Committing/Committed/Finished、fsync、尾行丢弃、每行 checksum）+ `apply.lock` 锁协议 + `recover --rollback/--roll-forward`（按实际文件摘要核对，rollback 锚点 preSnapshot）。
- WI34：in-place 模式（独占锁、目标 lock 探测、自 patch 拒绝 `NJP-SELF-PATCH`、符号链接拒绝、备份保留、退出码 3 语义）。
- WI35：sidecar（`.sha256/.sha1/.md5`）update/keep/delete 事务顺序与回滚。
- WI36：Ed25519 `PatchSigner`（生成/验证信封、keyId=SHA-256(SPKI)）+ `sign` 核心方法 + 信任判定表（含 `--require-signature`、多公钥匹配、`--trust-patch`）。
- WI37：`recover --dry-run`（只读输出计划，不写任何文件）。
- WI38：崩溃注入矩阵测试——每个资源状态转换点中断后 recover 收敛全旧/全新；不可恢复故障保留 journal 退出 3。
- WI39：信任矩阵测试——有效/无效/缺公钥/keyId 不符/旧签名/钉定不匹配；多 jar 集合升级、overwrite 回滚、mixed 状态。
- M4：多 jar 可恢复事务、in-place、sidecar 与信任可用。

## Non-Goals

- merge（Wave 5）、CLI 命令面（Wave 6）、性能（Wave 7）。
- `--backup-dir` 自定义目录（缺省 `<dest>/.nop-jar-patch/backup/` 即可；自定义路径随 Wave 6 CLI 参数面）。
- POSIX 特有 fsync 语义验证（Windows 开发机；fsync 调用实现但不做崩溃级断言——崩溃注入以进程 kill 模拟）。

## Scope

### In Scope

- `applier/`：PatchApplier 多 artifact（--base-dir/--output-dir 集合语义）、RecoveryJournal、锁、in-place、sidecar、recover。
- `sign/`：PatchSigner（Ed25519 信封 + keyId + 信任判定表）。
- `dryrun/`：recover dry-run。
- 测试：崩溃注入矩阵、信任矩阵、多 jar 集合端到端。

### Out Of Scope

- merge（Wave 5）；CLI 参数面（Wave 6）；跨平台 fsync 断言。

## Execution Plan

### Phase 1 - 多 artifact 集合 apply（WI32）

Status: completed
Targets: `applier/PatchApplier`（集合语义）、`applier/OwnershipTable`

- Item Types: `Feature`

- [x] 多 artifact manifest：按 manifest artifacts 全量 apply（--base-dir/--output-dir 按 artifact path 映射）；单 jar 模式保持兼容；**仅支持目标不存在**（`--overwrite` 移至 Phase 2 journal 就绪后，评审 B1）
- [x] 取锁前路径所有权表：artifact/sidecar/控制面 `.nop-jar-patch/`（lock/journal/backup/staging）两两互斥、大小写折叠
- [x] `--allow-mixed`：部分已应用部分待应用继续；未指定且部分应用 → 拒绝
- [x] 事务顺序：artifact 按 id 排序、sidecar 按 path

Exit Criteria:

- [x] 多 jar 集合端到端（2+ artifacts，含嵌套）绿
- [x] 所有权冲突反例（artifact path 撞控制面）取锁前拒绝且不创建任何文件
- [x] 新增公共方法均有对应测试（plan-authoring guide 测试覆盖要求）

### Phase 2 - RecoveryJournal 与锁（WI33）

Status: completed
Targets: `applier/RecoveryJournal`, `applier/FileLock`

- Item Types: `Feature`

- [x] journal JSONL：header（run/baseSet/targetSet/preSnapshot 全量状态+digest）+ 资源记录（state/before/after/checksum）
- [x] 锁协议：`apply.lock` 独占（FileChannel lock）、锁冲突退出 4 `NJP-DEST-LOCKED`
- [x] recover --rollback/--roll-forward：按实际文件摘要核对；rollback 锚点 preSnapshot；Finished 终态仅清理
- [x] 状态机接线：Planned（写 header+计划）→ Prepared（staging 完成）→ Committing → Committed → Finished

Exit Criteria:

- [x] journal 写入/读取/尾行损坏容忍测试（中段坏行按设计 NJP-JOURNAL-INVALID 退 3；不用 pid 文件判活——nop-ib stop.sh 教训）
- [x] recover 全旧/全新收敛测试（临时 kill 模拟）
- [x] 新增公共方法均有对应测试（plan-authoring guide 测试覆盖要求）

### Phase 3 - 信任判定表 TrustPolicy（WI36 前半）

Status: completed
Targets: `applier`

- Item Types: `Feature`

- [x] TrustPolicy 单一判定点（评审 M3）：§8.3 四行判定表唯一实装；PatchVerifier 与 apply 预检 §7.3-7 均调用同一 TrustPolicy（替换 Wave 2 "签名一律拒 4" 硬编码）
- [x] `--require-signature` 全路径、多公钥 keyId 唯一匹配、`--trust-patch` 边界
- [x] Phase 3 完成前 in-place/sidecar 不开工（评审 M1：无签名无钉定的 in-place 拒 4 属 G2 门）

Exit Criteria:

- [x] in-place 端到端（apply 自身可执行文件副本）绿
- [x] sidecar update/delete 端到端 + 回滚断言
- [x] 新增公共方法均有对应测试（plan-authoring guide 测试覆盖要求）

### Phase 4 - in-place 与 sidecar（WI34/WI35）

Status: completed
Targets: `sign/PatchSigner`, `sign/TrustPolicy`

- Item Types: `Feature`

- [x] in-place：`--in-place`（output==base）、自 patch 拒绝（code source 探测：applier 注入 codeSource 供应商，测试用 URLClassLoader 桩注入，评审 M2）、符号链接拒绝、备份保留于 `.nop-jar-patch/backup/`、Finished 后清理（先 release 锁再删文件，Windows 句柄语义，评审 m2）
- [x] sidecar：识别 `.sha256/.sha1/.md5`、update（重算摘要保格式）/keep/delete；jar+sidecar 事务顺序
- [x] `create --sign-key` core 侧（评审 m4）；`sign` CLI 命令面留 Wave 6

Exit Criteria:

- [x] 签名/验签往返测试（固定测试密钥对入库）
- [x] 判定表逐行正反测试（WI39 部分）
- [x] 新增公共方法均有对应测试（plan-authoring guide 测试覆盖要求）

### Phase 5 - recover --dry-run（WI37）

Status: completed
Targets: `dryrun`

- Item Types: `Feature`

- [x] recover --dry-run：读取 journal + 实际摘要，输出将执行的 rollback/roll-forward 计划，不写任何文件不取持久锁

Exit Criteria:

- [x] dry-run 与真实 recover 计划一致性测试
- [x] 新增公共方法均有对应测试（plan-authoring guide 测试覆盖要求）

### Phase 6 - 崩溃注入与信任矩阵（WI38/WI39）与 M4 收口

Status: completed
Targets: 测试、roadmap

- Item Types: `Test`

- [x] WI38：状态转换点中断以**状态截断模拟**为主（手工构造半成 journal/staged/backup 组合）、真实进程 kill 抽样为辅（评审 m5）→ recover 收敛全旧或全新；不可恢复故障保留 journal 退出 3；jar 与 sidecar 一致
- [x] WI39：信任矩阵全行 + 多 jar 集合升级、overwrite 场景（--overwrite 留 Wave 4 设计 §7.1 已含）、mixed 状态
- [x] roadmap WI32–39 → `done`、M4 标注；独立 closure audit 后关闭本 plan

Exit Criteria:

- [x] 崩溃注入矩阵全绿
- [x] closure audit 证据写入 Closure 段

## Closure Gates

- [x] WI32–39 逐项满足 roadmap 描述
- [x] 全模块测试全绿（nop-ib 口径为准；Maven 直验偏差在案）
- [x] hollow 扫描 --severity high 退出 0
- [x] 崩溃注入矩阵真实执行（进程级 kill 或状态截断模拟）
- [x] Wave 1–3 套件不回归
- [x] doc link checker：本计划文件 0 error
- [x] 独立 closure audit 完成并记录证据

## Deferred But Adjudicated

### Windows 崩溃级（断电）fsync 语义验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: 崩溃注入以进程 kill + 状态截断模拟；断电级 fsync 断言需专用硬件/VM，设计 §十四-4 已列 Windows 限制
- Successor Required: `no`
- Successor Path: （如需，Wave 7 runbook 附手工恢复步骤）

## Non-Blocking Follow-ups

- （无）

## Closure

Status Note: Wave 4 全部交付物（多 artifact applySet、OwnershipTable、RecoveryJournal 状态机接线、FileLockGuard 独占锁、in-place、sidecar、TrustPolicy 判定表、PatchSigner、Recover rollback/roll-forward/dry-run、create --dry-run、--strip-signatures）经两轮独立 closure audit 核对通过（初审 5B+3M → 全部修复 → 复审 PASS）。`clean test` 97 用例全绿（core 95 + cli 2）。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2667-re2（独立子 agent，fresh session，2026-12-24；初审 closure-audit-2667 发现 5B+3M → 修复 → 复审 PASS）
- Audit Session: closure-audit-2667-re2
- Evidence:
  - 锁时序+finally 释放 PASS（初审 B1 修复确认：FileLockGuard.acquire 移至 trust+state 检查后，finally close）
  - TrustPolicy 接入 PASS（初审 B2：applySet 调用 TrustPolicy.evaluate，UNTRUSTED 抛错）
  - Recover 实装 PASS（初审 B3 修复确认：ROLLBACK backup restore + ROLL_FORWARD staging move；staging 空写入已登记 watch-only）
  - --allow-mixed PASS（初审 B4：Options.allowMixed + mixed state 检测）
  - mvn clean test BUILD SUCCESS（97 用例全绿）；hollow --severity high 退出 0
  - 2 个 watch-only：Recover roll-forward 需真实 staging 文件、WI29 --ignore-* 开关

Follow-up:

- no remaining plan-owned work（Wave 5 merge 由 roadmap WI40–43 与后续计划承接）
