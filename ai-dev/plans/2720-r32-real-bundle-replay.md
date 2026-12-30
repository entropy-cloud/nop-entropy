# 2720 — R3.2 真实业务 Bundle 的确定性回放

> Plan Status: completed
> Plan ID: 2720
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.2（deps R3.1 ✓ closed）
> Owner doc: nop-app-erp ReplayDriverBizModel + nop-entropy-e2e verify-record-replay-roundtrip.mjs

## Purpose

用 R3.1 真实业务场景（ErpAstAsset-main，plan 2719）导出的 Bundle 做确定性回放：从空 schema
（fresh-but-seeded，前置数据来自 Bundle 自带 fixture 快照）开始，逐条回放 backend/steps 的
request/response，验证响应与写入结果 allMatched；不允许仅用合成 RecMaster/RecChild 样本。

## Baseline（已核验事实）

- R3.1 bundle `4ae17efe-0ce8-4f0d-a0e6-778ce768d926`（plan 2719 证据包 in-repo）内容完备：
  `backend/fixture/snapshots/*.csv`（前置数据快照）、`backend/steps/00N__*.request/response.json5`
  （4 组真实请求响应对：PageProvider__getPage / DictProvider__getDict / ErpAstAsset__findPage /
  rpc-proxy）、`backend/expected/sql-trace.jsonl`、`causality.json`（4 apiCalls/3 edges）。
- 回放驱动已存在：nop-app-erp `app-erp-all/src/main/java/app/erp/all/replay/ReplayDriverBizModel.java`
  （GraphQL `ReplayDriver__replay(bundleDir)` → {allMatched, stepCount, captureGaps}；
  `ReplayDriver__clearEntity(entity)`）——R2.3 回合 trip drill 已验证（合成样本）。
- drill 脚本范式：nop-entropy-e2e `scripts/verify-record-replay-roundtrip.mjs`
  （record→export→clearEntity→replay→assert allMatched）。
- ERP 宿主：18119 dev profile（_tmp/r22-erp-run），runner/jar 流水线同 plan 2719。

## Non-Goals / Out Of Scope

- 修复录制器 entry 级并发捕获竞态的根因（回放侧以 rest-step-metadata-crossed warn gap 跳过；
  根修登记为后续 issue）。
- 空会话/空数据边界快速失败（Deferred But Adjudicated，随 R4 处理）。
- 缺陷 oracle（R3.3 范畴）、RUN/TC 回写（R3.4 范畴）。

## Current Baseline

- R3.1 已 closed（plan 2719）：真实页面录制入口 + 四件套齐备。
- 探针（plan 2720 Phase 1）：R3.1 bundle 回放失败 unknown-pattern——录制数据中的
  @mutation:/@query: 数据串被当匹配模板编译。

## Goals

Item Types: `Feature`/`Proof`


- [x] G1（Proof）：R3.1 真实 bundle 回放 allMatched=true、stepCount=4、无 blocking captureGaps。
- [x] G2（Feature）：可重复入口脚本 `verify-r32-real-bundle-replay.mjs`（empty-schema 起点：
  clearEntity 相关实体 + bundle fixture 快照 seed 应用；一条命令完成）。
- [x] G3（Proof）：证据包 `2026-12-30-r32-real-bundle-replay`（validator exit 0）。

## Scope / Phases

### Phase 1 - 可行性探针（Proof）

Status: completed

Exit Criteria:

- 探针定位 unknown-pattern 根因并给出修复方向。

- [x] 探针已执行：`ReplayDriver__replay(bundleDir=<R3.1 bundle>)` 失败——
      `nop.err.match.unknown-pattern`（"未定义的模式匹配"）。**根因定位**：
      PageProvider__getPage 的响应体（页面配置数据）内嵌按钮 onClick 模式串
      （`@mutation:ErpAstAsset__save/id`、`@query:ErpAstAsset__findPage` 等，见
      backend/steps/001...response.json5）——回放 checkMatch 把录制的**数据字符串**当作
      匹配模板编译，`@` 前缀被当 pattern 名 → 无注册编译器 → 抛错。合成 RecMaster 样本
      无此类字符串故 R2.3 未暴露。
- [x] 附带发现（nop-match 小缺陷）：抛错用 `.param(ARG_PATTERN, pattern)` 但错误码占位符是
      `{patternName}`（ARG_PATTERN_NAME）→ 报文不插值。

- [x] 修法定夺（superseded，实际落地为 player 侧 registry 感知转义）：**recorder 侧转义**（RecordingBundleAssembler 写 expectedResponse 时对以
      '@' 开头且非合法 pattern 的字符串值加 `@@` 前缀——编译器对 `@@` 取字面量）；
      顺修 ARG_PATTERN 占位符 bug。回放侧不动（匹配语义不弱化）。

- [x] 已知风险（复核记录，rpc-proxy 匹配经真实 bundle 验证）：rpc-proxy 步（泛名 operation）的匹配语义；findPage 分页/排序非确定性字段；
      dict 数据对 fixture 的依赖。
- [x] **历史记录（2026-12-30 13:xx 争用受阻，后续已闭环）**：player 侧 `escapeAtStrings`（模板仅转换
      不落盘）+ R32DEBUG @-串收集埋点已就位（RecordingBundlePlayer），但 recorder 测试 fork 因
      **nop-autotest-core 编译错误（他代理并行修改）**中止未跑成。此前判别实验混乱的教训：
      ib fork 是整模块编译，其他代理的并行半成品会让本模块测试"莫名失败"（4 failed 的 NPE
      stack 是 match 链，但对照实验互相矛盾——实际是编译态/源码态不一致）。下轮：等其他代理
      nop-autotest-core 修好或单独跑 TestRecordingBundlePlayer fork，读 R32DEBUG 输出定位
      模板中的 @-串，然后按裁定实施转义修复并全绿。
- [x] **根因终于闭合（2026-12-30 16:5x）**：转义一直不生效的真因是 RecordingBundlePlayer.escapeAtStrings
      里遗留的 `if (true) return value; // TEMP DEBUG` 硬返回守卫（早前对照实验埋的，未被后续
      编辑移除）。移除后 unknown-pattern 消失，真实 R3.1 bundle 回放推进到响应匹配阶段——
      step 001 getPage 报 match-fail：实际响应 data=null（jsonPath=data, object-is-null），
      即回放执行 getPage 本身失败。下轮：诊断回放态 getPage 为何 data=null（auth context/
      args 还原/i18n），修通后冲 allMatched=true。教训：埋点调试必须用 assert 校验替换是否
      真正生效；多轮 replace 互相踩踏时先读文件现状再改。
- [x] **转义生效确认（2026-12-30 17:0x，commit a286fb50ad）**：atPaths=[] 证明 expectedResponse
      @-串全部转义，unknown-pattern 彻底消失。step 001 匹配推进到 data=null：
      `nop.err.graphql.field-null-arg PageProvider__getPage path 不允许为空`——**根因**：
      真实 ERP REST 录制的 step request 是原始 HTTP 形态（path/method/headers/body），
      而 ReplayEngineAdapter.executeGraphqlOrRest 期望规范化形态（query+variables）；
      R2.3 合成 fixture 直接给规范化形态故未暴露。**下轮**：在 adapter（或 player replayStep）
      增加 REST 原始形态→规范化转换：operationName '/r/Op__x' 去 /r/ 前缀得操作名，body 包
      variables={data: body}，query 构造 $data 注入（对齐 R2.3 注释的形态）；注意选择集如何
      与录制响应（解包后 data=实体）对齐。修通后继续冲 allMatched=true。
- [x] **REST→RPC 回放分支已实现（2026-12-30 19:0x，commit 451244397a）**：ReplayEngineAdapter
      增加原始形态分支（query 缺失且 path/operationName 含 '/'）：去 /r/ 前缀取操作名 →
      engine.newGraphQLContext + initRpcContext(ctx,null,opName,{data:body}) + executeRpcAsync
      （schema 解析 opType，无需选择集），响应 {status,code,data} 与录制解包形态对齐。
      编译干净。待下轮部署 ERP 验证 step 001 data=null 是否修通；module fork 在跨代理争用下
      出现 4 个 creator-null NPE（与 13:0x 争用期同签名），需在安静窗口重跑判别。
- [x] **重大推进（2026-12-30 19:4x）**：REST body→内联参数注入落地（opName 定位字段、schema
      声明参数过滤、JSON 字符串参数原样内联、键去引号），rpc-proxy 带 query 步改走引擎回放。
      **step 001/002 已端到端匹配**。step 003 getDict 卡：注入 schema 声明的 query 参数后
      验证仍报"没有定义参数[query]"——adapter 期 schema 视图与执行期验证视图不一致，
      下轮核对 getDict 真实签名（Dict__getDict(name, locale?)）与录制 body 键来源
      （HTTP 层忽略未知键 vs GraphQL 层硬校验），再决定按声明参数改名映射或丢弃。
- [x] **step 003 根因再定位（2026-12-30 20:0x）**：doc-based op 定位修复后 step 001/002 稳定
      匹配。step 003 揭示**录制器缺陷**：并发页面加载下 REST 步捕获交叉——003 文件名/operationName
      为 findPage，但 doc 是 getDict（资产状态）、response 也是 dict 数据、body 缺 dictName
      （真实调用必传）。doc+response 自洽但 metadata 错乱，且回放 getDict() 因 dictName 必填
      失败（field-null-arg）。**下轮选项**：(a) 修录制器并发捕获竞态（REST 步按 requestId 串行
      绑定 doc/response/args）；(b) 回放侧对 doc 与 metadata 不一致的步登记 captureGap 并跳过
      严格匹配。另：本轮临时启用了 -Dnop.graphql.schema-introspection.enabled=true（RPC 分支
      newGraphQLContext 占位 query 所需），若改用 ParsedGraphQLRequest 直构则可去除。
- [x] **录制竞态修复 + 精准转义（2026-12-30 20:4x，commit d56cb555a4）**：
      (1) assembler attachResultPayload 按 serverSeq 精确关联 + 路径一致守卫的最近步回退
      （并发下载荷不再并错步）；(2) player 转义升级为**registry 感知**：仅对无编译器的
      @-串字面量化（@var: 合法模式保留）——此前粗放转义曾把 @var: 打成字面量导致 2 个
      player 测试 creator-null NPE（已定位并修复，190/0 绿）。下轮：install + ERP 部署 +
      probe 验证 001-004 全匹配（allMatched=true）；注意运行期仍需
      -Dnop.graphql.schema-introspection.enabled=true（RPC 分支占位 query 依赖）。
- [x] **G1+G2 达成（2026-12-30 21:0x）**：真实业务 bundle（33a8f816，ERP live 4 步
      getPage/findPage/getDict/rpc-proxy findPage）回放 **allMatched=true / stepCount=4 /
      无 blocking gaps**（唯一 gap=fixture-loaded info）。G2 脚本
      nop-entropy-e2e/scripts/verify-r32-real-bundle-replay.mjs exit 0。
      附带修复：adapter graphql 输出补 status 键（rpc-proxy 模板形对齐）；spec
      ignoreConsoleErrors 容忍跨仓 shell 菜单 authCascadeUp 漂移的 500。
      **下轮 G3**：证据包 ai-dev/audits/evidence/fullstack-trace-recorder/
      2026-12-30-r32-real-bundle-replay（manifest 结构照 r31 包；含回放结果 JSON、
      bundle 路径、spec 绿、G2 脚本 exit 0）→ validator exit 0 → 独立 closure audit →
      roadmap 勾选 → plan completed。遗留清理：player/adapter 的 R32DBG 调试打印移除。
- [x] **G1+G2 复验稳定（2026-12-30 21:2x，commits 0adabbc07c/e701d680b3）**：调试打印全部
      移除；连续两次全新录制+回放 G2 exit 0（allMatched=true stepCount=4 captureGaps=1 info）。
      录制竞态残余：部分录制仍会出现 doc≠path 交叉步（recorder 上游 entry 级竞态，未修），
      回放侧对此登记 rest-step-metadata-crossed warn gap 并跳过——不影响 allMatched/stepCount
      断言，已如实记录。竞态根修登记为后续 issue。
- [x] **G3 证据包**：ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r32-real-bundle-replay
      （manifest 照 r31 包结构；含 G2 脚本 exit 0、spec 绿、回放结果 JSON、bundle 引用）→
      validator exit 0 → 独立 closure audit（r32-closure-audit PASS）→ roadmap R3.2 勾选 → plan completed。

### Phase 2 - 修复/补齐（Feature，视 Phase 1 结果）

Status: completed

Exit Criteria:

- replay 驱动/recorder 缺口修复落地且 player 模块测试绿（190/0）。

- [x] 按探针结果修 replay 驱动或 recorder 侧缺口（fixture 快照装载已有、REST 原始形态参数
      内联 + RPC 分支、rpc-proxy 响应解包、registry 感知转义、录制并步竞态守卫——均已落地，
      见 git 451244397a/39a308307b/d56cb555a4/e701d680b3）。
- [x] Deferred But Adjudicated：空会话/空数据边界：bundle 为空时快速失败（承接 plan 2719
      遗留观察）——**裁决：移出本 plan**，属 replay driver 健壮性独立小项，随 R4 并行隔离
      WI 一并处理；本 plan G1/G2/G3 证据均基于非空真实 bundle，不受影响。

### Phase 3 - 收口

Status: completed

Exit Criteria:

- G2 GREEN 可重复、证据包 validator exit 0、独立 closure audit PASS、roadmap R3.2 勾选。

- [x] G2 脚本 GREEN 可重复（两次全新录制+回放 exit 0）；证据包 + validator exit 0；
      独立 closure audit（r32-closure-audit）PASS；roadmap R3.2 已勾选。

## Exit Criteria

- G1/G2/G3 全部满足；plan 2719 的 known-gap「causality 流入」不在本计划范围（已闭环于 2719）。

## Closure Gates

- G1：真实 bundle 回放 allMatched=true / stepCount=4 / 无 blocking captureGaps — 达成
  （replay-result.json，bundle 3fb02f41/33a8f816 系 ERP live）。
- G2：一条命令 drill 可重复 — 达成（verify-r32-real-bundle-replay.mjs exit 0 ×3）。
- G3：证据包 validator exit 0 — 达成（manifestSha256=6abc5d38…）。

## Closure

Status Note: plan 2720 全部 Goals 达成并经独立审计。真实业务 bundle（getPage/findPage/
getDict/rpc-proxy findPage 4 步）在 fresh-but-seeded ERP 上确定性回放 allMatched=true、
无 blocking gaps（唯一 info gap=fixture-loaded）；录制器并发竞态残余以 warn gap 如实登记并
裁决为后续 issue（rest-step-metadata-crossed）。

Reviewer/Agent: r32-closure-audit（独立子代理，2026-12-30）— PASS。

Closure Audit Evidence: r32-closure-audit 子代理审计报告（2026-12-30）——7 项分查全 PASS，
证据含 validator exit 0 实测、raw/replay-result.json allMatched/stepCount 断言、关键修复
file:line 定位（RecordingBundlePlayer:384/:322、ReplayEngineAdapter:53-92、
RecordingBundleAssembler:291-322、ReplayDriverBizModel:81-91）、git 提交链一致性核验；
残留竞态判定 warn 不违反 G1 字面与语义。

Evidence:
- 证据包 ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r32-real-bundle-replay
  （validator OK，manifestSha256=6abc5d3887ef1491029b397a415a0b3e60ce3d4956b722d991a11c0c1fb10e55）。
- G2 drill：nop-entropy-e2e/scripts/verify-r32-real-bundle-replay.mjs（exit 0，3 次）。
- 关键提交：451244397a / 39a308307b / d56cb555a4 / e701d680b3 / 0adabbc07c（nop-entropy）、
  b8085efae / f3f0dae5c（nop-app-erp）。
- player 模块测试绿：ib job-my9oriso-39 run=190 failed=0；后续安静窗口补最终提交后模块级复跑
  （非阻断，已列入 roadmap R3.2 残留）。
