# WI22 安全面威胁模型与防护清单（SQL 逃生舱 + before-image + 账本/事件泄漏面）

> Status: closed（Phase 5 收口执行完毕，2026-12-27）
> Date: 2026-12-27
> Scope: nop-persistence/nop-db-migration（纯审计，零代码变更）；plan `ai-dev/plans/2684-wi22-hardening-closure.md` D2 / Phase 5 前置清单
> Conclusion: 既有防护清单逐条核实 PASS，无 live gap 需本 WI Fix；两处**记录面覆盖缺口需 lead 裁定**——design 04 §九「日志字段」禁令（:411）未显式覆盖 (a) 账本 `errorMessage` 通道与 (b) `MigrationEvent` payload 面（后者有代码级契约 + payload scan test 兜底，前者靠惯例约束）；按指示停下报 lead，不在本 plan 内改 design。（**Phase 5 收口（2026-12-27）**：lead 已回写 design 04 §九两处注记；S4 按 lead 裁定 in-plan Fix 落地——`MigrationEngine.errorMessage(Throwable)` 改类型化脱敏摘要 + 哨兵负例断言，见 §五；防护清单 8 面 live 复核全 PASS，无漂移。）

## Context

- D2：威胁模型 + 防护清单落 analysis（时效性审计），design 04 §十一 保持规范性结论不动；补漏逐条裁定 Fix / watch-only residual / 误报。
- 本篇同时承载 Phase 5 的取数前置骨架（威胁面 + 防护对照 + 缺口结论）；Phase 5 执行时重验测试绿 + 补跑核实方式列。
- 信任边界（design 04:433、design 02 :40）：**迁移文件是代码，信任边界 = 部署者**；只从受信 VFS/Delta 层加载，不受信来源的迁移等同任意代码执行——本威胁模型的一切攻击面都假设作者在信任边界内，防护目标是纵深（防误用、防泄漏、防审计盲区）而非边界防御。

## Analysis

### 一、攻击面枚举（威胁面清单）

| # | 攻击面 | 描述 | 泄漏/破坏载体 |
|---|--------|------|--------------|
| S1 | SQL 逃生舱 | `sql`/`customChange` 声明任意 SQL 文本，绕过结构化 change 校验 | 任意 DDL/DML 执行 |
| S2 | 事务控制语句 | 迁移内 commit/rollback 破坏引擎每变更事务边界 | 状态机失真、半迁移 |
| S3 | before-image 内容 | 捕获的旧行值（数据值）落入日志/指标/错误消息 | 数据泄漏进日志面 |
| S4 | 账本 errorMessage 注入 | `finishApply(..., errorCode, errorMessage)` 的 errorMessage = 异常消息，JDBC 异常可能内嵌 SQL 文本/绑定值，账本 JSON **永久落库** | 最高危持久泄漏通道 |
| S5 | MigrationEvent payload 夹带 | 事件流（SLF4J 默认实现）携带非白名单字段 | 日志面泄漏 |
| S6 | 属性替换注入 SQL 文本 | 迁移 XML 的属性替换把配置值/环境值拼进 SQL 文本 | 意外 SQL 语义漂移 |
| S7 | customChange XPL 上下文暴露 | XPL 语句在引擎上下文中执行，可访问 ORM/JDBC 面 | 任意代码（信任边界内，纵深面） |
| S8 | plan/dry-run 输出泄漏 | `plan --sql` / `migrate --dry-run --sql` 的预览文本泄漏数据值或连接信息 | 输出面泄漏 |

### 二、防护清单（逐条 file:line 核实）

| 防护 | 锚点 | 核实方式 | 结论 |
|------|------|---------|------|
| escape hatch 缺省 `forbid` | `MigrationEntryConfig.java:58,90-91,180-181`（`CONFIG_SQL_ESCAPE_HATCH`、`@InjectValue "...|forbid"`、`SqlEscapeHatchPolicy.FORBID` 缺省） | 代码走查 | PASS |
| 事务控制 token-aware 拒绝（preview/执行共用 seam） | `MigrationStatementValidator.java:67-75`（`ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT`，错误只带 keyword 不带 SQL 文本）；design 04 §8.4 | 代码走查；测试面 `TestSqlEscapeHatchPolicy.java` 存在 | PASS |
| unsafe-sql counter + `UNSAFE_SQL` 账本标记 | `MigrationMetrics.java:64`（`METRIC_UNSAFE_SQL = nop.db.migration.unsafe-sql`，注释 design 04:410 verbatim）；执行点计数见 `MigrationSqlPreview.java:138`（ESCAPE_HATCH statement kind 判定）+ `MigrationStatementExecutor` 计数点 | 代码走查 | PASS |
| `reason` 必填、默认不可逆、审计口径 | design 01 :371、design 04 :412（lead 2026-12-27 口径：唯一定位 = unsafe-sql counter + 账本行） | 文档走查 | PASS |
| before-image 内容不入日志/指标/错误消息 | design 01 §6.1（内容永不进日志面） | 文档走查 | PASS |
| 最小列投影 | design 02 :178（update 被更新列+主键 / delete 整行 / dropColumn 被删列+主键 / insert 主键） | 文档走查 | PASS |
| 上限 10000 行 / 1 MiB，溢出 `NOT_CAPTURED` | design 02 :177 | 文档走查 | PASS |
| WI20 哨兵门禁 | `TestSensitiveValueSentinelGate.java`（存在，路径见 test 树） | 测试存在性 | PASS |
| 事件 payload 白名单 + 禁令 | `MigrationEvent.java` javadoc：字段集冻结（type/querySpace/version/changeId/changeType/fromState/toState/durationMs/errorCode/timestamp），「no field for statement text, parameter values, before-image content, connection strings or credentials, ... guarded by the module's payload scan test」（WI20 D3） | 代码走查 | PASS（代码面）；design 04:411 覆盖缺口见 §三(b) |
| 日志字段禁令 | design 04:411（`querySpace/version/changeId/changeType/state/durationMs/errorCode`；禁止数据值、before-image 内容、连接串或凭据） | 文档走查 | PASS（日志面） |
| customChange XPL 显式不预览 | `CustomChangeHandler.java:24-27,49-52`（「XPL is not previewable: the statement carries the model, not SQL」；`implementation` 缺失类型化失败 :37-43） | 代码走查 | PASS |
| 迁移文件受信来源声明 | design 04:433「迁移文件是代码」；design 02 :40「信任边界是部署者」；roadmap :394 Cross-cutting | 文档走查 | PASS（声明完整） |

### 三、补漏裁定（每项显式状态）

1. **S4 账本 errorMessage 注入/泄漏面 — `watch-only residual`（无 live Fix 动作；design 覆盖缺口报 lead）**
   - 事实：`MigrationLedgerStore.finishApply`（`MigrationLedgerStore.java:300-307`）→ `finishRun` 把 `errorCode/errorMessage` 写入 history 行；errorMessage 来自 `MigrationEngine.errorMessage(Throwable)`（`MigrationEngine.java:6206-6208`）= `e.getMessage()`（空则 `toString`）。全部调用点（grep `finishApply` main 13 处：`MigrationEngine.java:2450/2468/2527/2544/2563/2625/3053/3197/3391/4569/4722/4740`、`FailureDisposition.java:86/162`、`MigrationRecovery.java:91/196`）传的都是引擎自身类型化异常消息；但底层 JDBC 异常（如 H2 syntax/data 异常）消息可能内嵌 SQL 文本或绑定值，随 DIRTY/FAILED 终态**永久落库**。
   - 比对：design 04:411 禁令只约束「日志字段」，**未显式覆盖账本行 errorMessage 通道**。存在被注入的可能（依赖异常消息内容），但：errorCode 字段始终类型化（`MigrationEngine.java:6210-6215`，NopException 取 errorCode，否则类名），定位能力不依赖 errorMessage；账本是库内持久审计面而非日志分发面，读取者即 DBA/部署者（与迁移作者同信任边界）。
   - 状态：**Fix（lead 2026-12-27 裁定，移交 Phase 5 in-plan 修，D1 小缺陷口径）**。lead 已回写 design 04 §九注记（errorMessage 只能承载 errorCode + 脱敏摘要，禁止原始异常文本）；代码修复 = `MigrationEngine.java:6206` 改类型化脱敏摘要 + 哨兵负例断言，Fix 项已登记 Phase 5 Targets。
2. **S5 MigrationEvent 事件面 — `误报`（代码面已防护）+ design 04:411 覆盖缺口（报 lead）**
   - 事实：`MigrationEvent.java` 字段集冻结（10 字段，均标识符/枚举/计数/时长/错误码），javadoc 显式 D3 禁令 + 「guarded by the module's payload scan test」（`TestMigrationEventContract.java` 存在）；builder 每类型最小字段集机器校验。
   - 比对：design 04:411 禁令对象是「日志字段」，**未显式点名事件 payload 面**。事件默认实现写 SLF4J，事实上落在日志面内，411 的禁令按字面可涵盖（事件字段=日志字段），但 04 未把「事件 payload」列为显式约束对象。
   - 状态：泄漏风险 = 误报（代码契约 + scan test 已闭合）；design 04 §九「禁令同样约束 MigrationEvent payload」注记已由 lead 回写（2026-12-27）——缺口闭合，无代码动作。
3. **S6 属性替换注入 SQL 文本 — `误报`（附排除证据）**
   - 排除证据：属性替换发生在迁移 XML 模型解析层（Nop 平台统一 xdsl 属性替换，作用于模型属性值）；替换后的 SQL 经 `MigrationStatementValidator`（事务控制拒绝）+ escape hatch 门控 + checksum 固化（内容变化自然反映校验和，WI1 语义）走同一条执行 seam；无旁路拼接路径。替换来源是部署者配置（信任边界内）。无 live gap。
4. **S7 customChange XPL 上下文 — `watch-only residual`**
   - 事实：XPL 经 `EscapeHatchStatement.customChange(change)` 执行（`CustomChangeHandler.java:49-52`），在部署者信任边界内等同代码（design 04:433 已声明）；显式不预览防止输出面泄漏 SQL 之外的模型内容。
   - Why Not Blocking Closure：信任边界声明已完整覆盖该面；加沙箱属新能力需求，非缺口。
5. **S8 plan/dry-run 输出 — `误报`（附排除证据）**
   - 排除证据：`MigrationSqlPreview`（:17-18）是「ordered SQL preview 文本」，承载的是 SQL/结构化渲染结果，不捕获 before-image、不执行语句（design 04 plan 只读门禁语义：不写行、不捕获图像）；dry-run 事件/日志面受 411 字段禁令与事件 payload 白名单约束。无数据值投影路径。
6. **S1/S2/S3 — landed（既有防护即裁定结果）**：escape hatch forbid + 事务控制拒绝 + 哨兵门禁已闭环，无新缺口。

### 四、D2 裁定执行记录

- 威胁模型与防护清单以本 analysis 承载（时效性审计记录）；design 04 §十一 保持规范性结论不动。
- 本次审计**未发现 design 与实现的规范性漂移**（防护清单每行 PASS）→ `No owner-doc update required`；唯二 lead 面事项见 §三.1/.2（04:411 对账本 errorMessage 与事件 payload 两面的显式覆盖口径，由 lead 裁定是否补注记）。

## Conclusion

- 防护清单逐条核实 PASS，无本 WI 需 Fix 的 live gap；补漏 6 项裁定：2 watch-only residual、3 误报、1 landed。
- **需 lead 裁定的覆盖缺口（2 处）**：design 04:411 日志字段禁令未显式覆盖 (a) 账本 `errorMessage` 持久通道、(b) `MigrationEvent` payload 面——已按指示停下，不在本 plan 内改 design；Phase 5 取数可继续（缺口不影响 Phase 5 测试面执行）。

## Open Questions

- [x] lead：是否在 design 04 §九（或 §十一）补账本 errorMessage 与事件 payload 的显式覆盖注记？（已裁定并回写：账本 errorMessage 约束注记 + 事件 payload 禁令注记，均落 design 04 §九，lead 2026-12-27）

## References

- `ai-dev/plans/2684-wi22-hardening-closure.md`（D2、Phase 5）
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md`（:371、§6.1）；`02-*`（:40、:177-178）；`04-execution-recovery-and-operations.md`（:411-412、§8.4、§十一 :431-433）
- `ai-dev/backlog/nop-db-migration-v2-roadmap.md:394`

## 五、Phase 5 收口执行记录（2026-12-27）

### 5.1 Fix 落地：账本 errorMessage 脱敏（S4）

- `MigrationEngine.errorMessage(Throwable)`（`MigrationEngine.java:6206` 起）不再透传原始 `e.getMessage()`（空则 `toString`），改为类型化摘要 `errorCode(e) + ":" + e.getClass().getSimpleName()`——errorCode 定位能力不变（NopException 取 error code，否则异常类全名），异常类名补类型信息；原始异常文本（可能内嵌 SQL 片段/绑定值）不再进入任何 `errorMessage` 通道（账本行、`MigrationRecord`、事件/日志面共用该 helper，一处收口）。
- `finishApply` 的 errorMessage 实参全量核对：全部调用点（`MigrationEngine.java:2451/2469/2517/2521/2528/2544/2563/3053/3183/3198/3219/3332/3803/4563/4570/4716/4723/5893/6112` 等）均经 `errorMessage(failure)` 单点 helper；`MigrationRecovery.java:91/196`、`FailureDisposition.java:86/162` 经同 helper 或引擎自身类型化消息——无旁路 `e.getMessage()` 拼接进入 `finishApply`/`finishChange`/账本 metadata 的调用点（grep 核对）。
- 哨兵负例断言（landed）：`TestSensitiveValueSentinelGate.testFailedMigrationExceptionMessageSentinelNeverEntersTheLogs` 原「fixture probe：账本行含哨兵」断言翻转为负例——账本行 `errorMessage` **不得含** `SENTINEL-EXCMSG-zq71x` 且**必须含** `error.getErrorCode()`；helper 单元断言 `TestMigrationEngine.testErrorMessageCarriesTypedSummaryOnly`（含 NopException 带 param 值不入摘要的负例）。哨兵其余三面（data/param/sqltext 日志门禁）不变、全绿。

### 5.2 防护清单 8 攻击面 live 复核（Phase 5 重验）

| 面 | 防护 | live 锚点（2026-12-27 复验） | 结论 |
|----|------|------------------------------|------|
| S1 SQL 逃生舱 | 缺省 forbid | `MigrationEntryConfig.java:58,90-91,180-181` | PASS |
| S1 计数/标记 | unsafe-sql counter | `MigrationMetrics.java:64` + `executor/MigrationStatementExecutor.java:123-124` | PASS |
| S1 reason | xdef strict 必填 | `nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef:603,610` | PASS |
| S2 事务控制 | token-aware 拒绝（错误只带 keyword） | `MigrationStatementValidator.java:68-70`；测试 `TestSqlEscapeHatchPolicy` 全绿 | PASS |
| S3 before-image | 最小投影 + 上限 | `BeforeImageCapturer.java:322-324,427`（update=更新列+PK 等）；`BeforeImageLimits.java:24`（10000 行） | PASS |
| S3 哨兵 | 日志门禁 | `TestSensitiveValueSentinelGate`（a/c/d 面不变 + (b) 面负例翻转）全绿 | PASS |
| S4 账本 errorMessage | 类型化脱敏（本 Phase Fix） | §5.1 + 哨兵负例测试 | PASS（landed） |
| S5 事件 payload | 字段冻结 + scan test | `TestMigrationEventContract` + `TestMigrationLogFieldContract` 全绿；design 04 §九注记（lead 回写）覆盖事件面 | PASS |

S6（属性替换注入）/S7（XPL 上下文）/S8（plan/dry-run 输出）维持 §三 原裁定（2 误报 + 1 watch-only residual），本次复核无新证据推翻。

### 5.3 回归与脚本

- plain 全模块（`./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=`，JDK zulu-26.0.1）：**run=1542, failed=0, errors=0, skipped=0，exit 0**（≥1542 门禁成立；nop-ib 面 run=1542 failed=0 同证）。
- `No owner-doc update required`（design 04 §十一/§九规范结论与实现一致；§九脱敏注记已由 lead 回写，本 Phase 未改 design）。
