---
mission: orm-model-refactor
work-item: WI-F3
verify: [refactor-java-tests, cli-rename-e2e, roadmap-f3-correction, plan-checklist]
---

# 2661 WI-F3 私有成员同类裸调用 rename 绑定——调查后改题：member rename span 排序缺陷修复

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/orm-model-refactor-roadmap.md`（follow-up F3，L56-57）；nop-app-mall 实证 `app-mall-service/.../notification/MallNotificationService.java`（`sendSms`，同类裸调用点）；本计划作者的调查实证（见 Purpose 下「调查结论（作者实测，turn-1 复现）」）
> Related: `ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md`（CLI rename 面，completed）、`ai-dev/plans/nop-refactor/11-wi11-rename-second-rung.md`（member face 语义权威先例）、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorRenameOrmEndToEnd.java`（R1/R2 e2e harness）
> Review: 双 approver 已签核（f3-approval-1 corrections A/B + 3 additions；f3-approval-2 re-scope sign-off + pre-adjudications；见 Review Record）+ 独立 closure audit PASS（2026-12-21，f3-closure-auditor；见 Closure 段）

## 双审批注意（protected repo 强制）

nop-entropy 是 protected repo：**本计划在实施开始前必须由两个相互独立的 approver 会话（fresh session，互不共享上下文，且与 author 不同会话）逐一签核通过**，由 coordinator 负责派发与记录签核证据（会话 id + 结论）到本文件 `## Review Record`。单一 approver 或 author 自审不构成开工许可。

> 特别提示：本计划**改题**（F3 原文为「私有成员隐式 this 绑定增强」，调查证明前提不成立，真因是 span 排序缺陷，见下）。approver 须对改题本身显式签核，不允许默认接受。

## Purpose

Roadmap F3 记载：`nop-cli refactor rename --language java` 对私有成员（实测 MallNotificationService.sendSms，同类裸调用点）按设计 CONFLICT 拒绝，后续可增强「同类内私有成员隐式 this 绑定」。

本计划起草时的代码调查 + 离线复现（对 `JavaSymbolResolverAdapter` 的隔离 classpath 实测，未改动受保护源码）**推翻了 F3 的前提**：

### 调查结论（作者实测，turn-1 复现）

1. **同类裸调用早已被绑定**。`memberRename` 对 declaring file 的 rewrite 集由 `declaringFileBoundRanges` 收集：METHOD face 收集 declaring class 内所有 unqualified（隐式 this）或 `this.`-scoped 同名 `MethodCallExpr`（`JavaSymbolResolverAdapter.java:529-542`），FIELD face 收集 `definitionOf` 绑定的 `NameExpr` + `this.f` tail（`:509-527, :543-555`）。**不看修饰符**——private/public 一视同仁，静态上同类裸调用本就无歧义。实测 mall-shape（private 方法 + 3 个裸调用点）在「新旧名字字节数相同」时 **RESOLVED**（4 rewrites = 声明 + 3 调用点）。
2. **F3 实测到的 CONFLICT 是一个 bug，不是保守面设计**。复现最小对：同文件 private 方法 + 裸调用点，当 `newName` 字节长度 ≠ `oldName` 字节长度时 → CONFLICT（detail: "the rename preview is not symmetric"）；换同长度新名 → RESOLVED。**与 private/public 无关**：同 shape 的 public 方法同样 CONFLICT。
3. **根因（精确位置）**：`JavaSymbolResolverAdapter.memberRename` 的 declaring-file `FileRewrite` span 列表**未按 startByte 升序排序**（`:434-441`；对照：typeRename 在 `:287` 排序、static-import 分支在 `:463` 排序，唯独 declaring file 分支漏排）。`declaringFileBoundRanges` 先 append 声明 span 再 append 调用/访问 span → 天然降序。`memberPreviewSymmetry`（`:969-1057`）的 preview 拼接按**倒序索引**替换（`:977-981`），该写法只对升序 span 正确；对降序 span，先替换了靠后的 span、再用**原字节坐标**替换靠前的 span，一旦新名长度 ≠ 旧名长度，坐标错位，preview 内容损坏（实测产生 `sendzzz x)` 形损坏 / `sendTextMessagesendTextMessage` 重叠拼接）→ 解析失败或对称性重数不等 → fail-closed CONFLICT（`:471-476`）。
4. **落地路径安全**：`RenameOperation.plan` 把 span 转成 `Fix` 后，落地由 nop-lint-core `Fixer`（`fix/Fixer.java:73` 按 startByte 排序）执行——缺陷只影响 adapter 内部的 preview 对称性断言（假阳性拒绝），不影响已落盘结果。即当前缺陷形态是「该成功的 rename 被假 CONFLICT 拒绝」，不是「落盘损坏」。
5. **修复已验证**：作者在隔离副本（/tmp 调试拷贝，非受保护源码）中为 declaringSpans 补一行升序 sort，mall-shape 三用例（private/len-diff、private/same-len、public/len-diff）全部 RESOLVED。

### 推论：F3 改题

- 「私有成员隐式 this 绑定增强」**无工可做**——绑定已存在且正确。
- 真实工单 = member face declaring-span 排序缺陷修复 + 回归测试 + **roadmap F3 文案更正**（closure audit 时把「按设计 CONFLICT 拒绝」改述为「span 排序缺陷导致的假阳性拒绝，已修复」；tick 纪律见 Closure Gates）。
- 「private-only vs private+package-private」裁定问题**随之消解**：现有绑定是可见性盲的、且静态安全（同类裸调用对任何可见性都无歧义），无需引入 private-only 门。

## Current Baseline

- `nop-tools/nop-refactor/nop-refactor-java/src/main/java/io/nop/refactor/java/JavaSymbolResolverAdapter.java`（1619 行）：member face 语义如上；preview 对称性断言为 fail-closed 设计（正确，保留）。
- 既有回归面：`nop-refactor-java` 测试（`TestRenameSecondRungFixtures`：bound-file receiver-token 冲突、sibling static-import 歧义冲突、unbound 豁免；`TestRenameOperationFirstRung`、`JavaSymbolResolverRenameContractTest` 等）。
- CLI e2e harness：`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorRenameOrmEndToEnd.java`（R1/R2 模式）。
- 已知等长绕过：测试与 erp 金样 replay 恰好未覆盖「同文件多 span + 新旧名不等长」组合，故缺陷至今未暴露。

## Goals

1. 修复 `memberRename` declaring-file span 排序：`declaringSpans` 在构造 `FileRewrite` 前按 `startByte` 升序排序（与 `:287`/`:463` 同款 comparator，最小 diff，一行 sort）。
2. 回归测试锁定：不等长改名 mall-shape 用例从 CONFLICT 变 RESOLVED，且 preview/落地内容逐字符正确。
3. 保留全部既有保守面：overload 歧义（clause a）、同包 bound-file receiver-shaped token（clause b）、static-import 歧义、wildcard static 歧义、对称性断言本身——均不得放松。
4. roadmap F3 文案更正 + tick（closure audit 时执行，见 Closure Gates）。

## Non-Goals

- 不改 `ScopeAnalyzer` / nop-lint-java 语义面。
- 不引入修饰符（private/package-private）感知的绑定门——现有可见性盲绑定已静态安全；若未来要做可见性感知的**跨类**保护面，另立 work-item。
- 不动 Fixer/FixApplier 落地引擎、不动 RenameOperation/RenameRequest 契约。
- 不做 orm→java 复合 recipe（F1 候选方向）。

## Scope

### In Scope

- `JavaSymbolResolverAdapter.memberRename`：declaringSpans 排序（一行）。
- `nop-refactor-java` 新增/扩展测试（见 Execution Plan Phase 1）。
- `nop-cli-core` rename e2e 一条 mall-shape 用例（R1/R2 harness 模式，`--file` + byte offset + 不等长新名）。
- `ai-dev/backlog/orm-model-refactor-roadmap.md` F3 条目更正（Phase 2）。
- `docs-for-ai/03-modules/nop-refactor.md`：若其中有「私有成员裸调用 CONFLICT」相关表述则同步更正（实施时核查；起草时未检出该表述）。

### Out of Scope

- first-rung（locals/parameters）与 TYPE face——已各自排序，不受影响。
- 多模块/跨仓库索引（WI2 裁定的 module-scope 不变）。

## Execution Plan

### Phase 1 - 缺陷修复与回归测试

1. `memberRename`：`declaringSpans.sort(Comparator.comparingInt(span -> span.range().startByte()))`（与既有两处同款），附一行理由注释（与 typeRename/static-import 分支的排序纪律一致）。
2. `nop-refactor-java` 测试扩展（放 `TestRenameSecondRungFixtures` 或新 fixture 类）：
   - mall-shape：单文件 private 方法 + ≥3 个同类裸调用点，rename 为**不等长**新名 → RESOLVED，断言 preview 后每个调用点/声明逐字符替换正确（直接断言 planned content 或复用既有 preview 校验）。
   - 等长新名同 shape → RESOLVED（锁住既有行为不回退）。
   - FIELD 变体：private 字段 + 声明文件内 `this.f` 与裸 `NameExpr` 混用，不等长改名 → RESOLVED。
   - 负例（必须仍 CONFLICT）：同文件 overload（clause a）；同包另一文件 receiver-shaped 同名调用（clause b，既有用例已有，补不等长组合）；另一类型同名 static member 的 exact static import（既有用例）。
   - 可见性负例对：public 成员同 shape 不等长改名 → RESOLVED（防止有人日后按 F3 旧文案加 private-only 门把 public 也误伤——行为锁）。
3. `nop-cli-core`：mall-shape e2e（临时 fixture java 文件 + byte offset 定位 + 不等长新名，走真实 `refactor rename` CLI 路径），断言三态退出码为成功且 diff 精确。

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

### Phase 1 完成勾选（executor f3-impl，2026-12-21）

1. [x] `memberRename` declaringSpans 升序 sort 已落地（`JavaSymbolResolverAdapter.java` memberRename 构造 `FileRewrite` 前一处，与 :287/:463 同款 comparator，附理由注释）。
2. [x] 测试扩展已落地：新 fixture 类 `nop-refactor-java/src/test/java/io/nop/refactor/java/TestRenameMemberSpanOrderFixtures.java`（10 用例：mall-shape private 不等长 + CJK 注释逐字符断言、calls-before-decl shape、等长锁、public 行为锁、FIELD 变体、FIELD 对抗排序（this.f 先于裸 NameExpr）、static-importer FIELD 跨文件 len-diff、overload clause (a) 负例、receiver-token clause (b) 负例、static-import 歧义负例——负例均在不等长组合下断言仍 CONFLICT）。
3. [x] CLI e2e 已落地：`nop-cli-core` `TestCliRefactorRenameEndToEnd#memberOffsetLocatorLandsMallShapeCjkRenameEndToEnd`（真实 `rename apply --file --offset --language java` 路径，CJK fixture + sendSms→dispatchSms 不等长 + 落盘逐字符断言）。

### Executor Receipt（Phase 1, session f3-impl）

- 改动文件（仅计划声明范围）：`JavaSymbolResolverAdapter.java`（一行 sort + 注释）、新增 `TestRenameMemberSpanOrderFixtures.java`、`TestCliRefactorRenameEndToEnd.java`（+1 用例）、本计划文件。未 git commit；roadmap F3 未 tick/未改写（留 closure auditor）；其它会话脏文件未触碰。
- 第三处 `FileRewrite` 构造点核查（Deferred 第 2 条）：全模块 grep 仅 3 处构造（typeRename :289 已排序、member :441 本次补排序、static-import :465 已排序），无第四处未排序点。
- 修正采纳：correction A（非单调机制表述）与 correction B（红面双形态 + 对抗性 FIELD 用例）已采纳；建议项 1（多字节中文注释 fixture）已采纳（mall-shape、FIELD 变体均含 CJK 注释）；建议项 2（static-importer FIELD len-diff 组合）已采纳。

**RED-before-GREEN 证据（未修复代码上先跑新测试）**

RED run 1（修复前，`mvn test -pl nop-tools/nop-refactor/nop-refactor-java -Dtest=TestRenameMemberSpanOrderFixtures`，exit 1，Tests run: 9, Failures: 0, Errors: 1）：
- `fieldAdversarialOrderingThisAccessBeforeBareUseResolves` → **thrown NopRefactorException**（correction B 预言的抛错面）：`indexing failed for 'a/FieldHolder.java' … nop.err.javaparser.parse-failed`（损坏 preview 重解析失败）。
- 其余 8 例通过——实证 correction A：声明 span 物理先于全部调用点的 shape 恰好整体升序，缺陷只在 span 列表双向非单调时暴露。

RED run 2（补 calls-before-decl shape，exit 1，Tests run: 10, Failures: 1, Errors: 1）：
- `mallShapeCallsBeforeDeclarationUnequalLengthResolves` → **CONFLICT**（:471 字符串面）：`the rename preview is not symmetric (planned span count != re-parsed new-name count) … (fail-closed)`。
- `fieldAdversarialOrderingThisAccessBeforeBareUseResolves` → 同上 thrown NopRefactorException。
- 两个红面（CONFLICT-at-:471 + 抛错 parse-failure）均实证，与 correction B 红面预判一致。

GREEN run（一行 sort 落地后同命令）：**exit 0，Tests run: 10, Failures: 0, Errors: 0, Skipped: 0**。

**全量验证**

- `mvn test -pl nop-tools/nop-refactor/nop-refactor-java`：exit 0，**Tests run: 39, Failures: 0, Errors: 0**（含全部既有保守面，无回归）。
- `mvn test -pl nop-runner/nop-cli-core`：exit 0，**Tests run: 103, Failures: 0, Errors: 0, Skipped: 15**；rename 面 `TestCliRefactorRenameEndToEnd` 6/6、`TestCliRefactorRenameOrmEndToEnd` 6/6；`TestCliGenMigrationCommand` 3/3 绿（nop-db-migration/nop-dbtool-core 已在本地仓库，无需先行 install）；TestCliJqCommand 14/14 绿（本机未复现既知 ×2 既有失败）。

### Exit Criteria

- [x] `nop-refactor-java` 全部测试绿（nop-ib `ib-run test`，fallback 命令记录在案）。
  - 实测走 fallback 命令 `mvn test -pl nop-tools/nop-refactor/nop-refactor-java`：**exit 0，Tests run: 39, Failures: 0, Errors: 0, Skipped: 0**（含全部既有面 TestRenameSecondRungFixtures/TestRenameOperationFirstRung/TestRenameTypeSecondRung/两个 ContractTest，无回归）。
- [x] 新增用例在未修复代码上**先证明失败**（修复前 red / 修复后 green 证据留在本文件 Review Record 或执行日志）。
  - 证据见下方「Executor Receipt（Phase 1）」RED/GREEN 段。
- [x] `nop-cli-core` rename e2e 绿。
  - `mvn test -pl nop-runner/nop-cli-core`：**exit 0，Tests run: 103, Failures: 0, Errors: 0, Skipped: 15**；rename 面 `TestCliRefactorRenameEndToEnd` 6/6（含新增 `memberOffsetLocatorLandsMallShapeCjkRenameEndToEnd`）、`TestCliRefactorRenameOrmEndToEnd` 6/6。gen-migration 面 `TestCliGenMigrationCommand` 3/3 绿（nop-db-migration/nop-dbtool-core 已在本地仓库，无需先行 install）。TestCliJqCommand 14/14 绿（本机未复现既知 ×2 既有失败）。
- [x] 无既有保守面测试回归。

### Phase 2 - 文档与 roadmap 更正

1. roadmap F3 条目改写：CONFLICT 根因更正为 span 排序缺陷（假阳性拒绝），标注修复计划号 2661；byte-offset 附注保留。
2. `docs-for-ai/03-modules/nop-refactor.md` 相应表述核查与更正（若有）。
3. `ai-dev/logs/` 当日日志登记（nop-entropy 仓日志，非 erp 仓）。

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

**Exit Criteria**

- [x] roadmap F3 更正且交叉引用 2661。
- [x] nop-refactor.md 核查结论记录（`:25` 确有同款过时前提表述，已更正为 post-fix 表述——bare 同类调用可绑定；保守面保留于 overload / receiver-token / static-import 歧义）。
- [x] 日志登记（`ai-dev/logs/2026/12-21.md`）。

## Closure Gates

- [x] Phase 1 / Phase 2 Exit Criteria 全 `[x]`。
- [x] 独立 closure audit：重新审计 live 仓库——确认排序修复在源码中、负例测试仍在、roadmap F3 已更正；audit 结论登记 Review Record。
- [x] Roadmap F3 tick 纪律：F3 的「隐式 this 绑定增强」不按原目标 tick，而按本计划的改题结论（缺陷修复 + 文案更正）在 closure audit 通过后由 coordinator 勾选并注明「改题关闭，见 2661」。**不允许**按原文宣称「已增强绑定」。

## Closure

> 2026-12-21 · 独立 closure auditor：f3-closure-auditor（fresh session，direct child of lead）

**Verdict: PASS**（改题关闭）

- Status Note: F3 改题关闭——原前提（私有增强）被推翻，真实 span 排序缺陷已修复并回归锁定；全部复跑绿，范围红线干净。
- Reviewer / Agent: f3-closure-auditor（独立会话，direct child of lead），2026-12-21。
- Evidence:

  独立复跑证据（auditor 本人执行，非转录）：
  - `mvn test -pl nop-tools/nop-refactor/nop-refactor-java`：exit 0，**Tests run: 39, Failures: 0, Errors: 0**（surefire 汇总：TestRenameMemberSpanOrderFixtures 10 + TestRenameSecondRungFixtures 4 + TestRenameTypeSecondRung 4 + 两个 ContractTest 6+9 + TestRenameOperationFirstRung 6）。
  - `mvn test -pl nop-runner/nop-cli-core`：exit 0，**Tests run: 103, Failures: 0, Errors: 0, Skipped: 15**（含 `TestCliRefactorRenameEndToEnd` 6/6、`TestCliRefactorRenameOrmEndToEnd` 6/6、`TestCliGenMigrationCommand` 3/3）。
  - `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict`：exit 0。
  - 独立 mall 探针（真实 `nop-app-mall` 的 `MallNotificationService.java` 拷贝至 /tmp，private `sendSms` + 6 个同类裸调用点，字节偏移定位 + 不等长新名 `dispatchSms`，直接驱动 `NopRefactorCli.runFull`）：**修复后 preview exit 0 / apply exit 0，7 处 sendSms→dispatchSms 全部落盘，与逐出现替换逐字节相等（EXACT=true）→ RESOLVED**；同一探针换用修复前已安装 jar（未含 sort）复跑 → **exit 2，`memberPreviewSymmetry:983` 处 `javaparser.parse-failed` 抛错**——独立复现红面，与 executor RED 证据（CONFLICT-at-:471 + parse-fail 双形态）一致。
- 结论叙事：F3 原前提（「私有成员同类裸调用点按设计保守拒绝」）被作者调查推翻——同类裸调用绑定早已存在且可见性盲、静态安全；真因是 `memberRename` declaring-file `FileRewrite` span 列表未按 startByte 升序排序（typeRename/static-import 分支均已排序，唯漏此处），降序/非单调 span 使 preview 拼接（倒序索引替换）在**新旧名不等长**时坐标错位 → preview 损坏 → fail-closed 假 CONFLICT / parse-fail。F3 按改题结论关闭：一行升序 sort + 回归测试 + roadmap/doc 文案更正；**不**宣称「已增强绑定」。
- 范围核查（scoped red-line）：F3 触碰面仅 ①`JavaSymbolResolverAdapter.java`（一行 sort + 理由注释）②新 fixture 测试 `TestRenameMemberSpanOrderFixtures.java` ③`TestCliRefactorRenameEndToEnd.java`（+1 用例）④本计划 + roadmap/doc/log。worktree 中其余脏/未跟踪文件均属其它并发会话（nop-code identity、db-migration v2、nop-ib 等），已排除在 F3 提交清单外。

## Deferred But Adjudicated

### 可见性感知绑定（private-only 门）
原 F3 讨论的 private-only vs private+package-private 裁定：**消解**。现有 member face 对同类裸调用是可见性盲的且静态安全；引入可见性门反而需要索引携带 modifier 元数据（`SymbolDeclaration` 现不携带），收益为零。Deferred（无期限）：仅当未来出现「跨类 protected/package 访问的保守面增强」需求时另立 work-item，届时先补 modifier 索引元数据。

### 多 span 降序列表的其它消费方
本计划只修 declaring-file 分支；typeRename/static-import 分支已排序。实施时需 grep 确认没有第三处未排序的 `FileRewrite` 构造（起草时核查：仅上述三处构造点）。

## Review Record

### Plan 审批（双 approver，2026-12-21，coordinator 代登记）

- **f3-approval-1（approver 1，fresh session，direct child of lead）**：**APPROVE（含更正，已采纳）**。独立 /tmp 隔离 classpath 复现 + 复核根因（`JavaSymbolResolverAdapter.java:434-441` 未排序 declaringSpans）与一行升序 sort 修复（8 用例全翻绿；保护源码未触碰）。更正：(A) 机制表述——declaringSpans 为双向非单调（decl-max-first + 各 kind 升序 uses），非「天然降序」；倒序拼接仅在升序 span 下安全；(B) 红面可表现为 preview 重解析抛错（`memberPreviewSymmetry :983`），非仅 `RenameResolution.conflict`——测试应断言「非 RESOLVED / fail-closed」。建议（均采纳）：FIELD 对抗排序用例、多字节（CJK）fixture、static-importer len-diff 组合。
- **f3-approval-2（approver 2，fresh session，session-id `ec04ea57-6391-4c45-95af-6e3e80378488`）**：**APPROVE（含更正，无阻塞项）——含对改题本身的显式签核**。原「private 隐式 this 绑定增强」前提不成立；真缺陷为 `memberRename` 未排序 declaring-file span 列表（`:434-441`）。自证：private sendSms 不等长 → CONFLICT（exit 1）、等长 → RESOLVED、public 不等长同 CONFLICT；独立拼接模拟复现 preview 损坏并确认升序 sort 后 preview 与 naive replace 逐字节一致；`Fixer.java:73` sort 保证落地安全。可见性盲断言确认（`SymbolDeclaration.java:14` 无 modifiers）；无测试/消费方依赖损坏 preview 的 CONFLICT。预裁决登记：(a) CLI e2e fixture 钉多字节（CJK）内容；(b) 建议 this 限定调用变体用例；(c) 「无第三处未排序 FileRewrite」grep 会命中 `RenameResolution.java:70`（结构安全——声明先于 uses）与 `OrmSymbolResolverAdapter.java:121`（登记为已核查、deferred，F3 范围外）。

### Closure Audit（2026-12-21，f3-closure-auditor，独立会话）

**PASS**。live 仓库复审：sort 修复在源码（`JavaSymbolResolverAdapter.java` memberRename 构造 `FileRewrite` 前，含理由注释）；负例/正例测试齐全（fixture 10 用例含 3 个负例）；复跑 39/39 + 103 全绿；独立 mall 探针 red/green 双向复现；roadmap F3 已按改题更正并 tick「改题关闭，见 2661」；`docs-for-ai/03-modules/nop-refactor.md:25` 过时前提表述已更正（byte-offset 约定附注保留）；日志已登记。签名：f3-closure-auditor（direct child of lead），2026-12-21。
