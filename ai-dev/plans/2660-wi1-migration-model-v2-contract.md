# 2660 WI1 nop-db-migration 迁移模型 v2 契约

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI1；`ai-dev/design/nop-db-migration/02-migration-model.md`
> Related: `2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据与门裁决）

## Purpose

把 `migration.xdef` 从 v1 契约推进到 v2 契约：类型化缺省值、EQL 承载的视图体与数据谓词、`eql` 变更、contexts/labels 表达式、删除 `executeMark`、`runOn` 三值语义、回滚/逆变更契约、校验和规范化输入，以及 strict / legacy 两档解析。`_gen` 模型类必须由官方 xdsl 代码生成器重生成，不得手改。

## Current Baseline

> 口径：HEAD `03164aa0d5`（起草时）。与 WI0 基线 `fce278aefc` 之间本计划的目标路径无改动，WI0 的锚点仍成立；工作区有并发会话的未提交改动，与本模块无关。

- 契约文件：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef` 共 **543** 行。
- 字符串承载的语义字段：`createView/selectSql`（`:351`）、`update/where`（`:422`）、`delete/where`（`:435`）、`sql/body`（`:380`）、`customChange/implementation`（`:445`）。
- `sql` 无 `reason` 属性（`:372-376`），与设计 `02` §4.3“必须给 reason”不符。
- `dbTypeFilter/changes`（`:468-489`）允许全部 16 种变更，包括语义变更；设计 `02` §4.1 只允许包住 `sql` / `customChange`。
- 静默跳过入口：`MigrationEngine.executeChange:300-304` 在 `change.type == null` 时直接 `return`；未注册的类型才会抛 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`（`:307-310`）。`eql` 元素加入模型时必须同时进入 `CHANGE_TYPE_BY_CLASS`，否则会被静默跳过。
- 无执行器的控制变更：`executeMark` 只声明于 `:453-456`（`dbTypeFilter` 的 changes 中没有它），引擎分发表 17 项无对应执行器，`MigrationFileScanner.CHANGE_TYPE_BY_CLASS` 注释说明它 type 保持 null 被跳过。
- 缺省值是裸字符串：`ColumnDefinition.defaultValue`（`:170`）与 `AlterColumnChange.newDefaultValue`（`:306`）由 `DdlSyntax.checkDefaultValue`（`:159`）做注入校验后直接拼进 SQL（`CreateTableExecutor:99-101`、`AddColumnExecutor:102-104`、`AlterColumnExecutor:78-80`）。v1 语义是**原始 SQL 片段**，不是字符串字面量。
- 类型化值的既有先例：`InsertColumnModel` / `UpdateColumnModel` 用 `value` / `valueNumeric` / `valueBoolean` / `valueDate` 四个并列属性（`:405`、`:420`）。
- `runOn` 枚举已有三值 `RunOnChange.ALWAYS / ON_CHANGE / NEVER`，但 `MigrationEngine:161` 只处理 `NEVER`，`ALWAYS` 与 `ON_CHANGE` 当前行为相同（gap，owner = WI6）。
- contexts/labels 契约未实现：`MigrationContext.matchesContext:114` 是字符串相等，`hasLabel` 是 `contains`，`MigrationEngine:164` 使用它们。
- 回滚契约不完整：`rollback/changes`（`:508-522`）只注册 10 种变更（`dropTable/createTable/dropColumn/addColumn/dropIndex/createIndex/dropView/createView/sql/customChange`），缺 `alterColumn/renameTable/renameColumn/insert/update/delete/dbTypeFilter/eql`。
- 无 `eql` 元素；模块 main 零 EQL 使用、pom 无直接 `nop-orm-eql`（WI0 F5）。
- `xdef:deprecated` 是**元素级**元数据（`xdef.xdef:67`），解析时不做拒绝，只进入 `ObjPropMeta`（`ObjPropMetaImpl:124`）；**属性级 deprecated 用类型前缀 `~`**（`XDefTypeDeclParser` 的 `XDEF_TYPE_PREFIX_DEPRECATED`）。
- `xdef:check-mutex` 是根节点下的独立子元素，`id` / `select` 必填、`props` 为 csv-list、`atLeastOne` 缺省 false（`xdef.xdef:149-151`）。
- 官方 xdsl 生成模板：`nop-kernel/nop-codegen/src/main/resources/_vfs/nop/templates/xdsl/...`；驱动形态见 `nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen`（`codeGenerator.renderModel('/nop/schema/orm/dialect.xdef','/nop/templates/xdsl','/',$scope);`）。注意 `nop-dao/pom.xml:125` 明确不执行 precompile；本模块 pom 已声明 `exec-maven-plugin`，根 `pom.xml:328-351` 定义 `precompile` execution（mainClass `io.nop.codegen.task.CodeGenTask`）。
- EQL 校验入口：`EqlCompiler.compile` 需要完整 `ISqlCompileContext`（方言、实体元数据、alias generator）；独立可用的入口是 `EqlASTParser.parseFromText`（`nop-orm-eql/.../parse/EqlASTParser.java`）+ `SqlStatementKind`（`.../ast/SqlStatementKind.java`）。
- 契约回归测试：`TestMigrationXdefContract`（`CHANGE_TAGS` 含 `executeMark`）；`TestMigrationFileScanner:225-227` 断言 nine-types 的 9 个 typed change + `executeMark` type 为 null。
- `migrations/` 下 14 个旧 fixture 全部缺 `id` 属性（xdef 为 `id="!string"`）且多数标签名/属性与现行 xdef 不符，无任何测试把它们作为目录扫描消费——即 v1 路线图所谓“零引用 fixture”。
- 旧 fixture 与现行 xdef 不一致（已逐个打开确认）：`V1.0.2` 用 `indexName` + 子 `<column>`、`V1.0.5` 用 `dropTable tableName`、`V1.0.6` 用 `createView viewName/replaceIfExists` + 裸 SQL body、`V1.0.7` 用 `dropView viewName`、`V1.0.8` 用 `<custom><c:script>`、`V1.0.10` 用 `<modifyDataType>`、`V1.0.12` 用 `dropIndex indexName`、`nine-types` 含 `executeMark`（`:49`）。其余 11 个文件的可解析性在 Phase 5 逐文件实测。
- 兼容资产：23 个 `.migration.xml`（契约示例 5 + 模块测试 18；`nop-xdefs/.../examples/` 与模块 test resources）。`nop-xdefs` 的 test resources 不在本模块 test classpath 上。

## Goals

- `migration.xdef` 表达 v2 契约，并保留 legacy 档所需的旧元素（显式 deprecated）。
- 类型化缺省值、EQL 视图体、EQL 数据谓词、`eql` 变更进入模型；`executeMark` 从契约与代码中删除。
- `runOn` 三值语义、回滚/逆变更契约、校验和规范化输入写清；可逆/重放分类不进入用户模型（由处理器派生）。
- strict 是缺省：旧元素在 strict 档被类型化拒绝；legacy 档（按 location 显式启用）可解析可解析的旧 fixture，不可解析者显式登记。
- `_gen` 由官方生成器重生成，并留下可重复命令。

## Non-Goals

- 不实现 EQL 的**执行**、谓词编译为方言 SQL、视图创建与 UNSAFE_SQL 标记的执行语义（WI6 / WI18）。
- 不实现 DDL 渲染管线与方言能力位（WI15 / WI16）；例外仅为 Phase 4 的**单一 typed-default 访问器**适配（把 5 种 v2 缺省值属性映射到既有 `IDialect` 字面量方法，不新建渲染器）。
- 不实现账本、锁、事务、检查点（WI2 / WI4 / WI5 / WI7）。
- 不实现 `validate` / `plan` / `repair` 等命令面（WI13 / WI14）。
- 不实现 `runOn=ALWAYS` 的可重放性校验（WI6）。
- 不改 `docs-for-ai/` owner doc（WI21）；不改 `docs/db-migration/*` 历史稿。
- 不裁决任何门（G-1..G-9 已由裁决人于 2026-12-21 裁决，结论住 v2 roadmap Gate 表）。

## Scope

### In Scope

- `migration.xdef`、`nop-db-migration/model` 与其 `_gen`。
- `MigrationFileScanner` 的解析入口、strict/legacy 模式与预检。
- `MigrationContext` 的 context/label 表达式匹配。
- 为保持编译与既有测试绿所需的最小 executor 适配（不改方言渲染语义）。
- `DbMigrationErrors` 新增错误码。
- `TestMigrationXdefContract`、`TestMigrationFileScanner`、新增契约测试与双档 fixture 测试。

### Out Of Scope

- 执行器/渲染器的 v2 语义实现（见 Non-Goals）。
- 账本与 ORM 模型（WI2）。
- `MigrationChangeGenerator` 的类型化缺省值映射（输入 `IColumnModel.getDefaultValue()` 是 `String`，类型信息在源头不存在；留待 WI15/WI19 以 `StdDataType` 映射）。

## 平台复用（引用 v2 roadmap「平台复用表」）

| 复用表行 | 本计划如何复用 |
|---|---|
| 迁移文件解析 | `DslModelParser` + VFS + Delta；strict/legacy 模式挂在读取器，不另写 parser |
| EQL | 只用 `EqlASTParser` + `SqlStatementKind` 做语句种类/数量校验，不编译、不执行 |
| 错误码 | 新增拒绝错误码走 `DbMigrationErrors` + `ErrorCode` |
| 生成物红线 | `_gen` 只经官方 xdsl 模板生成 |
| ORM 模型元数据 | 不适用（本 WI 不碰 ORM 模型） |

## Design Decisions

> 契约决策；类签名与实现细节属源码，不进本表。

| ID | 决策 | 理由 / 被拒方案 |
|---|---|---|
| D1 | **类型化缺省值**：`defaultValue` 保持 v1 **原始 SQL 片段**语义并作为 legacy 属性（类型写 `~string` 表 deprecated）；v2 增加 `defaultString`（经 `getStringLiteral`）、`defaultNumeric`、`defaultBoolean`、`defaultDate`（`date` → `LocalDate`）、`defaultDateTime`（`datetime` → `LocalDateTime`）。`alterColumn` 用 `newDefaultString` 等同族属性。至多一个由模型类 setter 校验保证（见 D15 的机制说明）。**禁止 `timestamp` def-type**：它映射到 `java.sql.Timestamp`，违反零裸 JDBC。 | 与 `InsertColumnModel:405` 先例一致；单一 string 无法区分 `'0'`、`0` 与原始 SQL；`valueDate` 的既有先例是 `java.time.LocalDate`（`_InsertColumnModel.java:45`）。拒绝方案：加 `type` 判别属性（仍需二次解析，且 raw SQL 与字面量无法区分）。 |
| D2 | **`createView` 的 EQL 体**进入新元素 `<body>string</body>`；旧 `<selectSql>` 保留并标元素级 `xdef:deprecated="true"`，只允许 legacy 档。两者同时出现由 `CreateViewChange` 的 setter 校验拒绝（不静默丢 `selectSql`）；空视图体由既有执行错误暴露。 | 无 `eql` def-type 域，只能 `string` 并由引擎校验；`selectSql` 名称暗示 SQL。 |
| D3 | **`update` / `delete` 的谓词**沿用 `<where>string</where>`，v2 语义为 EQL 布尔表达式；strict 档要求其为 EQL 谓词；**谓词的语法/语义校验归 WI18**（`EqlASTParser` 是语句级入口，裸谓词不可直接解析，WI1 不发明包装文法）。legacy 档的“先试 EQL、失败按 UNSAFE_SQL”同样由 WI18 执行面实现。 | 元素名不变使旧文件可解析；语义由模式决定。 |
| D4 | **新增 `<eql id>` 变更**，body 为一条 EQL DML（`<body>string</body>`）；加入 `changeset`、`dbTypeFilter/changes`、`rollback/changes`。 | EQL 是一等变更，不是 `sql` 的别名。 |
| D5 | **删除 `executeMark`**：xdef、模型类、`_gen`、`CHANGE_TAGS`、nine-types fixture、`TestMigrationFileScanner` 断言同步删除。strict 与 legacy **都拒绝**旧文件中的 `<executeMark>`，错误带迁移指引（改用 `dbTypeFilter` 或显式 `sql`）。 | 它既无执行器也无语义；设计 `02` §4.4。拒绝不是兼容档能力，因此不是“成对用例”。 |
| D6 | **`runOn` 三值语义**写入 xdef 注释：`ON_CHANGE` 缺省、`NEVER` 跳过、`ALWAYS` 每次执行且仅当全部变更可重放或迁移可重复（校验属 WI6）。 | 枚举已是三值；`ALWAYS` 的运行时 gap 登记为 WI6 owner。 |
| D7 | **contexts / labels 表达式**：文法为逗号 = OR，`and`/`or`/`!` 可组合；`contexts`/`labels` 字符串按 csv-set 解析为集合（保留旧单值访问器），新增模块内共享解析器，并把 `MigrationContext.matchesContext` / label 匹配接到该解析器（`MigrationEngine:164` 的过滤入口因此生效），配从过滤入口到结果的端到端测试。 | 只写注释不接线是空洞契约。 |
| D8 | **strict / legacy 单 schema 模式**：xdef 同时声明新旧元素；`MigrationParseMode {STRICT, LEGACY}` 由读取器传入。strict 拒绝在**解析前的原始 XNode 预检**中完成（因为 `<custom>` 与 `<customChange>` 解析为同一 `CustomChange` 类，且被删除的 `executeMark` 在模型映射前就会失败）；legacy 接受并记录兼容告警。用户声明的 `type` 按设计 `02` §10 处理：与文件名推导值比对，冲突才失败（strict 与 legacy 相同）。模式按 location 配置的 API 在本 WI 提供，接线属 WI9。 | 两张 xdef 会让 `_gen` 出现两套模型类并破坏单一契约。拒绝方案：解析前改写旧文件（Ledger L7）。 |
| D9 | **官方生成入口**：新增 **nop-persistence/nop-db-migration/precompile/gen-migration-xdsl.xgen**（待建），内容为 `codeGenerator.renderModel('/nop/schema/db-migration/migration.xdef','/nop/templates/xdsl','/',$scope);`，经本模块 pom 已声明的 exec 插件与根 pom 的 `precompile` execution 执行。 | `nop-dao` 的模板并不执行（`nop-dao/pom.xml:125`）；本模块有自己的 exec 声明。手工改 `_gen` 违反生成物红线。 |
| D10 | **可逆/重放分类不进入用户模型**：xdef 不新增任何 `reversible` / `replay` 属性；`rollback` 只保留 `impossible` 与显式逆变更。契约测试断言这些属性不存在。 | 设计 `02` §7：分类由 `IMigrationChangeHandler` 派生。 |
| D11 | **`rollback/changes` 与 `changeset` 同集**：补齐全部变更类型（含 `alterColumn/renameTable/renameColumn/insert/update/delete/dbTypeFilter/eql`），不再维护 10 项子集。 | 设计 `02` §7：逆操作也是同一变更模型，走同一渲染器/执行器/账本。 |
| D12 | **逃生舱与过滤收窄**：`sql` 增加 `reason="string"`（strict 要求非空）；`dbTypeFilter` 的嵌套校验（**两档相同**，这是硬契约）只允许 `sql` / `customChange`（`custom` 为 legacy 别名）；xdef 仍声明全集供解析。 | 设计 `02` §4.1/§4.3；若在 xdef 层收窄会让 legacy 文件无法解析。 |
| D13 | **校验和策略（WI1 的输入契约）**：模型必须可规范化——按契约顺序输出语义属性，排除 `description/author/contexts/labels/ignore/runOn/failOnError/comment`，EQL 文本做空白规范化（大小写/注释/token 级归 WI2 的校验和算法）。WI1 交付规范化契约与确定性测试；哈希算法、算法版本注册表、账本存储归 WI2。 | 设计 `02` §6；WI2 不应自行发明规范化输入。 |
| D15 | **互斥校验的机制**：不用 `xdef:check-mutex`（XSelector 只能可靠表达固定绝对路径；变更嵌在 `dbTypeFilter` / `rollback` 时同一规则要复制多份，且仓库无既有用例），改在 `ColumnDefinition` / `AlterColumnChange` / `CreateViewChange` 的 setter 中校验并抛类型化错误，覆盖全部嵌套路径并有单测。 | 执行期偏差记录：原 D1/D2 计划 xdef 级，实施后改为模型级；契约（至多一个）不变。 |
| D14 | **`custom` 别名**在 xdef 中声明为 `xdef:ref="CustomChange"` 的 deprecated 元素；strict 的拒绝由 D8 的 XNode 预检完成（不依赖模型类区分）。 | 模型层无法区分别名。 |

## Execution Plan

### Phase 1 - xdef v2 契约编辑

Status: completed
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`、**nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/v2-contract/**（待建）（新增样例）

- Item Types: `Feature`, `Decision`

- [x] 按 D1/D15 增加字符串/数值/布尔/日期/日期时间缺省值属性，旧 `defaultValue` 写 `~string`，互斥校验在模型层
- [x] 按 D2 增加 `createView/body`，`selectSql` 标元素级 deprecated，加 `body/selectSql` mutex
- [x] 按 D3/D6 更新 `where`、`runOn` 注释（语义、文法、owner）
- [x] 按 D4 增加 `eql` 变更并在 `changeset`、`dbTypeFilter/changes`、`rollback/changes` 三处注册
- [x] 按 D11 把 `rollback/changes` 补齐为与 changeset 同集
- [x] 按 D12 增加 `sql/reason`
- [x] 按 D14 增加 `custom` 别名（deprecated）
- [x] 按 D5 删除 `executeMark`
- [x] 按 D10 不新增可逆/重放属性
- [x] 新增 v2 全元素样例（含 `eql`、五种 typed default、`createView/body`、`sql/reason`、`rollback` 全类型）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] xdef 可被 `ResourceComponentManager` 成功加载
- [x] 互斥负例在模型层被拒绝（`TestMigrationV2Contract`：defaultString+defaultNumeric、body+selectSql）
- [x] `executeMark` 在 xdef 中零残留
- [x] 每个新增元素/属性都有注释说明语义与兼容档行为
- [x] **端到端验证**：样例覆盖 changeset / preconditions / rollback / dbTypeFilter / properties 五区
- [x] **接线验证**：不适用（模型类在 Phase 2 才生成；xdef 级校验已在上一项覆盖）
- [x] **无静默跳过**：无“声明了但没有语义”的元素
- [x] No owner-doc update required（设计 `02-migration-model.md` 的语义未变；实现细节在 xdef 与源码）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 模型类与官方 `_gen` 重生成

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/`（含 `_gen/`）、**nop-persistence/nop-db-migration/precompile/gen-migration-xdsl.xgen**（待建）

- Item Types: `Feature`, `Proof`

- [x] 按 D9 新增 precompile 生成任务
- [x] 运行官方生成器，重生成全部 `_gen` 模型类
- [x] 手写模型类同步：删除 `ExecuteMarkChange`，新增 `EqlChange`，`ColumnDefinition`/`AlterColumnChange` 新属性，`CreateViewChange` body，`SqlChange` reason
- [x] 生成前后 diff 审查：只含本 WI 预期的变化

Exit Criteria:

- [x] 重生成命令可重复执行，第二次运行 diff 为空（确定性）
- [x] `_gen` 无手改痕迹（diff 全部可由生成器解释）
- [x] 模块 `main` 编译通过（nop-ib）
- [x] v2 全元素样例（Phase 1 建）可解析为完整模型
- [x] 删除的 `ExecuteMarkChange` 无残留引用（编译证明）
- [x] **端到端验证**：xdef → `_gen` → 模块编译的一条命令链已记录
- [x] **接线验证**：不适用（scanner 映射在 Phase 3 验证）
- [x] **无静默跳过**：不适用
- [x] No owner-doc update required（生成物由 xdef 派生）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - strict / legacy 预检读取器与 context/label 表达式

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationFileScanner.java`、`MigrationContext.java`、`DbMigrationErrors.java`、**nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/ContextExpression.java**（待建）（新增）

- Item Types: `Feature`, `Fix`

- [x] 引入 `MigrationParseMode`（STRICT 缺省 / LEGACY）并接入读取路径
- [x] 解析前 XNode 预检：strict 拒绝 `selectSql`、`defaultValue`/`newDefaultValue`（raw SQL 片段）、`custom` 别名、`executeMark`（两档都拒绝）、`dbTypeFilter` 内非逃生舱变更、无 reason 的 `sql`；`executeMark` 在 legacy 也拒绝
- [x] legacy 接受并在结果中记录兼容告警（不静默）
- [x] 新增类型化错误码（携带 version、元素名、指引）
- [x] 实现 `ContextExpression` 解析器（逗号 OR、`and`/`or`/`!`），接入 `matchesContext` 与 label 匹配
- [x] `type` 属性按“与文件名比对，冲突失败”处理（两档相同）

Exit Criteria:

- [x] 每个可兼容的 legacy 目标都有 strict 拒绝用例与 legacy 接受用例；`executeMark` 是两档都拒绝的单一用例
- [x] strict 是缺省值（无配置时旧 fixture 被拒绝）
- [x] legacy 模式按 location 配置的 API 已就位（接线属 WI9，本 WI 只测 API）
- [x] context/label 表达式有单元测试，并有从 `MigrationEngine` 过滤入口到执行结果的端到端测试
- [x] 错误码在 `DbMigrationErrors` 中定义且带参数
- [x] **端到端测试**：一个可解析旧 fixture 经 legacy 档完整解析为模型
- [x] **接线验证**：`MigrationFileScanner` 的解析调用确实经过模式参数与预检（测试断言）
- [x] **无静默跳过**：legacy 告警可见；未知元素不 `continue`
- [x] No owner-doc update required（设计 `02` §10 已定义兼容表）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - 最小编译适配与既有测试/fixture 更新

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CreateTableExecutor.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/AddColumnExecutor.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/AlterColumnExecutor.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CreateViewExecutor.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationFileScanner.java`、`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationFileScanner.java`、`nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`（nine-types 与不匹配 fixture）

- Item Types: `Fix`

- [x] 缺省值渲染统一经一个 typed-default 访问器（v2 按类型选 `IDialect` 字面量方法；legacy raw 片段仍走 `checkDefaultValue`）
- [x] `createView`：body 与 selectSql 同时出现由 mutex 拒绝；body 存在时抛 `ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`（不把 EQL 当 SQL 执行，也不静默忽略），legacy `selectSql` 保持现有渲染（UNSAFE_SQL 标记与执行属 WI18）
- [x] `CHANGE_TYPE_BY_CLASS` 增加 `EqlChange → eql`，但**不注册 executor bean**：WI18 之前抛 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`，直接与 `dbTypeFilter` 嵌套两条路径都断言（防 `MigrationEngine:302-304` 的 null-type 静默跳过）
- [x] nine-types fixture 删除 `executeMark`，`TestMigrationFileScanner` 断言改为 9 个 typed change
- [x] 修复 `migrations/` 下 14 个零引用 fixture（补 `id`、修正标签名/属性）使其在 legacy 档可解析，并新增目录级扫描测试（保留各自变更类型意图）
- [x] 既有扫描测试（it-migrations / type-coverage / nine-types / wi9b）逐处显式设置 `MigrationParseMode`，不依赖缺省
- [x] `dbTypeFilter` 内嵌分发表如与新契约冲突则同步（不新增执行器）

Exit Criteria:

- [x] 既有测试全绿（`nop-ib`），且没有测试因为 strict 缺省而以非预期原因变红
- [x] typed-default 访问器有正例与负例（raw legacy 与 typed 各一）
- [x] `eql` 在 WI18 落地前是响亮失败（测试断言）
- [x] **端到端验证**：既有可解析 fixture 在 legacy 档 migrate 到 H2 全绿（保持既有行为）
- [x] **接线验证**：typed-default 访问器被三个 executor 共同调用（测试或代码追踪）
- [x] **无静默跳过**：无空方法体/no-op 分支
- [x] No owner-doc update required（行为面由后续 WI 定义）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - 契约测试、双档 fixture 矩阵与校验和规范化证明

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationXdefContract.java`、`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationV2Contract.java`（规范化、legacy 兼容与 fixture 矩阵均并入此类）

- Item Types: `Proof`

- [x] xdef 契约测试覆盖 changeset / preconditions / rollback / dbTypeFilter / properties 的全部元素（含新增与删除）
- [x] `CHANGE_TAGS` 去掉 `executeMark`，加入 `eql`
- [x] 18 个模块 fixture 逐文件实测并分类：Phase 4 修复后断言 legacy 解析成功；任何仍不可解析者必须有具体原因且登记 Deferred，不允许未分类
- [x] 5 个 `nop-xdefs` 契约示例：登记为 Deferred（不在模块 test classpath，无运行时消费者）
- [x] D10 负例：xdef 无可逆/重放属性
- [x] D13 规范化测试：空白差异得到相同结果、语义变化得到不同结果（XML/JSON 格式差异不另测：规范化输入是解析后的模型，格式差异在解析层已消除）

Exit Criteria:

- [x] 契约测试覆盖每个顶层元素与每个变更类型（缺一即失败）
- [x] strict 拒绝与 legacy 接受各有独立断言；`executeMark` 两档拒绝
- [x] 每个 fixture 都有分类（不允许未分类文件）
- [x] 新增功能全部有对应测试（guide rule 25）
- [x] **端到端验证**：Phase 1 新建的自包含 legacy chain（create table → add column/data → update → view via selectSql → sql）在 legacy 档完整 migrate 到 H2，不依赖 V1.0.x 相互依赖链
- [x] **接线验证**：`eql` 元素经解析进入 `DbChangeModel` 列表（非 DynamicObject）
- [x] **无静默跳过**：未知/未实现路径均断言抛出
- [x] No owner-doc update required（测试与 fixture 不改变平台契约）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Risks And Rollback

- **风险**：`_gen` 重生成产生大面积无关 diff。缓解：先记录生成前哈希，只接受可由 xdef diff 解释的变化。
- **风险**：strict 模式破坏既有测试。缓解：旧 fixture 显式切 legacy；strict 用例单独建。
- **风险**：EQL 校验依赖 ORM 元数据。缓解：只用 `EqlASTParser` + `SqlStatementKind`。
- **风险**：fixture 本身不符合现行 xdef。缓解：逐文件分类，不可解析者登记 WI21，不假装通过。
- **回滚**：xdef 与 `_gen` 同一次提交内回退；不保留手改的 `_gen`。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] WI1 出口：xdef 契约测试覆盖全部元素；旧 fixture 的 legacy/strict 行为逐文件有结论；`_gen` 用官方生成器重生成
- [x] 所有 in-scope confirmed live defects 已修复
- [x] 所有 in-scope confirmed contract drifts 已收敛或有明确 successor WI
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步（`ai-dev/design/nop-db-migration/02-migration-model.md` 若契约表述变化），或明确 No owner-doc update required
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 验证组件调用链在运行时连通，无空方法体/静默跳过/no-op
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2660-wi1-migration-model-v2-contract.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：本计划与 `nop-db-migration` 相关文件 0 issue；全局 exit 1 来自既有的 `docs-for-ai/03-runbooks/rename-field-full-workflow.md`（2 个 error，非本计划 Targets），按显式例外记录并交该文档 owner / WI21
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] 模块 `check` / `test` 通过（nop-ib，见 AGENTS.md Commands）
- [x] checkstyle / 代码规范检查通过

## Deferred But Adjudicated

### 5 个 `nop-xdefs` 契约示例的归属（范围变更登记）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 它们位于 `nop-kernel/nop-xdefs/src/test/resources`，不在 `nop-db-migration` 的 test classpath 上，且模块测试不应跨模块读文件；WI1 的 strict/legacy 契约由模块内新样例与 fixture 证明。WI0 资产清单原把它们指派给 WI1，因此这是显式登记的范围变更。
- Successor Required: `yes`
- Successor Path: v2 WI21（fixture 清理或迁入模块测试）；该 WI 尚无 plan，待建。

## Non-Blocking Follow-ups

- `MigrationChangeGenerator` 的类型化缺省值映射：输入 `IColumnModel.getDefaultValue()` 只有 `String`，需按 `StdDataType` 定义映射规则；归 WI15/WI19。
- `runOn=ALWAYS` 的可重放性校验与运行时语义：归 WI6。
- EQL 的编译、执行与 UNSAFE_SQL 标记路径：归 WI18。

## Closure

Status Note: WI1 出口达成：`migration.xdef` v2 契约（类型化缺省值、EQL 承载字段、`eql` 变更、`sql/reason`、`custom` 别名、完整 rollback 集、删除 `executeMark`、`type` 由文件名推导）、官方生成器可重复重生成 `_gen`、strict/legacy 双档读取器与 context/label 表达式、规范化投影与 EQL 语句校验均已落地并有测试。独立 closure audit 先判 APPROVED-with-corrections（M1–M8），全部修正后终审 APPROVED。
Completed: 2026-12-21

Closure Audit Evidence:

- Reviewer / Agent: wi1-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi1-closure-auditor`（两轮：初审 APPROVED-with-corrections → 修正复核 APPROVED）
- Evidence:
  - Exit Criteria：Phase 1–5 全部 PASS（审计逐条核验）。关键项：xdef 可加载；互斥负例被模型层拒绝；`executeMark` 零残留且两档拒绝；v2 全元素样例（含 dbSpecific sql 正例）strict 可解析；`_gen` 重生成确定性（生成前后哈希一致）；strict 为缺省、legacy 链在 H2 完整 migrate；14 个旧 fixture 与 legacy 目录解析；D10 负例；D13 规范化三分测试。
  - Closure Gates：M1–M7 修正复核 PASS（dbSpecific sql 不被误要求 reason、空 reason 拒绝、D12 两档一致、`MigrationModelValidator` 的 EQL 语句种类/数量校验、D13 收窄、计划文本漂移、xdef 注释/告警/label E2E）。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2660-wi1-migration-model-v2-contract.md --strict` 退出码 0。
  - `node ai-dev/tools/check-doc-links.mjs --strict`：本计划相关文件 0 issue；全局 2 个 error 在既有 runbook（显式例外，见 Closure Gates）。
  - Anti-Hollow：typed-default 访问器三 executor 共用、`ContextExpression` 接入两处过滤、`EqlChange` 无 executor 故响亮失败、错误码均被使用；`MigrationCanonicalizer` 的运行时消费方是 WI2（已登记）。
  - Deferred 分类检查：Deferred 仅 5 个 nop-xdefs 示例（watch-only，successor WI21）；Non-Blocking Follow-ups 均为 WI6/WI15/WI18/WI19 范围，无 in-scope live defect 被降级。
  - 并发环境：一次合并运行出现 `NoClassDefFoundError`（并发构建 classpath 抖动），受影响类逐个重跑全绿（V2Contract 26/26、HistoryGuard 4/4、HistoryManager 16/16）。

Follow-up:

- `MigrationCanonicalizer` 的运行时消费方是 WI2（校验和算法）。
- `where` 谓词的 EQL 校验、EQL 执行与 UNSAFE_SQL 标记路径归 WI18。
- `runOn=ALWAYS` 的可重放性校验归 WI6。
- `MigrationChangeGenerator` 的类型化缺省值映射归 WI15/WI19。
