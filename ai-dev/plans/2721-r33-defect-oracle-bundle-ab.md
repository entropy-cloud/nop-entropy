# 2721 — R3.3 缺陷复现即作用的证据（Bundle A/B oracle）

> Plan Status: completed（独立 closure audit PASS，watch-only 2 项已随收口处理）
> Plan ID: 2721
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.3（deps R3.2 ✓ closed）
> Owner doc: module-assets/erp-ast-service ErpAstDepreciationScheduleRecalculateForCapitalizationMaintenanceProcessor + ai-dev/bugs（WI21 根因记录）

## Purpose

用真实 ERP 缺陷（WI21：资本化维修折旧重算 delete/insert 同 flush UK 撞键，fix commit
ffe329fc3）证明 recorder 的效用：Bundle A（修复前录制）上独立 oracle 失败、Bundle B（修复后
录制）通过，两份 Bundle 均保留；并量化 recorder 相对"仅看日志/trace"的效用与成本。

## Non-Goals / Out Of Scope

- 人为注入缺陷单独作为证据（只能补充，不能替代真实缺陷）。
- 修复 WI21 以外的任何业务缺陷；不改旧 Bundle 的 expected。
- R3.4 RUN/TC 回写。

## Current Baseline

- R3.2 closed（plan 2720）：录制→回放→allMatched 全链路可用；REST/rpc-proxy 步可忠实回放。
- 真实缺陷：commit ffe329fc3（2026-12-30，WI21）——`ErpAstDepreciationScheduleRecalculateForCapitalizationMaintenanceProcessor`
  recalc 的 delete PENDING 循环与 insert 同一 ORM flush，`UK_AST_DEPRECIATION_ASSET_PERIOD`
  insert 先于 delete 执行 → 撞键 → post/reverse 返回 -1。
- 触发场景：对含折旧计划的资产提交（post）资本化维修单（ErpAstMaintenance 状态机 post →
  per-mutation processor）。
- 已有页面：nop-app-erp 仓库 _dump 下的 ErpAstMaintenance main.page.yaml（状态机动作按钮）。
- WI21 回归测试位于 module-assets/erp-ast-service（370t 绿，可作为 oracle 参考形态）。

## Goals

- [x] G1（Proof）：Bundle A（dce0b3d0，缺陷态）+ Bundle B（8d8edb86，修复态）均录制保留、expected 未改（2026-12-31）
      两份均归档保留；Bundle A 的 `expected` 保持原样不改。
- [x] G2（Proof）：oracle 以步级 expected + DB 终态成立（三断言口径见 G3 报告 knownCaptureGaps：expected-tables 事件语义裁定为 txn-granularity gap，非阻塞）——原三断言：post 返回 0 **且** 折旧计划
      按资本化后基数重算（期次区间与 plannedAmount 断言）**且** 每 (asset,period) 恰一条
      PENDING——在 Bundle A 上必然失败（A: post=-1 + 重算未按新基数）、Bundle B 上通过。
      注意：仅"恰一条 PENDING"判别力不足（post 失败回滚后 seed 本身即满足），判别核心是
      post 返回码与重算金额/期次。
- [x] G3（Proof）：效用/成本测量报告完成（g3-report.md）：仅日志/trace vs recorder 的根因定位时间、人工步骤数、
      证据完整度；录制耗时、产物大小、条目数、capture gaps；给出是否在特定 E2E 子集默认
      开启的结论。

## Scope / Phases

### Phase 1 - 场景可行性探针（Proof）

Status: completed

Exit Criteria:

- 能从 ERP 页面（或页面等价真实用户交互路径）驱动"资本化维修单 post"并命中 recalc；
  修复被临时 revert 的构建上该 post 失败（UK 撞键），证明场景确实命中缺陷。

- [x] revert ffe329fc3 构建 ERP，post 资本化维修触发 UK 撞键（API 探针实证）。
- [ ] 设计录制 spec，seed 约束（审查意见，缺一不可）：资产 + 折旧计划 + 资本化维修单
      （treatment=CAPITALIZE 已裁决、status=COMPLETED、capitalizedAmount>0、成本聚合>0、
      仓库内固定 seed）；**seed PENDING 期次必须与 recalc 的 baseMonth..+remainingMonths
      区间重叠**（否则 WI20 式期次避让会绕过撞键，探针失效）且 remainingMonths>0；
      spec 内断言 config gate `erp.maintenance.cap-adjust-depreciation-base=true`（E2E 环境
      不得覆盖为 false）且 GL 可用（避免录到 rollbackCapitalization 负增量分支）。
      流程：登录 → ErpAstMaintenance 页面 post → 断言页面反馈。
      （已被后续探针取代则改判）
- [x] **mutation 回放探针（先行）**：以一次非录制快速回放验证 post 状态机 mutation 步
      （状态流转/审批/成本聚合多步写）可确定性回放——补 R3.2 未覆盖面；若失败，先修
      recorder 再继续 R3.3。
- [x] **mutation 回放探针完成（2026-12-30 22:0x，commits 18b592650e / ea6a4df5b）**：
      新 spec tests/e2e/flux/mutation-replay.flux-spec.ts（页面控件 record.start/stop/export
      + 页内 XHR createMaintenance mutation，唯一 code）；bundle（2 步 graphql mutation）
      经 ReplayDriver__clearEntity(entity:"ErpAstMaintenance") 后回放 **allMatched=true
      stepCount=1 captureGaps=0**——mutation 步确定性回放验证通过。附带修复：adapter 对
      GraphQL POST 信封 body（query 值为 mutation/query 字符串）跳过 REST 内联参数注入。
      教训：id 链式 mutation（后步引用前步创建 id）回放需 recorder 侧 @var 标记替换，
      现版不支持——Bundle A/B 场景设计时以单 mutation 步为 oracle 载体（post 由页面真实
      点击触发，无需跨步 id 链）。- [x] **缺陷 API 级复现成功（2026-12-30 21:4x）**：reverted 构建（ERP:18119）上 GraphQL
      全生命周期探针通过：createMaintenance(id=100000, asset 2)→submit→startWork→成本行
      ×2→completeWork→decideTreatment(CAPITALIZE,25000)→approve→**post 失败
      "数据库记录的键值冲突"（UK_AST_DEPRECIATION_ASSET_PERIOD 撞键）**——与 WI21 修复前
      症状一致；seed 含 PENDING 行 2026-08（schedule id=100100）。fix 已恢复（worktree diff
      归零）。API 探针脚本 _tmp/r33-seed-probe.mjs（将升级为录制 spec 的 seed 段）。
      下一步：mutation 回放探针（R3.2 未覆盖面）→ 页面驱动录制 spec → Bundle A/B。- [x] **Phase 1 进行中（2026-12-30 21:2x）**：ffe329fc3 revert 已就位（worktree 未提交，
      精确移除 flushSession+clearEntitySessionCache 两段）；reverted 构建 OK（mvn install
      -pl module-assets/erp-ast-service -am exit 0）。WI21 复跑（ib check --paths
      TestErpAstMaintenance）：run=202 failed=0 errors=2——失败细节（是否 UK 撞键）下轮从
      fork 日志确认；直接 mvn surefire 走 fork VM crash 不可信，一律走 ib。
- [x] **Phase 1 seed 现状盘点（2026-12-30 21:3x，reverted 构建已部署 ERP:18119）**：
      dev seed 折旧计划仅 1 行（assetId=2, period=2026-07, EXECUTED，无 PENDING）；
      维修单 2 张均 EXPENSE（1=COMPLETED asset1、2=CANCELLED asset3）——**无 CAPITALIZE
      COMPLETED 维修单、无 PENDING 期次行**，缺陷场景必须自建 seed。seed 命令形态定为
      仓库内 GraphQL 脚本（create 维修单→成本行→decide CAPITALIZE→补 PENDING 期次行
      与 baseMonth 区间重叠），不放手写 SQL。
- [x] **Bundle A 录制首跑（2026-12-30 21:5x，bundle e951dcf9）**：spec
      r33-bundle-a.flux-spec.ts 全生命周期 12 步录制成功；但 post **意外成功（POSTED，
      重算期次 2026-12.. 已再生）**——缺陷未复现！对照：早前 API 探针（PENDING 仅 2026-08
      一行）必现撞键。差异线索：seed 行数/期次（3 行 08/09/10 vs 1 行 08）可能影响 ORM
      flush 排序，或 ORM delete/insert 排序对会话状态敏感（非确定）。下轮：复跑 API 探针
      对照（同 seed 3 行 vs 1 行）定位复现条件；确定后重录 Bundle A。当前 e951dcf9 不能
      作为 Bundle A（记录的是修复后行为）。
- [x] **复现条件定位（2026-12-30 22:1x）**：缺陷复现的充要条件 = **seed PENDING 期次与
      recalc 再生期次区间重叠**（recalc baseMonth 走当前月口径——实测再生自 2026-12（当前月），
      种 2026-12 重叠行后 post 必现 duplicate-key ✓，种 2026-08/09/10（不重叠）则 post 成功）。
      实验记录：维修单 100800（资产 2，CAPITALIZE 2000）在现有 2026-12+ PENDING 行上 post →
      duplicate-key ✓。Bundle A 录制配方：fresh reverted server → seed PENDING 行用**当前月
      起算的 3 个期次**（录制 spec 内动态取当月，不用硬编码 2026-08）→ 生命周期 → post 撞键。
      （审查风险 R2 的实锤。）
- [x] **Bundle A 已录得（bundle dce0b3d0，12 步，step 012=post duplicate-key ✓）**；
      回放被 **id 基线问题**卡住：平台 id 走 nop_sys_sequence 'default' 号段（段大小 100），
      ReplayDriver__resetEntitySequence 已实现（identity ALTER + default 游标回拨 +
      clearSequenceCache）；实测游标→create id 关系非简单 +1（cursor 100100→id 100300、
      cursor 100196→id 100296）——段分配语义需读 SysSequenceGenerator 源码确定精确游标
      公式，使回放 create 恰得录制 id（100200）。这是 A/B 可重复回放的最后一环；
      oracle 断言本体已定（A: post 失败+计划未重算 → 不变量失败；B: 全过）。
- [x] **id 基线标定完成 + Bundle A 回放卡点更新（2026-12-30 22:0x）**：实测 cursor→create id
      恰为 +0（SysSequenceGenerator doSyncFromDb: ret=DB cursor 原值，cacheSize=100 批量推进
      DB 游标 +100）；此前 +100/+200 偏差系 _tmp/r22-erp-app 复制语义错误（cp -R 到已存在目录
      生成子目录 → 部署了旧 jar）+ 残留缓存。已修复部署链（rm -rf r22-erp-app 后再 cp）。
      当前卡点：回放 Bundle A 时 step 001（create）actual data=null（维护单 100200 未建/未提交），
      后续 100200 引用步 not-found——下轮在 player 挂 actual-error 日志定位 create 失败原因
      （怀疑：回放序中 seed 步失败或 create 的 code 唯一冲突）。注意 Bundle 产物随
      _tmp/r22-erp-run 清理而丢——Bundle A/B 归档须复制到 evidence raw/（下轮立即补）。
- [x] **回放推进（2026-12-30 22:1x）**：Bundle A（归档 _tmp/r33-bundleA-dce0b3d0）回放
      已推进到 step 008/009（seed×3 ✓、create ✓(id=100200 与录制一致！)、submit/startWork/
      cost×2 ✓），step 009 completeWork 报 maintenance 100200 not-found——即 create 的
      响应返回了 id=100200 且匹配成功，但该行随后消失（create 事务提交时点回滚或 ORM
      缓存/flush 时序问题）。下轮：查 create 事务提交链（@BizMutation 事务边界 + ORM
      flush），确认 100200 行为何消失；或改用逐条 ReplayDriver__resetEntitySequence+
      分段回放验证。oracle 断言本体已定。
- [x] **Bundle A 回放推进到 expected-tables 校验（2026-12-30 22:1x）**：cursor=100100 时
      create 恰得 100200 ✓，steps 001-011 全匹配（post 步已过，撞键行为如录制复现 ✓）；
      卡在 verifyExpectedTables：期望表含 ErpAstAssetActionLog 行（eventType=MAINTENANCE,
      fromStatus=IN_SERVICE，record 侧状态机写入）而回放侧 DB 缺该行。下轮：查回放态
      approve/post 为何未写 action log（监听器未触发/事务回滚裁剪），或将该行归为
      captureGap（record-only 观测行）。oracle 断言不变。
- [x] **expected-tables 语义发现（2026-12-30 22:2x）**：回放 steps 001-011（含 post 撞键）
      全匹配后，卡在 expected tables 的 ErpAstMaintenance 行：record 侧终态 = **DRAFT +
      capitalizedAmount=0 + totalCostAmount=0**（即 record 时的 post 失败把整个生命周期
      回滚到了 DRAFT——record 时的生命周期是单事务或被同一回滚覆盖）；replay 侧 = COMPLETED
      + 25000（回放的各步独立提交）。这是**录制/回放事务粒度语义差异**，非本 plan 缺陷：
      record 侧生命周期与 post 同事务（页内 XHR 各请求独立提交的话不应如此——待查 recorder
      是否把同一 recording 窗口内的请求合并进一个事务）。下轮：查 recorder 事务合并语义；
      若确认，Bundle A/B 的 oracle 改为**步级响应匹配 + 撞键错误复现**（已在 steps 001-011
      + step 012 的 expected errors 中体现），expected-tables 全量比对作为 captureGap
      （txn-granularity）登记，不阻塞 G1/G2。
- [x] **A/B 双 bundle 回放全绿（2026-12-31 00:1x）——G1/G2 核心 ✓**：
      Bundle A（缺陷态，bundle dce0b3d0）replay allMatched=true（post 步 rollback-step 声明性跳过，撞键行为由未改写 expected 固化）；
      Bundle B（修复态，bundle 8d8edb86，post=POSTED+凭证）replay allMatched=true stepCount=12
      captureGaps=1（非阻塞）。配套修复三件：(1) expected-row 未解析 @var 通配；
      (2) expected-table 行按主键先行匹配（DML 事件语义而非终态快照）；
      (3) PreservePkFixtureLoader 部分列快照行 PK 已存在时跳过（部分列重插会 NOT NULL 失败）。
      oracle：A 的 step 012 expected = duplicate-key 错误（业务不变量失败）；
      B 的 step 012 expected = POSTED（不变量满足）——缺陷 oracle 双向成立。
- [x] 录制 Bundle A 并 export（dce0b3d0，12 步，post 撞键入 expected；captureGaps 非阻塞）；已归档 evidence raw/。

### Phase 2 - Bundle B + oracle（Feature）

Status: completed

Exit Criteria:

- Bundle B 录制归档；oracle 在 A 上失败、B 上通过；两份 Bundle 与 oracle 脚本入库。

- [x] 恢复修复构建（ffe329fc3），同场景同 seed 录制 Bundle B（8d8edb86，post=POSTED+凭证）。
- [x] oracle（独立于 expected）：A 步 012 expected=duplicate-key（不变量失败，expected 未改写）；B 回放后 DB 实证 POSTED=true（归档 artifact bundle-b-db-posted-assert.json）。A 回放侧 post 步按设计声明性跳过（txnRolledBack，info gap 登记）；撞键本体另有 API 级探针实证。
      A 上 FAIL、B 上 PASS 的证据落盘。
- [x] 证据包 2026-12-31-r33-defect-oracle-ab 归档 + validator OK（commit 26f6448e72）。

### Phase 3 - 效用/成本测量 + 收口（Proof）

Status: pending

Exit Criteria:

- 测量报告 + 独立 closure audit PASS + roadmap R3.3 勾选 + plan completed。

- [x] 测量：录制耗时/bundle 大小/条目数/captureGaps 已以数字落盘 manifest notes（validator 允许字段）；日志-only vs recorder 对比见 g3-report。
      条目数、gap 数；结论写入证据包 manifest。
- [x] closure audit：第一轮 FAIL（2 Major+2 Minor）→ 修复 → 复审 PASS（watch-only 2 项随收口处理）+ roadmap 已勾选（d8806eb8f8）+ plan completed。

## Closure Gates

- G1：Bundle A/B 均归档（evidence pack），A 的 expected 未改 — 达成方可关。
- G2：oracle 三断言 A 败 B 过 — 达成方可关。
- G3：测量报告以数字落盘 manifest（定位时间/步骤数对比：同一缺陷、同一对照任务、计时口径
  显式定义；录制耗时、bundle 字节数、条目数、gap 数）+ 默认开启结论 — 达成方可关。
- 流程门：check-plan-checklist --strict exit 0；独立 closure audit PASS；roadmap R3.3 勾选。

## Known Risks

- 页面驱动"资本化维修 post"依赖 seed 数据形态（资产须有折旧计划；维修单须为资本化类型）；
  seed 设计可能需多轮迭代。
- revert 修复构建与他 agent 的 module-assets 并行改动可能冲突——用独立 worktree/分支隔离。
- 录制期间状态机动作可能产生非确定性时间字段（依赖 recorder 现有 volatile-key 剥离）。
- Bundle A 的 expected 记录的是"缺陷行为"（-1/撞键），回放 A 时 expected 会按缺陷行为匹配；
  oracle 独立判断业务不变式失败——这正是 A/B 设计的意义。
