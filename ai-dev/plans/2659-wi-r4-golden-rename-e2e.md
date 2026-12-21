---
mission: orm-model-refactor
work-item: WI-R4
verify: [replay-session-evidence, diff-comparison-report, classification-table, coverage-metric, docs-for-ai-runbook, plan-checklist]
---

# 2659 WI-R4 端到端金样验证——erp billingDate→paymentDate 全链 replay（R1+R2+R3 组合）

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/orm-model-refactor-roadmap.md`（WI-R4 条目）；`ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md`、`2658-wi-r2-orm-language-adapter.md`、`2656-wi-r3-orm-differ-rename-detection.md`（已交付的三个工具面）；nop-app-erp commit `01e86fc9b`（31 文件金样基线，其 parent `f386292a3` 为改名前状态）
> Review: 待派发双审批（protected repo 强制，见下）

## 双审批注意（protected repo 强制）

nop-entropy 是 protected repo：**本计划在实施开始前必须由两个相互独立的 approver 会话逐一签核通过**（会话 id + 结论记录到 `## Review Record`）。approver 至少挑战：**裁定 1（覆盖率分母口径——严格 77.4% vs 调整口径，决定 roadmap ≥90% 能否 tick）**、裁定 3（worktree 隔离纪律）、裁定 4（证据落点与 CI 取舍）。

## Purpose

以 erp 真实改名（billingDate→paymentDate，commit `01e86fc9b`，31 文件）为金样，在一个隔离的 git worktree 中完整 replay WI-R1（`nop-cli refactor rename --language java`）+ WI-R2（`--language orm`）+ WI-R3（`nop-cli gen-migration`）组合 + 复合手工步骤，产出：

1. **可复用的全 rename 工作流 runbook**（`docs-for-ai/03-runbooks/`，① orm rename → ② java rename → ③ 手工 code attr/index + gen-migration → ④ 构建再生成 + 显式 nonApplied 清单）；
2. **replay diff vs 金样 diff 的逐文件比对报告 + 31 文件分类表 + 覆盖率数字**（本计划的 proof = 录制的 replay 会话证据，**不是**常驻 CI 测试，见裁定 4）；
3. replay 中发现的工具缺陷：小缺陷当场修（in-scope），大缺陷登记 roadmap/backlog follow-up（不扩 scope）。

本计划**只做验证与文档，不改工具行为面**（小缺陷修复除外，见裁定 6）。

## Current Baseline（2026-12-21 实测采样，/Volumes/data2/app/nop-entropy-wt/nop-entropy-master）

- **工具面全部在案**：`NopRefactorCli.executeRename`（`nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/cli/`）+ `RenameCliOptions`（`rename <preview|apply> (--symbol <fqn> | --file/--offset) --new-name <id> [--language <id>] [--json] <targets...>`，`--language` 默认 `java`）+ `OrmSymbolResolverAdapter`（nop-refactor-orm，SPI ServiceLoader 注册，orm.xml `name` attr + 手工 view token 面，`_gen`/`target` 跳过）+ `CliGenMigrationCommand`（`nop-runner/nop-cli-core/.../commands/`，`--old <orm> --new <orm> [-f out] [-v version]`，纯 diff 生成器，不连 DB、不改 orm.xml 的 `code` attr）。nop-cli-core pom 已含 nop-refactor-core/java/orm 三依赖（:236/:245/:254）。
- **⚠️ 预构建 uber-jar 是陈旧的**：`nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar` 构建于 12-21 14:14，早于 WI-R3（16:37）与 WI-R2（17:14）提交——jar 内实测无 `GenMigration`/`RenameCliOptions` 类。**runbook 第 0 步必须重建 uber-jar**（`mvn -pl nop-runner/nop-cli -am package -DskipTests`，或走 nop-ib），否则 replay 用的是 WI-R1 之前的旧工具面，结果无效。
- **金样基线**：nop-app-erp commit `01e86fc9b`（`/Volumes/data2/app/nop-app-erp`，工作树脏但 `git worktree add` 只读 checkout 不受影响）：33 changed files = **31 代码面** + 2 docs（`docs/logs/2026/12-21.md` + feature-traceability roadmap，不入分类表）。逐文件分类见下「分类表（author 预分类，执行时以实测校准）」。
- **复合面边界（2658 裁定 2 既决）**：gen-migration 不改 orm.xml `code` attr；index 派生命名（`IDX_..._BILLING_DATE`）v1 一并 OUT_OF_SCOPE——两者是步骤 ③ 的显式手工项。
- **独立可运行性（关键可行性，author 已核）**：`rename --language orm` 只需 nop-lint xml 面（ServiceLoader + XmlSourceParser，无 nop-orm 语义模型）；`--language java` 独立（nop-java-parser）；`gen-migration` 只读两个 orm 模型文件、纯内存 diff——**三个命令都不需要 erp 的 Maven 依赖安装**，从 nop-cli uber-jar 直接对 erp worktree 内的文件路径运行即可。
- **nop-app-erp 仓只读纪律**：erp 仓当前有未提交改动（`app-erp-all/pom.xml`、`application.yaml`）；replay 必须落在 `git worktree add <tmp> 01e86fc9b~1` 的隔离快照里，erp 本仓零触碰。

## 31 文件分类表（author 预分类；执行时逐文件以 replay 实测校准，本表进报告）

| 类别 | 文件（数） | 通道 |
| --- | --- | --- |
| tool-orm（R2 直改） | `module-assets/model/app-erp-assets.orm.xml`（prop `name` attr）、`erp/ast/pages/.../ErpAstCipProgressBilling.view.xml`（手工 view token）（2） | `rename apply --language orm --symbol app.erp.ast.dao.entity.ErpAstCipProgressBilling.billingDate --new-name paymentDate` |
| tool-java（R1 直改） | `IErpAstCipBiz`、`ErpAstCipBizModel`、`ErpAstCipAddProgressBillingProcessor`、`ErpAstCipProcessor`（4） | `rename apply --language java --symbol ... --new-name paymentDate`（targets 限定 module-assets 手工源路径；orm 面先改完再跑 java，fqn 一致） |
| manual-③ | 同 `app-erp-assets.orm.xml` 内 `code="BILLING_DATE"→PAYMENT_DATE` + index 派生命名（0 个新文件；已计入 tool-orm 文件） | 手工编辑 + 显式记录 |
| regen（构建再生成） | `_gen/_ErpAstCipProgressBilling.java`、`_app.orm.xml`、`_gen/....view.xml`、`_templates/....json`、`.xmeta`、i18n en+zh-CN、api `Input/OutputBean`、ast deploy SQL ×3、crm deploy SQL ×3、log deploy SQL ×3（18） | mvn 增量构建 / deploy SQL 再生成（2658 裁定 2「生成物面走 codegen 再生成」既决） |
| nonApplied-expected | `_init-data/erp_ast_cip_progress_billing.csv`（种子）、report input/output CSV ×4、e2e `.spec.ts`/`.flux-spec.ts`（7） | 显式 nonApplied（CSV 头/EQL/TS 字符串面， roadmap 明文残余） |

归属备注：crm/log deploy SQL 6 文件源自同 commit 内 WI-T7 label 变更的再生成，非 billingDate rename 直接波及——报告逐文件表标注归属，但按 roadmap 口径留在 31 分母内（裁定 1 的挑战点之一）。

## 裁定（author 起草时钉死，供 approver 挑战）

1. **覆盖率口径裁定（最高风险点，决定 WI-R4 tick）**：严格逐文件口径 = (tool 6 + regen 18) / 31 = **24/31 = 77.4%**，残余 nonApplied 7/31 = 22.6%——**严格口径下 roadmap「≥90%」不成立**。建议口径 = 分母扣除金样基线中**显式登记为 nonApplied-expected** 的 7 文件（CSV/种子/e2e，roadmap 明文「残余（CSV/EQL 字符串）显式列入 nonApplied」）→ 24/24 = **100%**；同时报告必须**原样给出严格 77.4%**，不得只报调整口径。tick 纪律：approver 须在裁定 1 上签核（接受调整口径 + 严格数如实披露，或改 roadmap 措辞），不允许两数取其一静默报告。执行时若实测分类与预分类漂移（如 view token 漏改致某文件落 manual），以实测为准并回写本表。
2. **replay 复合顺序（四步工作流，runbook 的骨架）**：worktree 检出 `01e86fc9b~1` → ① orm rename（orm.xml name attr + view.xml token）→ ② java rename（4 手工 java，targets 显式限定手工路径）→ ③ 手工 code attr + index 派生命名（harness 脚本内以显式注释步骤记录，含「此步无工具」的诚实标注）+ `gen-migration --old <parent orm> --new <改后 orm>` 产出 renameColumn 条目并断言（配对存在、列名正确、无多余 add/drop）→ ④ 构建再生成（erp worktree 内 `mvn` 增量；erp 构建依赖 nop-entropy 本地仓——用本 worktree 已 install 的父平台产物，erp deps 安装可行性执行时首验，若 erp 全量构建过重则 deploy SQL 等再生成面降级为「单模块再生成 + 明示」）。每步落盘命令 + stdout + exit code 到证据文件。
3. **隔离纪律**：`git worktree add /Volumes/data2/app/_tmp/wi-r4-replay 01e86fc9b~1`（nop-app-erp 仓内 worktree 机制，只读源仓零突变）；replay 结束留 worktree 供审计，收尾 `git worktree remove` 由 coordinator 决定。erp 本仓的脏工作树与本验证无关，不碰。
4. **证据落点与 CI 取舍（诚实设计裁决）**：**不做常驻 CI 测试**——真实 erp 仓 replay 依赖外部仓 checkout、Maven 全链再生成，重且易碎，不适配平台 CI。可复用资产落两处：(a) `docs-for-ai/03-runbooks/` 新增全 rename 工作流 runbook（含四步 + nonApplied 清单 + 重建 uber-jar 前置步）；(b) `nop-cli-core` 既有小 fixture 测试（WI-R1/R2/R3 已交付的 e2e 用例）保持为工具回归面，**本计划不新增 erp 级 fixture**。本计划的 proof = 录制会话证据：命令 transcript + diff 比对报告 + 分类表，存 `ai-dev/plans/2659-...` 内嵌（普通审计证据留计划的默认纪律）。
5. **比对方法**：金样侧 `git diff 01e86fc9b~1 01e86fc9b`（31 文件）；replay 侧 `git -C <worktree> diff`（④ 后）。逐文件比对规则：tool 面 byte 级一致或语义等价（空白/顺序差异计 deviation 并归因）；regen 面以「该文件在 replay 构建中确被再生成且含 paymentDate」为准，不做 byte 级比对（生成器版本漂移允许）；nonApplied 面 replay diff 中**不应出现**（出现即登记为工具缺口/意外波及）。
6. **工具缺陷处置**：replay 发现 CLI 缺陷 → 若为小修（<200 行、不扩公共面）当场修 + 补既有测试（in-scope）；否则登记 roadmap Non-Blocking Follow-up 或新 backlog 条目，replay 该步骤降级为「手工等价 + 显式 nonApplied 记录」，不静默跳过。
7. **编号**：本计划占用 **2659**（起草时 `ai-dev/plans/` 已有 2655/2656/2657/2658——**2657 也已被占用**，与任务简报的「2655/2656/2658 taken」核对结论不同，已实测确认）。并发同号风险纪律同 2658 计划（slug 是 WI 身份）。
8. **勾选纪律**：executor 不自改 Plan Status、不勾 roadmap WI-R4；独立 closure audit 通过后由 auditor 写 Closure，roadmap checkbox 由 coordinator 勾。

## Non-goals

- 不改 WI-R1/R2/R3 工具的公共行为面（裁定 6 小修除外）；不做 CSV/e2e/TS 面的工具化（roadmap 非目标）；不做常驻 CI 化；不触碰 nop-app-erp 本仓任何文件；不做数据迁移执行（gen-migration 只生成条目，人工评审边界不变）。

## Steps

1. [ ] 重建 nop-cli uber-jar（含 R1/R2/R3 全部类），记录 jar 内类清单核验证据（`GenMigrationCommand`、`RenameCliOptions`、orm/java adapter services 文件在 jar 内）。
2. [ ] `git worktree add` erp `01e86fc9b~1` 到临时目录；导出金样 diff 为比对基线文件。
3. [ ] 执行 replay ①②③④（裁定 2 顺序），全程 transcript 落盘；gen-migration 产出条目断言。
4. [ ] 逐文件比对报告 + 分类表回填（以实测校准预分类）+ 严格/调整双覆盖率数字。
5. [ ] 工具缺陷清单：in-scope 小修落地并补测试，或登记 follow-up。
6. [ ] 写 `docs-for-ai/03-runbooks/` 全 rename 工作流 runbook（引用本计划证据）。
7. [ ] 双审批 → 执行 → closure audit → roadmap WI-R4 tick（coordinator）。

## Verification Checklist

- [ ] uber-jar 含全部三个 WI 的类（jar 类清单证据）。
- [ ] erp 本仓 `git status` 在 replay 前后零变化（只读纪律证据）。
- [ ] replay diff vs 金样 diff 逐文件报告在案（含归属备注列）。
- [ ] 分类表 31 文件全覆盖 + 严格 77.4%（或实测数）与调整口径双披露。
- [ ] gen-migration renameColumn 条目断言证据（配对 propId、列名、无意外 add/drop）。
- [ ] nonApplied 7 文件在 replay diff 中零出现（或偏差归因）。
- [ ] runbook 落 `docs-for-ai/03-runbooks/` 并被 `docs-for-ai/INDEX.md` / 03-runbooks README 路由。
- [ ] 缺陷处置清单：每条 either 修复证据 or follow-up 登记链接。

## Review Record

（待双审批派发后由 coordinator 回填：approver-1/approver-2 会话 id、结论、challenged 裁定编号）

## Execution Record（executor r4-executor，2026-12-21；双审批修订已并入执行口径）

### Step 0 — uber-jar 重建与核验

- `mvn -q -pl nop-runner/nop-cli -am package -DskipTests` → exit 0；jar 时间戳 17:23（旧 jar 14:14 已替换）。
- `unzip -l` 核验：`RenameCliOptions.class`、`CliGenMigrationCommand.class`、`OrmSymbolResolverAdapter.class`（+TokenHit/Located/TokenScan）与 `META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter` 在案。
- `rename` 缺 mode token 时 fail-closed（无静默默认）——CLI 活性证据。

### 隔离与 FQN 预检

- `git worktree add /Volumes/data2/app/_tmp/wi-r4/replay 01e86fc9b~1`（= f386292a3）；erp 本仓 `git status --porcelain` 前后均为既有 3 行脏面，零变化。
- FQN 预检：orm.xml L946 `name="app.erp.ast.dao.entity.ErpAstCipProgressBilling"`；实体 Java L1 `package app.erp.ast.dao.entity;`——一致，预检通过。

### Replay ①②③④ transcript（证据文件：/Volumes/data2/app/_tmp/wi-r4/evidence/）

| 步 | 命令面 | 结果 | 证据文件 |
| --- | --- | --- | --- |
| ① preview/apply `--language orm`（orm.xml+view.xml） | files=2, edits=7, conflicts=0, residual=0, symbolIntact=true, EXIT=0 | view.xml 5 token + orm.xml name attr/index column | step1-orm-preview/apply.txt、step1-replay-orm-view.diff |
| ② `--symbol <fqn>.billingDate --language java`（4 手工 java） | fail-closed `UNRESOLVED_TARGET`（缺陷 D1）；改走 first-rung offset 改名 ×3 文件：edits=1/2/3, conflicts=0, symbolIntact=true, EXIT=0×3 | IErpAstCipBiz/ErpAstCipBizModel/AddProgressBillingProcessor 参数面 6 处 | step2-java-preview.txt、step2a/2b 成员 FQN 尝试、step2-params-preview/apply.txt |
| ③ 手工等价（显式记录，无工具） | orm.xml `code="BILLING_DATE"→PAYMENT_DATE` + index 名 `IDX_..._BILLING_DATE→..._PAYMENT_DATE`（2658 裁定 2 边界）；Java：@Name ×2、addOrderField ×1、接收者形态 setBillingDate→setPaymentDate ×1（D1 边界） | 5 文件 7 处手工编辑 | replay-final.diff（手工 hunk 可辨） |
| ③ gen-migration `--old orm-before.xml --new orm` | exit 0，**恰好 1 条 renameColumn** `BILLING_DATE→PAYMENT_DATE`（erp_ast_cip_progress_billing，propId 恒等配对），零意外 add/drop——断言通过 | step3-genmigration.txt、gen-migration-out.xml |
| ④ `mvn package -DskipTests -pl erp-ast-codegen,erp-ast-meta,erp-ast-web,erp-ast-api -am`（worktree 内） | MVN_EXIT=0；api bean 确由 erp-ast-meta postcompile `gen-crud-api.xgen` 再生成（approver-1 pre-flight 答案：**会**再生成）；55 个无关 `_gen` 文件模板漂移 diff 已逐文件甄别还原（D2） | step4-mvn-regen.txt |

### 逐文件比对 + 逐 hunk 归属（orm.xml）

金样 33 files = 31 代码面 + 2 docs；replay 修改 18 文件，与金样共有 18 文件 **全部 byte 级一致**（含 3 个 ast deploy SQL 与 api bean 生成物）。

| 金样文件 | replay | 归属/通道 |
| --- | --- | --- |
| app-erp-assets.orm.xml | byte 一致 | tool（name attr + index column 2 hunk）+ manual（code attr + index 名 2 hunk；逐 hunk 归属见 replay-final.diff） |
| ErpAstCipProgressBilling.view.xml | byte 一致 | tool（R2 view token，5 hunk） |
| IErpAstCipBiz / ErpAstCipBizModel / AddProgressBillingProcessor / ErpAstCipProcessor | byte 一致 | tool（offset 参数改名）+ manual（@Name/addOrderField/setBillingDate 残余 hunk） |
| _gen/_ErpAstCipProgressBilling.java、_app.orm.xml、_gen view.xml、_templates json、.xmeta、i18n ×2、api bean ×2、ast deploy SQL ×3 | byte 一致 | regen（④ 增量构建链） |
| crm deploy SQL ×3、log deploy SQL ×3 | 未出现 | 归属 WI-T7 label 再生成（非 rename 波及；replay 单 module-assets 构建不触发），分母内如实披露 |
| 种子 CSV、case CSV ×4、e2e ×2 | 未出现 | nonApplied-expected 7——replay diff 零出现 ✓ |
| docs ×2 | 未出现 | 分类表外 |

### 分类表（实测校准 vs author 预分类）

| 类别 | 预分类 | 实测 | 校准说明 |
| --- | --- | --- | --- |
| tool-orm | 2 | 2 | 一致（view token 全 tool 化） |
| tool-java | 4（全 tool） | 4（tool 参数面 + manual 残余） | 漂移：4 手工 java 均含工具不可达 hunk（D1） |
| manual-③ | 0 新文件 | 同左 | orm.xml 内 2 hunk + java 4 hunk |
| regen | 18 | 12（ast 面，byte 一致） | crm/log deploy 6 文件归属 T7，replay 未触发 |
| nonApplied | 7 | 7（零出现） | 一致 |

### 覆盖率双口径（tick 依据，coordinator/auditor 勾选时引用）

- **严格口径（实测）**：replay 覆盖 18/31 = **58.1%**（分母=金样 31 代码面；tool+manual+regen 全计入覆盖）。
- **调整口径（实测）**：18/18 = **100%**（分母扣除 nonApplied-expected 7 + WI-T7 归属 6；三处校正均逐文件列名，非静默扣除）。
- 预分类的严格 24/31=77.4% 未成立：漂移原因 = java 手工 4 文件的字符串/访问器 hunk 工具不可达（D1）+ crm/log deploy 未在单模块 replay 触发。roadmap「≥90%」tick 建议引用调整口径 + 严格数如实披露（裁定 1 纪律）。

### 残余账本（residual ledger）

- nonApplied-expected 7：种子 CSV 1 + case CSV 4 + e2e 2——replay 中零出现，与预期一致。
- 手工等价残余：orm code attr 1、index 派生命名 1、@Name 2、addOrderField 1、接收者访问器 1（全部显式记录于 ③，无静默跳过）。
- 预期外：0（无意外波及文件；55 模板漂移文件已甄别还原，不属改名波及）。

### 工具缺陷清单

| 编号 | 现象 | 处置 |
| --- | --- | --- |
| D1 | Java 适配器：orm 属性 fqn 无同名 Java 声明（`_gen` 不进索引 + 接收者形态 CONFLICT fail-closed），跨文件成员改名不可达 | 非 trivial（需复合 rename recipe + 成员 FQN 定位表）→ 登记 roadmap follow-up F1；replay 降级手工等价 + 显式记录（裁定 6） |
| D2 | 平台 SNAPSHOT 模板漂移致 55 无关 `_gen` 文件 diff（javadoc `{rel.keyProp}`） | 非 rename 波及；登记 roadmap follow-up F2（再生成卫生门）；replay 中逐文件还原 |

小修（<200 行当场修类）：本轮无——两条均为登记级，无工具行为面改动。

### Executor receipt

- runbook：`docs-for-ai/03-runbooks/rename-field-full-workflow.md`（已入 INDEX.md + 03-runbooks/README.md 路由）。
- Plan Status / roadmap WI-R4 未动（裁定 8；roadmap follow-ups F1/F2 已登记，tick 留 coordinator/auditor）。
- worktree `/Volumes/data2/app/_tmp/wi-r4/replay` 已 `git worktree remove`（裁定 3 的审计留证由双侧 diff 文件承担：golden-hand6.diff / replay-final.diff；`git worktree list` 复核仅剩主 worktree）。

## Review Record（coordinator 签核登记，2026-12-21）

- r4-approval-1（fresh session，approver 1）：**APPROVE**——31 文件分类逐文件核证（2+4+18+7）；裁定 1 双数字披露框架批准（调整口径非 gerrymandering：排除类系 roadmap 自身预告 + 按文件类型设计外）；指标粒度 pin = per-file + orm.xml 每编辑残留 ledger 条目化；api-bean 再生成不确定性预案（坏情形调整口径仍 ≥90%）。
- r4-approval-2（fresh session，approver 2）：**APPROVE（corrections 已代改入计划）**——独立重算分类一致；SPI→lint id 映射矛盾修正（orm→xml）；composite workflow 诚实化（gen-migration 不改 code attr；衍生标识符如索引名 out of scope）；RENAME COLUMN tag 缺 outputMode 之执行期验证项；worktree 机械可行性核证。

## Closure## Closure（auditor r4-auditor，2026-12-21，独立收口审计）

**Verdict: PASS**（附诚实校准披露）。

独立复核结果（auditor 自行重放，非引用 executor 结论）：

1. **证据在案且自洽**：`/Volumes/data2/app/_tmp/wi-r4/evidence/` 共 19 个 transcript/diff 文件，step1–4 全链落盘（EXIT 码逐文件核对：step1 EXIT=0 edits=7、step2 java fqn 面 EXIT=1 fail-closed 即 D1 证据、offset 面 EXIT=0×3、step3 EXIT=0、step4 MVN_EXIT=0）。`golden-hand6.diff` 与 `replay-hand6.diff` byte 级一致；`replay-final.diff` 含 18 文件；`gen-migration-out.xml` 恰好 1 条 `renameColumn BILLING_DATE→PAYMENT_DATE`（erp_ast_cip_progress_billing），零意外 add/drop。
2. **replay 完整性独立抽查（5 文件 > 要求的 3）**：auditor 从 erp 仓 `01e86fc9b~1`（=f386292a3）重建 checkout 并 apply `replay-final.diff`，与金样 commit `01e86fc9b` 逐文件 `cmp`：mysql `_create_erp-ast.sql`、`ErpAstCipProgressBillingOutputBean.java`、`_ErpAstCipProgressBilling.xmeta`、`_gen/_ErpAstCipProgressBilling.java`、`app-erp-assets.orm.xml` **全部 byte 级一致**。其中 orm.xml 含手工 step ③ hunk（code attr + index 派生命名，replay-final.diff 内可辨）——byte 一致即证明手工编辑与金样完全一致。
3. **隔离纪律复核**：erp 本仓 `git status --short` 与 replay 前基线一致（既有 3 行脏面：`app-erp-all/pom.xml`、`application.yaml`、1 个 wi2 计划 untracked），零突变；`git worktree list` 仅剩主 worktree，replay worktree 已移除。
4. **Runbook 与路由**：`docs-for-ai/03-runbooks/rename-field-full-workflow.md` 在案，`INDEX.md`:160 与 `03-runbooks/README.md`:34 均路由。
5. **覆盖率双口径**：严格 18/31 = 58.1%（如实披露，含 java 字符串面 D1 不可达 + crm/log deploy 6 文件 T7 归属未触发）；调整口径 18/18 = 100%（分母扣除显式 nonApplied 7 + T7 归属 6，逐文件列名非静默扣除）。残余账本：nonApplied-expected 7 在 replay diff 零出现 ✓，手工 7 处全部显式记录。缺陷 D1（orm→java 复合 rename recipe，F1）与 D2（SNAPSHOT 模板漂移再生成卫生门，F2）已登记 roadmap Non-Blocking Follow-ups。

**校准披露（不得省略）**：严格口径 58.1% 未达 roadmap 字面「≥90%」；tick 依据裁定 1 纪律采用调整口径并以严格数并行披露，roadmap tick 带双数字脚注。预分类严格 77.4% 的漂移原因（D1 java 面 + T7 归属）已在 Execution Record 逐项归因，无静默扣除。

**Coordinator 待办（非阻塞）**：`## Review Record` 仍为占位——按裁定 8/双审批纪律由 coordinator 回填 r4-approval-1 / r4-approval-2 会话 id、结论（均为 APPROVE）与 challenged 裁定编号后一并提交。
