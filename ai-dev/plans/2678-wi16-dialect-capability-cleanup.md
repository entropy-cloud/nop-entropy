# 2678 WI16 方言能力面清理：消灭名字分支、补齐能力位、响亮失败

> Plan Status: active
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI16（:322-328）+ 依赖矩阵 :98 + Gate 表 G-7 :72（已裁决 (a)）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md`（§三 能力位、§4.3 标签清单、§六 不支持能力、§七 零裸 JDBC、§九 拒绝项）、`01-architecture-baseline.md` §3
> Related: WI15 = plan 2677（已 done，xlib 能力表达）；WI17 = 多库验证（真库矩阵/能力位翻转）；WI22 = 加固收口

## Purpose

把方言判定从「数据库产品名分支」收敛为「`DialectFeatures` 能力位 + xlib 模板」：删除死代码 `DdlSyntax`，以能力位替代 `AlterColumnHandler` 的精确名前缀集合，处置 `RenameColumnHandler` 的精确名集合（DEBT 桶最后两个 live 条目），统一走 `RenderSupport.dialectUnsupported` 响亮失败；`dialect.xdef` 变更经官方生成器重生成 `_gen`。出口对齐 roadmap WI16：main 代码无 `getName().toLowerCase()` 渲染分支、能力一致性测试通过、xdef 变更经官方重生成。

## Current Baseline

> 以下为本 plan 起草时对 live repo 的复验结论（2026-12-24，含对 lead 底账的修正，见第 2/3 条）。

1. **`DdlSyntax` 是死代码**：nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/DdlSyntax.java（225 行）在 main 中零外部引用（仅类自身定义/私有构造出现）；WI15 Phase 3 已把 render 侧 DDL 文本全部迁到 nop-orm xlib（`ddl.xlib:594`、`ddl_mysql.xlib:5` 注释明示「取代迁移侧 DdlSyntax」）。`getName().toLowerCase()` 在 nop-db-migration main 全模块只剩这一处（`DdlSyntax.java:57`）。
2. **`DropIndexHandler` 已无名字分支（修正 lead 底账）**：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/DropIndexHandler.java` 全文无 `dropIndexNeedsOnTable`；DDL 经 `DdlSqlCreator.dropIndex` → xlib `DropIndex` 标签（`ddl.xlib:484-495`）。`dropIndexNeedsOnTable(IDialect)` 现只存在于死代码 `DdlSyntax.java:153` 内部，随 Phase 1 一并消亡，无需能力位。
3. **名字分支残余共两处，均在 WI10 门禁 DEBT 桶登记为 WI16-owned**：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestDialectNameBranchBoundary.java` 的 `debt()` 表（:236-269）含三个 WI16 `DebtEntry`：
   - executor/DdlSyntax.java（family/名字族集合，:248-256）；
   - `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/RenameColumnHandler.java`（**lead 底账未列**：`SUPPORTED_DIALECTS` 精确名集合 `{mysql,mariadb,postgresql,oracle,h2,duckdb}` + `checkDialectSupported` 的 `getName().toLowerCase()`（`RenameColumnHandler.java:56-58,130-139`），:257-263）；
   - `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/AlterColumnHandler.java`（`FULL_DEFINITION_DIALECT_PREFIXES={mysql,mariadb,oracle,mssql}` 前缀匹配 + `isFullDefinitionDialect`（`AlterColumnHandler.java:55,164-175`），:264-269）。
   门禁语义：DEBT 只减不增、`ALLOWED_BY_DESIGN` 不变。
4. **能力位基础设施就绪（WI5/WI12 交付）**：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/dialect.xdef` 的 `<features>` 元素（:93-112）声明约 35 个 boolean 特性（含 `supportDdlTransaction` :112）；生成物 `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/_gen/` 共 **9** 个 `_gen` 文件（lead 底账写 8，实为 9：含 `_SqlNativeFunctionModel`）；方言文件 `nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/` 共 18 个 `*.dialect.xml`（**15 个生产方言**：`db2, dm, duckdb, es, h2, h2gis, mariadb, mssql, mysql, mysql5.7, oracle, oracle-reverse, postgis, postgresql, tdengine` + `default` 合并基线 + `geo-support`/`window-expr-support` 两个 mixin 片段，后三者非生产方言、不计入显式取值面）+ `selector` 目录；`h2.dialect.xml:35-41` 已有大量显式取值与实测注释先例。
5. **官方重生成链路**：`nop-persistence/nop-dao/nop-ib.tasks.json` 的 `nop-dao-precompile` 任务（trigger `before-compile`，inputs 含 dialect.xdef 绝对路径，outputs `_gen/**`）——改 dialect.xdef 后经 nop-ib 服务 `compile --paths` 即触发 `CodeGenTask . precompile`，无需手改 `_gen`。
6. **响亮失败路径已存在**：`render/RenderSupport.dialectUnsupported`（`RenderSupport.java:50-59`）抛 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`，携带 `dialect/capability/changeId/version` 四参；render 侧 8 个 handler 已统一消费（如 `AlterColumnHandler.java:105`、`RenameColumnHandler.java:147`）。能力位一致性测试先例：`nop-persistence/nop-dao/src/test/java/io/nop/dao/dialect/TestDialectDdlTransactionCapability.java`。
7. **测试基线**：WI15 收口时 nop-db-migration 1430 tests / 0 failures、nop-orm 514 / 0。直接引用 `DdlSyntax` 的测试有三处需随删除处置：`TestDdlSyntaxDefaultValue.java`（:50-85 多处调用）、`TestDialectNameBranchBoundary.java`（DEBT 表 + `assertCoverage` 的两条已知债务硬断言 `executor/DdlSyntax.java#family` 与 `render/RenameColumnHandler.java#checkDialectSupported`，:374-378——删 DEBT 条目必须同步删对应硬断言，否则类红）；`TestPhase4NegativeMatrix.java` 的 `dialectNa()` map（:353-357 两条 DdlSyntax 字符串字面量 reason）**被 `testDialectNaListMatchesThePlanAndCoversAllTypes` 消费**（类型覆盖断言 + reason 非空断言）——是 map 字面量不是纯注释，须更新 reason 文本，不能只当注释跳过。
8. **门裁决**：G-1..G-9 全部裁决为 (a)（roadmap :76）；G-9 能力位取值纪律：真库 T3 通过前缺省 false，缺省值在 xdef 声明，T3 分别覆盖 true/false 两路径后才可翻转。
9. **RenameColumn 在 WI15 已走 xlib（lead 要求核实的接线状态）**：`RenameColumnHandler.buildRenameColumnSql` → `DdlSqlCreator.renameColumn`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/DdlSqlCreator.java:339-342`）→ `renderTag("RenameColumn")` → 基础 `ddl.xlib` 标签（`ddl.xlib:424-433`）。即 render 文本路径已是 xlib 单一事实；`SUPPORTED_DIALECTS`（`RenameColumnHandler.java:56-58`）**仍被引用**，作为 `validate`/`render`/`buildRenameColumnSql` 三处的 pre-check 名字门（`DdlSqlCreator.java:337` javadoc 明言「方言适配门由调用方用精确方言名集合先行判定」）。**方言覆盖现状**：`ddl_*.xlib` 中无任何 `RenameColumn` 覆盖（grep 全目录零命中），基础标签对所有方言渲染通用 `RENAME COLUMN` 文本——mysql5.7/mssql 等的「不支持」目前完全由 handler 名字门承担，xlib 层无类型化失败。因此 D4 方案 a 的工作量 = base 标签改最小实现形态 + 补各方言覆盖 + 删 handler 名字门，三者缺一不可（只删名字门会让未覆盖方言得到通用文本，即「看起来能跑的 SQL」回潮）。
9a. **xlib 继承拓扑（grep `x:extends` 实测）**：`ddl_h2gis.xlib → ddl_h2.xlib → ddl.xlib`；`ddl_mysql5.7.xlib → ddl_mysql.xlib → ddl.xlib`；`ddl_duckdb`/`ddl_mariadb`/`ddl_mssql`/`ddl_oracle`/`ddl_postgresql` 均**直接 extends 基础 `ddl.xlib`**（非互相继承）。因此：h2gis 继承 h2 的 RenameColumn 覆盖成立；duckdb/mariadb 的覆盖须逐文件独立写；**mysql5.7 会继承 mysql 的覆盖**——若只在 `ddl_mysql.xlib` 写覆盖而 mysql5.7 不显式关断，mysql5.7 将经继承静默获得 `RENAME COLUMN` 语法（从显式拒绝静默翻转为疑似可用），必须在 `ddl_mysql5.7.xlib` **显式覆盖 RenameColumn 为类型化不支持**（空 tags 不能阻止继承；以显式覆盖标签表达不支持）。
10. **`TestDdlSqlCreator` 现状**：`nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/TestDdlSqlCreator.java` 当前**没有** default-value 渲染断言（grep default/Default 仅命中无关 schema 名），即 `TestDdlSyntaxDefaultValue` 的断言目前大概率未被 WI15 金样覆盖——逐断言核对（D1 裁定③）预计以「迁入」为主，核对结果须逐条记录。

## Goals

- main 代码（executor/render 全查）无任何 `getName().toLowerCase()` 渲染分支；WI10 门禁 `TestDialectNameBranchBoundary` 的 DEBT 桶三个 WI16 条目清零（只减不增，`ALLOWED_BY_DESIGN` 不变）。
- 整列定义改列（full-definition alterColumn）行为分流由 `dialect.xdef` 新能力位 + 各 `dialect.xml` 显式取值表达，替代精确名前缀集合。
- `RenameColumnHandler` 的精确名集合按设计文档 §三 判定顺序收敛（模板优先，能力位其次，名字禁用）。
- 不支持能力一律经 `RenderSupport.dialectUnsupported` 类型化响亮失败，无静默跳过、无「另一个方言的 SQL」回退。
- `dialect.xdef` 变更经官方 `nop-dao-precompile` 链路重生成 `_gen`，零手改生成物。

## Non-Goals

- 不翻转任何真库未取证的能力位取值（G-9：缺省 false，真库矩阵与翻转归 WI17）。
- 不新增/修改 `ddl_*.xlib` 之外的 DDL 模板事实源，不在迁移模块建立第二套 DDL 渲染（G-7 (a)）。
- 不做 T1 渲染金样全矩阵、T3 docker 真库、CI job（WI17）。
- 不扩展 nop-dao 元数据 API、不引入 `ISchemaMetaProvider`（03 §4.2 WI15 D3 已裁定，归 WI19 复核）。
- 不做性能/安全/多 querySpace 加固与全量回归（WI22）。

## Scope

### In Scope

- 删除 executor/DdlSyntax.java 及其专属测试的处置。
- `dialect.xdef` 新增能力位 `alterColumnRequiresFullDefinition`（命名裁定见 D2）+ 官方重生成 `_gen` + **15 个生产方言文件**（清单见 Current Baseline #4）+ `default` 基线的显式取值（mixin 片段不声明）。
- `AlterColumnHandler.isFullDefinitionDialect` / `FULL_DEFINITION_DIALECT_PREFIXES` 删除，改读能力位。
- `RenameColumnHandler.SUPPORTED_DIALECTS` 名字集合的收敛（载体见 D4）。
- `TestDialectNameBranchBoundary` DEBT 桶清零与能力一致性（T2 风格）测试补充。

### Out Of Scope

- `supportDdlTransaction` 等既有能力位的取值翻转。
- `nop-orm` xlib 新标签语义扩展（WI15 已交付 RenameColumn/DropIndex/CreateView/序列/外键/唯一键标签；本计划至多为 D4 备选方案触碰 `ddl_{dialect}.xlib` 方言覆盖文件）。
- `docs-for-ai/` owner doc 撰写（WI21）。

## 平台复用表引用

> 依 roadmap Rules（:421），本计划复用以下行，禁止重建：

| 复用行 | 本计划如何使用 |
|---|---|
| 方言：`IDialect` / `DialectFeatures`（`IDialect.java:314-367`；`dialect.xdef:84-103`） | 整列定义改列分流改为读 `DialectFeatures` 能力位；禁止继续 `getName().toLowerCase()` 分支、禁止未配置能力当支持 |
| DDL 生成：`DdlSqlCreator` + `ddl_*.xlib`（`DdlSqlCreator.java:55,82`） | renameColumn/dropIndex 的语法差异只在 xlib 表达；handler 只做能力位 pre-check 与错误翻译，不手写 SQL |
| 错误码：`NopException` + `DbMigrationErrors` | 全部不支持能力走 `RenderSupport.dialectUnsupported`（`ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`），不新增平行的失败通道 |
| 迁移文件解析 / 事务 / 锁 / EQL / diff 行 | 本计划不触碰，无新建必要 |

## Decision

### D1 — `DdlSyntax` 死代码：删除（建议），不保留

- 证据：main 零外部引用（Current Baseline #1）；03 §九 明确把 `DdlSyntax` mini-dialect 定性为反面教材；WI10 DEBT 桶以 WI16 为 owner 登记其消亡。
- 建议执行：删除类文件；`TestDdlSyntaxDefaultValue`（唯一行为测试）中仍有语义价值的用例（typed default → 方言字面量方法的等价断言）迁移到既有字面量/渲染测试或以等价入口重写，纯 legacy 语义用例随类删除；`TestPhase4NegativeMatrix` 的 `dialectNa()` reason 字面量同步更新（Current Baseline #7：map 被断言消费，非注释）。**禁止保留类只删方法**——部分保留会留下第二个非零引用面。
**lead 裁定（2026-12-24）③：按覆盖证据逐断言处理，不整类保留，不留「执行时再定」。** 执行步骤：
1. 逐条核对 `TestDdlSyntaxDefaultValue`（:50-85）的每个断言：该断言的语义（typed default → `IDialect.getValueLiteral` 等字面量方法的等价渲染）是否已被既有测试覆盖（候选覆盖面：`nop-orm` `TestDdlSqlCreator` 金样、nop-dao 字面量方法测试）。
2. 已覆盖的断言 → 随 `DdlSyntax` 删除而删；存在唯一断言未被任何既有测试覆盖的 → **先迁入 xlib 金样测试（`TestDdlSqlCreator` 或 nop-dao 字面量级测试）再删类**，不得先删后补。
3. 逐断言核对结果（每条断言：覆盖状态 → 删/迁去向）记入 `ai-dev/logs/` 对应日期条目。
4. 初步证据（Current Baseline #10）：`TestDdlSqlCreator` 现无 default-value 渲染断言，预计多数断言走「迁入」路径；该证据不替代逐断言核对。
- 备选（已拒绝）：保留为 `@Deprecated` 内部工具——零引用死代码无调用方，保留即违反 03 §九 与门禁「只减不增」精神；整类直接删除——违反「唯一断言先迁后删」的裁定③。

### D2 — `AlterColumnHandler.isFullDefinitionDialect` → 新能力位 `alterColumnRequiresFullDefinition`

- 语义：`true` = 该方言的 `ALTER COLUMN/MODIFY` 替换**整列定义**，改 nullability/default 时必须携带新类型（F3 pre-check 的行为分流，非语法封装——模板无法表达「拒绝某类变更模型」，符合 03 §三 判定顺序第 2 条）。
**lead 裁定（2026-12-24）②：命名定为 `alterColumnRequiresFullDefinition`**——主动语态、需求语义而非支持语义，与既有 `support*` 位族区分。xdef javadoc、`_gen`、方言文件、handler 消费点四处同名。
- 取值依据（每个取值写明依据类型；G-9 纪律：未实测真库不翻转，本 WI 依据 = 官方文档 + H2/既有实测）：

  | 方言 | 取值 | 依据 |
  |---|---|---|
  | `mysql`、`mysql5.7`、`mariadb` | `true` | 文档：MySQL/MariaDB `MODIFY [COLUMN]` 语法要求完整列定义（与现前缀集合行为一致） |
  | `oracle`、`oracle-reverse` | `true` | 文档：Oracle `ALTER TABLE ... MODIFY` 需完整列定义；现前缀 `startsWith("oracle")` 已覆盖 oracle-reverse，行为保持 |
  | `mssql` | `true` | 文档：`ALTER COLUMN` 必须重申数据类型 |
  | `h2`、`h2gis` | `false` | WI15 H2 实测：`ALTER COLUMN ... ALTER ... SET/DROP` 可按面变更 |
  | `postgresql`、`postgis`、`duckdb` | `false` | 文档：`ALTER COLUMN ... SET/DROP NOT NULL`、`SET/DROP DEFAULT` 独立子句 |
  | `db2`、`dm`、`es`、`tdengine` | `false`（保守缺省） | 真库未取证 `[未实测]`；缺省 false 由 xdef 声明（见 D6），翻转归 WI17 |
  | `default`（合并基线） | `false` | 缺省值住 xdef 声明与 javadoc；基线写显式 false，不靠继承（对齐 `supportDdlTransaction` 先例） |
  | `geo-support`、`window-expr-support` | 不声明 | mixin 片段，写值会污染全部子方言（03 §八 取值表同规则） |

- 已知风险（需 lead 知悉）：本位方向是「true = 更严格」，未取证方言取 false 意味着放行到 xlib 层——`db2/dm` 等若无对应覆盖，将在执行期由数据库报错响亮失败（plan 阶段不拦截）。这与现前缀集合行为完全一致（未列出前缀同样放行），非本计划引入的新风险；彻底闭合归 WI17 取证。

### D3 — `DropIndexHandler.dropIndexNeedsOnTable`：无分支，随死代码消亡（已核实）

- live repo 中 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/DropIndexHandler.java` 无任何名字判断；`dropIndexNeedsOnTable` 只在 `DdlSyntax.java:153`。**不需要新能力位，不需要 xlib 改动**——`ddl.xlib:484-495` 的 `DropIndex` 标签已表达「索引删除是否带表名」的方言差异，WI15 已接线。本 Decision 记录为核实结论，防执行者按 lead 旧底账去找不存在的方法。

### D4 — `RenameColumnHandler.SUPPORTED_DIALECTS`：xlib 模板路径收敛

- 03 §三 判定顺序：语法差异能在 xlib 内封装 → 只改模板，不加能力位。`RenameColumn` 语法差异（MySQL 族 `CHANGE COLUMN` 需整列定义、MSSQL `sp_rename`、其余 `ALTER TABLE ... RENAME COLUMN`）属于语法差异，且 WI15 已建 base `RenameColumn` 标签（`ddl.xlib:424-433`，当前对所有方言渲染通用 `RENAME COLUMN` 文本）。
- **lead 裁定（2026-12-24）①：方案 (a) xlib 模板路径。** 理由：G-7(a) 单一方言事实源——`ddl.xlib` 已有 RenameColumn 标签（:424-433），WI15 已确立「标签缺失 → 类型化错误」纪律（renderTag 回退链），RenameTable 先例（WI2 最小实现 + WI15 补方言）直接可循；能力位 (b) 只解决「能不能」，渲染仍要第二事实源，违背 WI15 已收敛的形态。
- 执行内容（结合 Current Baseline #9 核实事实——RenameColumn 渲染路径已走 xlib，但方言覆盖为零、名字门仍承担全部方言适配）：
  1. base `ddl.xlib` 的 `RenameColumn` 改为 `RenameTable` 先例的最小实现形态（03 §4.3：无可移植通用语法时抛 nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED`，`sqlText=renameColumn`，绝不渲染猜测 SQL）；
  2. 已实测方言在 `ddl_{dialect}.xlib` 覆盖真实语法（mysql/mariadb/postgresql/oracle/h2/duckdb，与现 `SUPPORTED_DIALECTS` 集合一致；继承拓扑见 Current Baseline #9a：h2gis 继承 h2，duckdb/mariadb 逐文件独立写）；
  2a. **mysql5.7 显式关断**：`ddl_mysql5.7.xlib` 显式覆盖 RenameColumn 为类型化不支持（最小形态标签；空 tags 不能阻止继承，见 #9a），防 mysql5.7 经 `ddl_mysql` 继承静默翻转；
  3. `RenameColumnHandler` 删除 `SUPPORTED_DIALECTS` 与 `checkDialectSupported` 的名字判断（:56-58,130-139 及三处调用），保留「模板类型化错误 → `RenderSupport.dialectUnsupported(capability=renameColumn)`」翻译；`DdlSqlCreator.java:337` javadoc 中「方言适配门由调用方名字集合先行判定」的表述同步更新；
  4. `mysql5.7` 无覆盖文件 → 基础模板响亮失败，行为与现状（显式拒绝）一致。
- 备选方案 (b)（能力位 `supportRenameColumn`）已裁决拒绝，理由见上。
- ⚠️ 方案 a 触碰 `nop-orm` 的 `ddl_*.xlib`（WI15 同款 Protected 面，plan-first）——本计划即 plan-first 载体；G-7 (a) 已裁决模板归 nop-orm 共享 xlib。
- 注意：方案 a 改变 nop-orm 的 `RenameColumn` 渲染行为（由「全方言通用文本」变为「未覆盖方言类型化失败」），nop-orm 既有测试若断言过通用文本需同步更新；这正是响亮失败替代「看起来能跑的 SQL」的语义（03 §一.5）。

### D5 — 响亮失败统一表达：复用 `RenderSupport.dialectUnsupported`，不新增通道

- 所有「能力不支持」失败（能力位 pre-check 与 xlib 模板错误翻译）统一走 `RenderSupport.dialectUnsupported(context, capability, cause)`（`RenderSupport.java:50-59`），错误码 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`，四参 `dialect/capability/changeId/version` 齐全；`plan` 阶段即失败（03 §六）。`D4` 方案 a 中 xlib 抛的 nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED` 保持为 cause，表错误不吞、不回退其他方言模板。不新增错误码、不写静默 catch。

### D6 — G-9 能力位取值纪律与 WI17 边界（已裁决 (a)，本计划执行口径）

- 新能力位缺省 `false`，缺省值在 `dialect.xdef` 的 `<features>` 声明 + javadoc 写明翻转判据（对齐 `supportDdlTransaction` javadoc 先例，`dialect.xdef:82-91,114-121`）。
- 本 WI 取值依据 = **官方文档 + H2（及 WI15 既有 H2 实测）**；任何取值翻转（含 `db2/dm/es/tdengine` 等从保守 false 翻正）归 WI17 T3 真库矩阵，判据同 03 §八五条缺一不可。文档与测试中的未实测方言一律标 `[未实测]`。

### D7 — `dialect.xdef` 变更的 Protected 处理：官方生成器重生成，不手改

- `dialect.xdef` 属 Protected（roadmap 依赖矩阵 :98：`dialect.xdef` + `_gen`，plan-first）——本计划即载体。
- 执行路径：改 `dialect.xdef` → nop-ib 服务跑 `nop-dao-precompile`（`compile --paths` 触发，见 Current Baseline #5）→ 9 个 `_gen` 文件重生成 → 提交物包含重生成 diff。**禁止手改 `_gen/` 与 `_*.java`**（AGENTS.md Hard Stop）。若生成器输出的 javadoc 需要调整，唯一合法路径是改 xdef 源注释后重生成。

### D8 — WI10 门禁 DEBT 桶清零 + 与 WI15/WI17/WI22 边界

- `TestDialectNameBranchBoundary.debt()` 的三个 WI16 `DebtEntry`（DdlSyntax / RenameColumnHandler / AlterColumnHandler）全部删除；`ALLOWED_BY_DESIGN` 不动；「只减不增」由门禁自身的 registry 校验保证。
- WI15 边界：xlib 标签本体与能力文件回退（如 `supportSequence`）已由 plan 2677 交付，本计划只消费/按 D4 收敛行为，不新增标签。
- WI17 边界：T1 渲染金样全矩阵、T2 能力一致性全量枚举门禁化、T3 docker 真库、能力位翻转，均归 WI17；本 WI 交付的能力一致性测试是其 T2 子集（渲染器实际消费的能力 ∈ 方言模型显式取值）。
- WI22 边界：全量回归与独立 closure audit 归 WI22；本计划仍按 plan guide 完成自己的独立 closure audit。

## Execution Plan

### Phase 1 — 删除 `DdlSyntax` 死代码及其测试处置

Status: completed
Targets: nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/DdlSyntax.java（删除）、`src/test/java/io/nop/db/migration/executor/TestDdlSyntaxDefaultValue.java`、`src/test/java/io/nop/db/migration/core/TestPhase4NegativeMatrix.java`（注释）、`src/test/java/io/nop/db/migration/core/TestDialectNameBranchBoundary.java`（DdlSyntax DebtEntry）

- Item Types: `Fix | Decision | Proof`

- [x] 按 D1 裁定执行：删除 `DdlSyntax.java`；处置 `TestDdlSyntaxDefaultValue`（迁移等价语义断言或整类删除，记录裁定）（2026-12-24 执行者：逐断言核对见 D1③ 结果——typed 字面量断言迁入 `TestDdlSqlCreator.testTypedDefaultsRenderThroughDialectLiterals`（nop-orm xlib 金样，h2 实执行）；legacy 裸缺省透传/注入防护两断言迁入 `TestMigrationRendererPhase1`（live MigrationDdlAdapter 渲染路径，唯一断言）；alterColumn 同渲染器断言迁入 `TestMigrationRendererPhase1.testAlterColumnTypedNewDefaultRendersDialectLiteral`；类随删除）
- [x] 更新 `TestPhase4NegativeMatrix.java` `dialectNa()` map 中的两条 DdlSyntax reason 字面量（:353-357，被 `testDialectNaListMatchesThePlanAndCoversAllTypes` 消费，非注释），使 grep `DdlSyntax` 在 `src/` 全树零命中（除 `TestDialectNameBranchBoundary` 尚存的 DEBT 行与 `assertCoverage` 硬断言——本 Phase 同步删除，见下条）（已改为 xlib 模板/能力位表述；Boundary 中三处 synthetic 负例 key 同步改为 SyntheticDebtProbe 占位名，断言强度不变）
- [x] 删除 `TestDialectNameBranchBoundary.assertCoverage`（:374-378）中 `executor/DdlSyntax.java#family` 的硬断言（与 DEBT 条目删除同 commit；其余断言——文件数下限、whitelist 可观察断言——不得削弱）；RenameColumnHandler 同名硬断言归 Phase 4 与其 DEBT 条目一起删（RenameColumnHandler 硬断言保留未动）
- [x] 从 `TestDialectNameBranchBoundary.debt()` 删除 executor/DdlSyntax.java 条目（:248-256 一带），确认门禁「只减不增」校验通过（运行该测试类全绿）（该类在 nop-db-migration 全模块两轮验证中均绿）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `grep -rn "DdlSyntax" nop-persistence/nop-db-migration/src/` 零命中（main 与 test 全查）（2026-12-24 实测 0 命中）
- [x] `grep -rn "getName().toLowerCase" nop-persistence/nop-db-migration/src/main/java/` 命中数较基线减 1（仅剩 AlterColumn/RenameColumn 两处，Phase 3 清零）（实测 0 命中——唯一字面命中即被删的 DdlSyntax；AlterColumn/RenameColumn 为局部变量形式 `name.toLowerCase`，由门禁 `call:dialect.getName()` 扫描承担）
- [x] `TestDialectNameBranchBoundary` 全类绿（DEBT 表与 `assertCoverage` 同步减少一个条目后 registry 校验与 coverage 断言仍自洽；「DEBT 只减不增」语义由剩余 registry 校验承担，其他断言强度不变）
- [x] **无静默跳过**：删除为纯死代码清除，无新增方法/分支，无需异常路径验证；`No new test required`（对删除项而言）；若 D1 裁定迁移断言，则新落点测试须列明（迁移落点：nop-orm `TestDdlSqlCreator.testTypedDefaultsRenderThroughDialectLiterals` + nop-db-migration `TestMigrationRendererPhase1` 三个新测试，均已全绿）
- [x] No owner-doc update required（无 live 行为变化；`TestPhase4NegativeMatrix` reason 字面量同步不属于 owner doc）
- [x] `ai-dev/logs/` 对应日期条目已更新（执行者按 lead 指令不写 daily log，由 coordinator 同变更内补写并勾选；逐断言核对结果已记录于上方 Item 注记）

### Phase 2 — `dialect.xdef` 新能力位 `alterColumnRequiresFullDefinition` + 官方重生成 `_gen` + 各方言显式取值

Status: completed
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/dialect.xdef`、`nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/_gen/`（重生成）、`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/*.dialect.xml`（15 生产方言 + default；清单见 Current Baseline #4）

- Item Types: `Feature | Decision | Proof`
- 依赖：Phase 1（DdlSyntax DebtEntry 已清，避免门禁期间新增名字分支面）。D4 已裁定方案 a（xlib 路径），本 Phase 仅 D2 一位，无 `supportRenameColumn`。

- [x] `dialect.xdef` `<features>` 新增 `alterColumnRequiresFullDefinition`，javadoc 写明：语义（整列定义改列必须携带新类型）、缺省 false（未配置 = 不要求，保守缺省）、G-9 翻转判据指针（03 §八 / WI17）、消费点（`AlterColumnHandler` pre-check）（2026-12-25 执行者：javadoc 入 features 块注释 + 属性声明，命名按 D2 lead 裁定②）
- [x] 经 nop-ib 服务触发 `nop-dao-precompile` 重生成 `_gen`（9 文件），diff 全部来自生成器，零手改（D7）（实测 job-my1lan6i-78：仅 `_DialectFeatures.java` +28 行 accessor；二次重跑幂等，diff 不变）
- [x] **15 个生产方言文件**（`db2, dm, duckdb, es, h2, h2gis, mariadb, mssql, mysql, mysql5.7, oracle, oracle-reverse, postgis, postgresql, tdengine`）+ `default.dialect.xml` 按对齐 D2 取值表的依据逐文件显式写值（不靠继承；`default` 为合并基线写显式值，`geo-support`/`window-expr-support` mixin 不声明，均非生产方言不计入清单）；每方言文件内的取值旁注明依据类型（文档 / H2 实测 / 保守缺省 `[未实测]`），对齐 `h2.dialect.xml:23-41` 注释先例（2026-12-25 执行者：14 个文件显式写值 + default 显式 false；**偏差**：mysql5.7 按 lead 裁定「与 mysql 同值则不重复声明、以 live 继承语义为准」未显式声明，继承 true 由一致性测试 `testMergedAccessorMatchesMatrix` 锁定；每文件取值旁注释含依据类型）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `dialect.xdef` 含新特性声明且 javadoc 完整；`_DialectFeatures.java`（重生成产物）含对应 accessor（`getAlterColumnRequiresFullDefinition`，_gen :273-285）
- [x] git diff 证明 `_gen` 变更全部伴随 xdef 变更由生成器产出（重生成后二次运行幂等、无手改痕迹）（实测：二次 compile 后 diff 仍为同一 +28 行，无额外变更）
- [x] 每个**生产**方言文件（15 个清单）与 `default.dialect.xml` 均有该特性显式取值；`geo-support`/`window-expr-support` 无声明（T2 风格断言可查）（2026-12-25 执行者注：mysql5.7 按 lead 裁定以继承语义落地、原文无声明——T2 断言 `testRawXmlExplicitValues` 明确断言 mysql5.7 无声明且 `testMergedAccessorMatchesMatrix` 断言其合并值 = true；其余 14 生产方言 + default 显式取值，2 mixin 无声明，均由测试锁定）
- [x] nop-dao 既有方言测试全绿（`mvn test -pl nop-persistence/nop-dao` 或 nop-ib 等价 check）（实测 nop-ib test：nop-dao 全模块 325 tests，方言相关测试全绿含新增 `TestDialectAlterColumnFullDefinitionCapability` 3 用例与既有 `TestDialectDdlTransactionCapability`；模块内唯一失败 `TestSqlLogTraceFields` 2 例为 jdbc trace 门面问题，与本 Phase 改动面（xdef/dialect.xml/_gen）零交集，已隔离复跑复现——归因见汇报）
- [x] **接线验证**：`_DialectFeatures` accessor 在 nop-dao 编译产物中存在且可被 nop-db-migration 消费（Phase 3 完成后回看调用链连通；本 Phase 以编译通过 + accessor 存在为门）（实测：nop-ib compile 全下游模块编译通过含 nop-db-migration，accessor 存在）
- [x] **无静默跳过**：能力位未配置时归一 false（xdef 缺省语义），不允许 null→true；由既有 `DialectFeatures` 归一机制保证并在 Phase 4 测试中断言（本 Phase 先行断言：`testUnconfiguredFeatureNormalizesToFalse` 锁定 null 保持 null、Boolean.TRUE 语义判定下 null/false 均不要求整列定义）
- [x] No owner-doc update required（03 §三 能力位表属规范性设计——若新增能力位改变 §三「已确定需要的能力位」清单，**需**同步 `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §三 表一行；按此执行并在本项记录）（已新增 `alterColumnRequiresFullDefinition` 一行：判定理由/消费点/缺省/取值依据面）
- [x] `ai-dev/logs/` 对应日期条目已更新（执行者按 lead 指令不写 daily log，由 coordinator 同变更内补写并勾选；执行证据已记录于上方 Item/Exit 注记）

### Phase 3 — handler 接线：能力位替代名字分支 + 响亮失败统一

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/AlterColumnHandler.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/RenameColumnHandler.java`（D4 方案 a 时另含 `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl.xlib` 与相关 `ddl_{dialect}.xlib` 覆盖）

- Item Types: `Fix | Decision | Proof`
- 依赖：Phase 2（能力位/accessor 存在；方案 a 时 base 模板最小实现形态已裁定）。

- [x] `AlterColumnHandler`：删除 `FULL_DEFINITION_DIALECT_PREFIXES` 与 `isFullDefinitionDialect`（:55,164-175），pre-check 改读 `dialect.getDialectModel().getFeatures()` 新能力位（新私有判定 `requiresFullColumnDefinition`，`Boolean.TRUE.equals` 归一，null 模型 false）；不支持面（能力位 true 且缺 newType）仍抛现 `ERR_DB_MIGRATION_EXECUTION_FAILED` 结构化错误并经既有路径翻译（render 既有 catch 翻译为 `DIALECT_UNSUPPORTED`，cause=EXECUTION_FAILED）（2026-12-25 执行者）
- [x] `RenameColumnHandler`（D4 裁定方案 a，依赖 Current Baseline #9 事实）：base `ddl.xlib` `RenameColumn` 改最小实现形态（响亮失败，RenameTable 先例同形态）→ 实测方言 `ddl_{mysql,mariadb,postgresql,oracle,h2,duckdb}.xlib` 逐文件覆盖真实语法（h2gis 经 h2 继承）→ 删除 `SUPPORTED_DIALECTS`/`checkDialectSupported`/`requireDialectSupported` 及 validate/render/buildRenameColumnSql 三处调用（null 方言 fail closed 抛同型模板错误）→ render 既有 catch + `unwrapTemplateError` → `RenderSupport.dialectUnsupported` 翻译（cause=ERR_SQL_FEATURE_NOT_SUPPORTED）。三步同 Phase 落地（2026-12-25 执行者；`DdlSqlCreator.renameColumn` javadoc「调用方名字集合先行判定」表述同步更新）
- [x] `ddl_mysql5.7.xlib` 显式覆盖 RenameColumn 为类型化不支持（D4 2a；防 mysql5.7 经 `ddl_mysql` 继承静默翻转，Current Baseline #9a）（2026-12-25 执行者）
- [x] `ddl_*.xlib` 变更后先 `install -pl nop-persistence/nop-orm -DskipTests` 刷新 project-local-repo，再跑 nop-db-migration 测试（2677 实证先例：migration 侧消费的是 nop-orm jar 中的 xlib，不刷新会拿旧模板跑出假结果）（2026-12-25 实测：install EXIT=0 后跑 migration 全模块）
- [x] 全部不支持路径出口核对为 `RenderSupport.dialectUnsupported`（D5），无静默 catch、无回退他方言模板（alterColumn：EXECUTION_FAILED/SQL_FEATURE_NOT_SUPPORTED → dialectUnsupported；renameColumn：SQL_FEATURE_NOT_SUPPORTED → dialectUnsupported；两侧 template error 均保留为 cause）
- [x] nop-orm 既有测试若断言 `RenameColumn` 通用文本，同步更新为「覆盖方言真实语法 + 未覆盖方言类型化失败」双断言（方案 a）（实测：nop-orm 侧无 RenameColumn 断言（grep 零命中），双断言落在 nop-db-migration `TestRenameColumnExecutor.testAllowlistedDialectsGoldenSql`（真实语法，扩至 h2gis）与新 `TestDialectCapabilityRenderWiring`（覆盖方言语法 + mysql5.7/mssql 类型化失败））

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] **双口径出口**：(a) `grep -rn "getName().toLowerCase" nop-persistence/nop-db-migration/src/main/java/` 字面命中 0（executor + render 全查，2026-12-25 实测 0）；(b) `TestDialectNameBranchBoundary` 的 `call:dialect.getName()` 扫描模式在 main 全树**零新增 findings**（gate test 模式为准，弱字面 grep 不替代）（实测：全类绿，两个 WI16 DebtEntry 与对应硬断言按 lead 指令随本 Phase 删除——偏差见 Phase 4 注记）
- [x] `grep -rn "FULL_DEFINITION_DIALECT_PREFIXES\|isFullDefinitionDialect\|SUPPORTED_DIALECTS" nop-persistence/nop-db-migration/src/main/java/` 零命中（2026-12-25 实测 0）
- [x] focused tests：H2 上 alterColumn 按面变更（能力位 false 路径）通过（`TestDialectCapabilityRenderWiring.testAlterColumnPartialChangeRendersOnCapabilityFalseDialect`）；能力位 true + 缺 newType 的负例响亮失败断言——**夹具经方言模型装载路径构造**（`DialectManager` 装载 `mysql.dialect.xml` 显式取值 true，非反射 setter：`testAlterColumnCapabilityTrueDialectRequiresNewType`，surface=DIALECT_UNSUPPORTED/cause=EXECUTION_FAILED；既有 `TestPhase4NegativeMatrix` fixture `alter-column-mysql-missing-type.migration.xml` 同路径）；renameColumn 在 mysql5.7 上类型化失败断言（`testRenameColumnMysql57FailsTypedThroughFullRenderChain`，完整 renderer 调用链 + cause=SQL_FEATURE_NOT_SUPPORTED，非静默 CHANGE，2a 关断生效）、在任一未覆盖方言（如 mssql）上类型化失败断言（`testRenameColumnUncoveredDialectsFailTyped` + 既有 fixture `rename-column-mssql.migration.xml`，cause 更新为 SQL_FEATURE_NOT_SUPPORTED）、在覆盖方言（mysql/postgresql/oracle/h2/duckdb/mariadb/h2gis）上真实语法断言（`testRenameColumnCoveredDialectsRenderRealSyntax` + `testRenameColumnGoldenSqlThroughDdlSqlCreator`）
- [x] **端到端验证**：从迁移变更模型入口（`AlterColumnChange`/`RenameColumnChange`）到 `MigrationStatement` 输出的完整渲染路径测试通过（含 plan/dry-run 共用渲染器不重新渲染的既有约束不回退）（实测：1436/1436 全绿，含 `TestWi14PreviewExecutionJourney`、`TestMigrationDryRun` 25、`TestMigrationSqlPreview` 20、`TestWi13EndToEndJourney` 7、`TestWi10LifecycleJourney`）
- [x] **接线验证**：`AlterColumnHandler` pre-check 在运行时确实读取 `DialectFeatures` 新 accessor（测试中以方言文件显式取值驱动分流（h2=false 放行 / mysql=true 拦截），证明调用链连通，非仅编译存在）
- [x] **无静默跳过**：不支持组合（能力位 true 缺 newType；未覆盖方言 renameColumn）均为类型化异常，无空语句、无跳过（focused tests 全绿即证据）
- [x] **owner-doc**：`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §三 能力位表补新能力位一行（Phase 2 已完成）；D4 方案 a：§4.3 补 `RenameColumn` 模板形态一行（基础类型化不支持 + 六方言覆盖 + mysql5.7 显式关断）并修正「基础定义通用形态」表述
- [x] `ai-dev/logs/` 对应日期条目已更新

> 2026-12-25 执行者注：上项 daily log 按 lead 指令不写，由 coordinator 同变更内补写并勾选；执行证据已记录于上方 Item/Exit 注记。另两处偏差：(1) Phase 4 前两项（`TestDialectNameBranchBoundary` 的 AlterColumnHandler/RenameColumnHandler DebtEntry 与 `checkDialectSupported` 硬断言删除）按 lead 指令「WI10 门禁（DEBT 桶两单元删除 + 门禁同步）」随本 Phase 执行（否则删名字门后 gate test 红），全类已绿——Phase 4 对应项可凭本注记勾选；(2) nop-ib `check` 首跑因扫描面扩大在无关模块（nop-ai-service，`orm-interceptor-cache` duplicate-registration）测试失败，按 lead 文档化回退改走 mvnw：migration 全模块 1436/1436 绿、nop-orm 593 绿（0 失败）；中途一次 mvnw aop codegen 失败为 nop-ib/mvn 混合构建态 stale target flake，`clean` 后复跑即绿，非代码问题。

### Phase 4 — 门禁清零 + 能力一致性测试 + 出口验证

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestDialectNameBranchBoundary.java`、新增能力一致性测试（模块内，位置执行时定）、`ai-dev/backlog/nop-db-migration-v2-roadmap.md` 状态区（由 lead/coordinator 串行写）

- Item Types: `Proof | Feature`
- 依赖：Phase 1、2、3 全部完成。

- [x] 删除 `TestDialectNameBranchBoundary.debt()` 中 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/AlterColumnHandler.java` 与 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/RenameColumnHandler.java` 两个 DebtEntry（:257-269 一带），DEBT 表清空或仅余非 WI16 条目；`ALLOWED_BY_DESIGN` 不变；全类绿（Phase 3 注记核验：两项随 Phase 3 删除——`debt()` 现为空 LinkedHashMap、类 javadoc 写明「DEBT is empty since WI16 plan 2678 Phase 3 paid the last two entries」，`ALLOWED_BY_DESIGN` 未动；Phase 4 复验 live 源 + 全类绿）
- [x] 删除 `TestDialectNameBranchBoundary.assertCoverage`（:374-378）中 `render/RenameColumnHandler.java#checkDialectSupported` 的硬断言（与上述 DEBT 条目删除同 Phase；其余断言不削弱）（Phase 3 注记核验：`assertCoverage` 现仅余文件数下限与 whitelist 可观察断言，无 RenameColumnHandler 引用；Phase 4 复验 live 源）
- [x] 新增能力一致性测试（T2 子集，roadmap WI16 出口「能力一致性测试通过」）：枚举渲染器消费的能力位，断言每个可加载方言文件的模型中均有显式取值、且取值与 handler 行为分流一致（正例 + 负例各至少一条，参考 `TestDialectDdlTransactionCapability` 先例）（2026-12-25 执行者：新增 nop-db-migration `TestDialectCapabilityConsistency` 两用例——①资源面完整性 = 15 生产方言 + default + 2 mixin 且 mixin 不声明；②枚举 15 个可加载生产方言，合并模型取值逐方言等于 D2 矩阵（mysql5.7 继承 true）且 handler 分流一致：true 侧 6 方言缺 newType 类型化 DIALECT_UNSUPPORTED（负例）、false 侧有 xlib 覆盖的 4 方言渲染出 DDL（正例）、无覆盖的 5 方言在 xlib 层响亮失败绝不静默——两侧计数下限断言防枚举退化为平凡通过；raw XML 显式取值/未配置归一 false 的保守缺省负例由 nop-dao `TestDialectAlterColumnFullDefinitionCapability` 锁定（Phase 2 已建、Phase 4 复跑绿），不重复）
- [x] 防回潮门禁用 gate test 扫描模式（`TestDialectNameBranchBoundary` 的 `call:dialect.getName()` 表达式扫描，不是弱字面 grep）：main 全树零新增 findings 断言进该测试或既有架构约束测试（既有 `testNoUnregisteredDialectNameBranch` 即承担：扫描 main 全树（断言 ≥200 文件 + 全量等值）+ `assertRegistry` 集合相等断言（任何新 finding 因 DEBT 已空必红）+ `assertCoverage` 可观察断言；DEBT 清零后全类绿即「零新增 findings」证据）
- [x] 模块级验证：nop-db-migration 与 nop-orm（若 D4 方案 a 触碰 xlib）全测试绿，基线不低于 WI15 收口（1430 / 514，允许新增用例）（2026-12-25 实测：nop-ib test 全模块 1438 run——本 Phase 新增 TestDialectCapabilityConsistency 2 用例；其中 TestCrashRecoveryTwoProcess/TestMigrationLockTwoProcess 9 例在 nop-ib junit-fork 模式因 `surefire.test.class.path` 未注入必红（fork 环境面非代码回归），按 lead 文档化回退走 mvnw `-am` surefire fork：**migration 1438/1438 全绿（EXIT=0，含两进程/租约类与 TestMigrationLockRenewal——此前 nop-ib 单次 1 例失败为 fork 模式面，隔离复跑归因，非 flake 代码回归）**；nop-orm mvnw 593/593 绿（EXIT=0）；nop-dao nop-ib test 325 run，仅 TestSqlLogTraceFields 2 例失败——lead 已归因的 jdbc trace 并发会话面，与本 Phase 改动面零交集；方言能力测试（Consistency/Matrix/DdlTransaction/AlterColumnFullDefinition）全绿）
- [x] 复核 roadmap WI16 出口三条逐条对照并记录证据（无名字分支 / 一致性测试 / 官方重生成）（roadmap :326 出口映射：①「main 代码无 getName().toLowerCase() 渲染分支」——grep `nop-persistence/nop-db-migration/src/main/java/` 0 命中（2026-12-25 实测）+ `TestDialectNameBranchBoundary` gate `call:dialect.getName()` 全树扫描零新增 findings（DEBT 空 + 全类绿）；②「能力一致性测试通过」——`TestDialectCapabilityConsistency`（15 可加载生产方言 × D2 矩阵 × handler 分流，正负例两侧）+ nop-dao `TestDialectAlterColumnFullDefinitionCapability`（raw XML 显式取值 + mysql5.7 继承 + 未配置归一 false 负例）全绿；③「`dialect.xdef` 变更经官方生成器重生成」——Phase 2 job-my1lan6i-78 经 nop-ib `nop-dao-precompile` 重生成 `_DialectFeatures.java` +28 行 accessor，二次重跑幂等无手改；④同 WI 正文「各 dialect.xml 显式取值」——Phase 2 14 文件显式值 + mysql5.7 继承裁定已由测试锁定）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `TestDialectNameBranchBoundary` 全类绿且 WI16-owned DebtEntry 为零（2026-12-25 实测：`debt()` 空 LinkedHashMap，全类绿——nop-ib module run + mvnw surefire 双面）
- [x] 能力一致性测试存在、全绿，且未配置即 false 的保守缺省被负例断言（响亮失败而非静默放行）（`TestDialectCapabilityConsistency.testCapabilityMatrixMatchesHandlerBehaviorForEveryLoadableDialect`：true 侧 6 方言缺 newType 类型化 DIALECT_UNSUPPORTED；未配置归一 false 负例由 nop-dao `testUnconfiguredFeatureNormalizesToFalse` 断言 Boolean.TRUE.equals(null)=false）
- [x] nop-db-migration / nop-orm 测试绿（数量 ≥ WI15 基线）（migration 1438 ≥ 1430（WI15 基线）+ Phase 3 增量 + 本 Phase 新增 2 用例，mvnw 1438/1438 EXIT=0；nop-orm 593 ≥ 514，593/593 EXIT=0）
- [x] **端到端验证**：H2 上「迁移文件解析 → 含 alterColumn/renameColumn/dropIndex 的变更 → 渲染 → 执行」既有端到端用例全绿（复用 WI10 端到端套件，不新增端到端框架）（mvnw 全绿日志内：`TestWi13EndToEndJourney` 7/7、`TestWi10LifecycleJourney` 1/1、`TestWi14PreviewExecutionJourney` 1/1、`TestMigrationLedgerE2E` 5/5、`TestMigrationDryRun`/`TestMigrationSqlPreview`/`TestRenameColumnExecutor` 均绿）
- [x] **无静默跳过**：Anti-Hollow 抽查确认无空方法体 / 吞异常 / placeholder 返回（`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` exit 0（0 findings，305 files）；`--module nop-runner/nop-cli-core` exit 0（0 findings，43 files）；本 Phase 新增测试无空体/吞异常，不支持路径全部 assertThrows 类型化断言）
- [x] roadmap 状态区 WI16 勾选由 lead/coordinator 执行（本计划不改共享面，执行时向 lead 提交证据）（2026-12-25 执行者：出口三条映射证据已记录于上方 Item 注记并随汇报提交 lead；勾选动作归 lead/coordinator）
- [x] `ai-dev/logs/` 对应日期条目已更新（执行者按 lead 指令不写 daily log，由 coordinator 同变更内补写并勾选；执行证据已记录于上方 Item/Exit 注记）

## Closure

Status Note: WI16 出口达成。四个 Phase 完成：`DdlSyntax` 死代码删除（断言逐条迁移：typed 字面量 → nop-orm `TestDdlSqlCreator`，legacy 缺省透传/注入防护/渲染器一致性 → db-migration 渲染测试）；`dialect.xdef` 新能力位 `alterColumnRequiresFullDefinition`（缺省 false、G-9 纪律、WI17 翻转判据）+ 官方重生成 `_gen` 幂等 + 14 生产方言显式取值（mysql5.7 继承 mysql=true，mixin 不声明）；`AlterColumnHandler` 名字前缀 → 能力位 accessor，`RenameColumnHandler` 名字门删除（SUPPORTED_DIALECTS/checkDialectSupported/requireDialectSupported），方言语义改由 xlib 层表达（mysql/mariadb/postgresql/oracle/h2/duckdb 六覆盖 + mysql5.7 显式类型化不支持阻断继承）；响亮失败统一 `RenderSupport.dialectUnsupported`。独立 closure audit 判 APPROVED-with-corrections（无代码返工项）。

Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: wi16-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi16-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无代码返工项）；四个 Phase 全部 live 复验 PASS。
  - live 实跑（mvnw -am 文档化回退，EXIT=0）：migration 全模块 **1438/1438**（含 RenderWiring 6、Boundary 7、Consistency 2、RenameColumnExecutor 7、Phase4NegativeMatrix 24、DryRun 25、SqlPreview 20、两进程/租约类）；nop-dao/nop-orm 方言面全绿。
  - roadmap 三出口逐条 PASS：双口径（grep 0 + gate test 7/7 零新增 findings）；能力一致性 15 生产方言枚举 + 正负例（true 侧 6 方言类型化失败 / false 侧渲染 / 无覆盖 5 方言 xlib 层响亮失败，计数下限断言）；xdef 经 `nop-dao-precompile` 幂等重生成（+28 行 accessor）。
  - 9 条锚点全 PASS（DdlSyntax 删除与断言迁移、能力位与取值矩阵含 mysql5.7 继承、_gen 幂等、RenameColumn 名字门删除与六覆盖 + mysql5.7 显式关断、响亮失败统一含 cause 保留、DEBT 桶清零与 assertCoverage 同步、一致性测试、install 刷新流程、无静默降级）。
  - Anti-Hollow PASS（pre-check 真读 accessor、xlib 真抛类型化错误、翻译链真携带 cause；scan 双模块 0 findings）。
  - Deferred/watch 诚实性 PASS（db2/dm/es/tdengine 未实测保守 false，翻转归 WI17；T1/T3/CI 归 WI17、加固归 WI22）。
  - 三脚本：check-plan-checklist --strict 0；hollow 双模块 0；check-doc-links --strict 0（18 warnings 为 2678 引用已删 DdlSyntax 锚点的并发遗留 + 2676/2677 计划遗留，0 errors）。
  - cosmetic 注记：计划 D4/Baseline 叙述「MySQL 族 CHANGE COLUMN」与 live mysql/mariadb 覆盖的 `RENAME COLUMN`（MySQL≥8.0 语法）不符——live 以 owner doc 03 与金色断言为准；计划文本残留不阻塞。

Follow-up:

- db2/dm/es/tdengine 的 alterColumnRequiresFullDefinition 真库翻转：WI17（G-9 纪律）。
- T1/T3/CI 多库矩阵：WI17；加固：WI22。
- （cosmetic）计划文本 CHANGE COLUMN 叙述残留：WI21 文档收口顺手清理。
