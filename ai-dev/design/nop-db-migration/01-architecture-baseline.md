# nop-db-migration 架构基线

**范围**：`nop-persistence/nop-db-migration` 的引擎、迁移模型运行时、账本与平台集成边界
**状态**：active（目标架构）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。
> 愿景与不可违反的性质见 [00-vision.md](00-vision.md)；模型语义见 [02-migration-model.md](02-migration-model.md)；方言与 DDL 见 [03-dialect-and-ddl.md](03-dialect-and-ddl.md)；执行与恢复细节见 [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md)。
> 涉及 Gate 的结论是推荐设计；最终选项、裁决人与状态只住 v2 roadmap 的 Gate 表。

---

## 一、设计结论

1. **一个引擎、三入口同源**：启动期 IoC bean、`nop-cli` 子命令、编程 API 共用同一套解析、计划、校验与执行路径；不存在第二套“CLI 专用逻辑”。
2. **迁移是语义模型，不是 SQL 文本**：变更类型表达表、列、约束、索引、视图、数据与 EQL；DDL 由 `DdlSqlCreator` + `IDialect` 渲染；SQL 只是显式逃生舱。
3. **账本记录到变更级**：一次迁移的每个变更都有独立状态（`SUCCEEDED` / `ALREADY_SATISFIED` / `FAILED` / `COMPENSATED` …），它不是“整个迁移成功/失败”的布尔值。这是断点续跑、精确幂等与有界补偿的基础。该优势在**可守卫的结构变更**上成立；无守卫的数据/SQL 变更保证的是“不盲重放、状态可见、可补偿或显式待修”。
4. **重放安全是变更类型的声明属性**：引擎在重试前必须知道一个变更能否重放、是否已被满足、是否只能人工裁定；禁止把失败迁移从头 blind replay。
5. **锁与事务来自平台**：整轮命令用 `IResourceLockManager` 互斥；迁移单元用 `ITransactionTemplate` 包装；方言是否支持 DDL 事务由 `DialectFeatures` 能力位决定，不支持时进入检查点协议而不是假装原子。锁管理器需要平台初始化完成后才可用；没有锁管理器的独立进程使用方言模板化、带租约的守卫表回退。
6. **可逆性是模型契约**：每个变更类型声明逆变更或显式 `impossible`；数据类变更有选择地捕获 before-image；失败补偿只作用于失败迁移的成功前缀，永不自动回滚更早的迁移。

## 二、问题与动机

版本化数据库迁移工具的难点不在“执行 SQL”，而在失败之后的语义：

- 进程在第三条变更后崩溃：数据库里前两条已生效，账本里却没有任何记录。
- 迁移在非事务 DDL 的库上失败：前半段已提交，工具只能提示“恢复备份”。
- 两个实例同时启动：两边都看到“未执行”，于是各执行一次。
- 有人手工改过库：工具无法判断“已满足”还是“结构漂移”。
- 回滚：只有手写 down 脚本，且没人验证它和 up 是否对称。

Flyway 与 Liquibase 分别用“整轮锁 + 历史表状态机”和“changeset 事务 + 显式 rollback”解决了其中一部分，但它们的恢复粒度仍是迁移/changeset 级，失败后的默认出路仍是人工修库。本设计把恢复粒度下沉到变更级，并把“已满足 / 可重放 / 必须补偿 / 必须人工”变成模型中的显式契约。

## 三、分层架构

```mermaid
flowchart TB
    subgraph Authoring["作者面"]
        ORM[ORM 模型 *.orm.xml]
        MIG[迁移文件 *.migration.xml / json / yaml]
        DELTA[Delta 覆盖层]
    end

    subgraph Resolution["解析与计划"]
        SRC[IMigrationSource<br/>VFS 发现 + XDSL 解析]
        RES[IMigrationResolver<br/>版本/可重复/context/label]
        VAL[IMigrationValidator<br/>checksum/缺失/乱序/脏状态]
        PLN[IMigrationPlanner<br/>待执行计划 + 渲染预览]
    end

    subgraph Execution["执行"]
        LCK[IMigrationLock<br/>IResourceLockManager]
        TXN[IMigrationTransaction<br/>ITransactionTemplate]
        LED[IMigrationLedger<br/>history + change 账本]
        REN[IMigrationRenderer<br/>DdlSqlCreator / IDialect / EQL]
        EXE[IMigrationChangeExecutor<br/>IJdbcTemplate / IOrmTemplate]
        REC[IMigrationRecovery<br/>补偿 / 待修 / 续跑]
    end

    subgraph Surfaces["入口"]
        BOOT[启动期 IoC bean]
        CLI[nop-cli 子命令]
        API[编程 API]
    end

    subgraph Generation["模型驱动闭环"]
        DIFF[OrmDbDiffer]
        GEN[迁移文件生成器]
    end

    ORM --> DIFF --> GEN --> MIG
    MIG --> SRC
    DELTA -.覆盖.-> SRC
    SRC --> RES --> VAL --> PLN
    BOOT --> PLN
    CLI --> PLN
    API --> PLN
    PLN --> LCK --> TXN --> EXE
    REN --> EXE
    TXN <--> LED
    EXE --> REC --> LED
```

方言不是单独一层，而是渲染器与执行器的属性：`IMigrationRenderer` 持有目标 `IDialect`，`IMigrationChangeExecutor` 通过 `IJdbcTemplate` 获得同一 querySpace 的方言。这样不存在“方言层”和“执行层”各自判断数据库的两套逻辑。

## 四、核心对象与职责

| 对象 | 职责 | 不负责 |
|---|---|---|
| `IMigrationEngine` | 命令门面：`migrate` / `plan` / `validate` / `info` / `repair` / `baseline` / `rollback` / `generate` / `upgrade-ledger` | 不解析文件、不拼 SQL、不写账本 |
| `IMigrationSource` | 按配置位置从 VFS 发现迁移资源并解析为迁移模型；Delta 覆盖由资源存储完成 | 不做版本筛选、不校验 |
| `IMigrationResolver` | 版本/可重复迁移排序、重复检测、context/label/runOn 过滤、与账本状态合并为 `MigrationInfo` | 不执行 |
| `IMigrationValidator` | checksum、缺失、乱序、脏/失败/运行中、重复、方言不支持等问题的结构化判定 | 不自动修复 |
| `IMigrationPlanner` | 把待执行集合变成有序 `MigrationPlan`，每个条目带变更清单、检查点边界、逆计划摘要与风险标记 | 不写库 |
| `IMigrationLock` | 整轮命令的跨进程互斥；`withLock(querySpace, task)`；超时带持有者信息 | 不管理账本行 |
| `IMigrationTransaction` | 用 nop-dao 的事务模板包住迁移单元或变更单元；决定是否可回滚 DDL | 不感知迁移语义 |
| `IMigrationLedger` | 账本 schema 自愈、状态读写、带期望状态的状态迁移（fencing）、查询 `MigrationInfo` | 不执行迁移 |
| `IMigrationRenderer` | 把变更模型渲染为有序 `MigrationStatement`（DDL、已渲染 DML 或 EQL 编译后的 SQL），只经 `DdlSqlCreator` / `IDialect` / EQL 编译器 | 不执行、不写账本 |
| `IMigrationChangeHandler` | 每种变更类型的契约实现：校验、渲染、守卫派生、逆变更、重放分类、before-image 需求 | 不管理事务 |
| `IMigrationChangeExecutor` | 通过 `IJdbcTemplate` / `IOrmTemplate` 执行渲染结果，绑定参数，翻译异常 | 不开连接、不提交事务 |
| `IMigrationRecovery` | 失败归类：回滚事务、补偿成功前缀、标记待修、生成 repair 选项 | 不静默重放 |
| `IMigrationCompensator` | 按逆注册表与 before-image 生成并执行逆操作，记录补偿结果 | 不回滚更早的迁移 |
| `IMigrationReporter` | 结构化事件与指标；默认 SLF4J | 不改变执行结果 |

对象之间的依赖方向是单向的：入口 → 计划 → 执行 → 账本/恢复；`IMigrationChangeHandler` 只依赖渲染上下文与模型，不依赖账本。

## 五、命令生命周期

### 5.1 `migrate`

行为契约（不变量，执行顺序由实现决定）：

1. 整轮命令持有 querySpace 的迁移锁，并强制走主数据源（`ReadWriteHint.runWithPrimary`）；账本与元数据读取不得路由到只读副本。
2. 持锁后先完成账本引导（建表/自愈/升级 marker 门禁），再重新读取账本快照、校验、计划；校验失败或存在待人工裁定的状态时不执行任何变更。
3. 方言支持 DDL 事务时，一个迁移单元的“变更执行 + 账本落账”在同一 `REQUIRES_NEW` 事务内，失败即整体回滚。
4. 方言不支持 DDL 事务时，不注册迁移单元事务：先写 `RUNNING` 意图，再逐变更执行并写检查点，每次账本写入以 `runWithoutTransaction` 独立提交。
5. 任一变更失败后，恢复决策表决定“可续跑 / 可补偿 / 必须待修”；`DIRTY` 状态下不执行后续迁移。
6. 一个变更在“执行成功”之前不得出现 `SUCCEEDED` 账本行；一个迁移在全部变更成功之前不得出现 `SUCCEEDED` 历史行。

先锁后引导：引导是命令的数据库效果，且升级 marker 的检查与执行必须处于同一互斥域，否则并发的账本升级会形成 check-then-act 竞态。锁层级固定为整轮锁 → 账本 DDL 守卫 → 版本写守卫。

失败时由恢复层接管（§八），不进入下一条迁移，直到状态被显式修复。

### 5.2 `plan` / `validate` / `info`

- `plan` 是**只读**命令：解析、校验、按需渲染，但不写账本、不执行、不引导账本、不捕获 before-image。它以 `info` 的十二状态为唯一状态词表，把每个版本键映射为七类视图（待执行/已应用/失败/缺失/乱序/基线/忽略）加显式 `NONE`（没有迁移模型的账本孤儿）；每个版本键恰好一个 `{action, reason, executable}`，`executable` 当且仅当该版本被选中、单元决策为执行且无阻断问题。摘要用统一词表：七类 + `none` 计数、单独计数的 `running`（`RUNNING`/`ROLLING_BACK`）、派生的 `attention`。每条变更带重放分类、原子性、可逆性、守卫声明、逆计划摘要与风险标记；`plan` 不求值守卫、不评估前置条件，需要锁内精确性时用 `migrate --dry-run`。账本结构不匹配（含 v1 形态）只作为 `LEDGER_SCHEMA_MISMATCH` 问题报告，不渲染 SQL。
- `validate` 是**只读**命令：只产生结构化问题清单，不修库、不改账本。并发迁移期间的结果是快照；`migrate` 在锁内会重新校验，不把快照当授权。
- `info` 把账本状态与已解析迁移合并为逐条 `MigrationInfo`（状态、checksum、安装时间、耗时、错误摘要），供 CLI 表格/JSON 输出。
- `plan --sql` 与 `migrate --dry-run` 的区别：前者离线快照，后者在锁内、基于最新账本渲染，二者共用同一个 `IMigrationRenderer`（A9）。dry-run 的精确语义：持整轮锁（登记为 COMMAND 的 `migrateDryRun` 入口），复用与真实执行同一套接管探测、只读残留分类、锁内预检、单元决策、前置条件与守卫求值，只渲染不执行、零账本/零数据库写入（锁载体自身的平台簿记除外）；遇残留只读分类并阻断，不 finalize、不写 `DIRTY`。dry-run 对每个条目报告等价域：`IN` 表示其语句序列与真实执行逐条一致（由测试比对）；`OUT` 命名排除类别（跨变更状态依赖 / 依赖账本的前置条件 / 依赖前序变更对象的守卫 / 逻辑 schema 投影），域外条目仍显示但不声称等价。`--fake` 与 `--dry-run` 在 CLI 与引擎两级类型化互斥。

### 5.3 `rollback`

行为契约：

1. 持锁并强制主库；恰好一个选择器（`--last` / `--count N` / `--to V`，`--version V` 是保留的兼容别名），按版本比较器而不是字符串序降序选择已应用版本。baseline 行排除且不阻塞；fake / `MARKED_RAN` 行被选中即整个命令类型化拒绝。
2. 任何写入前完成全部预检：下界之上的 history 行状态门、迁移模型唯一可解析、`rollback/impossible=true` 拒绝、每个正向位置都有逆操作且可渲染、破坏性逆操作已授权、无 `RUNNING` 行。任一失败零写入、零 DDL。
3. 每个版本一条独立回滚运行记录（attempt），再按变更逆序执行逆操作；已 `SUCCEEDED` 的逆操作行与已 `COMPENSATED` 的正向行跳过，`ALREADY_SATISFIED` 的正向位置不产生逆操作。
4. 逆操作优先取显式 `<rollback>`，否则取逆注册表；`IMPOSSIBLE` 或未授权的破坏性逆操作立即停止。
5. 全部成功才置 `ROLLED_BACK`；任一失败置 `DIRTY` 并停止，不回滚更早版本，已完成记录保留。`DIRTY` 不能由回滚命令直接续跑（先经 `repair` / `--resume`）；`ROLLING_BACK` 只能由 `--version V` 在同一 attempt 内续跑。

回滚是独立命令，有自己的运行记录（attempt）与变更行；它引用并补偿正向尝试的变更行，不覆盖它们。选择、预检、dry-run 与失败/重入语义以 [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md) §6.3 为准。失败补偿的边界见 §八。

命名契约：回滚运行写入 history 的 `attempt`（本行所属运行）与 `attempt_kind=ROLLBACK`，被补偿的正向 attempt 保留在 `apply_attempt`，不被回滚 attempt 覆盖；每条逆操作写入 change 行（`run_kind=ROLLBACK`、`attempt`=回滚 attempt、`apply_attempt`=被补偿的正向 attempt）。逆操作成功后，对应正向行写 `compensated_by_attempt`（指向回滚 attempt）并推进到 `COMPENSATED`；逆操作失败时正向行记 `COMPENSATION_FAILED`，且不写 `compensated_by_attempt`。可重复迁移只补偿当前 `apply_attempt` 的正向行，更早 attempt 仅保留审计。

**repair 补偿的命名例外**：`repair --compensate` 的补偿运行不改变 history 行的 `attempt` / `attempt_kind`，history 保持被补偿的 APPLY attempt；补偿 attempt 只存在于 change 行（`run_kind=ROLLBACK`、`attempt`=补偿 attempt、`apply_attempt`=被补偿的正向 attempt），正向行只写 `compensated_by_attempt`。理由：repair 的后续前置继续按 APPLY attempt 判定（重入、`--mark-applied`、`--remove-failed`），把 history 改成补偿 attempt 会让这些前置失效、使二次 `--compensate` 无法重入；补偿运行的可见状态就是 history 的 `DIRTY`，不需要 `ROLLING_BACK`。普通 `rollback` 命令不适用该例外，仍按上面的命名契约写 history attempt。

### 5.4 `repair` / `baseline`

- `repair` 是**显式**操作，子动作互相独立：`--resume`（用守卫从第一个未成功变更继续，仅当剩余变更可重放）、`--compensate`（补偿成功前缀）、`--mark-applied`（只改账本，标记 fake）、`--align-checksum`、`--remove-failed`。每个动作写入账本并产生审计事件；不存在“repair 自动猜”。
- `baseline` 在指定版本写入基线行，之后低于基线的迁移按策略忽略或报错；它不执行任何 DDL。

## 六、账本与状态机

### 6.1 账本模型

账本由**一个 ORM 模型**拥有，DDL 由 `DdlSqlCreator` 从 `IEntityModel` 渲染，不再存在手写建表 SQL 与 ORM 模型两份定义。列定义以该 ORM 模型为唯一事实源，本档只定义实体的职责与身份契约。

两个实体：

| 实体 | 粒度 | 职责 |
|---|---|---|
| `MigrationHistory` | 每个迁移版本一行 | 当前状态、当前 attempt、checksum 与算法版本、迁移类型、脚本位置、安装审计、错误摘要、baseline/fake 标记 |
| `MigrationChange` | 每个运行的每个变更一行（正向与回滚） | 变更身份、序号、类型、状态、守卫结果、重放分类、耗时、错误摘要、before-image、被哪次回滚补偿 |

身份与约束：

- `MigrationHistory` 以 `version` 为身份，只保留每个版本的最新状态；完整审计在 `MigrationChange`。
- 每个版本有一条单调递增的 attempt 序列：history 行的 `attempt` 是本行所属运行，`attempt_kind` 区分 `APPLY` / `ROLLBACK`，`apply_attempt` 指向当前已应用的正向 attempt。
- `MigrationChange` 的身份是 `(version, attempt, change_id)`：`attempt` 是产生该行的运行，`run_kind` 区分 `APPLY` / `ROLLBACK`。正向行 `apply_attempt = attempt`；回滚行 `apply_attempt` 指向被补偿的正向 attempt。
- 回滚不重写正向 attempt，也不覆盖正向变更行；回滚在变更行上记录 `compensated_by_attempt`（只出现在被成功补偿的正向行），因此回滚可重入且不会重复补偿已完成项。
- 可重复迁移的账本身份是稳定的 `R__<description>` 键，不用描述文本裸值。
- `MigrationHistory` 的 `version` 唯一；`MigrationChange` 的 `(version, attempt, change_id)` 唯一。
- repair 补偿的例外：补偿 attempt 只写在 `MigrationChange` 上，`MigrationHistory` 保持被补偿的 APPLY attempt 与 `DIRTY` 状态（见 §5.3）。

**before-image 的存储与读取边界**（见 [02-migration-model.md](02-migration-model.md) §七）：

- before-image 属于 `MigrationChange`：头部（状态、已捕获方面、原因）是可单独读取的小列，图像内容是可空 CLOB。头部是唯一事实源；内容文档只含身份与 payload，重复头部字段时必须与列相等，否则视为不可读。
- 标准账本读取（history/change 行、残留扫描、repair、rollback 计划）**永不投影内容列**；只有逆生成器在同一次调用内通过内部 seam 读取内容。内容永不进入日志、错误消息或指标。
- 新增列是可空加列，属于账本既有的「只加列/建索引」自愈加列范围，不需要新的升级阶段；旧行缺列即为「未捕获」，不是损坏。

引导与自愈：

- 表结构自愈只做“加列/建索引”：`existsColumn` 探测 + `DdlSqlCreator.addColumn`，永不自动删列、改名或改类型。
- 旧账本（不同主键或含已废弃列）先做结构指纹检查；不兼容时抛 `LEDGER_SCHEMA_MISMATCH`，只有显式的 `upgrade-ledger` 命令可以升级，绝不静默并存。升级是分阶段、可重入的（marker 记录阶段），未完成时 `migrate` / `rollback` 一律拒绝；详见 [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md) §7.7。
- 升级 marker 表（`nop_db_migration_ledger_upgrade`）是升级机制表，不是本账本的两张数据表（history + change）：它只记录一次显式升级的阶段、源表/源形态、时间与行数计数，单行、常驻，`DONE` 后保留供审计，只有显式 cleanup 才随 `*_v1` 备份一起删除。marker 有独立引导路径：在 v1 账本被指纹判定为不兼容时，先只建 marker 表并记录 `DETECTED`，再触碰账本表。
- 运行期行访问经 `IJdbcTemplate`（可用 ORM 模型元数据生成列名，不手写列清单）；账本必须在 ORM session 之前、CLI 独立进程中都可读写。

### 6.2 状态

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> RUNNING: beginMigration
    RUNNING --> SUCCEEDED: completeMigration
    RUNNING --> FAILED: change failed (transaction rolled back)
    RUNNING --> DIRTY: crash / non-transactional partial
    SUCCEEDED --> RUNNING: repeatable rerun (new attempt)
    FAILED --> RUNNING: repair --resume
    FAILED --> PENDING: repair --remove-failed
    DIRTY --> RUNNING: repair --resume (guards ok)
    DIRTY --> SUCCEEDED: repair --mark-applied
    DIRTY --> PENDING: repair --compensate
    PENDING --> MARKED_RAN: baseline / precondition MARK_RAN
    PENDING --> SUCCEEDED: migrate --fake (fake=true)
    SUCCEEDED --> PENDING: rollback --fake (fake row only)
    MARKED_RAN --> PENDING: rollback --fake (non-baseline only)
    SUCCEEDED --> ROLLING_BACK: beginRollback
    ROLLING_BACK --> ROLLED_BACK: completeRollback
    ROLLING_BACK --> DIRTY: compensation failed
    ROLLED_BACK --> PENDING: next migrate
```

变更级状态：`PENDING`、`RUNNING`、`SUCCEEDED`、`ALREADY_SATISFIED`、`FAILED`、`COMPENSATED`、`COMPENSATION_FAILED`、`SKIPPED`。

变更级迁移：

| 边 | 触发 |
|---|---|
| （无行）→ `RUNNING` | 正向变更开始执行，或回滚逆操作开始执行（`run_kind` 区分） |
| `RUNNING` → `SUCCEEDED` / `FAILED` | 变更执行成功 / 失败 |
| （无行）→ `SKIPPED` | 同一运行中失败之后的变更不再执行，显式记账 |
| `SUCCEEDED` → `COMPENSATED` / `COMPENSATION_FAILED` | 逆操作成功 / 失败 |
| `COMPENSATION_FAILED` → `COMPENSATED` | 新的回滚运行重试逆操作并成功 |
| `RUNNING` → `ALREADY_SATISFIED` | 守卫判定效果已满足（跳过执行） |
| `RUNNING` → `PENDING` | 崩溃恢复把残留运行行退回待定 |

history 的 `FAILED` / `DIRTY` 复位只允许由显式的 `repair` 子动作执行；普通 `migrate` / `rollback` 不得走这些边，遇到时以类型化错误拒绝，而不是静默跳过或自动重试。

**fake-only 边表**（`migrate --fake` / `rollback --fake` 专用；普通与 repair 面都不可达）：

| 边 | 触发 | 条件更新谓词 | 普通命令可达性 |
|---|---|---|---|
| `PENDING → SUCCEEDED` | `migrate --fake --version V`：单条条件更新，`fake=true`，同一次更新分配 APPLY attempt（`attempt=apply_attempt=旧值+1`），不经过 `RUNNING`、不写 change 行 | `version + PENDING + attempt` | 否：普通 `migrate` 的 `PENDING → SUCCEEDED` 是 `INVALID` |
| `SUCCEEDED → PENDING` | `rollback --fake --version V` 取消 `SUCCEEDED+fake` 标记：清 `fake`（回到 null），不改 attempt / `apply_attempt` / checksum | `version + SUCCEEDED + attempt + fake=true` | 否：普通 `rollback` 走 `SUCCEEDED → ROLLING_BACK` |
| `MARKED_RAN → PENDING` | `rollback --fake --version V` 取消非 baseline 的 `MARKED_RAN` 标记 | `version + MARKED_RAN + attempt + baseline 非 true + fake 非 true` | 否：普通与 repair 面均为 `UNSUPPORTED` |

这三条边只由 `LedgerStateMachine` 的 fake 专用分类器放行；`historyTransition` / `repairHistoryTransition` 的结论不变。fake 写仍是 fencing 条件更新：0 行是类型化的并发冲突，不重试。

补偿不引入新状态：`repair --compensate` 运行期间 history 保持 `DIRTY`，全部逆操作成功后走既有的 `DIRTY → PENDING`，部分成功或失败保持 `DIRTY`；补偿 attempt 只在 change 行，不改变 history 的 attempt/`attempt_kind`（§5.3）。不使用 `ROLLING_BACK` 表达补偿，也不存在 `COMPENSATING` 状态。

### 6.3 Fencing

所有状态迁移都是条件更新：`UPDATE ... SET state=?, attempt=? WHERE version=? AND state=? AND attempt=?`（change 行以主键 + 期望 state 为条件）。更新 0 行即“别人先改了”，按并发冲突响亮失败，不覆盖。该模式与平台已有的迁移作业状态存储一致（期望相位谓词 + 二次 load 消歧）。账本行的写入仍在迁移锁内，fencing 是第二道防线，不是替代锁。

- **首个 PENDING 行**：`insert-if-absent`（`version` 主键）。唯一冲突时不重试：二次读取该行并以类型化冲突退出，不执行迁移。
- **attempt 分配**：单次条件更新同时完成 `attempt = attempt + 1` 与期望状态校验；0 行只做二次 load 诊断，然后抛类型化冲突（携带期望与实际 state/attempt），禁止重试该迁移。
- **禁止 retry**：冲突后的重试可能重复执行同一迁移，因此重试只能由人通过 `repair` 显式发起。
- **写序与提交点**：先写 change 行（意图 → 执行 → 结果），最后写 history 行；history 状态是提交点。多语句之间不保证原子，事务边界由执行层提供；没有事务时崩溃会留下可检测的 `RUNNING` 残留，而不是不可见的半完成状态。

## 七、锁与事务

### 7.1 锁

- **主路径**：`IMigrationLock` 由 `IResourceLockManager` 实现，资源名 `db-migration/<querySpace>`，holder 含实例标识。该路径要求平台 IoC/ORM 初始化完成；启动 bean 由 `ioc:after` 保证顺序。
- 若默认锁管理器依赖 ORM session，迁移命令必须在平台初始化之后运行；账本的 `IJdbcTemplate` 访问本身不依赖 ORM session。守卫表回退用于确实无法完成平台初始化的独立进程。
- **租约续期由迁移引擎负责**：锁管理器只提供 `tryLockWithLease` / `tryResetLease`，不自动续期。`IMigrationLock` 在持锁期间按租期的三分之一周期续期；续期失败立即中止命令，不再执行任何变更。锁等待超时只限制“获取锁”，不限制命令总时长；长迁移由续期保证持锁。
- **回退**：没有锁管理器 bean 的独立 CLI/bootstrap 场景，使用带租约的守卫表单行锁（资源名主键、owner、租约到期时间、fencing version、原因与时间戳）。建表、读行、抢占、续期、释放 SQL 全部由迁移模块自有的方言模板渲染（`/nop/db-migration/xlib/lock.xlib`，按需以 `lock_<dialect>.xlib` 覆盖），经 `IJdbcTemplate` 执行；不使用数据库名分支，也不在引擎内实现 advisory lock。获取为条件 INSERT，失败后读行并对过期行做条件 UPDATE 抢占；续期与释放都是 owner + version 条件更新，释放 0 行即视为失去锁。过期判定在条件语句内由数据库 `CURRENT_TIMESTAMP` 求值，新租约写 `max(数据库时钟) + 租期`。并发首建为“先探测存在性、再普通建表、失败后复核存在性”，不按错误码/错误文本分类，也不使用条件建表子句。旧的无租约守卫表不再读写，残留行由运维清理。
- **范围**：整轮命令（migrate / rollback / repair / baseline），不是单行写入。所有写账本或执行 DDL 的命令都持整轮锁，只读命令不持整轮锁且不得写库；命令外壳统一走一个锁包装，任何命令不得绕过。写入口与只读入口的登记规则见 [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md) §8.5。
- **锁层级**：整轮锁 → 账本 DDL 守卫 → 版本写守卫。账本引导在整轮锁内执行（§5.1）。
- **与事务的边界**：锁在事务之外。命令先获取整轮锁，再进入任何迁移单元事务（`REQUIRES_NEW`），事务提交或回滚后才最终释放；锁的获取、续期与释放从不加入调用方的环境事务，调用方事务必须被挂起或断言不存在。续期线程不参与任何事务，并在自己的主库 hint 上下文内运行。
- **多 querySpace**：每个 querySpace 使用独立的锁子图。多库命令按 querySpace 字典序逐个执行：获取 → 执行 → 释放，再处理下一个；同一时刻最多持有一把迁移锁，不并行持有。跨 querySpace 的原子性不支持（见 00-vision §四），失败按 querySpace 隔离报告。主路径的锁存储在平台缺省 querySpace（`nop_sys_lock` 所在库），回退路径的守卫表在迁移目标 querySpace；跨库部署时二者不在同一库，不能假设锁一定在目标库。

### 7.2 事务

- **事务模板的唯一来源是 JDBC 接缝**：命令从 `jdbcTemplate.txn()` 取 `ITransactionTemplate`，`MigrationContext` 不新增第二个模板字段；取不到时类型化失败，不回退到全局单例、不静默降级为非事务。
- **effective querySpace 只归一一次**：命令入口把 querySpace 归一（空即 `default`）后，命令期间以 `QuerySpaceEnv` 固定该值，使 `JdbcTemplateImpl` 的动态 remap 恒等；锁资源名、账本访问、txnGroup 与方言解析共用同一个值。remap 与命令不一致时类型化拒绝。方言从 `jdbcTemplate.getDialectForQuerySpace(effectiveQuerySpace)` 解析，与 context 声明的方言按名称不一致即类型化拒绝。
- **作用域分离（每个作用域只做一件事）**：锁获取、账本引导、单元前的账本读取/校验/计划与种子行、锁释放各在独立的 `runWithoutTransaction` 作用域内执行；每个作用域进入后必须确认该 querySpace 没有已注册/已打开的事务，否则类型化拒绝（挂起不可保证时绝不加入调用方事务）。作用域结束（调用方事务恢复）后才进入迁移单元。禁止在挂起作用域内再开启事务。
- **支持 DDL 事务**时，迁移单元经 `runInTransaction(querySpace, REQUIRES_NEW, work)` 执行；单元范围从 `beginApply` 到终态 `finishApply`。`REQUIRES_NEW` 保证迁移不被调用方的事务静默包住，也不把调用方的失败语义带进迁移；进入单元后必须确认拿到的是已打开的事务。
- **DDL 事务能力是方言能力位**：`DialectFeatures` 的 `supportDdlTransaction`（缺省 false，只有经过真库验证的方言置 true）。不支持时不得声称原子，改用 §八 的检查点协议。MySQL/Oracle/H2 等 DDL 隐式提交的方言永远为 false。
- 支持 DDL 事务时：变更执行与账本写入在同一事务内，失败即整体回滚，账本不会留下半完成行。单元内任何失败都必须抛出单元以强制回滚；`failOnError` / `failFast` 只决定单元外是否继续下一条迁移，绝不在单元内把失败吞成“继续”。
- **失败强制回滚**：不依赖“异常缺省恰好会回滚”。`notRollback` 的 `NopException` 与 `Error` 也必须使单元回滚（把事务标记为只能回滚，或等价的强制手段），绝不提交失败单元。
- **回滚后的状态记录**：单元事务回滚后，history 回到单元前状态（通常 `PENDING`）；随后**另起 `REQUIRES_NEW` 单元**把 history 由 `RUNNING` 记成 `FAILED` 并写错误摘要。`beginApply` 之前失败保持 `PENDING`；可重复迁移在单元前已是 `SUCCEEDED` 时，失败后恢复 `SUCCEEDED`，绝不改记 `FAILED`；若重读仍是 `RUNNING`（隐式提交方言可能已把意图行提交），保留 `RUNNING` 交恢复流程，不在被回滚的单元里强写 `DIRTY`/`FAILED`。
- **提交结果未知**：提交报失败等于结果未知，必须在新连接上重读 history 行再分支：`SUCCEEDED` 报告“已提交”（不改写状态、不报“未提交”）；`PENDING` 按干净失败处理；`RUNNING` 保留交恢复流程。绝不把未知结果记成成功，也不强写 `DIRTY`。
- 不支持 DDL 事务时：**不注册迁移单元事务**，单元由 `runWithoutTransaction` 包住。变更执行经 `IJdbcTemplate` 的 `SUPPORTS`（无环境事务即自动提交），每次账本写入独立提交，按“先写意图、再执行、后写结果”的顺序记录；崩溃留下的 `RUNNING` 行在下次启动时被识别为 `DIRTY`。有成功前缀的失败记 `DIRTY`，无前缀记 `FAILED`；`DIRTY` 永远停止命令，`failOnError` / `fail-fast` 只决定 `FAILED` 之后是否继续。账本写失败立即中止，结果行写失败时保留 `RUNNING` 待修状态，不重试也不继续后续变更。
- 整轮迁移在 `ReadWriteHint.runWithPrimary` 内执行：账本、元数据探测与 DDL 都走主库，禁止读写分离把只读查询路由到从库。
- 任何执行器都不得自行打开 `Connection`、设置 autocommit 或 commit/rollback；事务边界只有协调器一处。

## 八、失败与恢复

失败分三类：

| 类别 | 判定 | 处理 |
|---|---|---|
| **事务内失败** | 迁移单元在支持 DDL 事务的方言上运行 | 事务回滚；账本随事务回滚；另起单元记录 `FAILED` 与错误摘要；无需补偿。可重复迁移恢复此前的 `SUCCEEDED` |
| **提交结果未知** | 单元提交报失败 | 新连接重读 history：`SUCCEEDED` 报已提交、`PENDING` 按干净失败记录、`RUNNING` 交恢复流程；不写 `SUCCEEDED`、不强写 `DIRTY` |
| **部分完成** | 非事务 DDL，失败变更之前已有成功变更 | 成功前缀全部可补偿且非破坏性 → 逆序补偿并记 `COMPENSATED`；否则 `DIRTY` + 可选动作清单 |
| **崩溃残留** | 启动时发现 `RUNNING` 行且无活进程持锁 | 恢复期残留处置以 `04` §五 为准 |

硬规则：

- **禁止 blind replay**。一个迁移只有在“全部未完成变更都是可重放/可守卫”时才允许 `--resume`；否则必须先补偿或人工裁定。
- **补偿只限失败迁移的成功前缀**，永不跨迁移。
- **补偿失败即 `DIRTY`**，不得继续执行后续迁移。
- **`failOnError=false` 只影响“是否继续执行后续迁移”**，不能让失败迁移被记成成功。
- **阻塞性校验不受 `failOnError` 影响**：checksum 不匹配、缺失迁移、乱序、`DIRTY`/`RUNNING`、方言不支持、未知变更类型、前置条件 `HALT` 永远停止命令。

## 九、模块边界与依赖

```mermaid
flowchart LR
    CLI[nop-cli-core] --> DBM[nop-db-migration]
    BOOT[启动期 bean] --> DBM
    DBM --> DAO[nop-dao]
    DBM --> ORM[nop-orm]
    DBM --> EQL[nop-orm-eql]
    DBM --> CORE[nop-core / nop-xlang]
    DBM -. SPI .-> DIFFSPI[ISchemaDiffProvider]
    DBM -. SPI .-> METASPI[ISchemaMetaProvider]
    DBM -. 默认实现 .-> DIFFSPI
    DBM -. H2 回读实现 .-> METASPI
    CLI -. 装配 .-> DIFFSPI
    CLI -. 装配 .-> METASPI
    CLI --> DBT[nop-dbtool-core]
    DBM -. DIFF 实现与 gen 作者辅助 .-> DBT
    DBM --> LOCKAPI[nop-commons lock API]
    SYS[nop-sys-dao] -. 注入 .-> LOCKAPI
```

- `nop-db-migration` 不依赖 `nop-sys-dao`（锁实现经接口注入）、不依赖 `nop-cli-core`。
- **逻辑 schema 投影边界（lead 2026-12-27，WI22 Deferred #1）**：投影为最小形态——`ProjectionPreflight` 的 `entitiesCreated ∪ existsTable` 窗口（同迁移/run 内先建后引用 + 目标库已应用表）。窗口外语义（临时 ORM 片段、删除列窗口）不投影；重启判据：(i) 引擎内出现窗口外投影真实消费路径 (ii) 库侧可回读重建窗口外语义的证据面 (iii) 显式产品诉求——全部满足才立 plan。评估见 analysis 2026-12-27 projection-rename-probe-evaluation。
- **`nop-dbtool` 的实际边界**：引擎运行时（core / executor / ledger / lock）不依赖 `nop-dbtool-core`，diff 经 `ISchemaDiffProvider` / `ISchemaMetaProvider` SPI 由 CLI 层组合；但 `gen` 作者辅助包（迁移文件生成）与 diff SPI 默认实现（`DefaultSchemaDiffProvider`，经 `io.nop.dbtool.core.diff.*` 的 `OrmModelDiffer`/`IDiffValue` 结构化中间层）当前编译依赖 `nop-dbtool-core`（WI19 后实测边界，见 analysis 2026-12-27 评估报告）。该依赖的最终拆分归 CLI/工具层，核心引擎不因“模型驱动生成”反向依赖工具模块。
- CLI 层已有 `nop-dbtool-core` 与 `nop-db-migration` 两侧依赖，是组合 `generate` 的正确位置。
- **平台契约扩展是显式交付物，不是“现成复用”**：nop-orm 的最小 DDL 输入模型与缺失 xlib 标签、`dialect.xdef` 的迁移能力位、以及必要时的 nop-dao 元数据 SPI，都要在 roadmap 中单独立项并承担回归面。
- 两个 SPI 的职责必须分开：`ISchemaDiffProvider` 输出**语义差异模型**（用于 `generate`），不是已渲染的 DDL 字符串；`ISchemaMetaProvider` 提供索引/视图/外键/列细节等元数据（用于诊断、显式回滚与 `repair --compensate`）。二者都不驱动自动失败补偿。语义 diff 的接口与默认实现都在 nop-db-migration（实现侧基于 nop-dbtool 的结构化模型级 diff 中间层投影语义变更，nop-dbtool 保持渲染器角色、公共 API 不变），CLI 只做装配与选项映射，不承载 diff 逻辑。

### SPI 契约：`ISchemaDiffProvider` / `ISchemaMetaProvider`

接口定义于 nop-db-migration（`io.nop.db.migration.api`），与默认实现同模块；CLI 层只装配。

**`ISchemaDiffProvider`**（输入/输出/失败语义）：

- 输入：旧 ORM 模型 + 新 ORM 模型（首版仅双模型 diff）；方言上下文由调用方传入，渲染不发生在 SPI 内。
- 输出：迁移模型语义 change 列表（`DbChangeModel` 域），限定 10 种可自动生成的结构变更 `createTable/dropTable/renameColumn/addColumn/dropColumn/alterColumn/createIndex/dropIndex/createView/dropView`；每个 change 携带逻辑表/列/索引名、列完整定义（类型/size/decimalDigits/nullable/default/主键标记）、querySpace 与 diff 诊断（rename 判定依据、`propIdSetChanged`/`suspiciousMassRename` 旗标透传）。`renameTable` 可被迁移模型表达（作者手写），但语义 diff 不自动判定。
- aspect-filter：支持按方面清单过滤比较范围（缺省全方面）；受限投影比较（如漂移检查对库侧回读模型）以受限方面清单调用。
- 判定边界：表级 rename 不自动判定——检测到「仅名字变、结构同」即类型化失败 `UNSUPPORTED_TABLE_RENAME`（列出新旧表名，提示手写 `renameTable`），永不产出 drop+create；列级 rename 沿用列名 pairing 证据，不可判定时产出 add+drop 并附诊断，不静默猜测；foreignKey/sequence/独立 uniqueKey 因迁移模型无对应 change 类型，按显式策略类型化拒绝或报告（fail 缺省 / report 半成品可见），永不静默丢弃、永不以 `sql`/`customChange` 逃生舱冒充。
- 首版默认实现的输入可见面（2026-12-25 实现裁定，`diff/DefaultSchemaDiffProvider`）：结构化投影以 nop-dbtool `OrmModelDiffer` 的实体级 diff（columns/uniqueKeys/indexes）为基底，因此 (a) `OrmModel` 不携带视图清单，`createView`/`dropView` 不在双模型 diff 的自动判定范围内（视图归作者手写或后续引入视图清单输入再扩）；(b) 结构化 diff 可见的超界类为 `uniqueKey`（幸存表上的唯一键增删改；新建表可内联一枚 uniqueConstraint），foreignKey/sequence 不在 `OrmModel` 结构化 diff 可见面内，待库侧投影（Phase 4）出现相应差异再按同一超界策略处理。
- aspect-filter 词表归 `SchemaDiffAspects`（tables/columns/columnTypes/nullability/defaults/indexes/uniqueKeys；空集=全方面，未知方面名类型化失败）；漂移检查的可恢复方面清单由该词表的子集表达。
- 失败语义：模型不可加载、两侧 querySpace 不一致、未知方面名 → 类型化错误；实现必须类型化失败，**不得返回空结果冒充“无差异”**。

**`ISchemaMetaProvider`**（三值语义）：

- 职责：仅为诊断输出、显式 `rollback` 与 `repair --compensate` 补齐元数据，不改变自动状态迁移/自动补偿判定。
- 输出：表存在性、列级 nullable/default/precision/scale/comment/PK 成员标记、索引（唯一性/列序/方法）、视图定义可用性、外键引用。每个方面一律三值：available / not-available（方言不支持探测）/ unknown；缺失绝不静默当「无」处理。
- 探测通道：全部经平台 JDBC 模板/数据集元数据与方言设施，零裸 JDBC。探测通道本身失败或坐标非法是类型化错误，与三值结果可区分。
- 首版实现：H2 `information_schema` 回读；未被任何闭环消费的方法允许 not-available 常量实现并在实现 javadoc 显式声明（三值语义保证可见、非静默）。生产装配（非测试实现注入）在真实消费方出现前保持缺省不注入。
- 渲染器、账本、执行器与锁都是**每 querySpace 一个子图**：不同 querySpace 可能是不同方言，禁止共享带方言状态的单例。
- 单 Maven 模块、分层包（`api` / `model` / `core` / `ledger` / `render` / `executor` / `precondition`）优先；在没有独立消费方之前不拆模块。

## 十、入口与配置

| 入口 | 形态 | 开关/顺序 |
|---|---|---|
| 启动期 | 普通 IoC bean + `@PostConstruct`（NopIoC 的 bean 内省支持该生命周期注解），不是 `ICoreInitializer` | `if-property nop.db.migration.startup.enabled`（缺省 false，独立于 CLI 的 `nop.db.migration.enabled`；为 true 时要求 `enabled=true` 且 schema owner 为 `migrate`）+ `ioc:after` ORM/dbtool 的相关 bean；删除旧的空 `ICoreInitializer` 服务注册，保证启动入口唯一 |
| CLI | `nop-cli db-migration <migrate|plan|validate|info|repair|baseline|rollback|upgrade-ledger|generate>` | 参数覆盖配置文件；输出支持文本与 JSON |
| API | `IMigrationEngine` bean 门面（以接口类型导出，不暴露具体实现） | 调用方提供 `MigrationContext` |

配置键（使用契约）：

- `nop.db.migration.enabled`（boolean，缺省 false；同时是 schema owner 的 `migrate` 旧开关）
- `nop.db.migration.startup.enabled`（boolean，缺省 false；只控制启动 bean，CLI 子命令不依赖也不触发它）
- `nop.db.migration.startup-fail-policy`（`fail` / `warn`，缺省 `fail`；`warn` 只覆盖迁移执行失败，配置与预检错误仍让启动失败）
- `nop.db.migration.locations`（资源路径列表）
- `nop.db.migration.query-spaces`（列表；缺省 `default`）
- `nop.db.migration.fail-fast`（boolean，缺省 true）
- `nop.db.migration.parse-mode`（`strict` / `legacy`，缺省 `strict`）
- `nop.db.migration.location-modes`（`path=mode` 列表，`mode` 为 `strict` / `legacy`；未列出的 location 取 `parse-mode`）
- `nop.db.migration.out-of-order`（`fail` / `ignore` / `execute`，缺省 `fail`）
- `nop.db.migration.baseline-version`（可选；有效基线的内存下界：低于等于它的已解析迁移被接管，不执行、不落种子行、不写账本行；显式基线行由 `baseline` 命令写入）
- `nop.db.migration.lock-provider`（`auto` / `resource-lock` / `guard-table`，缺省 `auto`；引擎 bean 初始化期解析一次，选定后运行期失败绝不切换载体）
- `nop.db.migration.lock-wait-timeout`（获取锁的最长等待，缺省 `30s`；不限制命令总时长）
- `nop.db.migration.lock-lease-time`（锁租期，缺省 `60s`；续期周期为其三分之一；合法值要求 `> 0` 且 `租期/3 >= 1ms`）
- `nop.db.migration.allow-destructive-rollback`（boolean，缺省 false）
- `nop.db.migration.sql-escape-hatch`（`forbid` / `allow`，缺省 `forbid`）
- `nop.db.migration.capture-before-image`（`never` / `destructive` / `always`，缺省 `destructive`）
- `nop.orm.schema-owner`（`init` / `auto-upgrade` / `migrate` / `none`；未设置时由已启用的路径开关推导）

布尔键一律按最终配置字符串精确等于 `"true"` 判定（与 `if-property` 相同，不做 `TRUE` / `1` / `y` 的宽松转换；YAML 布尔字面量由配置源转为 `true`）。命令类布尔选项对无法识别的拼写类型化失败，路径开关（`enabled` / `startup.enabled`）保持 `if-property` 的“非 `"true"` 即不启用”语义。

细粒度配置用 `@InjectValue`；功能开关用 `ioc:condition`/`if-property`，不用 `@InjectValue` 表达“整个功能开不开”。

**schema owner 唯一**：同一 querySpace 只允许一条 schema 演进路径（ORM init / dbtool auto-upgrade / 本迁移引擎）。nop-orm 的常驻仲裁 bean（`nopSchemaOwnerArbiter`，`ioc:force-init`，`ioc:before` ORM init 与 dbtool upgrade 两条 initializer）读取 `nop.orm.schema-owner` 与三个路径开关：

- 未显式设置 owner：由已启用开关推导（0 个 → `none`，1 个 → 对应 owner，≥2 个 → 启动失败并列出全部冲突开关与实际值）。
- 显式设置 owner：必须与已启用开关集合完全一致（`none` 要求全关）；不一致 → 启动失败，一次列出 owner 与全部冲突键及实际值。显式 owner 不静默覆盖旧开关。
- 布尔判定与 `if-property` 相同：最终配置字符串精确等于 `"true"` 才启用（不做 `TRUE`/`1`/`y` 的宽松转换）。
- owner 指向的模块（`auto-upgrade` → `nop-dbtool-core`，`migrate` → `nop-db-migration`）不在 classpath 时，同样类型化启动失败。
- 仲裁器只声明与校验 owner，不激活/停用路径：物理激活仍由各路径自己的 `if-property` 决定；解析结果只读暴露，启动入口消费已解析结果而不重新判定。

使用规则与推荐部署值见 `docs-for-ai/02-core-guides/orm-model-design.md`。`nop.orm.init-database-data` 是数据初始化，与 schema 演进正交。

**没有关闭 A7 失败的开关**：不存在 `strict=false` 或 `validate-checksum=false`。checksum 冲突的唯一出路是显式的 `repair --align-checksum`（写审计事件）。

配置优先级：变更/回滚上的显式属性 > 迁移头属性 > 全局配置。`fail-on-error` 是迁移头属性，只控制该迁移失败后是否继续后续迁移；它不能覆盖阻塞性校验。全局 `fail-fast=false` 不改变 `DIRTY` 必须停止的规则。

## 十一、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 保留手写历史表 SQL + ORM 模型双定义 | 两份事实必然漂移；账本自身不可信时一切上层语义都不可信 |
| 仅迁移级账本，失败后整条重跑 | 非幂等变更会重复执行；Liquibase/Flyway 的“repair 后重跑”正是要消灭的脆弱点 |
| 在引擎内自建 Flyway 式三层锁 | 平台已有 `IResourceLockManager`；只有无锁管理器时保留一个方言模板化、带租约的最小守卫表回退，不是第二套锁体系 |
| 在引擎内自建事务/连接管理 | 平台 `ITransactionTemplate` 已覆盖传播语义；自建会绕开 nop-dao 的异常翻译与连接治理 |
| 用 `dialect.getName()` 分支处理方言差异 | 名字判断无法表达能力差异，新增方言必须改代码；必须查 `DialectFeatures` 或模板 |
| 把 EQL 当 DDL 语言 | EQL 文法只有 DML；DDL 必须走语义变更 + 方言 DDL 模板 |
| 把裸 `.sql` 目录作为主路径 | 无法守卫、无法逆向、无法方言中立；只保留显式逃生舱 |
| 在核心引擎内依赖 `nop-dbtool` 做 diff | 反向依赖工具模块会固化错误的模块方向；diff 由 CLI 层组合 |
| 自动回滚更早的迁移 | 越界补偿把一次失败放大成不可控的数据丢失；只补偿失败迁移的成功前缀 |
| 没有租约的锁 | 崩溃即永久锁表，只能人工清理；Liquibase 的锁表就是反例 |
| 迁移读取走只读副本 | 账本/元数据读到旧值会把“已应用”误判为“未应用”，守卫也会误判；必须强制主库 |
| 允许 EQL/SQL 携带 `COMMIT` / `ROLLBACK` 或多语句事务控制 | 会绕开唯一事务边界，留下引擎无法解释的已提交状态；计划阶段即拒绝 |

## 十二、与已有设计的关系

- [00-vision.md](00-vision.md)：本档的性质与成功判据。
- [02-migration-model.md](02-migration-model.md)：`migration.xdef` 的 v2 契约与变更分类。
- [03-dialect-and-ddl.md](03-dialect-and-ddl.md)：方言能力位与 DDL 渲染。
- [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md)：检查点、恢复、回滚与运维细节。
- `ai-dev/design/nop-orm-data-migration-pipeline-design.md`：数据搬迁编排；与本引擎共享“显式状态机 + 断点 + 幂等”的思想，但对象不同。
- `docs-for-ai/02-core-guides/model-first-development.md`：ORM 模型与 schema 初始化/升级路径的平台使用规范。

`PENDING → MARKED_RAN` 是唯一的「已应用但未执行」边：前置条件 `MARK_RAN` 在 PENDING attempt-0 行上写入 `MARKED_RAN`，不分配 attempt、不写 change 行、不写 `SUCCEEDED`，并对可重复迁移与已有执行证据的行类型化拒绝。`MARKED_RAN` 参与 applied 判定，但跳过 checksum 比较，且被回滚选择门拒绝；`MARKED_RAN → PENDING` 只保留给显式的取消标记操作（`rollback --fake`），普通命令不得执行。
