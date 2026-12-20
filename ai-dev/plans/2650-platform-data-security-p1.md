# 2650 平台数据与安全 P1（DLQ / 报表缓存 / nop-git 操作语义 / actuator 白名单）

> Plan Status: completed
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

Status: completed
Targets: `nop-ai/nop-ai-agent`（DBMessageService + test 依赖）

- Item Types: `Fix | Proof`

- [x] **红测试构造裁定（硬性）**：H2 不可用（上述结构性原因），二选一：(a) Testcontainers PG（仓内有先例与 assume-skip 契约）；(b) 自定义 Connection 代理注入 SQLException(SQLState=23505) 且后续语句按 PG aborted-transaction 语义失败。裁定后红测试：修复前毒消息停留 PENDING
  - **裁定 = (a) Testcontainers PG**（docker 本机可达，选真实方言而非代理模拟）。理由 + 等效性说明：代理 Connection 只能"声明"aborted 语义，无法证明 pgjdbc 实际行为；已用一次性探针（临时 TestPgDupProbe，证据存 `_tmp/plan-2650/` patch 旁证 + 下方 job 日志）实测 pgjdbc 对 PG 唯一键冲突抛 `org.postgresql.util.PSQLException`（SQLState=23505，`instanceof SQLIntegrityConstraintViolationException == false`）——与 findings F-01 判断一致。测试走 `KafkaBrokerE2ETest` 同款 assume-skip 契约：有界 docker 探测（守护线程 60s 超时）+ `assumeTrue` 可见跳过；镜像经 `docker.m.daocloud.io/` registry 前缀（`-Dnop.test.agent.dlq.registry` 可覆盖），`-Dnop.test.agent.dlq.pg=false` 显式退出。H2 CLOB DDL 与 PG 不兼容由测试内 PG 原生 schema（TEXT）预建、`AiAgentMessageTable` 的 `CREATE TABLE IF NOT EXISTS` 随之 no-op 解决。
  - 红证据：job-mxv73wn0-290（pre-fix，run=1 failed=1：`expected: <30> but was: <0>`——毒消息停留 PENDING）。
- [x] 修复：幂等判重改为事务内先 SELECT（或方言化 ON CONFLICT/MERGE/savepoint，裁定记录）
  - **裁定 = savepoint 方案**：INSERT 前置 `setSavepoint()`，捕获 SQLException 后按方言中立判重（`SQLState=23505` 或 ICVE 子类）`rollback(savepoint)` 再继续 UPDATE。选 savepoint 而非先 SELECT：SELECT 只消历史脏数据路径、不覆盖并发 racer 撞主键的窗口，savepoint 两路都保（回滚到 savepoint 同时清除 PG aborted-transaction 状态，H2 语义等效），且改动最小、不动 SQL 方言层。
- [x] PG 语义回归测试入库（代理连接方案需说明与 pgjdbc aborted-transaction 语义等效性；Testcontainers 方案记录 docker assume-skip 契约）
  - `TestDBMessageServiceDeadLetterPostgres_2650`（nop-ai-agent test，Testcontainers PG 16-alpine）；绿证据 job-mxv73wn0-291（run=1 failed=0，status=30 DEAD_LETTER）。
- [x] 引用现存 H2 钉子作对照证据（executor 落地时定位既有 DLQ 测试并记录）
  - 既有 H2 钉 = `TestDBMessageServiceAtomicDeadLetter_2584`（H2 抛 ICVE 子类且语句级回滚 → 旧 catch 分支可达、无 aborted 语义，故掩盖 PG 缺陷——对照结构性理由）；修复后该钉 3 用例回归绿（job-mxv73wn0-293，run=3 failed=0）。

Exit Criteria:

- [x] 红→绿证据；毒消息路径测试绿（红 290 / 绿 291 / H2 对照 293；nop-ai-agent 全模块 3657/0，job-mxv73wn0-292）
- [x] 裁定（测试构造与幂等方案）记录于 plan 备注（本文件 Phase 1 checklist 内联）
- [x] No owner-doc update required（模块内部自建 JDBC 表行为修复，无契约/用法变化）
- [x] daily log 条目已更新（ai-dev/logs/2026/12-20.md 顶部）

### Phase 2 - 报表缓存 keyLocks 有界

Status: completed
Targets: `nop-report`（NopReportResultCache）

- Item Types: `Fix | Proof`

- [x] 红测试：大量不同 key 后锁表无界增长——修复后有界（弱引用/上限淘汰/单锁分段，裁定记录）
  - **裁定 = 单锁分段（固定 64 段锁条）**：`keyLocks` 由 `ConcurrentHashMap<String,Object>`（computeIfAbsent 永不清理，键含用户可控参数摘要）改为 `Object[64]` 按 key hash 取段。对比：弱引用锁在持锁期间不可回收（语义陷阱）；上限淘汰需逐出策略且可能破坏持锁中条目；分段表大小恒为常量、零维护成本，代价仅为不同 key 段碰撞时的良性串行化。有界性经 `lockFor`/`lockTableSizeForTest` 包私有 seam 观测。
  - 红证据：job-mxv73wn0-275（`lock table must be bounded (got 5000 entries for 5000 distinct keys)`）。
- [x] 修复 + 并发正确性测试（同 key 互斥语义不变）
  - `TestReportResultCacheLockBounds_2650`：5000 distinct key 有界断言 + 8 线程×200 轮非原子计数互斥断言（计数器零丢失 = 临界区严格串行）。绿证据：job-mxv73wn0-277（exit 0, failed 0）。

Exit Criteria:

- [x] 红→绿证据；并发回归绿（红 275 / 绿 277；nop-report-service 全模块回归见 daily log）
- [x] No owner-doc update required（`ai-dev/design/nop-report/result-cache.md` 所述单 JVM 去重锁语义不变，仅实现有界化）
- [x] daily log 条目已更新（ai-dev/logs/2026/12-20.md 顶部）

### Phase 3 - nop-git 操作语义

Status: completed
Targets: `nop-tools/nop-git`（AddCommand、Wave4Ops、WorktreeSupport、GitCompatCli）

- Item Types: `Fix | Proof`

- [x] 红测试 ×4：glob pathspec 静默不暂存 / mv 越出仓库 / worktree add 挂当前分支 / 畸形输入打堆栈——修复前全部复现
  - `CliOpsSemantics2650Test`（nop-git-cli，7 用例，真 git 仓库夹具）。红证据：job-mxv73wn0-299（6 失败：`add 'secret.*'` exit 0 静默、`mv a.txt ../outside.txt` exit 0 文件移出仓库、`mv a.txt sub` exit 128、worktree 两行同挂 `refs/heads/master`、bare repo `NoWorkTreeException` 堆栈、`log -n abc` `NumberFormatException` 堆栈）。
- [x] 修复：不支持的 pathspec 形式显式报错（英文消息）；mv 边界校验 + 原子化（索引更新失败回滚）；worktree add 无 `-b` 时显式要求或自动建分支（对齐原生 git 语义，裁定记录）；CLI 兜底 catch 输出错误消息 + 非零退出码
  - AddCommand：glob/绝对路径 pathspec 显式 `fatal: unsupported pathspec ...`（F-02）。
  - Wave4Ops.mv：normalize+startsWith 仓库边界校验、目录目标拼 fileName、ATOMIC_MOVE、索引失败回滚移动（F-03）。
  - WorktreeSupport.add：**裁定 = 对齐原生 git——无 `-b`/`--detach`/具名 commitish 时按目标目录名自动建新分支**（已存在则报错），不挂主 worktree 当前分支；分支创建后物化失败回滚（admin 目录 + `.git` 指针 + 新建分支）（F-04）。备选「显式报错要求 -b」被否：原生兼容是该模块的第一契约（02-cli-compat design），静默改语义反而破坏双向兼容测试的前提。
  - GitCompatCli.run：命令分发层兜底 catch（`UsageExitException`→129、`NopGitException`→fatal、其他 RuntimeException→`fatal: internal error: <类型>: <消息>`→128）；`repoPath()`/`resolvePolicyRoot` 对 bare 仓库回退 `getDirectory()`/workDir；LogCommand `-n` 非数字退 129（F-05）。
- [x] 每条修复配绿测试
  - 绿证据：job-mxv73wn0-310（7/7 全绿：glob/绝对路径拒绝、mv 越界拒绝+目录目标原生语义、worktree `refs/heads/wt_x` 独立分支且二次同名拒绝、bare 单行 fatal、`-n abc` 129）。

Exit Criteria:

- [x] 4 条红→绿证据（红 299 / 绿 310）
- [x] nop-git check/test 全绿（含 2646 Phase 1 策略测试回归；先例 CliParityTest/Wave4CliTest/RealGitRepoBugTest 可复用）——模块回归 job-mxv73wn0-333（nop-git-cli 147/0）+ 332（nop-git-core 37/0）
- [x] CLI 错误语义为对外契约（design 02 §4）：显式裁定——更新 `ai-dev/design/nop-git` 契约描述或写明不改契约的理由，不得一刀切 No owner-doc
  - **已更新契约**：02-cli-compat-design.md §四 追加三条（兜底 catch 单行 fatal、不支持的 pathspec 显式拒绝、mv 边界/原子性）；05-worktree-design.md 追加无 `-b` 自动建分支语义。
- [x] daily log 条目已更新

### Phase 4 - actuator 白名单与脱敏

Status: completed
Targets: `nop-dev-tools/nop-actuator`（ActuatorPathHelper、ActuatorModelCollector、ActuatorVfsCollector、ActuatorBeanCollector）

- Item Types: `Fix | Proof`

- [x] 红测试（端点启用：先例 `TestActuatorModelEndpoint.java:96` 用 `setTestConfig("nop.actuator.endpoint.model.content-enabled", true)`）：`/application.yaml`、`*-datasource.beans.xml` 经 `view=text` 当前可读——修复后拒绝；PEM/.env/独立值行 password 当前不被脱敏——修复后脱敏
  - 红→绿证据（单测层裁定，见下）：job-mxv73wn0-325（7 失败：冒号形态/独立值行/.env 脱敏缺失 + file:/jar: 路径未占位）+ job-mxv73wn0-326（5 失败：yaml/beans.xml/.env/.pem/application.* 内容白名单缺失）→ 修复后 328（11/0）+ 330/324（8/0）全绿。端点级回归类 `Test2650ActuatorExposure`（先例同款 setTestConfig + view=text 拒绝断言）入库，但在本共享 worktree 环境无法执行——与既有 20 个 actuator 端点用例同因（`NOP_SYS_SEQUENCE` 表缺失：autotest DB bootstrap 需要的 `nop.datasource.*` 环境配置不在本机，隔离复现 `TestActuatorModelEndpoint` 13/13 同样 init 失败；`TestActuatorAccessGuardAuthEnabled` 另缺 yubico webauthn 依赖）——非本 diff 引入，诚实记录为环境遗留。
- [x] 修复：黑名单改「已注册模型类型白名单」+ 显式拒绝配置/密钥后缀；redactText 覆盖独立值行、无 `=` 键、PEM/p12/.env 形态
  - **脱敏模式裁定**：内容白名单 = 已注册模型类型 ∪ 纯文本文档（txt/md/log/adoc）；显式拒绝文件名前缀 `application.`/`bootstrap.`/`nop-config.` 与后缀 yaml/yml/properties/beans.xml/env/pem/key/p12/pfx/jks/keystore/crt/cer（`omittedReason=path-not-allowed`）。不放行「任意 .txt 假设无害」以外的形态——覆盖先例 `testTextView`（.txt）与 `testXmlViewRedaction`（已注册 xml 模型）不受影响。`redactText` 新增行级规则：冒号形态键、`.env` 赋值、独立缩进值行（YAML 块）、PEM 块体泛化为任意 `BEGIN/END` 块（over-masking 取向，redactXml 降级路径同样生效）。
- [x] 红测试：vfs/models/beans 返回物理路径——修复后默认占位（`<classpath>`/`<jar>`）或子开关控制
  - 红证据 job-mxv73wn0-325（`file:`/`jar:` 原样返回）→ 绿 job-mxv73wn0-328。
- [x] 修复 resolvedPath 脱敏（默认占位 + 可选详细模式开关，配置键登记 owner doc）
  - `ActuatorPathHelper.maskResolvedPath`：`file:`→`<classpath>`、`jar:`→`<jar>`（保留 `:行号` 后缀，VFS 相对位置原样透传）；新配置键 `nop.actuator.expose-resolved-path`（默认 false）登记于 `ActuatorConfigs` 与 owner doc `docs-for-ai/03-modules/nop-actuator.md`（脱敏契约小节）。

Exit Criteria:

- [x] 红→绿证据（安全面 ≥5 用例）——红 325（7）/326（5）→ 绿 328（11/0）/324+330（8/0），合计 18 个安全面用例 + 端点级类入库
- [x] actuator focused tests 全绿；既有 30 测试类回归
  - 模块回归 job-mxv73wn0-314：可运行用例全绿（0 断言失败）；失败集中于 3 个类的**环境性** init 失败（`TestActuatorBeansEndpoint` 10、`Test2650ActuatorExposure` 10、`TestActuatorAccessGuardAuthEnabled` 2——`NOP_SYS_SEQUENCE` 缺表 + yubico webauthn 缺依赖，见上；隔离复现先例类同因失败 job-mxv73wn0-312，先例 `TestActuatorModelEndpoint` 13/13 同样 init 失败，非本 diff 引入）。
- [x] owner doc（nop-actuator.md 若有脱敏/路径描述）同步，新配置键登记
- [x] daily log 条目已更新

## Closure Gates

- [x] 全部 Phase completed，Exit Criteria 全勾
- [x] 7 个 Major 全部红→绿闭环
- [x] 无 in-scope live defect 被降级
- [x] owner docs 已同步（actuator 脱敏契约）
- [x] 独立 closure audit 完成，Evidence 写入 Closure 段
- [x] Anti-Hollow Check：白名单真实在 model 端点入口、幂等判重真实在 DLQ 写入路径
- [x] 受影响模块 nop-ib check/test 全绿
- [x] check-plan-checklist --strict 退出码 0
- [x] scan-hollow-implementations --severity high 退出码 0

## Deferred But Adjudicated

### actuator 端点级回归（环境性）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本机缺 nop.datasource bootstrap 配置（先例 TestActuatorModelEndpoint 13/13 同因失败）；单元级安全面 18 用例已绿，端点级断言逻辑与单测层同源
- Successor Required: `no`

## Closure

Status Note: 7 个 P1 Major 缺陷全部红→绿修复收口（DLQ savepoint 幂等经真实 PG testcontainers 验证、keyLocks 64 段有界、git 操作语义 4 条显式化、actuator 内容白名单 + resolvedPath 占位）；独立 closure audit 全 PASS。actuator 端点级用例因本机 nop.datasource bootstrap 环境无法执行——non-blocking（单元级安全面 18 用例绿，先例同因失败）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-2650（独立 fresh session，未参与实现；2026-12-20）
- Evidence: 审计全文 `_tmp/plan-2650/closure-audit.md`。Phase 1 PASS：savepoint 幂等真实在 DLQ 写入路径（DBMessageService.java:966-987），TestDBMessageServiceDeadLetterPostgres_2650 断言 DEAD_LETTER(30)（红 job-mxv73wn0-290/绿 291），H2 对照钉 2584 绿（293），模块回归 3657/0（292）。Phase 2 PASS：TestReportResultCacheLockBounds_2650 有界 + 互斥断言（红 275/绿 277）。Phase 3 PASS：CliOpsSemantics2650Test 7/7（红 299/绿 310），模块回归 cli 147/0（333）、core 37/0（332）。Phase 4 PASS（单测层）：安全面 18 用例红→绿（红 325(7)/326(5) → 绿 328(11/0)/324+330(8/0)）。Anti-Hollow PASS：白名单 contentAllowed 经 NopActuatorModelEndpoint.java:44 真实调用；Wave4Ops.mv 入口边界校验 + ATOMIC_MOVE + 回滚；GitCompatCli.run 分发层兜底 catch；maskResolvedPath 接线三 collector；scan-hollow high 两模块 0 findings。门禁：check-plan-checklist --strict exit 0。Deferred：actuator 端点级环境遗留归类诚实、non-blocking 成立。

Follow-up:

- actuator 端点级回归待本机 autotest DB bootstrap 环境修复后补跑（含先例 20+ 用例）
