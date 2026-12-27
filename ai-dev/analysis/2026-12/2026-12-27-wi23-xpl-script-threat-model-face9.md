# WI23 第 9 攻击面：xpl `<script>` 变更执行（威胁模型补面 + 防护清单）

> Status: closed（WI23 Phase 3 补面落地，2026-12-27）
> Date: 2026-12-27
> Scope: nop-persistence/nop-db-migration（WI23 `<script>` 变更类型的执行/回滚/dry-run 面）；前篇 `2026-12-27-wi22-security-threat-model-audit.md`（8 面，Status: closed）
> Conclusion: xpl script 执行面（bean/IO 调用爆炸半径、isDryRun 只读契约残余风险、compensate 作者契约）在既有信任边界与 WI20 哨兵/账本 guard 防护下**无 live code gap**；防护对照 6 项全 PASS，残余风险 2 项 watch-only（作者误声明 dryRun=execute 只读、compensate 语义错误），由 xdef 注记 + 威胁模型披露承载。

## Context

- WI23 为迁移 DSL 新增一等 `<script>` 变更（xpl body + 可选 `<compensate>` + `dryRun="skip|execute"`）。plan `ai-dev/plans/2685-wi23-xpl-script-change.md` Goal 5 要求威胁模型补第 9 攻击面。
- 报告载体选择：**新篇**而非向前篇追加节。理由：前篇 Status: closed（WI22 收口终态，analysis guide Status 枚举不含 reopened 语义），且本面是 WI23 新变更类型引入的新面、非前篇审计的漂移复核；两篇以 References 互链。
- 信任边界（承前篇）：迁移文件是代码（design 04:433），信任边界 = 部署者。本面所有攻击假设作者在边界内；防护目标是纵深而非边界防御。

## Analysis

### 一、第 9 攻击面枚举：xpl script 执行

| 子面 | 描述 | 泄漏/破坏载体 | 爆炸半径对比 |
|------|------|--------------|------------|
| S9a | script body 可调用任意 bean（`@Inject` bean 容器全量可见）与 IO（文件/网络） | 任意代码执行效果 | **高于 S1（SQL 逃生舱）**：sql 面限于 JDBC 文本，script 面越出数据库边界 |
| S9b | `dryRun="execute"` 只读是**作者契约**，引擎不可验证（body 可写库/写文件） | dry-run「零写入」不变量的唯一显式 carve-out（design 04:398）被作者误声明击穿 | dry-run 报告失真：plan 声称只读、实际有副作用 |
| S9c | `<compensate>` 正确性是作者契约：补偿体语义错误（漏补/错补/过补） | 回滚后状态与正向执行前不一致 | 结构可逆类有 before-image 证据，script 声明可逆类**无内容级证据**（账本只有执行事实） |
| S9d | body 文本进 plan JSON（D5 全文口径） | 输出面泄漏：body 内嵌的敏感字面量随 plan 输出进入终端/CI 日志 | 新增于 Phase 3（此前 customChange 不预览，无此通道） |

### 二、防护清单（逐条 file:line 核实，2026-12-27 live 代码）

| # | 防护 | 锚点 | 结论 |
|---|------|------|------|
| 1 | **同作者信任级别**：script 与 sql/customChange 逃生舱同一信任模型，不做沙箱（Non-Goal，plan Deferred 显式裁定）；爆炸半径差异由本面文档承载 | plan 2685 Non-Goals；design 04:433 | PASS（声明完整） |
| 2 | **dry-run 门控**：`dryRun` 枚举缺省 SKIP（极性安全缺省）；dry-run + SKIP 引擎与 executor 双 seam 不执行 | `ScriptDryRun.effective`（`io/nop/db/migration/ScriptDryRun.java`）；`MigrationEngine.dryRunMigration` SKIP 分支；`MigrationStatementExecutor.executeEscapeHatch` SCRIPT 分支（dryRun && SKIP → return） | PASS |
| 3 | **账本 guard 防双重补偿**：compensate 复用逆序回滚机制，`existsChange(ROLLBACK, SUCCEEDED)` 跳过 + `markCompensated`；双定义（inline compensate + 配对 rollback 反向 script）planner 类型化拒绝 | `MigrationEngine.executeRollbackTarget`；`MigrationChangePlanner.plan` D6 校验（`ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE`） | PASS |
| 4 | **WI20 哨兵纪律不因新通道失效**：script 失败哨兵负例（账本/日志不含 body 文本）；事件载荷 changeType=script 复用既有 14 事件清单，零新增字段 | `TestScriptExecution#testScriptFailureSentinelNeverEntersTheLogs`；`TestMigrationEventContract` 8 用例 | PASS |
| 5 | **xdef 作者契约注记三条**：dryRun=execute 只读 carve-out / compensate 正确性 / 双定义禁令 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`（`<script xdef:name="ScriptChange">` 注释节，:700 一带） | PASS |
| 6 | **plan 输出面泄漏防护（S9d）**：body 全文仅进 plan/dry-run JSON 与 `--sql` 文本预览（部署者显式请求的报告通道）；不进账本行（账本只写 changeId/changeType/state）、不进事件载荷、不进错误消息 | `MigrationPreviewStatement`（payload=body 全文，D5）；账本写面 `MigrationEngine` 落账路径 | PASS（残余见 watch-only 2） |

### 三、残余风险裁定

1. **S9b 作者误声明 dryRun=execute 只读 — `watch-only residual`**：引擎对 body 是否只读不可静态判定（与 xpl 沙箱化同根，plan Non-Goal 裁定不做沙箱）。缓解已齐：缺省 SKIP（安全缺省）+ xdef 注记 + design 04:398 残余风险披露 + dry-run 零账本写入（副作用即使发生也不落账本，只影响被迁移库本身——该库的写入者就是同一部署者信任边界）。重启判据：出现不可信迁移来源（市场分发迁移包）→ 立即触发 plan 2685 Deferred 的沙箱评估。
2. **S9c compensate 语义错误 — `watch-only residual`**：账本可证明「补偿执行过」（inv: 行 + COMPENSATED 标记），不能证明「补偿补对了」（无内容级证据；结构可逆类的 before-image 是唯一内容证据面，script 类显式不捕获）。缓解：M4(b) 失败路径 DIRTY 交 repair（design 04:139 规则）+ 账本 guard 防重入。属作者契约边界，与 S9b 同判据收口。
3. **S9a — 误报为新增缺口**：bean/IO 可达性在 customChange（S7）已存在，script 只是新增语法面；信任边界声明与纵深防护（哨兵/账本）不变，无 live gap。
4. **S9d — 误报为泄漏缺口**：plan 输出是部署者显式请求的报告通道（与 `--sql` 同级）；哨兵测试证明失败路径不外溢 body；watch-only 仅在「plan 输出被自动转发到低权限日志聚合」的部署形态下成立，该形态属部署者配置责任。

## Conclusion

- 第 9 攻击面（S9a-S9d）防护对照 6 项全 PASS，**零 live code gap**，本 Phase 只补文档面（本篇 + xdef 注记 + owner doc）。
- 残余 2 项 watch-only（S9b/S9c），均为作者契约边界，收口判据已登记（不可信迁移来源 → 沙箱 plan）。
- 被否决方案：向前篇 WI22 报告追加节（理由见 Context——closed 终态不重开）；引擎级 isDryRun 只读静态验证（属 xpl 沙箱化，plan Non-Goal 显式不做）。
- 后续工作：无新 plan；Watch 项由本篇 Status 承载。

## Open Questions

- 无（沙箱化触发判据见 plan 2685 Deferred But Adjudicated）。

## References

- 前篇（8 面）：`ai-dev/analysis/2026-12/2026-12-27-wi22-security-threat-model-audit.md`
- plan：`ai-dev/plans/2685-wi23-xpl-script-change.md`（D3/D4/D5/D8、Non-Goals、Deferred）
- design：`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` :398（carve-out）、:411（日志/事件/账本脱敏禁令）、:433（迁移文件是代码）
- owner doc：`docs-for-ai/03-modules/nop-db-migration.md`（script 变更节）
