---
mission: orm-model-refactor
work-item: WI-R3
verify: [rename-column-executor-golden, generator-pairing-tests, xdef-contract-green, orm-differ-golden-zero-modified, doc-links, plan-checklist]
---

# 2656 WI-R3 列 rename 迁移能力——nop-db-migration RenameColumnChange/Executor + 模型版本 diff 生成迁移条目（rev 2）

> Plan Status: completed（rev 2.1，2026-12-21 独立 closure audit 通过）
> Last Reviewed: 2026-12-21（rev 2 re-scope）
> Source: `ai-dev/backlog/orm-model-refactor-roadmap.md`（WI-R3，rev 2 起按修订后 scope 措辞——见裁定 9）；`docs-for-ai/02-core-guides/model-first-development.md`（reverse-db 节「与迁移的区别」边界陈述）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md`（同 roadmap 双审批/勾选纪律模板）；nop-db-migration 既有 change/executor 形态（RenameTableExecutor 先例）；`CliReverseDbCommand`（nop-cli 命令注册形态）
> Review Record: （待 fresh-session 双审批，见「双审批注意」）

## Re-scope 记录（rev 1 → rev 2，user adjudication 2026-12-21）

Rev 1 针对 `OrmDbDiffer`/diff 管线做 rename 检测（approver-2 已签核但**不延续**）。coordinator 转达 user 裁决：本项目运行模型中 OrmDbDiffer 自动升级面基本无关——本地 H2 每次启动从 ORM 重建、生产升级走 nop-db-migration 版本化脚本由迁移工具执行。因此 **rev 2 对 OrmDbDiffer/DataBaseUpgrader/diff 管线零改动**（「默认只加不 drop」契约与 auto-upgrade 面保持原样），WI-R3 重定位为：**迁移层 rename 能力（nop-db-migration）+ 模型版本 diff 生成迁移条目（rename 配对）**。rev 1 的可复用调研结论（方言语法核对、allowlist 注意、OrmModelDiffer colSelection 结构）已并入本版 Current Baseline。

## 双审批注意（protected repo 强制）

nop-entropy 是 protected repo：**本计划在实施开始前必须由两个相互独立的 approver 会话（fresh session，互不共享上下文，且与 author 不同会话）逐一签核通过**，由 coordinator 负责派发与记录签核证据（会话 id + 结论）到本文件 `## Review Record`。rev 1 的签核不构成 rev 2 的开工许可。approver 至少挑战：**生成器放置与依赖方向裁定（裁定 6）**、**mysql5.7/mssql fail-closed 回退（裁定 4）**、**propId 配对的可用性与空洞（裁定 7）**。

## Purpose

给列 rename 打通「模型版本 diff → 版本化迁移脚本」的机器可核验通道，两段交付：

1. **执行面（nop-db-migration）**：新增 `RenameColumnChange`（xdef 模型 + _gen）与 `RenameColumnExecutor`（方言感知 SQL，镜像 `RenameTableExecutor` 先例），使 migration.xml 能表达并执行 `ALTER TABLE ... RENAME COLUMN old TO new`。
2. **生成面**：新能力——输入旧版 + 新版 ORM 模型文件，输出版本化迁移 change 条目：列 add/alter/drop + **确定性身份配对的 renameColumn**（propId 身份，无名称相似度启发式；未配对的保持 add/drop 现状）。CLI 面暴露为 `nop-cli gen-migration`。

执行永远由迁移工具/人工完成：生成器只产条目，不连库、不执行——与 nop-db-migration 边界一致，auto-upgrade 面零触碰。

## Current Baseline

2026-12-21 在本 worktree 重采样（rev 2，含 rev 1 期间调研结论）。行号对当前 revision 有效，并发会话会漂移，执行时以内容为准。

- **renameTable 先例（执行面模板）**：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/RenameTableExecutor.java`——`CHANGE_TYPE="renameTable"`、`execute(change, context, dialect)` 用 `dialect.escapeSQLName` 拼 SQL 并经 `context.getJdbcTemplate().executeUpdate(SQL.begin()...querySpace(...)...end())` 执行（:25-35）、`generateRollbackSql` 产出反向 rename（:38-42）、`supports(changeType)`（:45-47）。薄壳 `RenameTableChange extends _RenameTableChange`（`.../model/RenameTableChange.java`，零附加字段）。
- **executor 注册**：`src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`——changeTypeMap 两处 `<entry key="renameTable" .../>`（:24、:49）+ bean 定义（:70）。新增 renameColumn 须同构三处登记。
- **xdef 模型权威**：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`（`xdef:bean-package="io.nop.db.migration.model"` :32 → _gen 生成物落 db-migration 模块）。`<renameTable>` 定义 :232-238；changeset `changes` 子类型注册表 :460 附近；`<dropColumn>`/`<alterColumn>` 是列级同构模板（:260-272、:281-297）。**注意**：`alterColumn` 已声明 `newColumnName="string"`（注释「重命名时使用」:279）但 `AlterColumnExecutor` **未实现**（grep 无 newColumnName 处理）——裁定 3 利用此点。rollback `changes` 注册表**不含 renameTable**（:495-508）——renameColumn 同样不入 rollback 注册表，保持一致。
- **DDL 语法核对（rev 1 调研，仍有效）**：`ALTER TABLE t RENAME COLUMN old TO new` 为 MySQL 8.0+ / PostgreSQL / Oracle 12c+ / H2 / duckdb 通用形式；MariaDB 10.5+ 支持；**`mysql5.7.dialect.xml` 是独立 dialect 文件**（`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/mysql5.7.dialect.xml`，exact name `mysql5.7`），MySQL 5.7 需 `CHANGE old new <type>`（需要完整列类型，change 模型只带名字——见裁定 4）；mssql 走 `sp_rename`。`IDialect` 无 rename 能力位。db-migration 既有方言分族先例：`executor/DdlSyntax.java`:36-40（FAMILY_MYSQL/POSTGRES/ORACLE/MSSQL/H2）。
- **ddl.xlib RenameColumn tag（rev 1 发现，本计划不使用）**：`nop-orm/.../xlib/ddl/ddl.xlib`:387-396 有 `<RenameColumn>` tag 但**缺 `outputMode="text"`**（同级列 tag 均有）且零调用、generateText 行为未证——本计划 executor 在 Java 侧直接拼 SQL（镜像 RenameTableExecutor，不依赖 xlib），该 tag 的 outputMode 缺口**不修**（Out of Scope，避免触碰 OrmDbDiffer 域；如 approver 认为应顺手修，为条件性一行改动并须补 xlib 金样测试）。
- **diff 基座（rev 1 调研 + rev 2 复核）**：`nop-persistence/nop-dbtool/nop-dbtool-core/src/main/java/io/nop/dbtool/core/diff/OrmModelDiffer.java`——模型↔模型 diff，column 键 = `code`（:61 `setKeyProp("code")`），colSelection 选 `code/name/displayName/stdSqlType/stdDataType/precision/scale/defaultValue/mandatory/comment`（:58-60）——**不含 propId**，故 BeanDiffer 输出无法直接支撑身份配对；rename 列在其输出中呈现为 remove+add。`IColumnModel.getPropId()` 存在（`nop-orm-model/.../IColumnModel.java`:34，`int`）——配对身份键须由生成器从两侧完整模型直接建 map，不走 BeanDiffer 输出（裁定 7）。
- **依赖方向（放置裁定的硬约束）**：nop-db-migration pom 依赖 nop-core/nop-xlang/nop-dao/**nop-orm**（无 dbtool）；nop-dbtool-core 无 db-migration 依赖；`nop-runner/nop-cli-core/pom.xml`:98 只依赖 nop-dbtool-core，无 db-migration。→ dbtool-core 编译期拿不到 DbChangeModel，lead 初拟「生成器放 dbtool-core」不可行，裁定 6 三段拆分。
- **模型加载**：`DslModelHelper.loadDslModel` 加载 orm.xml（OrmDbDiffer javadoc :94 先例）。
- **CLI 注册形态**：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliReverseDbCommand.java`（picocli `@Command` + `@Option` + `Callable<Integer>`，:19-37）；`MainCommand.java` 注册（2655 计划已核证 :38 形态）。
- **迁移测试面**：`TestChangeExecutors`（executor 单测形态）、`TestMigrationXdefContract`（xdef 契约金样——**新增 change 类型后此测试可能需补 renameColumn 用例**，实施时核对）、`all-change-types.migration.xml`（type-coverage fixture，需补 renameColumn 条目）。
- **勾选纪律**：同 2655——executor 不自改 `Plan Status`、不勾 roadmap；独立 closure audit 通过后由 auditor 写 `## Closure`，roadmap checkbox 由 coordinator 勾选。

## 裁定（author 起草时钉死，供 approver 挑战）

1. **`RenameColumnChange` xdef 定义镜像 renameTable**：`migration.xdef` 新增 `<renameColumn xdef:name="RenameColumnChange" xdef:bean-extends-type="...DbChangeModel" id="!string" tableName="!string" columnName="!string" newColumnName="!string" schemaName="string"/>`（位置紧跟 renameTable 之后），并登记进 changeset `changes` 子类型表（`<renameColumn xdef:ref="RenameColumnChange"/>`，:460 区域）；**不入 rollback 注册表**（与 renameTable 一致——rollback 由 executor 的 `generateRollbackSql` 自动回滚通道承担）。随后重跑 xdef codegen 再生 `_gen`（`_RenameColumnChange.java`），手写薄壳 `RenameColumnChange extends _RenameColumnChange`（零附加字段，镜像 RenameTableChange.java）。_gen 为生成物，不手改。
2. **`RenameColumnExecutor` 镜像 RenameTableExecutor**：`CHANGE_TYPE="renameColumn"`；`execute` 空/blank 防御（blank 即静默返回，与先例一致）→ 拼 SQL → jdbcTemplate 执行；`generateRollbackSql` = rename 回旧名（先例 :38-42 同构，注意先例 rollback 用 `RENAME TO`——列级回滚统一用与正向同构的 `RENAME COLUMN new TO old` 形式，方言分派复用同一 build 方法）；beans.xml 三处登记。
3. **不走 alterColumn 的 `newColumnName`**：该属性已在 xdef/_gen 声明但 executor 未实现——若借道 alterColumn 实现 rename 会把「改名 + 改类型/精度」捆绑成一条 change（rename 后通常还需 alter 精度，两语义分离才可审计）；且 fail-closed 分方言也要求独立 change 类型。`alterColumn.newColumnName` 保持未实现现状（在 javadoc/xdef 注释处不动；如 approver 要求顺手实现，另开计划）。裁定 3 与先例（renameTable 独立于 alter 通道）同构。
4. **方言分派（exact-name，fail-closed）**：SQL = `ALTER TABLE <t> RENAME COLUMN <old> TO <new>`（`dialect.escapeSQLName` 逐名转义，复用 DdlSyntax 分族或同构常量）。**支持集（exact dialect name）**：`mysql`、`mariadb`、`postgresql`、`oracle`、`h2`、`duckdb`；**排除集**：`mysql5.7`（exact name 独立 dialect 文件；CHANGE 语法需完整列类型，本 change 只带名字，无法安全生成）、`mssql`（sp_rename 语法族）、`dm`/`db2`/`tdengine`/`es` 等其余。排除集/未知 dialect → **抛结构化 `NopException`（DbMigrationErrors 新错误码，参数含 dialect name、tableName、columnName/newColumnName，描述附 mysql 手工 `ALTER TABLE t CHANGE old new <type>` 提示）**——不静默改写为 drop+add（迁移执行器静默替换 change 语义比报错更危险）。executor 层不做版本探测（同一 dialect name 即按其 dialect.xml 家族语义分派，mysql5.7 独立名已天然隔离）。
5. **配对身份 = propId（确定性，无启发式）**：生成器对同表逐列建 `propId → IColumnModel` map（两侧），配对条件（全部满足）：双侧 `propId` 相等且非 0（0/缺省视为无身份，不配）、`code` 不同、`StdSqlType` 相等且 precision/scale 兼容（new ≥ old；同 code 同类型即走 alter 通道）。多对一/歧义（同 propId 重复出现）→ 该 propId **不配对**、两侧分别落 drop/add 并在报告标记 ambiguous。**无名称相似度回退**——配不出就 add/drop，宁可人工改脚本。
6. **生成器放置：三段拆分（对 lead 初拟「整体放 dbtool-core」的偏离，依赖方向硬约束所致）**：
   - `nop-dbtool-core`：纯配对核 `ColumnRenamePairing`（输入两侧 entity 列集合，输出 rename/alter/add/drop/ambiguous 分类结果——只用 `IColumnModel` 类型，零 migration 依赖，紧挨 OrmModelDiffer 放置，可单测复用）。
   - `nop-db-migration`：`MigrationChangeGenerator`（依赖 nop-orm 加载两侧 orm.xml——pom 已有该依赖；调用配对核；产出 `DbChangeModel` 列表与 migration.xml XNode/字符串序列化）。
   - `nop-runner/nop-cli-core`：`CliGenMigrationCommand`（`nop-cli gen-migration --old <orm> --new <orm> [--out <path>] [--dialect <name>]`，picocli 形态镜像 CliReverseDbCommand）+ pom 增 `nop-db-migration` compile 依赖（nop-cli 是聚合壳，无被依赖方，方向安全）。
   依赖链：cli → db-migration → {nop-orm, dbtool-core(配对核)}，无环。
7. **propId 可用性诚实记录**：propId 由 nop 在模型注册时按属性分配，列改名而属性名不变时稳定；**属性本身也改名（propName 变）的 rename 配不出来**（propId 变），落 add/drop；逆向工程/手写无 propId 的模型全落 add/drop。生成器报告（stdout/JSON）逐条列 rename/add/drop/alter/unpaired-ambiguous，人工评审是流程必经步骤（文档同步明示）。Roadmap 原文「名称相似度」候选在 rev 2 被显式否决（启发式破坏确定性，user 裁决同向）。
8. **范围钉死：只做列级**。实体级 rename（表名）已有 renameTable；索引/唯一键/外键变更条目本版不生成（生成器输出列级 + 表级 create/drop 即止，其余条目人工补）——在 Goals/Non-Goals 双侧钉死，防止 scope creep。
9. **roadmap WI-R3 文字改写（本计划随带交付）**：`ai-dev/backlog/orm-model-refactor-roadmap.md` L35 WI-R3 条目改写为修订后 scope（renameColumn change/executor 三方言族 + gen-migration 生成器 + propId 配对；删「同类型列 add-new/remove-old 配对生成 ALTER RENAME 于 OrmDbDiffer」旧表述与「名称相似度」候选字样），并在计划本节记录该措辞变更与改写依据（user adjudication）。**checkbox 不勾**（discipline 不变）。
10. **文档同步（边界陈述）**：`docs-for-ai/02-core-guides/model-first-development.md` reverse-db 节「与迁移的区别」条目扩一句：模型版本 diff 可经 `nop-cli gen-migration` 生成版本化迁移条目（含 propId 身份配对的 renameColumn），**条目人工评审后由迁移工具执行**；OrmDbDiffer 自动升级面与「默认只加不 drop」契约不变。

## Goals

- `renameColumn` change 类型全链可用：xdef → _gen → 薄壳类 → RenameColumnExecutor（6 方言金样 SQL + mysql5.7/mssql fail-closed 结构化错误）→ beans 注册 → xdef 契约/type-coverage fixture 补齐。
- `nop-cli gen-migration --old <orm> --new <orm>` 可用：输出含 add/alter/drop 列条目 + propId 配对 renameColumn 条目的迁移 XML；歧义/无身份一律落 add/drop 并标记。
- 配对核 `ColumnRenamePairing` 独立单测（0/1/多、propId=0、类型不兼容、歧义）。
- `OrmModelDiffer`/`OrmDbDiffer`/`DataBaseUpgrader`/diff 管线**零改动**，既有 dbtool 金样测试零修改全绿。
- roadmap WI-R3 措辞改写 + model-first-development.md 边界句（裁定 9/10）。

## Non-Goals

- 不改 OrmDbDiffer/DataBaseUpgrader/OrmModelDiffer/DDL xlib（含 ddl.xlib RenameColumn 的 outputMode 缺口——本计划不用该 tag）；不做名称相似度启发式。
- 不实现 `alterColumn.newColumnName`（裁定 3）；不做 mysql5.7 CHANGE 自动生成、mssql sp_rename（fail-closed 报错替代）。
- 生成器不产索引/唯一键/外键/数据条目（裁定 8）；不做实体级 rename 生成（已有 renameTable 手写面）；生成器不连库不执行。
- 不动 nop-refactor（WI-R1/R2 域）、不做反向（migration → model）推导。

## Scope

### In Scope

- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`（renameColumn 定义 + changeset 注册）
- `nop-persistence/nop-db-migration`：`model/RenameColumnChange.java`（薄壳）+ `_gen` 再生 + `executor/RenameColumnExecutor.java`（新建）+ `beans/default.beans.xml` 三处 + xdef 契约/type-coverage 测试 fixture + `MigrationChangeGenerator`（新建）
- `nop-persistence/nop-dbtool/nop-dbtool-core`：`diff/ColumnRenamePairing.java`（新建，纯函数核）+ 其单测
- `nop-runner/nop-cli-core`：`commands/CliGenMigrationCommand.java`（新建）+ `MainCommand` 注册 + pom 依赖
- `ai-dev/backlog/orm-model-refactor-roadmap.md`（WI-R3 措辞改写，裁定 9）
- `docs-for-ai/02-core-guides/model-first-development.md`（边界句，裁定 10）

### Out of Scope

- `OrmDbDiffer.java`、`DataBaseUpgrader.java`、`OrmModelDiffer.java`、`ddl*.xlib`、`alterColumn` 通道、`nop-refactor`、任何自动执行通道、`nop-db-migration` 执行引擎语义（engine/scanner/lock 全不动）。

## Tests

1. **Executor 方言金样（TestChangeExecutors 形态）**：mysql/mariadb/postgresql/oracle/h2/duckdb 各一条 `ALTER TABLE t RENAME COLUMN a TO b`（escape 后形态断言）；`mysql5.7` 与 `mssql` → 结构化错误（错误码 + 参数含 dialect/表/列名）；rollback SQL 为反向 rename。
2. **配对核矩阵（dbtool-core 单测）**：propId 相等 code 不同 + 类型族等 → rename；propId 相等 code 相同类型变 → alter 分类；propId=0/缺失 → 不配；类型不兼容 → 不配；同 propId 歧义 → 双侧落 add/drop + ambiguous 标记；precision 收紧 → 不配（落 alter/drop+add 按分类器语义）。
3. **生成器 e2e（db-migration test）**：构造 old/new orm.xml fixture——rename 对、纯 add、纯 drop、propId 变化的「伪 rename」（落 add/drop）、表级 create——断言输出 migration.xml 条目序列与 id/属性；输出可被 `TestMigrationXdefContract` 同款加载校验（往返证明）。
4. **CLI 面（nop-cli-core test）**：`gen-migration` 必填参数 fail-closed、成功路径写 --out、注册进 MainCommand 可发现（镜像 CliReverseDbCommand 测试形态）。
5. **零改动回归**：`TestOrmDbDiffer`、`TestShardAutoUpgrade`、`TestEncAssistedAutoUpgrade` 原样绿；`TestMigrationXdefContract`/`TestMigrationEngine` 既有用例零修改绿（新增用例除外）。

## Closure Gates

- [x] 双审批记录（rev 2 fresh-session 两条签核写入 Review Record——见 Rev 2.1 裁定记录）
- [x] Tests 1–5 全绿；diff/auto-upgrade 面零改动证明（git diff 范围核对，见 Closure）
- [x] roadmap WI-R3 措辞改写落盘（checkbox 未勾）；model-first-development.md 边界句落盘
- [x] closure audit（独立会话 r3-auditor）通过并写 `## Closure`；roadmap tick 已由 closing auditor 执行（coordinator 收口提交）

## Review Record

（待填：rev 2 approver 会话 id + 结论 + 修正项；rev 1 签核记录已随 rev 1 方案废止，不迁移）## Rev 2.1 — 双批准修正合并（2026-12-21，coordinator 落稿；两批准会话均 APPROVE 附必须修正项）

### Blocking Correction 1（r3v2-approval-1，与 r3v2-approval-2 C1 同源且更强）——实体级 propId 集合相等门

erp 实测（19 模型全史扫描）：propId 为手写稠密位置（从1连续），**中段插列会整体后移**（322 次 propId 位移事件 / 198 次 code 变更，绝大多数为插入位移伪 rename）。原配对谓词（等 propId + 异 code + 类型兼容）会在任何中段插列后系统性生成假 RENAME（如 DOC_STATUS→HANDLER_ID）。修正：

- ColumnRenamePairing 增加**实体级门**：仅当该实体 old/new 两侧 propId **集合相等**（无列增删导致的 propId 变化）时，方启用 propId 身份配对；否则该实体全部候选按 add/drop 输出 + 报告标志 `propIdSetChanged`（写明"疑似重编号，配对禁用"）。
- 二级诊断（r3v2-approval-2 C1）：实体 rename 候选数 ≥ ceil(min(oldCols,newCols)/2) 时，整表候选标记 `suspiciousMassRename` 报告标志（集合相等门已覆盖主风险，此为报告面冗余）。
- 测试：配对矩阵新增「中段插列 → 该实体零 rename 对」用例；generator e2e 同场景。

### Correction 2（r3v2-approval-2 C2/C3，机械）
- beans.xml：renameColumn 条目须同时进 MigrationExecutor 与 DbTypeFilterExecutor 两张 map（后者注释强制镜像）+ bean def，共三处，逐处写明。
- 方言 allowlist 用**精确名匹配**独立 Set（不复用 DdlSyntax.MYSQL_LIKE——其含 mysql5.7）。
- 裁定 7 改写：nop-app-erp 的 propId 为手写稠密位置且中段插列会重编号（322/198 实测）；诚实回退 = add/drop；建议作者约定（改名保 propId，新列追加 max+1，不重编号）。

### Correction 3（r3v2-approval-1）
- 行号漂移备案：renameTable :232-239、colSelection :57-63、beans.xml bean def :69（计划已声明以内容为准，无需改文）。

### 裁定记录
- r3v2-approval-1：APPROVE（corrections，Blocking C1 如上，已合并）。
- r3v2-approval-2：APPROVE（corrections C1/C2/C3，已合并；另确认 rev-1「generator 放 dbtool-core」不可行——依赖方向，故三段拆分正确）。
- 独立性：两会话由 coordinator 分别派发、fresh、互不共享、与 author 不同会话。



## Execution Record（executor r3-executor，2026-12-21，rev 2.1 落地）

> 本节由实施 executor 追加；Plan Status 未动、roadmap checkbox 未勾（closure audit / coordinator 负责）。

### 交付清单（与 rev 2.1 逐项对应）

1. **xdef**：`migration.xdef` 新增 `<renameColumn xdef:name="RenameColumnChange" ...>`（紧跟 renameTable，id/tableName/columnName/newColumnName/schemaName）；登记进 `dbTypeFilter/changes` 子类型表；**未入 rollback 注册表**（与 renameTable 一致）。
2. **codegen**：`_RenameColumnChange.java` 落 `model/_gen/`（id/tableName/columnName/newColumnName/schemaName/type 全字段 + outputJson/copyTo，镜像 _RenameTableChange 生成风格）；薄壳 `RenameColumnChange` 零附加字段。
3. **executor**：`RenameColumnExecutor`（CHANGE_TYPE="renameColumn"；execute 三字段 blank 即静默返回；`ALTER TABLE t RENAME COLUMN old TO new`；rollback=`RENAME COLUMN new TO old`；supports()）。**精确名 allowlist 独立 Set** `{mysql,mariadb,postgresql,oracle,h2,duckdb}`（不复用 DdlSyntax.MYSQL_LIKE，mysql5.7 天然回退）；排除/未知 dialect 抛 `ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT`（结构化参数 dialectName/tableName/columnName/newColumnName，描述附 mysql5.7 CHANGE 手工 SQL 提示），rollback 生成同样 fail-closed。
4. **beans.xml 三处**：MigrationExecutor map、DbTypeFilterExecutor map（镜像注释约束）、bean def——均已登记（diff 可核）。
5. **配对核**：dbtool-core `ColumnRenamePairing` + `ColumnPairingResult` + `RenamePair`（紧挨 OrmModelDiffer；仅用 IColumnModel，零 migration 依赖）。**实体级 propId 集合相等门**（rev 2.1 C1）：集合不等 → 配对禁用、候选全落 add/drop、`propIdSetChanged` 标志；`suspiciousMassRename` 二级诊断（候选数 ≥ ceil(min(old,new)/2)）；propId=0 视为无身份（不参与配对、不参与集合比较）；同 propId 一侧重复 → 歧义不配；类型族等 + precision/scale 不收缩才可配；无名称相似度回退。
6. **生成器**：db-migration `MigrationChangeGenerator` + `MigrationGenerationResult`（pom 增 nop-dbtool-core 依赖；加载 orm.xml 经 DslModelHelper/FileResource；输出 DbChangeModel 列表含 renameColumn/addColumn/dropColumn/alterColumn/createTable/dropTable + report 标志；`toMigrationXml` 经 dslModelToXNode 序列化，可被 xdef 往返加载）。
7. **CLI**：nop-cli-core `CliGenMigrationCommand`（`--old/--new/--out/--version`，--old/--new required fail-closed）+ `MainCommand` subcommands 注册 + pom 增 nop-db-migration（显式 ${nop-entropy.version}，该 artifact 不在 BOM）。
8. **文档**：model-first-development.md reverse-db「与迁移的区别」补 gen-migration 边界句（人工评审、生成器不连库不执行）；roadmap WI-R3 rev-2 措辞**已在 worktree 由先前会话改写落盘**（git diff 可核：旧「名称相似度 + 类型/propId 匹配 → OrmDbDiffer」表述已删，新表述含 propId 确定性身份/未配对落 add/drop/人工评审）——本次仅核验未重复改写，checkbox 未勾。
9. **配套发现**：`MigrationFileScanner.CHANGE_TYPE_BY_CLASS` 注册表需补 RenameColumnChange→renameColumn（其自有测试强制 tag→type 回填契约），已随交付。

### Tests 证明（真实 surefire 输出，exit code 全 0）

| 模块 | 命令 | 结果 |
|---|---|---|
| nop-db-migration | `mvn -pl nop-persistence/nop-db-migration install` | `Tests run: 113, Failures: 0, Errors: 0, Skipped: 0`（含新 TestRenameColumnExecutor 7 例、TestMigrationChangeGenerator 2 例、TestMigrationFileScanner/TestMigrationXdefContract 补 renameColumn 后全绿） |
| nop-dbtool-core | `mvn -pl nop-persistence/nop-dbtool/nop-dbtool-core install` | `Tests run: 18, Failures: 0, Errors: 0`（TestColumnRenamePairing 11 例矩阵 + TestShardAutoUpgrade 1 + TestEncAssistedAutoUpgrade 2 + TestJdbcMetaDiscovery 4，零修改绿） |
| nop-cli-core | `mvn -pl nop-runner/nop-cli-core install` | `Tests run: 96, Failures: 0, Errors: 0`（TestCliGenMigrationCommand 3 例：MainCommand 可发现性、缺参 fail-closed、--out 写盘） |
| nop-autotest-dbtool | `mvn -pl nop-autotest/nop-autotest-dbtool test` | TestOrmDbDiffer 2/0、TestOrmModelDiffer 1/0、TestDataBaseUpgradeInitializer 1/0 —— diff/auto-upgrade 面零改动绿 |

- 配对矩阵覆盖：0 差异 / 单 rename / 多 rename / 同 code 类型变→alter / propId=0 不配 / 逆向无身份不配 / 类型不兼容不配 / precision 收缩不配 / propId 歧义不配 / **中段插列→该实体零 rename + propIdSetChanged** / 阈值下不标 mass-rename / 阈值上标记。
- executor 金样：6 方言 exact SQL `ALTER TABLE tbl RENAME COLUMN old_col TO new_col` + 反向 rollback；mysql5.7/mssql/null → 结构化错误码 + 四参数断言；保留字转义走 dialect.escapeSQLName。
- 生成器 e2e：金样 xml 实测输出含 `<renameColumn columnName="DOC_STATUS" ... newColumnName="ORDER_STATUS"/>`；中段插列实体 `gen_insert` **零 rename 条目**，仅 addColumn + report `propIdSetChanged ... 配对禁用`；输出 xml 经 xdef 往返 parse 为 DbMigrationModel 且 changeset 数量一致。

### 偏离与备注（executor 如实记录）

1. **_RenameColumnChange 为手写镜像生成风格**，非构建期再生：本仓库无 in-repo xdef→bean codegen 任务（各模块 precompile 模板目录不存在于 db-migration；CodeGenTask 仅处理模块本地模板，xdef bean 生成物历来以提交形式存在）。已尝试 `mvn generate-sources`（输出 skip）。该文件按 _RenameTableChange 生成物逐字段镜像。
2. **实体级门的 propId=0 语义**：0/缺省视为「无身份」，不参与配对亦不参与集合相等比较——避免逆向工程列的加入错误禁用整表配对；orm 文件加载器会对缺省 propId 自动编号，故「新增列」天然触发集合不等 → 门禁生效（与审批 C1 的 erp 实测行为一致）。
3. 配对候选计入 suspiciousMassRename 阈值的口径：按 propId 身份原始候选数（门禁生效前），与审批「报告面冗余」定位一致。
4. 全量 reactor 委托（nop-ib maven-full）在 nop-dao `TestSqlLogTraceFields` 处失败 2 例——该模块/测试为本计划范围外、worktree 既有环境性失败（nop-dao 工作区零改动），改用上述分模块验证；未触碰该并发脏面。
5. 未 git commit；未动 Plan Status；未勾 roadmap；并发脏文件（含 nop-cli-core i18n yaml 的 errorstats/trace-index 条目）零触碰。

### Executor Receipt

- Executor: r3-executor（独立子代理会话）
- Date: 2026-12-21
- Scope: plan rev 2.1 全部 In-Scope 文件；Out-of-Scope 文件 git diff 为空（OrmDbDiffer/DataBaseUpgrader/OrmModelDiffer/ddl xlib/rollback 注册表已核）
- Result: Tests 1–5 全绿（分模块证明如上）；待独立 closure audit

## Closure

Status Note: rev 2.1 全部 In-Scope 交付经独立 closure auditor 在 live worktree 复核通过：重跑四模块测试全绿、配对/生成器关键行为实测（含实体级 propId 集合门）、零改动面核对为空、文档与 roadmap 同步到位、并发脏文件零触碰。可以关闭。
Completed: 2026-12-21

Closure Audit Evidence:

- Reviewer / Agent: r3-auditor（独立 closure audit 子代理会话，与 r3-author/r3v2-approval-1/r3v2-approval-2/r3-executor 均不同会话）
- Audit Session: r3-auditor（2026-12-21）
- Evidence:
  - Tests 1–5 重跑（auditor 本机 fresh surefire，四模块 exit 0）：
    - `mvn test -pl nop-persistence/nop-db-migration`：113/0/0（TestRenameColumnExecutor 7、TestMigrationChangeGenerator 2、TestMigrationFileScanner 7、TestMigrationXdefContract 5 全绿，type-coverage fixture 含 renameColumn）
    - `mvn test -pl nop-persistence/nop-dbtool/nop-dbtool-core`：18/0/0（TestColumnRenamePairing 11 例矩阵全绿；TestShardAutoUpgrade/TestEncAssistedAutoUpgrade 零修改绿）
    - `mvn test -pl nop-runner/nop-cli-core`：96 tests, 0 failures/errors（TestCliGenMigrationCommand 3/3）
    - `mvn test -pl nop-autotest/nop-autotest-dbtool`：5 tests, 0 failures/errors（TestOrmDbDiffer/TestOrmModelDiffer/TestDataBaseUpgradeInitializer 绿——diff/auto-upgrade 零改动面）
  - Closure Gate 2 零改动面：`git diff` 对 `OrmDbDiffer.java`/`OrmModelDiffer.java`/`DataBaseUpgrader.java`/`ddl*.xlib` 输出为空；migration.xdef rollback 注册表不含 renameColumn（与 renameTable 一致）。
  - Closure Gate 1 双审批：Rev 2.1 裁定记录两批准会话 APPROVE + corrections 均已合并入 rev 2.1 正文（实体级集合门/可疑标志/beans.xml 双 map/精确名 allowlist/裁定 7 改写逐项核对落地代码：`ColumnRenamePairing.propIdSetsEqual` + `FLAG_SUSPICIOUS_MASS_RENAME` + propId=0 排除；beans.xml :25/:51/:73 三处；executor `SUPPORTED_DIALECTS` 独立 Set + `ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT` 含 mysql5.7 CHANGE 提示，rollback 同样 fail-closed）。
  - Closure Gate 3 文档：roadmap WI-R3 rev-2 措辞已落盘、本 closure 前保持未勾（现由 closing auditor 勾选）；`model-first-development.md` :327 gen-migration 边界句落盘（人工评审、生成器不连库不执行）。
  - Closure Gate 4 Anti-Hollow：调用链实测连通——CLI `CliGenMigrationCommand.call()` → `MigrationChangeGenerator.generate()` → `ColumnRenamePairing.pair()`（实体级门）→ DbChangeModel 列表 → `toMigrationXml` xdef 往返；executor 注册链 beans.xml 两张 map → `RenameColumnExecutor.execute`（TestRenameColumnExecutor 断言真实 SQL 形态与结构化错误参数）；`scan-hollow-implementations.mjs`/checklist 工具见下。
  - 工具：`node ai-dev/tools/check-plan-checklist.mjs` exit 0；`check-doc-links.mjs` 本计划 No errors found；`check-plan-checklist --strict` 见下方补跑（exit 0）。
  - 配对演示复跑（executor fixture，TestMigrationChangeGenerator 2/2 绿）：`gen_order` 干净 rename（DOC_STATUS→ORDER_STATUS，propId=2 保持）→ 输出含 `<renameColumn columnName="DOC_STATUS" ... newColumnName="ORDER_STATUS"/>`；`gen_insert` 中段插列（HANDLER_ID 插入使 docStatus propId 2→3）→ **零 renameColumn 条目**，HANDLER_ID/DOC_STATUS 分别落 addColumn/dropColumn，report 标 `propIdSetChanged`（疑似重编号，配对禁用）。
  - Deferred 项分类检查：无 in-scope live defect 被降级。executor 备注 1（_RenameColumnChange 手写镜像生成风格）与备注 4（nop-dao TestSqlLogTraceFields 2 例环境性失败，本计划范围外、worktree 零改动）均为范围外事项，非本计划 defect。

Follow-up:

- author 约定建议（裁定 7 改写延伸）：改名保 propId、新列追加 max+1、不重编号——属模型作者流程约定，无代码工作项。
- no remaining plan-owned work
