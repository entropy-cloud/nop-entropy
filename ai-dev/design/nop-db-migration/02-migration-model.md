# nop-db-migration 迁移模型

**范围**：`migration.xdef` 的 v2 契约、迁移文件发现、变更分类、EQL 一等公民、SQL 逃生舱、语义校验和、可逆性契约、前置条件
**状态**：active（目标架构）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。
> 架构上下文见 [01-architecture-baseline.md](01-architecture-baseline.md)。

---

## 一、设计结论

1. 迁移文件是**普通 XDSL 模型**，由 `migration.xdef` 定义；XML / JSON / YAML 由 XDSL 解析器统一支持，Delta 覆盖由资源存储完成。
2. 变更类型是**平台语义**，不是 SQL 片段：表、列、约束、索引、视图、序列、数据与 EQL。结构类变更不含任何 SQL 文本。
3. **EQL 是一等公民**：视图定义、数据变更谓词、集合式 DML 和只读检查都用 EQL；EQL 能表达的不写 SQL。
4. **SQL 只是逃生舱**：默认禁止；允许时必须有理由、必须被账本标记、默认不可逆。
5. 校验和是**语义校验和**（规范化模型），不是文件字节哈希；算法带版本，可以按旧版本重算。
6. 每个变更类型必须声明**可逆性**与**重放分类**；模型不提供“以后再想”的默认。
7. 未知类型、未知前置条件、方言不支持、方言过滤外的变更一律**响亮失败**。

## 二、迁移文件与发现

### 2.1 命名与身份

| 类型 | 文件名 | 身份 |
|---|---|---|
| 版本化 | `V<version>__<description>.<suffix>` | `version` |
| 可重复 | `R__<description>.<suffix>` | `description`（稳定 id） |

- 文件名是身份来源；模型内若声明 `version`/`description`，必须与文件名一致，冲突即失败。
- 版本按数值段比较（`1.2.10 > 1.2.9`），可重复迁移排在全部版本化迁移之后，按描述排序。
- 同一版本出现两次（跨目录、跨模块、Delta 后）即失败，报出两个来源路径。
- `suffix` 白名单缺省为 `.migration.xml`、`.migration.json`、`.migration.yaml`、`.migration.yml`；解析层是 XDSL，新增格式只需扩白名单。

### 2.2 发现

- 从 `nop.db.migration.locations` 列出的 VFS 路径**递归**发现。
- Delta 覆盖不是扫描器特性：同一逻辑路径在更高优先级资源层的内容由 `DeltaResourceStore` 自动生效；迁移内容变化会自然反映到校验和。
- 多模块应用各自拥有 VFS 路径，在配置中汇总；不提供 `include`/`includeAll`（路径安全与顺序歧义不值得）。
- 迁移文件的信任边界是部署者：迁移是代码，只能来自受信来源。

## 三、迁移头模型

| 属性 | 语义 |
|---|---|
| `version` / `description` | 身份（来自文件名） |
| `author` | 审计信息，不参与校验和 |
| `runOn` | `ON_CHANGE`（缺省：未应用或校验和变化时执行） / `NEVER`（跳过） / `ALWAYS`（每次执行；仅当全部变更为可重放或可重复迁移时允许） |
| `failOnError` | 失败时是否继续执行**后续迁移**；不影响失败迁移自身的记录 |
| `ignore` | 从解析集合排除；`info` 显示 `IGNORED`，不写账本 |
| `contexts` / `labels` | 运行时选择表达式（同一文法，见 §九） |
| `properties` | 文件内属性，用于显式替换；替换后参与校验和 |
| `preconditions` | 见 §八 |
| `changeset` | 有序变更列表 |
| `rollback` | 可选的显式逆变更；缺省由变更类型的逆契约生成 |

`type` 不再是用户属性：由文件名前缀推导为 `VERSIONED` 或 `REPEATABLE`。

## 四、变更分类

每个变更必须带稳定 `id`（同一迁移内唯一，回滚、检查点、账本都以它为准）。变更分为四族：

### 4.1 结构变更（方言中立）

| 族 | 变更 | 关键语义 |
|---|---|---|
| 表 | `createTable` / `dropTable` / `renameTable` | 列定义用 `std-sql-type`、size、decimalDigits、nullable、primaryKey、autoIncrement；表级 PK/UK/FK/comment |
| 列 | `addColumn` / `dropColumn` / `alterColumn` / `renameColumn` | `alterColumn` 表达类型、长度、可空、缺省值、注释、改名 |
| 约束 | `addUniqueKey` / `dropUniqueKey` / `addForeignKey` / `dropForeignKey` | 引用关系用逻辑表名/列名 |
| 索引 | `createIndex` / `dropIndex` | 唯一性、列顺序、可选方法（方法属方言能力，不支持即失败） |
| 视图 | `createView` / `dropView` | 视图体是 EQL SELECT，不是 SQL 字符串 |
| 序列 | `createSequence` / `dropSequence` | 经 `IDialect` 的序列方法渲染 |
| 过滤 | `dbTypeFilter` | 包装器仅允许包住 `sql` / `customChange`；不得用于语义变更（语义变更应查方言能力位）；`sqlFile` 自带同名过滤属性 |

结构变更的属性只允许逻辑名、`StdSqlType` 与平台语义值；不允许出现原始 SQL 片段、方言函数名或带引号的物理名。

### 4.2 数据变更（EQL 优先）

| 变更 | 语义 |
|---|---|
| `insert` | 实体名 + 属性名到类型化值的映射；值类型为 string / numeric / boolean / date-time |
| `update` | 同样的赋值映射 + EQL 谓词 |
| `delete` | 实体名 + EQL 谓词 |
| `eql` | 一条完整 EQL DML（`insert` / `upsert` / `update` / `delete`）；拒绝 `select` 与 DDL |

- 数据变更用 ORM 实体与属性名表达，不写物理表名/列名；由 ORM 模型解析为物理对象。
- `update` / `delete` 的谓词是 EQL 布尔表达式，由 EQL 编译器编译为目标方言 SQL，参数经 `SQL` 对象绑定。
- `eql` 经 `IOrmTemplate` / `IOrmSession` 执行；没有 ORM 运行时的入口在计划阶段即拒绝该变更（类型化错误），不得退回裸 SQL。
- 每条 `eql` 恰好一条 DML 语句，且不得是 `COMMIT` / `ROLLBACK` 等事务控制语句；计划阶段解析后即拒绝（事务边界只属于引擎）。
- 计划器按变更序列维护逻辑 schema 投影：EQL 只能引用在该变更位置已经存在、且在最终 ORM 模型中可解析的实体/列。需要读写将被删除的列时，使用迁移内声明的临时 ORM 片段（Delta）或拆成独立迁移；越界引用在计划阶段失败，不带着错误模型执行。
- 大批量数据搬运不是本引擎的目标（见 00-vision §四）；单条迁移内的集合式 DML 可以。

### 4.3 逃生舱

| 变更 | 契约 |
|---|---|
| `sql` | 必须给 `reason`；可给按方言的 `<dbSpecific>`；默认不可逆；账本标记 `UNSAFE_SQL` |
| `sqlFile` | 顶层变更，`path` 指向外部 SQL 脚本；默认不可逆，受同一逃生舱策略约束并标 `UNSAFE_SQL` |
| `customChange` | XPL 实现，经迁移 SDK 门面访问数据库（只暴露 `IJdbcTemplate` / `IOrmTemplate`（不可用时类型化失败）/ `ITransactionTemplate` / `IDialect` / `MigrationContext`），不得引用裸 JDBC；默认不可逆、不可重放 |

`sql` 的可用性由 `nop.db.migration.sql-escape-hatch` 控制：`forbid`（缺省）时含 `sql` 的迁移在计划阶段失败；`allow` 时仍逐条标记、计数并显示在 `info` 中。

`sql` 允许按需拆分为多条 DDL/DML，但解析后必须拒绝 `COMMIT` / `ROLLBACK` 及其他事务控制语句；它也不得包含 `SET AUTOCOMMIT` 一类连接状态语句。逃生舱不能成为绕过事务边界的通道。

`sqlFile` 的配置属性：`path`（必填）、`dbTypeFilter`（可选）、`splitStatements`（缺省 true）、`stripComments`（缺省 false）、`relativeToMigrationFile`（缺省 false）。非相对模式把 `path` 当作 VFS 资源绝对路径；相对模式以承载该迁移的源文件位置解析，两类路径都不允许越界。策略门控先于路径解析、文件存在性与方言过滤：默认 `forbid` 时即使该方言本会过滤掉也失败，空白/注释脚本和已过滤脚本同样不能绕过策略。

`sqlFile` 独立于内联 `sql` 的 `<dbSpecific>`：它把外部脚本的原始字节作为唯一来源，单次读取后先做严格 UTF-8 解码（只去除一个可选前导 BOM），再对全文做结构预检和切分。支持单/双引号、反引号/方括号标识符内的分号与双写单引号转义，以及 `--`、`/* */` 注释；引号或块注释未闭合是带行定位的类型化结构错误，不执行任何前缀。`stripComments` 只在解析后的执行单元中去注释并用空格保持行号；空脚本、仅注释/分号脚本或 `splitStatements=false` 的空白脚本均为类型化空脚本错误，不能成为成功的零操作。其余方言特有 delimiter、存储过程体内分号、`GO` 等不具备通用解析语义，不在支持范围；作者应把过程体整体作为单个不透明单元或改用 `customChange`。`splitStatements=false` 表示整份脚本作为一个不透明单元，不猜测内部语句边界。

`sqlFile` 的语义指纹由原始字节计算（`byteCount` 为原始字节数、`checksum` 为 SHA-256），`rowCount` 是该次解析得到的实际可执行单元数；被方言过滤时仍读取、校验结构并记录原始字节及零单元指纹，但不生成执行语句。证据与漂移判定始终使用这份原始字节指纹，不能使用去注释或规范化后的 SQL 文本。

### 4.4 控制

- `executeMark` 从 v2 模型删除。它既无执行器也无语义；保留会让“声明了却没发生”合法化。旧文件中的该元素在兼容模式下被响亮拒绝（附迁移指引）。
- `dbTypeFilter` 见 §4.1。

## 五、EQL 一等公民

EQL 的使用面固定为四处，全部复用 `nop-orm-eql` 的解析/编译：

1. **视图体**：`createView` 内部的 EQL SELECT。
2. **数据谓词**：`update` / `delete` 的 EQL 布尔表达式。
3. **集合式 DML**：`eql` 变更。
4. **只读检查**：前置条件 `eqlCheck` 的 EQL SELECT。

约束：

- EQL 文本是模型内容，参与校验和；参数化值经 `SQL` 对象绑定，不做字符串拼接。
- EQL 不支持 DDL（文法只有 DML）；结构变更永远走 §4.1 的语义变更 + 方言 DDL 模板，不允许把 DDL 塞进 EQL。
- EQL 的实体/属性名来自 ORM 模型；同一迁移在缺少对应 ORM 模型时于计划阶段失败。
- 每条 EQL 必须通过语句种类与数量校验：视图/检查恰好一条只读 SELECT；`eql` 恰好一条 DML；任何位置都不得出现事务控制语句。
- EQL 文本规范化（空白、大小写、注释）后参与校验和，避免格式变化造成假漂移。

## 六、语义校验和

校验和覆盖**解析、Delta 合并、属性替换之后**的语义模型：

```
checksum = H( checksumVersion,
              version,
              for each change in order:
                  change.type, canonical(change.semanticAttributes), normalizedEqlText )
```

- **算法带版本，按存储版本重算**：`checksum` 与 `checksumVersion` 分列存储。校验时按**已存版本**在注册表中查找算法重算，不是总用最新算法；算法升级不强制全库 repair。未注册的版本（包括旧 token `"1"`）是类型化错误，**不回落**到最新算法，也没有默认算法分支。
- **V2 是当前唯一自动算法**：SHA-256 over 域分隔前缀 + 规范化投影。域分隔把迁移级与变更级值域分开，并把算法版本写入前缀，未来算法不会与 V2 产生同值。
- **旧行一律 `LEGACY_UNKNOWN`**：v1 的 MD5 输入依赖 v2 模型收敛前的 JSON 序列化，**不可复现**。带旧 MD5 的行（以及缺少版本列的更旧行）只保留原值供审计：校验时告警并**跳过比较**，既不阻塞，也不触发可重复迁移重跑。旧的 V1 算法不在自动路径上，至多作为 `repair` 的显式工具。
- **包含**：版本、变更类型、语义属性（逻辑名、`StdSqlType`、size、nullable、缺省值、约束、EQL 规范化文本）。
- **排除**：`description`、`author`、`contexts`、`labels`、`ignore`、`runOn`、`failOnError`、注释。
- **规范化**：字段按契约顺序、数值规范形式、EQL 文本空白归一、标识符按逻辑名而非方言大小写。EQL token 级规范化（大小写、注释、字符串字面量）尚未实现；任何规范化变化都必须升 `checksumVersion`，不得原地改变既有版本的语义。
- 版本化迁移不匹配：阻塞。唯一出路是显式的 `repair --align-checksum`（写审计事件），没有“接受任意校验和”的配置逃生舱。
- 可重复迁移不匹配：视为内容变化，重跑。
- **单变更投影**：每个变更的校验和也写入变更账本，用于定位“是哪一条变更被改了”。单变更投影保留变更的 `id` 与 `type`——它们是变更自身的身份与操作种类（与迁移根 `type` 不同，后者由文件名推导，不属于语义内容）——排除与迁移级相同的非语义字段，对嵌套变更递归适用同一规则，EQL 文本同样空白归一。变更级前缀包含算法版本与 `change_id`，与迁移级值域域分隔。

## 七、可逆性契约

每个变更处理器必须声明以下之一：

| 级别 | 含义 | 例 |
|---|---|---|
| `EXACT` | 逆操作精确恢复结构与数据 | `renameTable` 的逆；`createIndex` 的逆 `dropIndex` |
| `CONDITIONAL` | 捕获 before-image 后精确，否则只能恢复结构 | `dropColumn`、`alterColumn`、`dropIndex`、`update`、`delete` |
| `LOSSY` | 能恢复结构，不能恢复数据 | `addColumn` 的逆 `dropColumn`；`createTable` 的逆 `dropTable` |
| `IMPOSSIBLE` | 无逆操作 | `sql`、`customChange`、无逆声明的 `eql` |

规则：

- `CONDITIONAL` 变更在 `capture-before-image` 策略允许时，执行前读取受影响对象并写入变更账本；有上限（行数与字节数）和敏感数据提示。可用的读取来源是唯一且分级的：
  - 数据行：`IOrmTemplate` 的实体查询（按主键/唯一键）。
  - 列类型：`IJdbcTemplate.getTableMeta` 返回的 `IDataSetMeta` / `IDataFieldMeta` 目前只给出字段名与 `StdSqlType`（含 `StdDataType`、是否计算列）；**nullable、precision/scale、default、comment、主键标记不在该接口中**。
  - 列细节与索引/视图/外键定义：只有注入 `ISchemaMetaProvider` SPI（由 dbtool/CLI 层实现）或扩展 nop-dao 元数据契约时才可获得。
  - 没有可用来源时，该逆操作不是 `CONDITIONAL`，而是 `IMPOSSIBLE`，并要求显式 `<rollback>`。
- `ISchemaMetaProvider` 只服务于显式操作（`rollback`、`repair --compensate`、诊断）；**自动失败补偿只使用 apply 时已捕获的 before-image**。未在 apply 时捕获的元数据不能成为自动补偿的依据。
- 逆注册表是 handler 表的逆生成视图：每个 handler 要么声明 `IMPOSSIBLE`，要么提供逆生成契约；不存在第二张类型→逆映射表。
- 显式 `<rollback>` 块优先于生成的逆操作，并且整块使用：存在显式块时不再从注册表回退，块内变更数与正向 changeset 不一致是类型化拒绝（唯一例外：导入的 v1 history 行没有正向 change 行，此时只允许显式块）。`rollback/impossible=true` 永远拒绝，即使声明了显式块或允许破坏性操作。
- `LOSSY` 与 `IMPOSSIBLE` 在 `plan` 中显示；`LOSSY` 逆操作需要 `allow-destructive-rollback`。handler 声明 `IMPOSSIBLE` 时没有自动逆操作，配对位置的显式 `<rollback>` 是唯一来源，且同样需要 `allow-destructive-rollback`；没有显式逆操作时直接拒绝。
- 逆操作本身也是变更模型，走同一渲染器、同一执行器、同一账本；不做字符串反转。数据变更（`insert` / `update` / `delete`）的行级逆由内部逆变更模型承载：它不出现在 `migration.xdf`，用户不能声明，其 SQL 文本只含占位符、值全部按列顺序参数绑定。

**before-image 的内容模型与消费边界**：

- 图像是**版本化自描述文档**（`formatVersion` + 身份 + 分节），只存逻辑名与类型化值，不存渲染后的 SQL，因此可对任意目标方言重新渲染。结构分节逐方面给出 `CAPTURED(value)` 或 `UNAVAILABLE(reason, requiredSource)`，不允许静默缺失；数据分节给出实体/表名、列清单（逻辑名 + `StdSqlType`）、稳定顺序的行、行数、行标识（主键）与每行类型化值。
- **头部与内容分离**：`status`（`CAPTURED` / `NOT_CAPTURED` / `UNREADABLE`）、已捕获方面与 `reason` 是变更行上的小列，是唯一事实源；只有图像内容是大 CLOB。可补偿性判定只读头部，标准账本读路径永不投影内容列；内容只由逆生成器在同一次调用内通过内部 seam 读取，不返回给补偿器、日志、错误消息或指标。
- **捕获时机**：正向 apply 中，变更的 `RUNNING` 意图行写入、守卫判定为未满足之后，执行语句之前；守卫已满足（`ALREADY_SATISFIED`）不捕获。捕获结果写回同一变更行（按主键 + `RUNNING` 条件更新，不改变状态）。
- **捕获策略**三值：`never`；`destructive`（缺省，声明了 before-image 需求且可逆性为 `CONDITIONAL` / `LOSSY` / `IMPOSSIBLE` 时捕获）；`always`（只要声明了需求就捕获，含 `EXACT`）。未知值是类型化配置错误，不回落缺省。策略只在捕获时生效：provider 只按账本内容回答三值结果，绝不用当前策略重新解释已存图像。
- **上限**：每变更有行数与字节数上限（缺省 10000 行 / 1 MiB），查询以 `max-rows + 1` 探测溢出，绝不无界加载或截断保存；超限写 `NOT_CAPTURED` 并写明触发的上限。内容超过已知方言容量时同样 `NOT_CAPTURED`；若数据库仍以 data-too-long 类错误拒绝，按 nop-dao 的类型化错误码映射为 `NOT_CAPTURED`，**不得让 apply 失败**。其余账本写失败才中止并保留 `RUNNING`。
- **最小列投影**：`update` 捕获被更新列 + 主键；`delete` 捕获整行；`dropColumn` 捕获被删列 + 主键（仅审计，逆仍 `IMPOSSIBLE`）；`insert` 捕获主键（生成键不可得时拒绝）。未选列不出现在图像中。
- **读取语义**：旧账本行缺列（头部与内容为 null）→ `NOT_CAPTURED`（legacy 原因）；只有未知 `formatVersion` 或内容损坏 → `UNREADABLE`，不做 best-effort 解析。
- 捕获与逆生成只经 `IOrmTemplate` / `IOrmSession` 的实体查询与 `IJdbcTemplate.getTableMeta` 的 `IDataSetMeta`；ORM 运行时缺失、实体映射缺失或 legacy SQL 谓词都是类型化 `NOT_CAPTURED` 原因。

`repair --compensate` 与 `rollback` 命令使用同一规则：handler 声明 `IMPOSSIBLE` 的变更，只有在配对位置存在显式 `<rollback>` 条目且 `allow-destructive-rollback` 生效时，才允许执行该显式逆操作。理由：显式 `<rollback>` 是用户声明的逆操作，`IMPOSSIBLE` 只说明 handler 无法自动证明逆操作无损，破坏性由显式策略授权；`rollback/impossible=true` 永远拒绝。

## 八、前置条件

- 模型：可嵌套的 `and` / `or` / `not`，叶子为类型化条件；`<preconditions>` 始终是 List，不引入 wrapper 对象。
- 每个节点有必填 `id`（同一棵前置条件树内全局唯一）与可选 `onFail`；容器可给缺省值。
- `and` / `or` 至少 2 个子条件，`not` 恰好 1 个；空容器是类型化错误。块级 `onFail` 合成根 `and` 豁免 2 子条件下限（单子合法），零子条件仍是模型错误。
- 块级 `onFail` 写在 `<preconditions>` 上，由扫描器在 raw XNode 阶段合成为一棵根 `and`（保留 id `__preconditions_root__`，用户声明同名 id 是错误）；没有块级 `onFail` 时不合成。
- 有效 `onFail`：节点自身声明 > 最近祖先容器（含合成根）的缺省 > `HALT`。`null` 在运行期解析为 `HALT`，模型层不写缺省。容器值只作后代缺省，不覆盖后代显式值。
- 布尔语义与 `onFail` 无关：`and` 全部满足、`or` 任一满足、`not` 否定唯一子条件；`expect` 在叶子先取反。求值不短路，以收集全部确定性失败。
- 根不满足时，动作取所有“对根不满足有贡献”的失败节点的有效 `onFail` 中严重度最高者；严重度全序 `HALT > MARK_RAN > WARN > CONTINUE`。求值异常（元数据不可用、未知类型、ORM 缺失、EQL 编译失败等）永远响亮失败，不经过 `onFail`。
- 求值在每次迁移 attempt 只发生一次：账本 seed 行之后、分配 attempt 之前。`HALT` 是命令级停止，不受 `failOnError` / fail-fast 影响：新执行保持 `PENDING`（不写 `FAILED`、不分配 attempt），续跑的 `RUNNING` 行写 `DIRTY`。`CONTINUE` / `WARN` 继续执行 changeset，并在命令结果中留下结构化诊断（分别为 `INFO` / `WARN`，含前置 id、type、message）；`MARK_RAN` 不执行 changeset，写 `MARKED_RAN` 历史行。
- 分派按单一类型表派生的 type token（沿模型类超类链查找），不按生成类名。未注册的 type 永远是类型化错误，绝不跳过；checker 的模型类型不匹配、空 XPL 表达式也是类型化错误；checker 抛出的异常不经过 `onFail`。
- `customCondition` 的 XPL 作用域：`context` 是只读 getter 视图（setter 失败），`jdbcTemplate` 是默认拒绝的只读查询门面（只允许 `executeQuery`、`exists*`、`getTableMeta`、`getDialectForQuerySpace`），另有 `dialect` 与 `change`（当前前置条件节点）。
- 内置叶子：`tableExists`、`columnExists`、`indexExists`、`foreignKeyExists`、`viewExists`、`sequenceExists`、`tableIsEmpty`、`rowCount`、`eqlCheck`、`dbms`、`changeSetApplied`、`customCondition`（XPL）。
- `expect` 保留枚举 `EXISTS` / `NOT_EXISTS`，统一表达正反；扫描器把历史拼写 `exists` / `notExists` 归一，缺省（null）由求值器解释为 `EXISTS`。`not` 是结构性否定，两者可组合。
- `MARK_RAN` 写一条 `MARKED_RAN` 历史行，之后视为已应用；它不是“成功执行”。
- 未知条件类型：永远响亮失败，没有 `strict=false` 的例外。
- 未知元素与未知枚举值由 xdef 解析期拒绝；未知属性按平台 XDSL 语义进入模型的 ext props，前置条件求值不消费它们。新增属性一律不写 xdef 缺省值。
- 求值只经 `IJdbcTemplate.exists*`（元数据）、`IOrmTemplate`（EQL）或 XPL；不手写 `INFORMATION_SCHEMA` 查询。
- `eqlCheck` 只接受一条只读 EQL SELECT，且只经 `IOrmTemplate` / `IOrmSession` 执行：没有 ORM 运行时是类型化失败（`ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`），绝不退回裸 SQL；实体/列的解析在计划阶段完成，解析失败是类型化错误而不是 false；本版本不支持运行期参数。SELECT 返回至少一行即成立，零行不成立，`expect=notExists` 取反；聚合查询（如 `count(*)`）恒返回一行，需要按值判断时应写成返回零行的谓词。方言/真库行为由多库矩阵覆盖。
- `tableIsEmpty` / `rowCount` 的计数查询经 `IJdbcTemplate` 执行 ANSI `SELECT COUNT(*)`：表名、模式名先按严格普通标识符校验，再由 `IDialect` 归一/转义后拼入，不作为可绑定参数，不查 `INFORMATION_SCHEMA`，不按方言分支；表不存在等查询失败是类型化错误，不返回计数 0。`tableIsEmpty` 以计数为 0 成立，`rowCount` 以 `min <= count <= max` 成立（`min > max` 是类型化错误），`expect` 对同一结果取反。
- `dbms` 把当前方言名经 `DbTypeNames` 归一后与声明的数据库族集合比较（`sqlserver` 与 `mssql` 同族）；集合是开放的，未命中是普通 false，不是错误。它是用户选择器，不是渲染分支，也不查方言能力位。
- `changeSetApplied` 经命令的只读 history 视图判定 applied（`SUCCEEDED` 或 `MARKED_RAN`）：不存在为 false，未知账本状态是类型化错误，绝不当作未应用；checker 不接触账本实体，也不额外查询 JDBC。

## 九、context / label / runOn

- `contexts` 与 `labels` 使用同一表达式文法：逗号是 OR，`and` / `or` / `!` 可组合；运行时分别提供 context 集合与 label 集合。
- 表达式为空 = 匹配。
- `runOn` 的语义在 §三；`ALWAYS` 与不可重放变更组合时在计划阶段失败。
- 过滤只决定“是否进入计划”，不改变账本状态；被过滤的迁移在 `info` 中显示 `IGNORED`。

## 十、兼容既有迁移资产

v2 读取器支持一个显式的 `legacy` 兼容档（按 location 配置，不在文件内自声明）：

| 旧形态 | legacy 行为 | strict 行为 |
|---|---|---|
| 用户声明 `type` | 忽略并与文件名推导值比对，冲突则失败 | 同左 |
| `<where>` 中的 SQL 文本 | 尝试按 EQL 解析；失败则作为 `UNSAFE_SQL` 谓词执行，并标记不可逆 | 拒绝，要求改为 EQL |
| `<selectSql>` 视图体 | 作为 `UNSAFE_SQL` 视图体渲染 | 拒绝，要求改为 EQL |
| `<sql>` | 受 `sql-escape-hatch` 控制 | 同左 |
| `<custom>` 元素名 | 接受为 `customChange` 别名 | 拒绝 |
| `executeMark` | 响亮拒绝并给出迁移指引 | 同左 |

兼容档是**按配置显式启用**的过渡能力，不是默认行为；strict 是缺省。是否提供自动改写工具由 roadmap 的门裁决。

## 十一、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 继续用文件字节哈希做校验和 | 格式化、注释、换行变化会造成假漂移；语义哈希才能表达“内容变了没有” |
| 用 SQL 字符串承载视图体和 where | 无法方言中立、无法校验、无法逆向；应使用 EQL |
| 让 `type` 由用户声明 | 与文件名双源；派生即可 |
| 保留 `executeMark` 占位 | 声明了却不发生，正好是 A7 要消灭的静默 |
| 用 `dbTypeFilter` 包住语义变更 | 会把“方言能力”退化成用户手写的数据库名分支；语义变更必须查能力位 |
| 自动把旧文件改写成新格式 | 模型语义（where SQL、视图 SQL）无法无损自动转换；先显式兼容，再按门决定是否提供工具 |
| 每迁移一个 checksum、无变更级 checksum | 无法定位被改的具体变更；变更级校验和是诊断的最小单位 |
