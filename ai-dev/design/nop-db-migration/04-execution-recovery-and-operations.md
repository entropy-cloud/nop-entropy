# nop-db-migration 执行、恢复与运维

**范围**：幂等与重放、检查点协议、崩溃恢复、补偿与回滚、validate/repair/baseline/out-of-order、CLI/启动/API、可观测性、三路径共存、安全
**状态**：active（目标架构）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。
> 架构上下文见 [01-architecture-baseline.md](01-architecture-baseline.md)。

---

## 一、设计结论

1. **幂等分四层**：命令级、迁移级、变更级、效果级。任何一层都不靠“再跑一遍应该没事”的假设。
2. **重放安全由变更类型声明**，失败后由决策表决定“可继续 / 必须补偿 / 必须人工”，不存在 blind replay。
3. **检查点先写意图、后执行、再写结果**；非事务 DDL 下崩溃留下的 `RUNNING` 行是显式的待修状态。
4. **补偿只作用于失败迁移的成功前缀**，永不跨迁移；补偿失败即进入待修。
5. **回滚是独立命令**，有独立尝试记录、预览、可重入，失败不掩盖。
6. **修库操作全部显式**：`repair` 的每个子动作都可审计，没有“自动猜”。
7. **三路径共存必须显式裁定**，默认不允许两个 schema 变更器同时启用。
8. **主库与子图**：所有命令在 `ReadWriteHint.runWithPrimary` 内执行；每个 querySpace 使用独立的渲染器、账本、执行器与锁子图，不共享带方言状态的单例。
9. **恢复优势的边界**：对可守卫的结构变更，引擎能自动判定并续跑；对无守卫的数据/SQL 变更，引擎保证“不盲重放、状态可见、可补偿或显式待修”，不承诺自动恢复。

## 二、幂等模型

| 层级 | 保证 | 机制 |
|---|---|---|
| **命令级** | 同一迁移集重复 `migrate` 是 no-op | 迁移级状态过滤；计划为空则不执行 |
| **迁移级** | 已 `SUCCEEDED` 的版本不再执行 | 账本 `state=SUCCEEDED`；可重复迁移按校验和重跑；回滚后状态为 `ROLLED_BACK` 才可重跑 |
| **变更级** | 同一正向尝试内已成功的变更不重复执行 | `(version, apply_attempt, change_id)` 唯一行 + 状态判定 |
| **效果级** | 效果已存在时不重复执行 | 守卫派生（§三）；结果记为 `ALREADY_SATISFIED` |

四层缺一不可：只有迁移级会重放半完成的迁移；只有变更级会在手工改库后制造重复对象；只有效果级无法区分“已满足”与“结构漂移”。

## 三、重放分类与守卫

每个 `IMigrationChangeHandler` 必须声明：

| 声明 | 取值 | 用途 |
|---|---|---|
| `replayClass` | `REPLAY_SAFE` / `GUARDED` / `TRANSACTIONAL_ONLY` / `NON_REPLAYABLE` / `MANUAL` | 失败后能否自动继续 |
| `guard` | 由变更类型派生的效果判定 | 判断已满足/未满足/冲突/未知 |
| `atomicity` | `SINGLE_STATEMENT` / `MULTI_STATEMENT` | 崩溃后是否可能半完成 |
| `reversibility` | `EXACT` / `CONDITIONAL` / `LOSSY` / `IMPOSSIBLE` | 补偿与回滚能力 |

### 3.1 守卫结果

| 结果 | 含义 | 处置 |
|---|---|---|
| `UNSATISFIED` | 效果不存在 | 正常执行 |
| `SATISFIED` | 效果已存在且可确认等价 | 记 `ALREADY_SATISFIED`，跳过 |
| `CONFLICT` | 对象存在但不等价，或状态互相矛盾 | 失败，报出期望与实际；交给 `repair` |
| `UNKNOWN` | 无法判定 | 按“不可重放”处理，除非在事务内 |

守卫只通过 `IJdbcTemplate.exists*` 与核心守卫求值器求值。**缺省存在性守卫 = CONFLICT，而不是 SATISFIED**：对象已存在但引擎无法证明结构等价时，必须让人裁定，不能假设“应该是好的”。

- 缺省求值器只使用所有入口都能获得的元数据：存在性 + `IDataSetMeta` / `IDataFieldMeta` 的字段名与 `StdSqlType`。该接口**不含 nullable、precision/scale、default、comment、主键标记**，所以列等价最多只能证明“同名同类型”，其余一律保守判 CONFLICT。
- 更丰富的元数据由 `ISchemaMetaProvider`（可选，CLI/dbtool 层注入）提供；它**只用于诊断输出、显式 `rollback` 与 `repair --compensate`，不改变自动状态迁移**。
- 因此所有入口共享同一套自动决策；CLI 只是能给出更详细的冲突证据。三入口同源的是执行语义，不是诊断信息的丰富度。

### 3.2 各类变更的守卫

| 变更 | 守卫 |
|---|---|
| `createTable` | 不存在 → UNSATISFIED；存在 → 缺省只能比较表与列名/类型：一致 → SATISFIED（约束/索引差异不可证），不一致 → CONFLICT |
| `dropTable` | 不存在 → SATISFIED（已删除）；存在 → UNSATISFIED |
| `addColumn` | 列不存在 → UNSATISFIED；存在 → 保守判 CONFLICT（缺省元数据无法证明 nullable/default 等价） |
| `dropColumn` | 列不存在 → SATISFIED；存在 → UNSATISFIED |
| `createIndex` / `createView` | 不存在 → UNSATISFIED；存在 → CONFLICT（缺省没有定义元数据可比较） |
| `dropIndex` / `dropView` | 不存在 → SATISFIED |
| `renameTable` / `renameColumn` | 旧不存在且新存在 → SATISFIED；旧存在且新不存在 → UNSATISFIED；两者都在或都不在 → CONFLICT |
| `alterColumn` | 无可靠守卫 → `TRANSACTIONAL_ONLY` |
| 数据变更 / `eql` | 无守卫 → `NON_REPLAYABLE`；有 before-image 时才可补偿 |
| `sql` / `customChange` | `MANUAL` |

## 四、检查点协议

### 4.1 支持 DDL 事务的方言

`supportDdlTransaction=true`：

1. 开启迁移单元事务（`REQUIRES_NEW`），并确认拿到的是已打开的事务；锁获取、账本引导、单元前的读取/校验/计划与种子行都在单元之外的独立挂起作用域内完成。
2. 单元范围从 `beginApply`（`PENDING`/可重复 `SUCCEEDED` → `RUNNING`）到终态 `finishApply`。变更执行与账本写入在同一事务内：`RUNNING` → 执行 → `SUCCEEDED` 都随事务提交或回滚。
3. 失败：任何 `Throwable`（含 `notRollback` 的 `NopException` 与 `Error`）都必须使事务回滚，不依赖“异常缺省恰好会回滚”；失败必须在单元内抛出，不在单元内决定是否继续下一条。
4. 回滚后 history 回到单元前状态（通常 `PENDING`）：另起 `REQUIRES_NEW` 单元写 `FAILED` 摘要（`beginApply` + `finishApply(FAILED)`）。`beginApply` 之前失败保持 `PENDING`；可重复迁移此前已 `SUCCEEDED` 时恢复 `SUCCEEDED`（不改记 `FAILED`）；若重读仍是 `RUNNING`（隐式提交方言可能已提交意图行），保留 `RUNNING` 交恢复流程，不强写 `DIRTY`/`FAILED`。
5. 提交报失败：结果未知。新连接重读 history 再分支：`SUCCEEDED` 报“已提交”、`PENDING` 按干净失败记录、`RUNNING` 交恢复流程；绝不写 `SUCCEEDED`，也不强写 `DIRTY`。
6. 崩溃：连接关闭时数据库回滚未提交的 DDL；重启看不到 `RUNNING` 残留。

这条路径是真正原子的，前提是能力位经过真库验证。

### 4.2 不支持 DDL 事务的方言

`supportDdlTransaction=false`：**不注册迁移单元事务，并挂起调用方事务**。一个迁移单元整体由一个 `runWithoutTransaction` 作用域包住；进入作用域后必须确认该 querySpace 没有已注册/已打开的事务，否则类型化拒绝（挂起不可保证时绝不加入调用方事务，零变更零账本写）。变更执行走 `IJdbcTemplate` 的 `SUPPORTS`（无环境事务即自动提交），因此每次账本写入都独立提交，不需要也没有第二条事务边界。MySQL/Oracle/H2 等 DDL 隐式提交的方言必须为 false，不得把“事务内回滚”写在纸面上。

```
history.state = RUNNING (apply_attempt=n, fencing)     # 意图
for change in changes:
    change.state = RUNNING                              # 意图
    execute(change)
    change.state = SUCCEEDED                            # 结果
history.state = SUCCEEDED                               # 终态

on failure:
    change.state = FAILED; 后续变更 = SKIPPED
    if 无成功前缀:                  history.state = FAILED
    else if 成功前缀可补偿 and 策略允许:
        补偿(成功前缀, 稳定逆序)      # history 保持 RUNNING
        history.state = FAILED      # 绝不 SUCCEEDED
    else:                           history.state = DIRTY
```

- 写序固定为 history `RUNNING` → 每变更意图 → 执行 → 结果 → history 终态；失败摘要（change `FAILED`/`SKIPPED`、history `FAILED`/`DIRTY`）也在同一个挂起作用域内写。失败处置按 §6.1：成功前缀可补偿且策略允许时先补偿，否则 `DIRTY`。
- 每次写入都是带期望状态的条件更新；0 行即并发冲突，响亮失败。
- **loadData chunk 的事务边界**：其余变更的每条语句仍按 `SUPPORTS` 自动提交，但 `<loadData>` 的每个 `batchSize` chunk 由执行器经 `jdbcTemplate.txn().runInTransaction(querySpace, REQUIRED, ...)` 包住 `executeBatch`，语义由外层单元是否存在决定。在 `supportDdlTransaction=true` 的迁移单元里外层事务已打开，chunk 加入它：任何 chunk、后续变更或证据写入失败都回滚整个单元（数据与账本成功行一起消失），随后由既有 rollback→FAILED 摘要路径承载，是干净 FAILED 而非 DIRTY；此模式不得把 chunk 行数提前计作已提交，也不能把外层提交结果当作已证明。在不支持 DDL 事务的方言上，迁移单元是挂起作用域、没有外层事务，`REQUIRED` 就是每个 chunk 自己的独立事务：成功提交后此前 chunk 保留并计入已提交/已插入；该 chunk 语句失败只回滚当前 chunk，已提交前缀存在时按 PARTIAL/DIRTY 报告实际已提交行数并交 repair；独立 chunk 的语句已执行但提交抛异常（提交结果未知）也按部分效果/DIRTY，即使此前没有 chunk 提交。整个文件从不被假定为跨方言原子，chunk 事务只有在无外层事务时才是独立提交边界。loadData 成功终态度量是提交事实：DDL 事务单元中的 CHANGE_SUCCEEDED 延迟到外层提交成功后发布，执行期间的行只记作未提交 pending，单元失败/回滚时丢弃且不发布成功事件；独立 chunk 路径只在自身提交成功后计入 insertedRows，部分失败只报已提交前缀。loadData 的删除补偿不是逐 chunk 独立提交：执行器在单一 `REQUIRED` 事务内运行完整 `scanVerified` DELETE 流，只有校验到 EOF 成功后才允许提交；render 后改源文件（即使达到一个或多个完整 batch）或删除流失败时全部回滚、零删除并返回类型化 mismatch，事务提交本身失败按提交结果未知处理。
- **SQL 脚本的逐单元提交与长子句边界**：内联 `sql`（缺省 `splitStatements=true`）和 `sqlFile`（缺省按 `splitStatements=true` 拆分）共用同一结构切分结果，按单元顺序逐次调用 `IJdbcTemplate.executeUpdate`（`migration-sql`）。`sqlFile` 每个成功单元推进已执行计数；外层无事务时成功单元已自动提交，有外层事务时则等整个单元提交，因此执行期失败不能一律归为干净 FAILED。只要失败不在已证明的“单命令被数据库拒绝”范围，或已有任何成功单元，变更记 `FAILED`、迁移记 `DIRTY`（不自动补偿前序成功变更），并保留此前已提交数据；内联脚本也适用同一规则。**唯一可判为干净 FAILED 的执行期失败**是：方言确为 H2、脚本为 `splitStatements=true`、失败单元本身是可直接交给 H2 的单条命令，且从抛出的 `Throwable` 出发沿 cause 与 `getNextException` 可达的每个 `SQLException` 都有非空五字符 SQLState，其前两位都属于 `21`/`22`/`23`/`42`；此外不允许存在无 SQLException 的解释。`splitStatements=false` 的不透明整脚本、非 H2 方言（包括 SQL Server/mssql）、已成功执行后抛出的未知确认异常，一律为 DIRTY，不能拿单命令的 H2 证据为它们担保。分类只读异常类与状态类，不保存 SQL 文本、驱动消息、绑定值或数据值。外层打开事务（如支持 DDL 事务的方言）时全部单元加入该事务；失败回滚整单元，保留原异常走既有干净 FAILED 事务分支，不进入 DIRTY 的前缀分类。
- **`sqlFile` 与前序变更的失败归属**：独立提交路径上，`sqlFile` 的 partial/unknown 结果和既有 `loadData` 的 partial/unknown 结果先于成功前缀补偿判定；即使策略允许破坏性补偿、前序 change 全部可逆，也必须停止在 `DIRTY`，不执行自动补偿。干净的程序化校验/结构/指纹/策略失败在首条执行前发生时没有数据效果，仍按既有无成功效果路径处理。终态错误只带版本、change id、原因与语句计数/异常类这类脱敏摘要，不带脚本或驱动原文。
- **终态为 `DIRTY` 时命令必须停止**：`failOnError` 只决定已记 `FAILED` 的迁移之后是否继续下一条，`DIRTY` 不受 `failOnError` 或 `fail-fast` 影响。
- **账本写失败立即中止**：不再执行后续变更。变更已执行但结果行写失败时，history 与 change 保持 `RUNNING`（可检测的待修状态），既不记成功也不重试。
- 崩溃或进程被杀：留下 `RUNNING` 行，可检测且**不自动重放**。恢复决策表执行前，下一次命令对 `RUNNING` 以类型化冲突拒绝；完整的 `DIRTY` 判定与修复选项见 §五。
- 单条 DDL 在多库上是原子的（要么生效要么不生效），但一个变更可能渲染成多条语句（例如建表 + 注释），因此 `atomicity` 必须声明；多语句变更的崩溃恢复按 §五决策表处理。

### 4.3 账本写入失败

账本写不进去时，迁移命令必须失败，不能继续执行数据库变更（否则执行了却无法记账）。账本异常与迁移异常分别上报。

变更已执行但结果行写失败时，history 与 change 行保持 `RUNNING`：这是显式的待修状态，命令立即中止，不重试、不继续后续变更，也不把已执行的变更记成成功。下一次命令遇到 `RUNNING` 历史行以类型化冲突拒绝，直到恢复流程（§五）处理它。

源指纹证据（`beforeImage` 既有 CLOB 列中的 `sourceFingerprint` 子键，不扩账本 schema）必须来自执行流实际消费的字节：渲染预检单遍扫描算出期望指纹；执行流在同一个 `scanVerified` 中校验末尾指纹，成功后把该指纹/资源路径保存在上下文中，证据捕获只写这组值，不在执行后重新打开文件。若证据记录写入失败，处置取决于事务路径：在无外层事务的独立 chunk 路径（不支持 DDL 事务的方言），数据效果已经提交，执行器把 change 标为 `FAILED` 摘要、把 history 置 `DIRTY` 交修复，绝不落成干净 `FAILED`；在 `supportDdlTransaction=true` 的单元中证据写入属于外层事务，失败会回滚整个单元（数据与账本成功行一起消失），随后走既有 rollback→`FAILED` 摘要，是干净 `FAILED` 而非 `DIRTY`。两条路径都不以 `RUNNING` 假装未决。`latest attempt` 的 `RUNNING`/`SUCCEEDED` 行生命周期由账本状态机与 `updateBeforeImage` 的 `state=RUNNING` fencing 谓词约束；证据写入本身不改状态。

## 五、崩溃与恢复决策表

启动或下一次命令持锁后，发现 `RUNNING` 残留：

| 场景 | 判定 | 处置 |
|---|---|---|
| 事务路径，事务已回滚 | 无残留（或不一致由数据库回滚） | 正常重试 |
| 非事务路径，变更守卫 `SATISFIED` | 效果已完成 | 记 `ALREADY_SATISFIED`，继续 |
| 非事务路径，守卫 `UNSATISFIED` 且 `SINGLE_STATEMENT` | 效果未发生 | 可安全重试 |
| 非事务路径，守卫 `UNSATISFIED` 且 `MULTI_STATEMENT` | 可能部分完成 | `DIRTY`，人工裁定 |
| 非事务路径，守卫 `CONFLICT` / `UNKNOWN` | 不确定 | `DIRTY`，人工裁定 |
| 数据变更 / `sql` / `customChange` | 无守卫 | `DIRTY`，人工裁定 |

在恢复流程执行之前，`RUNNING` 残留是阻塞性状态：下一次命令以类型化冲突拒绝，绝不自动重放。`DIRTY` 的完整判定与修复选项由恢复流程拥有，迁移执行本身只负责留下可检测的状态。自动恢复（写命令持锁后的前导步骤，含启动扫描）对 `UNSATISFIED` 一律不重试：单语句也标 `DIRTY`；上表的「可安全重试」只在显式 `repair` 入口成立。

已有补偿证据的 APPLY attempt（其 `apply_attempt` 下存在 `run_kind=ROLLBACK` 行）不得判为完整成功：即使全部正向行都已成功（逆操作全部完成但 history 终态未写的崩溃窗口），也判 `DIRTY` 交 `repair` 重入，不以「attempt 已完整」收尾为 `SUCCEEDED`。

`DIRTY` 的修复选项：

- `repair --resume`：按决策表继续；只要有一个变更不安全就拒绝。
- `repair --compensate`：逆序补偿成功前缀（需要逆操作与 before-image）。
- `repair --mark-applied`：只写账本（`fake=true`），用于确认人工已完成。
- `repair --remove-failed`：删除失败行并回到 PENDING，仅用于确认数据库未受影响。

`repair` 的每个动作都要求显式参数并写审计事件；不允许“默认全选”。

## 六、失败处置与补偿

### 6.1 迁移失败

```
on failure(entry, error):
    if inTransaction:
        rollback unit                         // any Throwable; never commit a failed unit
        reread history on a fresh connection
        if state == RUNNING:  report UNKNOWN, leave for recovery   // no forced DIRTY/FAILED
        if entry was SUCCEEDED before:  keep SUCCEEDED, return FAILED
        if state == PENDING and beginApply had succeeded:
            new unit: beginApply + finishApply(FAILED, error)
        return FAILED
    else:
        record FAILED(change, error)
        if allSucceededPrefixCompensable(entry) and policyAllows:
            compensate(entry.succeededPrefix in reverse)
            return COMPENSATED
        else:
            mark DIRTY(entry, error)
            return DIRTY
```

- `failOnError=true`：命令立即停止。
- `failOnError=false`：只有在失败迁移已进入 `FAILED`/`COMPENSATED` 时才能继续下一条；`DIRTY` 永远停止。
- `fail-fast` 与 `failOnError` 只影响 `FAILED` 之后是否继续：终态为 `DIRTY` 时命令必须停止，二者都不能越过它。
- 失败迁移的后续变更不再执行。
- `sqlFile` 或 `loadData` 的部分/未知执行结果先走 DIRTY 分支，优先于 `allSucceededPrefixCompensable` 检查；不会因为前序 change 可逆且策略允许就自动补偿。已成功执行的前缀保留并进入修复判断，失败 change 为 `FAILED`，history 为 `DIRTY`。
- 提交结果不确定不是失败也不是成功：必须按重读的 history 状态分支（见 §4.1 第 5 点），不得直接写终态。
- `COMPENSATED` 不是 history 状态：成功前缀补偿完成时账本映射为 history `FAILED`（带失败摘要）+ 成功前缀 change 行 `COMPENSATED` + `compensated_by_attempt` 指向补偿 attempt，`ALREADY_SATISFIED` 行保持原状；命令结果摘要记录补偿。失败迁移绝不记为 `SUCCEEDED`。补偿失败或不可补偿时 history 为 `DIRTY`。

### 6.2 补偿

- **来源与配对**：逆操作来自显式 `<rollback>`（按稳定逆序位置与正向行一一配对：正向行 `f[j]` 配对 `inv[n-1-j]`，`inv = reverse(rollback)`）或逆注册表。回滚 changeset 与正向 changeset 必须位置一一对应；计数不一致、配对位置缺失/不可渲染/类型不支持一律类型化拒绝，且在任何逆操作执行前零写入。
- **可补偿性**：前缀中的每个变更都要同时满足 handler 已注册、有逆操作来源、`reversibility` 允许、before-image 可用（`CONDITIONAL`）、`allow-destructive-rollback` 生效（`LOSSY` / `IMPOSSIBLE`）；失败变更必须被证明未执行（守卫 `UNSATISFIED` 且 `SINGLE_STATEMENT`）。任一项不成立即不可补偿，并给出类型化原因（change id + 原因）。
- **before-image**：只消费 apply 时已捕获的内容，永不为了补偿读当前库重建；结果三值（已捕获 / 未捕获 / 不可读），缺失或不可读都是类型化失败，不是静默跳过。捕获与存储有上限；没有来源的逆操作声明为 `IMPOSSIBLE`，要求显式 `<rollback>`。`ISchemaMetaProvider` 只服务于显式回滚/修复的诊断，不改变自动补偿判定。
- **执行**：逆操作经同一渲染器、执行器、账本；每条逆操作有自己的状态（`RUNNING` → `SUCCEEDED`/`FAILED`），正向行在成功后记 `COMPENSATED` + `compensated_by_attempt`，失败记 `COMPENSATION_FAILED` 且不写 `compensated_by_attempt`。
- **失败即停**：任一逆操作 `IMPOSSIBLE` / 失败 / 被拒绝：立即停止，剩余逆操作不执行，迁移置/保持 `DIRTY`。
- **repair 的 history 语义**：`repair --compensate` 运行期间 history 保持 `DIRTY`；全部逆操作成功走 `DIRTY → PENDING`；部分成功或失败保持 `DIRTY`。补偿 attempt 只存在于 change 行，不改变 history 的 attempt（见 01 §5.3）。
- **可重入**：正向行已 `COMPENSATED`、或其配对逆操作已 `SUCCEEDED` 时跳过，绝不重复执行；可重复迁移只补偿当前 `apply_attempt`。
- `IMPOSSIBLE` handler 的显式 `<rollback>` 例外（`allow-destructive-rollback` 生效时）见 02 §七；`rollback/impossible=true` 永远拒绝。

### 6.3 回滚命令

- 选择目标：`--last`、`--count N`（N≥1）、`--to <version>`，恰好一个。`--version V` 是保留的兼容别名：它的选择集合固定为 `{V}`，且要求 V 是最新已应用版本，或是一个可续跑的 `ROLLING_BACK` 回滚运行；它与三个选择器互斥。参数形状错误（零个/多个选择器、N<1）由 CLI 以用法错误退出；语义错误（N 超过可用数、`--to` 未知版本、空选择）由引擎类型化拒绝。
- `--to V` 回滚所有版本号严格大于 V 的已应用行，V 及其以下保持不动；V 必须已知（账本已应用或解析集合中存在），但不要求已应用。
- 选择在全部非 baseline 已应用行（`SUCCEEDED` 与 `MARKED_RAN`）上按版本序（不是字符串序）降序计算。baseline 行排除且不阻塞（§7.3）。
- 选择下界之上的全部 history 行先过状态门：`SUCCEEDED` 通过；fake / `MARKED_RAN` 拒绝并给出可执行路径（账本修正或 `rollback --fake`）；`FAILED` / `DIRTY` / `RUNNING` 拒绝并要求先 `repair` / `--resume` / 恢复；`ROLLING_BACK` 拒绝，除非是 `--version V` 的同一回滚 attempt 续跑；`ROLLED_BACK` / `PENDING` 不属于已应用集合，不阻塞。
- 预检在任何写入前完成：迁移模型唯一可解析、`rollback/impossible=true` 拒绝、每个正向位置都有逆操作且可渲染、破坏性逆操作已授权、正向行只能是 `SUCCEEDED` / `ALREADY_SATISFIED`。任一失败零写入、零 DDL。
- `ALREADY_SATISFIED` 的正向行按位置稳定跳过：不执行逆操作、不改变该行状态、不写 `compensated_by_attempt`。
- `--dry-run` 是非命令（§8.5）：不持整轮锁，但读主库。它使用与真实运行相同的选择、预检、逆生成与破坏性计算，输出逐版本逆计划（change id、正向类型、逆类型/id、是否破坏性、before-image 状态），不输出图像内容；不强制 `allow-destructive-rollback`，只标注真实运行会被拒绝。阻塞原因汇总而不是首个即抛。
- 按已应用版本倒序，逐迁移执行；每迁移一个尝试记录。
- 优先显式 `<rollback>`；否则逆注册表；`impossible=true` 直接失败。
- 回滚使用独立的运行记录（rollback attempt），在正向变更行上写 `compensated_by_attempt`；不覆盖正向变更行，也不把 `apply_attempt` 当作回滚 attempt。
- 回滚可重入：同一 attempt 内已 `SUCCEEDED` 的逆操作行与已 `COMPENSATED` 的正向行被跳过，不会重复执行逆操作。`ROLLING_BACK` 只能由 `--version V` 在同一 attempt 内续跑（不新增状态边）；存在 `RUNNING` 逆操作行时拒绝。`DIRTY` 不能由回滚命令续跑，必须先经 `repair` 或 `--resume`。
- 成功后历史行置 `ROLLED_BACK`，保留审计；再次 `migrate` 会以新的正向 attempt 重新应用。
- 回滚失败：历史行置 `DIRTY`，已完成的逆操作留在变更账本；不删除记录来掩盖，也不继续回滚更早的迁移（`fail-fast` / `fail-on-error` 不能越过 `DIRTY`）。

## 七、validate / info / baseline / out-of-order / repair / fake

### 7.1 validate 问题码

| 码 | 含义 | 严重级 |
|---|---|---|
| `CHECKSUM_MISMATCH` | 已应用迁移的语义校验和变化 | ERROR |
| `MISSING_MIGRATION` | 账本有、文件没有 | ERROR |
| `OUT_OF_ORDER` | 文件版本低于已应用最大版本且未应用 | ERROR（策略 `ignore` / `execute` 时 WARN） |
| `FAILED_MIGRATION` | 最近尝试失败 | ERROR |
| `DIRTY_MIGRATION` | 半完成/未知状态 | ERROR |
| `RUNNING_MIGRATION` | 运行中（持锁进程存活） | ERROR |
| `DUPLICATE_VERSION` | 两个来源同版本 | ERROR |
| `UNSUPPORTED_CHECKSUM_VERSION` | 账本中的算法版本无法重算 | ERROR |
| `DIALECT_UNSUPPORTED` | 某迁移的某个变更在目标方言上无法渲染 | ERROR |
| `LEDGER_SCHEMA_MISMATCH` | 账本结构不是可自愈范围 | ERROR |
| `EXISTING_SCHEMA_WITHOUT_LEDGER` | 账本不存在，但迁移引用的表已存在（存量库未接管） | WARN |
| `BASELINE_MISMATCH` | 已应用版本低于基线 | ERROR |
| `ROLLBACK_IMPOSSIBLE` | 迁移含不可逆变更 | WARN |

表的声明顺序就是问题的优先级顺序：同一版本可同时有多个问题，展示与可用修复动作都按该顺序取第一条。问题条目只承载判定证据（问题码、严重级、版本、来源、可用修复动作），不是异常：`WARN` 不会让命令失败，`ERROR` 由结果模型汇总，命令级失败另有错误码。

`migrate` 在锁内重新 validate，遇 ERROR 即停止。`validate` 命令本身只读。

### 7.2 info 状态

`PENDING`、`APPLIED`、`FAILED`、`DIRTY`、`RUNNING`、`MISSING`、`FUTURE`、`OUT_OF_ORDER`、`IGNORED`、`BASELINE`、`MARKED_RAN`、`ROLLED_BACK`。状态由“已解析集合 × 账本”推导，不额外存储重复状态。

每个版本键恰好一个显示状态，账本原始 token 单独保留（`ledgerState`），显示状态不替代证据：

- `FUTURE` / `MISSING` 只用于「账本有、文件没有」：版本高于全部已解析版本（解析集为空时一律如此）为 `FUTURE`，否则为 `MISSING`；`MISSING` 不用于 `PENDING` 孤儿（仍显示 `PENDING`）与 `ROLLED_BACK`（保留 token）。
- `IGNORED` 只用于**未应用**且被 `ignore` / context / label / `runOn=NEVER` 排除的已解析迁移；已应用但被过滤的行显示其账本状态（`APPLIED` / `MARKED_RAN` / …）并带 `ignored` 标记。
- `ROLLING_BACK` 没有独立状态：显示 `RUNNING`，原始 token 作为 flag 保留。

`MARKED_RAN` 是「已应用但未执行」：由 `baseline` 或前置条件 `MARK_RAN` 写入，不分配 APPLY attempt、不产生 change 行；`info` 原样展示该 token，checksum 不参与比较，回滚选择门拒绝它。`migrate --fake` 不写这个 token：它写 `SUCCEEDED+fake`（§7.6），`info` 显示 `APPLIED` 并带 `fake` flag。

### 7.3 baseline

- `baseline --version V [--confirm]` 在 V 处写一条 `type=BASELINE`、`baseline=true`、`state=MARKED_RAN` 的历史行：不分配新的 APPLY attempt（保留 seed 形态 `attempt=0`、`attempt_kind=APPLY`、`apply_attempt=0`），不写 change 行，`fake` 保持 seed 的 null（不为 true，也不写 false）；checksum / checksumVersion 在迁移模型可解析时写当前值，否则留空；`installed_on` / `installed_by` / `description` 是审计字段。
- **有效基线 B** = max（全部 `baseline=true` 行的最大版本，`nop.db.migration.baseline-version` 配置值）。配置值是**内存下界**：它同样抑制执行，但不写账本行。低于等于 B 的已解析迁移视为已存在：不执行、不落种子行、不报 `OUT_OF_ORDER`，`info` 显示 `BASELINE`；repeatable 迁移不受基线抑制。
- 已应用的非 baseline 行 `version < B` 是 `BASELINE_MISMATCH`（ERROR），`migrate` 预检阻断；baseline 行自身豁免。
- 命令前置条件（全部类型化、零写入）：先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门；任意残留（`RUNNING` / `ROLLING_BACK` / `DIRTY`）拒绝（退出码 3）；V 必填且必须是 versioned；V 处只接受 `PENDING` + `attempt=0` + 无 change 行（无行时先写 seed 行）；降低基线拒绝；提高基线需 `--confirm`；存在低于 V 的已应用非 baseline 行拒绝。
- 非空 schema 且账本不存在时，`migrate` 默认拒绝（提示先 `baseline` 或显式 `--allow-existing`）；这是接管存量库的保护。`--allow-existing` 只跳过保护，不写基线行。非空 schema 的探测是尽力而为：只对迁移脚本引用的表做存在性探测；任一存在即拒绝，全部不存在放行，没有可探测表时 WARN 后放行（平台没有表枚举 API）。
- 该接管门对启动 bean 与编程 API 同样生效。基线行不参与回滚执行；`--fake` 与 `baseline` 互斥。

### 7.4 out-of-order

- `nop.db.migration.out-of-order = fail | ignore | execute`，缺省 `fail`；未知值类型化失败，不回退缺省。CLI `--out-of-order MODE` 只在 `validate` / `migrate` 上覆盖它。
- 乱序候选：已解析、versioned、未应用、未被 `ignore` / context / label / `runOn=NEVER` 过滤、版本高于有效基线且低于已应用最大版本。repeatable 不参与；被基线接管的迁移不参与。
- 已应用最大版本 = history 中 `SUCCEEDED`（含 fake）与 `MARKED_RAN`（含 baseline）的最大 versioned 版本。
- `fail`：报 ERROR 并停止。`migrate` 在锁内预检以 `ERR_DB_MIGRATION_VALIDATION_FAILED` 阻断，`OUT_OF_ORDER` 是聚合问题码之一；不存在另抛的 `ERR_DB_MIGRATION_OUT_OF_ORDER`。
- `ignore`：跳过候选版本，零账本写入（不落种子行）；命令结果以结构化字段列出被跳过版本，`info` 标 `OUT_OF_ORDER`。
- `execute`：按文件（版本）顺序正常执行；账本以 `installedOn` 反映实际执行顺序，`info` 对已执行行标注 `outOfOrderExecuted`（时间缺失或相等时标 unknown，不猜测）。
- 三策略都在 `MigrationResult` 中返回统一摘要（策略、候选、被跳过、被执行版本），不存在默认继续或静默跳过。

### 7.5 repair

| 子动作 | 语义 | 前置 |
|---|---|---|
| `--resume` | 按 §五决策表继续 | 所有未完成变更可安全重放 |
| `--compensate` | 补偿成功前缀 | 逆操作可用且允许破坏性 |
| `--mark-applied` | 只改账本，`fake=true` | 显式确认 |
| `--align-checksum` | 把账本校验和对齐当前模型 | 显式确认 |
| `--remove-failed` | 删除失败/脏行回到 PENDING | 显式确认库未受影响 |

**问题码 → 可用动作（单一决策表）**：诊断输出的可用动作只有一份事实源，动作词表就是上表的五个子动作，不存在第二个动作枚举或 token 表。

| 问题码 | 可用动作 | 来源 |
|---|---|---|
| `RUNNING_MIGRATION` | `RESUME`（决策表证明安全时） | 恢复门 |
| `DIRTY_MIGRATION` | `RESUME` / `COMPENSATE` / `MARK_APPLIED` / `REMOVE_FAILED`（按恢复门的可用性） | 恢复门 |
| `FAILED_MIGRATION` | `RESUME` / `MARK_APPLIED` / `REMOVE_FAILED`（按恢复门的可用性） | 恢复门 |
| `CHECKSUM_MISMATCH` | `ALIGN_CHECKSUM` | 显式分类器 |
| 其余问题码 | 无 | 显式分类器 |

- 残留问题码（`RUNNING_MIGRATION` / `DIRTY_MIGRATION` / `FAILED_MIGRATION`）的动作来自恢复门生成的 `RepairOptions`：门判定为 `UNAVAILABLE` 的动作不展示；`RUNNING` 只有在决策表证明可安全续跑时才展示 `RESUME`。`FAILED` 不是残留扫描器的残留状态，但仍是 repair 目标，其残留由该版本的 change 行构造。
- 非残留问题码由唯一的显式分类器逐码决定；未分类的问题码是构建期失败（穷举 switch），不是空动作列表。
- `LEDGER_SCHEMA_MISMATCH` 没有 repair 动作：它只指向 `upgrade-ledger`。
- `validate` 的问题条目与 `info` 的状态行都以 `repairActions` 字段携带该表的结果；展示动作不等于自动选择，`repair` 仍要求恰好一个显式动作、显式版本与必要确认。

### 7.6 fake

两个 fake 变体都只写账本，不执行 SQL，也不写 change 行。二者都是整轮命令：先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门与只读残留检查；存在任意残留（`RUNNING` / `ROLLING_BACK` / `DIRTY`）时以 `MIGRATION_DIRTY` 拒绝（退出码 3）。

- `migrate --fake --version V`：版本显式给出（不用 target 选择器），且必须已解析、未应用、未被 `ignore` / context / label / `runOn=NEVER` 过滤、高于有效基线、不是 repeatable。
  管道：取锁 → 升级门 → 只读残留检查 → resolve → baseline/过滤/行检查 → 写 fake 行 → 返回。它在恢复之前**短路**：不运行恢复、不 finalize 残留、不写 `DIRTY`。
  行形态：`state=SUCCEEDED`、`fake=true`、当前模型 checksum/checksumVersion、`installedOn` / `installedBy`、`type=VERSIONED`，并分配一个 APPLY attempt（`attempt=apply_attempt=旧值+1`）。缺失行先按 seed 路径写 `PENDING`，再用**单条条件更新**完成 `PENDING → SUCCEEDED(fake)`（不经过 `RUNNING`）。
- `rollback --fake --version V [--confirm]`：只按 V 查行并做反向门，不跑普通选择器/状态门，也不要求 V 是最新已应用版本。只做账本反向标记：`SUCCEEDED+fake → PENDING`（清 `fake`）或非 baseline 的 `MARKED_RAN → PENDING`；不执行逆操作、不建 ROLLBACK attempt、不写 change 行、不改 `attempt` / `apply_attempt` / checksum 审计值。
  取消任何 `SUCCEEDED+fake` 行都要求 `--confirm`（无论来源）；`MARKED_RAN`（非 baseline）不需要。审计日志记录推断来源：该 attempt 有 change 行 → `REPAIR_MARK_APPLIED`，否则 → `MIGRATE_FAKE`；来源只供参考，不决定确认要求。
  V 行不合格（baseline、普通 `SUCCEEDED`、`PENDING`、`FAILED`、`ROLLED_BACK`、未知 token）时类型化拒绝且零写入；`RUNNING` / `ROLLING_BACK` / `DIRTY` 由残留门先行拒绝。

冲突矩阵（全部类型化失败、零写入）：过滤、`V ≤ B` 或 V 处已有 baseline 行、repeatable；引擎级显式输入还有已应用版本、不存在于已解析集合、以及读取与写入之间的并发改动（0 行条件更新 → 类型化冲突，不重试）。互斥选项（如 fake 与 dry-run / 其他回滚选择器）是用法错误。

交互：fake 行带当前 checksum，因此文件变化后 `validate` 报 `CHECKSUM_MISMATCH`（fake 行按 `SUCCEEDED` 参与比较），`repair --align-checksum` 可修；`MARKED_RAN` / baseline 跳过比较。fake 行是已应用：`validate` 不视为 pending，`migrate` 不会重跑（repeatable 除外），`info` 显示 `APPLIED` + `fake` flag。

`fake=true` 的 `SUCCEEDED` 行与 `MARKED_RAN` 是互不替代的两个信号：前者是显式审计的「按已执行记账」，后者是独立状态「未执行」；二者都不产生执行证据，也都不参与回滚执行。

### 7.7 账本结构兼容

引导时先做结构指纹检查：旧账本（不同主键、已废弃列）不与新结构静默并存。不兼容时抛 `LEDGER_SCHEMA_MISMATCH`，只有显式的 `upgrade-ledger` 命令可以升级。可自愈的差异只限加列与建索引。

`upgrade-ledger` 的协议：

1. **升级 marker**：单行辅助表 `nop_db_migration_ledger_upgrade`，记录阶段、源表名、源形态、开始/更新时间、源行数、已映射行数与明细。它是升级机制表，不属于 G-1 的 history + change 两张账本数据表。marker 有**独立引导路径**：指纹判定不兼容时，先只建 marker 表并写 `DETECTED`，再触碰账本表。
2. **阶段**：`DETECTED → RENAMED → CREATED → IMPORTED → VERIFIED → DONE`。每个阶段的动作按物理事实幂等（已改名则跳过、v2 表已存在则自愈/跳过、目标键已存在则不插入），阶段推进是条件更新；任一点崩溃后从 marker 的阶段继续，不重复行，最终 `DONE`。
3. `RENAMED`：把旧表改名为 `<table>_v1`。改名经 `DdlSqlCreator.renameTable` 的 `RenameTable` 模板：基础模板对无覆盖方言抛类型化不支持，绝不渲染猜测 SQL；已实测方言（H2）覆盖为真实 SQL。无覆盖方言以 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（`capability=renameTable`）失败，marker 不进入 `RENAMED`。
4. `CREATED`：按 §6.1 的单一 ORM 模型创建 v2 账本（已存在则按引导规则自愈或跳过）。
5. `IMPORTED`：逐行导入，按目标键“不存在才插入”，可重入；任何一行不可映射都停在 `IMPORTED` 并类型化失败（携带源行数与已映射行数），永不 `DONE`。
6. `VERIFIED`：源行数与已映射行数一致，且无未映射行。`VERIFIED` 的计数是“源行在目标中已存在/已映射”的数量，不是本次插入数（幂等重跑时本次插入可为 0）。
7. `DONE`：`*_v1` 保留供审计与人工检查；`--cleanup` 在 `DONE` 前拒绝，`DONE` 后删除 `*_v1` 与 marker 行。`--dry-run` 零写入（不建 marker、不改名、不导入）。

任一阶段未完成时，`migrate`（含 `--fake`）/ `rollback`（含 `--fake`）/ `repair` / `baseline` 都以 `LEDGER_UPGRADE_INCOMPLETE` 拒绝，只有 `upgrade-ledger` 可以继续。

两种 v1 形态都支持：(a) 手写表（`version` 主键、`success`、无 `error_message`）；(b) ORM 表（`id` 主键、`version` 唯一、`success`、`error_message`）。无法识别的形态以 `LEDGER_SCHEMA_MISMATCH` 拒绝，不猜测映射。映射：`version`/`checksum`/`description`/`type`/`installed_on`/`installed_by`/`context`/`labels`/`error_message`/`create_time` 保留，`id` 丢弃，`execution_time` 拓宽为 BIGINT；`success=true → SUCCEEDED`、`false → FAILED`、`null → DIRTY`（未知结果不得当成功或失败）；`checksum_version` 一律 `LEGACY_UNKNOWN`（旧值仅审计保留、永不比较，由 `validate` 警告）；`apply_attempt=1`、`attempt=1`、`run_kind=APPLY`；`type` 为 null 时按版本键（`R__` 前缀）推导。

导入版本（没有正向 change 行）的回滚：只有迁移含显式 `<rollback>` 时才允许；回滚创建自己的 ROLLBACK 运行记录与逆操作 change 行，把 history 置 `ROLLED_BACK`，不伪造正向 change 行、不写正向 `compensated_by_attempt`；无显式 rollback 时类型化拒绝；回滚失败置 `DIRTY`。

## 八、入口契约

### 8.1 启动期

- 普通 IoC bean + `@PostConstruct`，不是 `ICoreInitializer`（后者在 IoC 之前运行，无法注入）；NopIoC 的 bean 内省支持该生命周期注解。旧的空 `DbMigrationInitializer` 及其 `ICoreInitializer` 服务注册已删除，启动入口唯一。
- 条件：`if-property nop.db.migration.startup.enabled`（缺省 false，独立于 CLI 的 `nop.db.migration.enabled`）；`ioc:force-init="true"`（否则 `START_LAZY` 启动模式下不执行）；顺序：`ioc:after` ORM session factory、ORM init 与 dbtool upgrade 两条 initializer、schema owner 仲裁 bean。
- 前置断言（代码内，不是 bean 条件）：`nop.db.migration.enabled=true` 且仲裁器解析出的 owner 为 `migrate`，否则类型化失败，不静默跳过。
- 执行：querySpace 归一、去重、按字典序逐个执行，每个 querySpace 经共享 context 工厂构建 context 并调用同一个 `IMigrationEngine.migrate`；同一时刻只处理一个 querySpace（不并行持锁）。`fail-fast` 决定失败后是否继续下一个 querySpace。
- 失败策略：`nop.db.migration.startup-fail-policy = fail | warn`，缺省 `fail`；`warn` 只覆盖迁移执行失败，并且也必须把错误写入启动状态载体、记 ERROR 日志（不得静默）；配置、预检（含 §7.3 的存量库接管拒绝）、owner 冲突与锁错误在 `warn` 下仍然让启动失败。
- 引擎 bean 为 `lazy-init`：启动入口关闭时不创建引擎实例。

### 8.2 CLI

```
nop-cli db-migration migrate  [--fake --version V] [--allow-existing] [--out-of-order MODE]
nop-cli db-migration migrate  [--dry-run [--sql]] [--json]
nop-cli db-migration plan     [--sql] [--json]
nop-cli db-migration validate [--json]
nop-cli db-migration info     [--json]
nop-cli db-migration repair   (--resume | --compensate | --mark-applied | --align-checksum | --remove-failed)
nop-cli db-migration baseline --version V [--confirm]
nop-cli db-migration rollback (--to V | --count N | --last | --version V) [--dry-run] [--json] [--allow-destructive-rollback]
nop-cli db-migration rollback --fake --version V [--confirm]
nop-cli db-migration generate (--from-orm PATH | --from-db-url URL) --to-orm PATH [--out DIR] [--dry-run] [--on-unsupported fail|report] [--description DESC] [--json]
nop-cli db-migration upgrade-ledger [--dry-run] [--cleanup]
```

`upgrade-ledger` 是升级未完成期间唯一允许写账本的命令：`migrate` / `rollback` / `repair` 在 marker 未到 `DONE` 时一律以 `LEDGER_UPGRADE_INCOMPLETE` 拒绝。

`generate`（plan 2681 D6/F3/F6/F8）是纯模型间操作：不持锁、无 `3`（DIRTY）语义。**（lead 2026-12-28 修订，plan 2686）**：旧模型来源二选一——`--from-orm`（模型文件）或 `--from-db-url`（存量库反向基线：经 nop-dbtool `JdbcMetaDiscovery` 反向发现为投影 ORM 模型，H2-only 实测，`PUBLIC` schema、VIEW 过滤、uniqueKeys/FK 不采集；连接配置走 config 变量，密码不入 argv；接管语义需显式 `--allow-existing` migrate）。二者互斥，同给类型化拒绝（usage 2）；反向基线是物理投影（衍生命名 + 可恢复方面清单见 analysis `2026-12-27-2686-from-db-discovery-aspect-coverage.md`），逻辑命名需作者精修。CLI 只做装配与选项映射——diff 经 nop-db-migration 的 `ISchemaDiffProvider`（默认实现 `DefaultSchemaDiffProvider`）执行；`--baseline-version` 已 Deferred。输出 `V<ts>__generate[.<desc>].migration.xml`，头含 `author="generate"` 标记与 diff 摘要；产物写盘后经既有 strict `migration.xdef` 解析链回读验证，失败计 `1`。`--dry-run` 只打印预览，零文件写入（不创建输出目录）。`--on-unsupported`（缺省 `fail`）决定超界变更（foreignKey/sequence/独立 uniqueKey）：`fail` 类型化失败零产物；`report` 写出范围内变更的半成品并打印诊断，但退出码仍为 `1`（半成品永不静默）。表级 rename 始终类型化拒绝 `UNSUPPORTED_TABLE_RENAME`（不产出 drop+create）。`--json` 文档：`{schemaVersion, querySpace:null, command, mode, success, dryRun, version, outputPath, changeCount, changeKinds, diagnostics, unsupportedChanges, exitCode}`。

`--version V` 是回滚的兼容别名（规范形态是 `--to` / `--count` / `--last`），语义见 §6.3：它选择恰好 `{V}`，并要求 V 是最新已应用版本或可续跑的回滚运行。`--fake` 必须带显式的 `--version V`，且只接受这一个选择器（`--confirm` 用于取消 `SUCCEEDED+fake` 行）；`migrate --fake` 同样要求显式 `--version V`（§7.6）。

`plan --sql` 是 `plan` 的渲染开关（不是独立格式）：默认只输出分类，带 `--sql` 时额外输出可执行迁移的有序语句。文本格式固定：首行 `-- db-migration plan: querySpace=<qs> dialect=<dialect>`；每个有语句的迁移一行版本注释，每个变更一行变更注释（含 replayClass / atomicity / reversibility），随后按固定顺序输出 `-- guard:`、`-- inverse:`、`-- risk:`（逃生舱另有 `-- escape-hatch:`）；SQL 原文逐行输出且不追加终止符；参数非空时紧跟一行 `-- params: <JSON 数组>`，空参数不输出该行；每个语句块后空一行；不可预览的变更只输出变更头与 `-- NOT PREVIEWABLE: <reason>`。被阻断的待执行迁移输出 `-- blocked: version=… reason=…`，乱序被忽略的输出 `-- skipped(out-of-order): …`，其余视图由末尾一行分类计数注释汇总，因此没有任何条目被静默省略。渲染失败按迁移记录为类型化问题、停止该迁移的后续变更、其他迁移继续，命令退出码非零。

退出码：`0` 成功；`1` 校验/阻塞/失败；`2` 用法错误；`3` 需要人工修复（`DIRTY`）。具体错误码由 `DbMigrationErrors` 定义。`baseline` 与 fake 变体在存在任意残留（`RUNNING` / `ROLLING_BACK` / `DIRTY`）时以 `MIGRATION_DIRTY` 失败（退出码 3），其余前置条件拒绝为 1。

诊断命令的 JSON 输出（`--json`）与文本输出是同一结构化模型：

- `validate`：`{querySpace, problems:[{code, severity, version, message, detail, source, repairActions}], errorCount, warningCount, outOfOrderPolicy}`。问题条目只含判定证据（版本、问题码、严重级、来源、可用修复动作），不含 before-image 内容或数据值；文本形态是逐行 `[SEVERITY] CODE version=… detail=…` 加 `errors=N warnings=M` 汇总。
- `info`：逐版本记录的数组，每条含 `version`、`type`、`state`（§7.2 的推导状态）、`ledgerState`（账本原始 token）、`applied`、flags、`installedOn`、`executionTime`、`description`、`checksum`、`checksumVersion`、`errorCode`、`errorMessage`、`repairActions`（§7.5 的单一动作词表，仅暴露可用动作、永不自动选择）。推导状态不存储。
- `validate` 的退出码：无 ERROR（含仅 WARN）为 `0`；ERROR 恰为 `DIRTY_MIGRATION` 为 `3`；其他 ERROR（含 `FAILED_MIGRATION` / `RUNNING_MIGRATION`）为 `1`；用法错误为 `2`。`info` 不使用 `3`。多 querySpace 按最严重值合并。

`plan` / `migrate` / `rollback` 的 JSON 文档（WI14，`schemaVersion: 1`）与文本输出是同一结果模型的两个视图（`toJsonMap()` 在模型上实现，CLI 只打印）：`--json` 与 `--sql` 是正交开关（`--json` 时 `statements` 为空数组且 `rendered=false`）。每个 querySpace 恰好一行 JSON 文档；所有键恒在，缺失值为 `null` 或空数组。布尔 `dryRun` 一律不存在，统一用 `mode`：`plan` / `dry-run` / `apply` / `rollback` / `rollback-dry-run`（`command` + `mode` 共同区分文档）。

- `plan` / `migrate --dry-run`（同一 shape）：`{schemaVersion, querySpace, command, mode, dialect, timeZone, success, errorCode, errorMessage, exitCode, baselineVersion, outOfOrderPolicy, takeover:{existingTables, allowed, unprovable}, entries:[…], summary, problems, errorCount, warningCount}`。entry 按版本比较器升序（repeatable 最后），携带 `state`/`ledgerState`/`action`/`reason`/`selected`/`executable`/`wouldSkip`/`wouldMarkRan`/`equivalenceDomain`/`equivalenceReason`/`problemCodes`（只引用 `problems`，不复制 detail）与 `changes`（`guard` / `inverseSummary` / `riskFlags` / `previewable` / `statements`）。`takeover` 报告只读接管探测结果；`plan` 不持锁也不探测 schema，其视图为空表列表 + `--allow-existing` 标志（不伪造表名）。
- `migrate` / `rollback` 真实执行：`{schemaVersion, querySpace, command, mode, timeZone, success, errorCode, errorMessage, exitCode, executedCount, totalExecutionTime, outOfOrderPolicy, outOfOrderVersions, outOfOrderSkippedVersions, outOfOrderExecutedVersions, baselineSkippedVersions, precheck, diagnostics, records}`；`precheck` 复用未改动的 validate JSON 对象（无 precheck 时为 `null`）；record 的 `installedOn` 从 history 行填充。
- `rollback --dry-run`：复用 `RollbackPlan`，输出 `{schemaVersion, querySpace, command:"rollback", mode:"rollback-dry-run", success, errorCode, errorMessage, exitCode, executable, notes, findings, entries:[{version, position, forwardChangeId, forwardChangeType, forwardState, inverseChangeId, inverseChangeType, destructive, beforeImageStatus, problem}]}`。`rollback --sql`（逆语句预览）本 WI 不做。
- 失败文档（抛异常失败与结果型失败同形，stdout 只输出该文档，人类可读错误行在 stderr）：`{schemaVersion, querySpace, command, mode, success:false, errorCode, errorMessage, exitCode}`；`exitCode` 是该 querySpace 的退出码（进程再按最严重值合并）。

时间编码按值类型：`java.util.Date`（record 的 `installedOn`）是瞬时值，直接格式化为 ISO-8601 UTC（`YYYY-MM-DDTHH:MM:SSZ`）；`LocalDateTime`（账本列、plan/dry-run entry 的 `installedOn`）按命令启动时捕获的平台时区解释后转 UTC，文档级 `timeZone` 记录该时区 id。取不到的时间写 `null`，不伪造。`validate` / `info` 的既有 JSON 形状**不变**（保持 `LocalDateTime.toString()`、无时区、无 `schemaVersion`）；差异由本节说明。所有文档不含 before-image 内容、连接串或凭据；`params` 只是语句模型的有序绑定值。

### 8.3 API

`IMigrationEngine` 接受 `MigrationContext`（querySpace、dialect、jdbcTemplate、可选 ormTemplate、lock、options；事务模板不在 context 中，唯一来源是 `jdbcTemplate.txn()`），返回 `MigrationResult` / `MigrationPlan` / `MigrationInfo` / `ValidationResult`。API 不读取全局单例，也不依赖 CLI 参数。

多 querySpace：每个 querySpace 构建独立的渲染器/账本/执行器/锁子图，按 querySpace 字典序逐个执行。每个 querySpace 的整轮锁在它的命令执行期间独占持有，释放后才获取下一个；同一时刻最多一把迁移锁，不并行持有。失败按 querySpace 隔离报告。缺省在第一个失败的 querySpace 停止；`fail-fast=false` 继续下一个但仍以失败退出。跨 querySpace 无原子性。

### 8.4 语句边界

EQL 与 SQL 在渲染后必须经过语句校验：`eql` 恰好一条 DML；`sql` 与 `sqlFile` 允许按单元执行多条 DDL/DML；两者都不允许 `COMMIT` / `ROLLBACK` / 事务或连接状态控制语句。违反者在计划阶段被类型化拒绝，不进入执行队列。`sqlFile` 额外先做严格 UTF-8（一个可选前导 BOM）、结构闭合、路径/资源存在、SHA-256 原始字节指纹与方言过滤校验；任何执行期失败都不能逃过同一单元级边界，过滤后的零单元结果也不能成为绕过结构性错误的成功。

`sqlFile` 的预览与执行共用 handler 一次性读出的结果：`--sql` 对每个有效单元输出一个 `SQL_FILE` 语句，携带原 SQL、资源路径、起始行和 `change:resource:line` 来源定位；预览的 JSON 语句对象键序固定为 `kind, sql, unsafe, resourcePath, line, sourceLocation`。被过滤的变更输出零语句而不是空语句；预览文本可以显示资源来源注释，但不把原始脚本再解析一遍。精确的单元文本、起始行和数量由同一份解析结果派生，执行器不再重新切分；证据中的单元数使用该结果。

事务/连接状态控制的判定是 token-aware 的，不是子串匹配：先跳过空白、注释、字符串字面量与引号标识符，只看语句的首个有效 token，并只对需要第二/第三 token 的形式继续读。拒绝形式：`COMMIT`、`ROLLBACK`（含 `ROLLBACK TO SAVEPOINT`）、`SAVEPOINT`、`RELEASE`、`BEGIN`、`END`、`ABORT`；`START TRANSACTION`；`SET AUTOCOMMIT` / `SET TRANSACTION` / `SET SESSION CHARACTERISTICS`；`LOCK TABLE[S]` / `UNLOCK TABLE[S]`。普通 `SET <db parameter>`、`CREATE TABLE ...`、`SELECT ...` 不拒绝；`INSERT ... VALUES ('COMMIT')`、`-- COMMIT` 注释、`CREATE TABLE "commit" (...)`、`CASE ... END`、`CREATE TABLE end (...)`、`SELECT end FROM t` 均不误拒。作用面是 `sql` 逃生舱 payload（`source=SQL`），多语句 payload 按执行侧同一拆分逐条校验。错误为 `ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT`，参数为 `version`、`changeId`、`statementIndex`、`keyword`（只带违规关键字，不带 SQL 文本）。校验位于预览与执行共用的渲染 seam，因此 `plan --sql` 与真实 `migrate` 对同一 payload 给出同一错误，且执行侧在第一条语句执行前失败。

### 8.5 写入口与整轮锁登记

写账本或执行 DDL 的入口必须持整轮迁移锁；只读入口不持排他锁：

- **命令（必须持锁）**：`migrate`（含 `--dry-run`）、`rollback`（除 `--dry-run`）、`repair` 的全部子动作、`baseline`、`upgrade-ledger` 与 fake 变体。
- **非命令（不持整轮锁）**：锁与引擎配置 setter、执行器与前置检查注册、bean 生命周期、只读查询与账本读取门禁（`plan` / `validate` / `info` / `rollback --dry-run`）。

新增公共入口时必须显式登记为其中一类并写明理由；未登记的公共方法视为契约缺口，由覆盖测试失败，不允许默认归类。`repair` / `baseline` 等命令实现落地时按其登记类别接入同一锁包装。

`migrate --dry-run` 的实现形态：引擎入口 `migrateDryRun(MigrationContext)` 显式登记为**命令**（持整轮锁），经典 `migrate` 入口对 dry-run 上下文类型化拒绝并指向该入口。其执行顺序镜像 `migrate` 去除一切写：取锁 → 只读结构/升级门（在残留扫描之前：marker 未 `DONE` → `LEDGER_UPGRADE_INCOMPLETE`；一般结构不匹配 → `LEDGER_SCHEMA_MISMATCH`，均为只读 `inspect()`）→ resolve → 只读接管探测（同一 `ExistingSchemaProbe` 与 `--allow-existing` 语义，不写基线行）→ **不引导账本** → 只读残留分类（阻断退出码 3，不 finalize、不写 `DIRTY`）→ 同一锁内预检（同一判定器与同一阻断集合）→ 逐迁移 `migrateOne` 控制流只读镜像（单元决策 `SKIP` 跳过、`ERROR` 同码类型化失败；`runOn=ALWAYS` 重放门只读；前置条件 `HALT` 停整轮且 fail-fast 不可越过、`MARK_RAN` 记 `wouldMarkRan` 不写不渲染并继续、`CONTINUE`/`WARN` 结构化诊断继续；守卫 `SATISFIED` 记 `wouldSkip` 不渲染、`CONFLICT` 同码类型化失败；单元失败（渲染失败/守卫冲突）记该迁移失败后按 `failFast && failOnError` 决定是否停整轮）。全程零账本写入、零迁移/业务数据库写入。**唯一显式 carve-out（lead 2026-12-27，WI23）**：`<script dryRun="execute">` 变更在 dry-run 中执行其 body（作者声明只读、注入 `isDryRun=true`、不落账本；无 `<compensate>` 执行——compensate 仅存在于回滚流）；残余风险（作者误声明只读）由威胁模型第 9 攻击面承载；`--fake` 与 `--dry-run` 互斥（fake 语义不触发 script dryRun=execute）。零 before-image；锁载体自身的平台簿记（资源锁行/守卫表租约）是唯一允许的写入目标。`--fake` 与 `--dry-run` 在 CLI 与引擎两级类型化互斥。

`plan` 的只读门禁语义：读主库的 resolved×ledger 快照，跑与 `validate` 相同的单一判定器，以十二状态推导七类视图和唯一的 `{action, reason, executable}`；不引导账本、不求值守卫或前置条件、不执行语句、不捕获 before-image、不写任何行。它不取整轮锁，因此结果可能与其他进程的迁移并发过期；需要锁内精确时使用 `migrate --dry-run`（持锁，见上）。

## 九、可观测性

- **事件 SPI**：`MigrationEvent`（command started/finished、migration started/succeeded/failed/dirty、change started/succeeded/failed/compensated、rollback、repair、baseline、fake）。默认实现写 SLF4J。
- **指标**（`GlobalMeterRegistry`）：
  - `nop.db.migration.command` counter，标签 `command`、`state`、`querySpace`
  - `nop.db.migration.migration` timer，标签 `type`、`state`
  - `nop.db.migration.change` timer，标签 `changeType`、`state`
  - `nop.db.migration.dirty` gauge
  - `nop.db.migration.unsafe-sql` counter
- **终态度量（可选数值槽，仅终态 CHANGE_* 事件）**：`MigrationEvent` 在既有 14 种事件类型上增加 `sourceBytes`、`dataRows`、`processedRows`、`insertedRows` 四个可空非负数值字段；不适用为 `null`（不造 0），不新增事件类型。loadData 成功时 `sourceBytes`/`dataRows` 取执行校验的源指纹（原始字节数/数据行数），`processedRows` 为已尝试转换行数，`insertedRows` 只计已提交 chunk 的行数；成功终态四值一致（`dataRows=processedRows=insertedRows`），部分失败时 `insertedRows` 只报已提交前缀，不把回滚或未提交 chunk 计入。DDL 事务单元中带度量的 CHANGE_SUCCEEDED 延迟到外层提交成功后发布：执行期未提交行只记入内部 pending，单元失败/回滚丢弃成功事件；独立 chunk 路径和部分失败仍只报各自已提交事实。补偿/删除不填 insertedRows，其他变更类型及非 loadData 路径保持 null。字段集冻结：不得加入自由 map、SQL 文本、数据行值或 chunk 进度。chunk 进度只由 batch 后端状态/日志承载，不进入事件（F17 裁定）。`sqlFile` 只在 `CHANGE_SUCCEEDED`/`CHANGE_FAILED` 的 `sourceBytes` 报告该次源文件原始字节数，`dataRows`/`processedRows`/`insertedRows` 保持 null；它没有行装载语义。`sql` 内联脚本也不填这些行槽。`sqlFile` 每个成功执行单元令 `nop.db.migration.unsafe-sql` counter 加一，失败单元不加；完整成功且有 N 个单元时为 N。内联 `sql` 的 all-success 路径仍按一个 change 计一次，失败路径不增加，保留旧计数契约。读取、策略/配置、路径、结构、指纹、方言过滤等终态失败同样按适用规则报告已读取的 `sourceBytes`（未读到文件/策略先于读取时为 null），不伪装为零字节。
- **日志字段**：`querySpace`、`version`、`changeId`、`changeType`、`state`、`durationMs`、`errorCode`。禁止记录数据值、before-image 内容、连接串或凭据。**（lead 2026-12-27 澄清，WI22 审计）**：该禁令同样约束 **MigrationEvent 事件 payload**（字段集冻结，不得夹带数据值）与**账本 errorMessage 持久通道**——账本行永久落库，`errorMessage` 只能承载类型化错误摘要（errorCode + 脱敏摘要），不得写入原始异常文本（JDBC 异常消息可能内嵌 SQL 片段/绑定值）。
- 审计事件（repair/fake/rollback/destructive/sql escape hatch）必须可在日志中唯一定位到版本与变更。**（lead 2026-12-27 口径澄清）**：sql escape hatch 的唯一定位由 `unsafe-sql` counter（聚合速率）+ 账本行（承载 version/changeId 的存储面审计）共同承载，不设独立事件类型——事件流重复账本的审计角色属冗余；此口径经 WI20 独立审计核可。

## 十、三路径共存

平台当前有三条 schema 演进路径：

1. `nop-orm` `DataBaseSchemaInitializer`：按 ORM 模型建缺失表/索引（只 CREATE）。
2. `nop-dbtool` `DataBaseUpgrader`：模型与库 diff 后 ALTER（拒绝 drop）。
3. 本迁移引擎：版本化、可逆、可审计。

共存规则：

- 每个 querySpace 只有一个 **schema owner**。`nop.orm.schema-owner = init | auto-upgrade | migrate | none`；已有的 `nop.orm.init-database-schema`、`nop.orm.db-differ.auto-upgrade-database` 与 `nop.db.migration.enabled` 是旧开关，分别映射到 `init` / `auto-upgrade` / `migrate`。
- **冲突即启动失败**：多个旧开关同时启用且 owner 未显式指定，或显式 owner 与已启用开关集合不一致（`none` 要求全关），都在启动期类型化失败，并一次列出 owner、全部冲突键与每个键的实际值。不存在“显式组合多条路径”的合法配置，也不存在用 `ioc:after` 排列组合顺序的逃生门。
- **仲裁位置与只读结果**：nop-orm 的常驻 force-init 仲裁 bean 先于 ORM init 与 dbtool upgrade 两条 initializer 执行；它只声明与校验 owner，不激活/停用路径（物理激活仍由各路径自己的 `if-property` 决定）。解析结果只读暴露，启动入口按类型消费，不重新判定。
- **布尔判定**与 `if-property` 相同：最终配置字符串精确等于 `"true"` 才启用（`TRUE` / `1` / `y` 不启用；YAML 布尔字面量由配置源转换为 `true`）。owner 指向的模块（`auto-upgrade` → `nop-dbtool-core`，`migrate` → `nop-db-migration`）不在 classpath 时同样启动失败。
- 推荐：生产 `migrate`；开发/临时库 `auto-upgrade`；空库/测试 `init`；`none` 关闭。
- 数据初始化（`nop.orm.init-database-data`）与 schema 演进正交，不在本规则内。

## 十一、安全

- **迁移文件是代码**：只从受信 VFS/Delta 层加载；不受信来源的迁移等同于任意代码执行。
- **SQL 逃生舱**：缺省禁止；允许时禁止把不受信输入插入 SQL 文本，属性替换是显式的。每次使用计数并审计。
- **before-image**：可能含敏感数据；只写账本、不进日志；保留策略与访问控制由部署者负责；可配 `never` 关闭。
- **凭据**：迁移文件不存连接信息；querySpace 配置由平台管理。
- **`customChange`**：XPL 以平台权限运行，SDK 只暴露允许的数据库接口；文档必须声明信任边界。
- **锁与账本**：账本表在业务 schema 内，遵循同一租户/权限边界；不额外引入跨租户可见性。

## 十二、性能与容量

- 账本每次变更至少两次写入（RUNNING/SUCCEEDED）；按 `(version, apply_attempt)` 建索引，按迁移批量读取。
- 迁移锁覆盖整轮命令：长迁移会阻塞其他实例。迁移锁在持锁期间负责租约续期，续期失败立即中止命令；`lock-wait-timeout` 只限制获取锁的等待，`lock-lease-time` 定义租期（续期周期为其三分之一），不限制命令总时长。该保证以显式假设为前提：租期大于最大 STW 暂停与最长单条语句时间，且续期线程能在租期到期前获得 CPU 与数据库连接。超出假设时，变更边界的身份校验仍会阻止后续变更，但无法阻止已发出的单条语句完成。
- 计划渲染是惰性的；`plan --sql` 才渲染全部语句。
- 数据变更应使用集合式 EQL，而不是逐行循环；超大搬运不属于本引擎。
- 账本增长由保留策略管理：历史/变更行可归档，但当前 apply attempt 与补偿记录必须保留。
- **连接预算**：迁移命令的单元事务 1 条连接 + 锁续期 1 条连接 = 2，因此调用方事务在 `migrate` 前不持连接（连接懒获取）是该预算成立的前提；调用方已持连接时，迁移仍只用一条连接顺序执行，续期在需要第二条连接时可能等待，但命令有界完成、不死锁。续期线程不参与任何事务。

## 十三、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 失败后删除失败行、从头重跑 | 非幂等变更会重复执行；这是要消灭的脆弱点 |
| 只记迁移级成功/失败 | 无法断点续跑、无法精确定位、无法有界补偿 |
| 锁只包住账本写入 | 两个实例仍会并发执行同一迁移；锁必须覆盖整轮命令 |
| 在非事务 DDL 上声称原子性 | 会制造虚假安全感；必须显式降级并留下可检测状态 |
| 失败迁移自动回滚所有更早迁移 | 越界补偿会把一次失败放大为不可控的数据丢失 |
| 回滚时删除历史行 | 失去审计；应保留 `ROLLED_BACK` 状态并用 attempt 区分 |
| `repair` 自动猜测修复方式 | 修库是不可逆操作，必须由人显式选择 |
| 多个 schema 变更器默认共存 | 同一列被 ALTER 两次 / schema 不确定；必须单一 owner |
