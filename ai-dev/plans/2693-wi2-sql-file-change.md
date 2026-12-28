# 2693 WI2 — `<sqlFile>` 外部 SQL 文件变更（nop-db-migration v3）

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-db-migration-v3-roadmap.md` WI2 + WI1 plan 2692 的解析/指纹/路径/证据基线
> Related: 2692 WI1；路线图 F1/F13/F17/F18

## Purpose

交付 `<sqlFile>`：在迁移资源空间里引用 SQL 文件，复用 inline `<sql>` 的一条解析/执行路径，做到全文结构预检、真实的 `stripComments`、方言过滤、位置可预览、原始字节指纹 exactly-once 登记及不误报的 DIRTY 失败归属。完成后关闭 WI2 并把 MA（WI1+WI2）收口。

## Current Baseline

1. WI1 `<loadData>` 已交付（plan 2692，commit `43705cac5a`；147 类/1609 tests 全绿）。`MigrationResourceResolver`、`MigrationFileFingerprint`、`MigrationSourceEvidence`（`beforeImage` CLOB 内 `sourceFingerprint`，零 schema 扩展）、`ISourceFingerprintProvider` 与 `MigrationValidator` 的已应用版本漂移检查已落地；当前只有 `LoadDataHandler` 实现该 provider。
2. 公开注册 change 类型 20 个（`ChangeTypes.ALL`）；`MigrationStatementKind` 五个：DDL/EQL/DML/ESCAPE_HATCH/LOAD_DATA。working tree 的 `sqlFile`/`batchJob` xdef+生成模型是未提交、未注册、未验证的脚手架，不是交付；其中 `<dbTypeFilter>` 下还误加了 sqlFile/batchJob refs，而 `MigrationFileScanner`/`DbTypeFilterHandler` 只允许 sql/customChange。
3. inline `<sql>` 渲染为一个 `EscapeHatchStatement`（保留整个 payload，preview 不拆）。执行走 `executeMultiSql` → `SqlHelper.splitSql`；该 splitter 能跳过单/双引号、`--` 行注释、`/* */` 块注释内分号，但不理解 backtick/bracket 标识符，也不报未闭合结构。`splitStatements=false` 时不拆。`stripComments` 无任何消费者。
4. H2 `supportDdlTransaction=false` 时每条语句自动提交，单元没有可回滚的外层事务；forced `supportDdlTransaction=true` 的迁移单元有外层事务。`FailureDisposition` 目前只在 `executedPrefix==0` 时识别 `ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE`；前序 change 成功后再发生 SQL 已提交前缀会被当作可补偿前缀，可能误落非 DIRTY。`MigrationStatementExecutor` 对未提交/不确定的单条执行没有“结果未知”分类。
5. `MigrationEvent` 四个可选 Long 数值槽 `sourceBytes/dataRows/processedRows/insertedRows` 已有，WI1 的终态/deferred 发布机制已存在；“不适用为 null，不造 0”。

## Goals

1. 新增并注册 `<sqlFile>`（公开 change 类型 20→21）：`path/splitStatements/stripComments/dbTypeFilter`，`relativeToMigrationFile` 沿 WI1。SQL 文件必须位于 VFS 迁移资源空间；路径/根校验复用 WI1。
2. **唯一共享解析/执行语义**：inline `<sql>` 与 `<sqlFile>` 共用同一 SQL 文本结构预检、注释剥离、语句切分与顺序执行路径。inline 仍只有单一 `ESCAPE_HATCH` 预览项；SQL 文件每条语句成为一个 `SQL_FILE` IR/预览项。
3. **全文结构预检先于第一条执行**：结构扫描覆盖单/双引号、backtick、方括号标识符、`--` 行注释、`/* */` 块注释（非嵌套、无反斜杠转义）；未闭合的任一结构是类型化失败，定位文件+1-based 行，零语句执行。数据库语法/约束错误仍由执行阶段报。普通多语句 SQL 是主正例。
4. `stripComments` 有真实消费者：仅剥引号外的注释；替换为空格并保留换行，使偏移与行号不变；对 inline 与 sqlFile 都生效。inline 在 `stripComments=true` 时 preview 展示与执行相同的剥离后文本；默认 false 时 preview 保持旧 raw payload 字节不变。
5. `splitStatements=false` 是“整份文本一个执行单元”，不是存储过程解析支持。**无条件非目标**：BEGIN/END 嵌套、自定义 delimiter、函数体解析、dollar-quote、`#` 注释、反斜杠转义；不以任何 fixture 声称“支持/反超”，只提供 `splitStatements=false`/`<script>` 替代。
6. `dbTypeFilter` 空（属性缺省或生成模型空集合）＝所有方言；非空时按 trim + `DbTypeNames.normalizeDbType` 归一化后精确匹配（`sqlserver` 等价 `mssql`），不匹配则 `dialectFiltered`、零 SQL 执行但文件路径/读取/结构/指纹仍验证并登记。任何非空但 trim 后为空的集合元素是类型化配置错误。
7. 复用 WI1 的原始字节 SHA-256 + byteCount + rowCount 指纹、`sourcePrefix` 的 `beforeImage` 证据与漂移检查。sqlFile 的 `rowCount` 是解析后的可执行语句数（`split=false` 为 1）；只记结构字段/资源路径，不写 SQL/数据值。文件按**严格 UTF-8** 解码，最多吃掉一个开头 BOM（BOM 仍在原始指纹内）；从 render 实际读到的同一份字节生成指纹与 IR，执行/证据不在执行后重读。账本 schema 零扩展。
8. 预览：每个 `SQL_FILE` 项给出生效 SQL、`resourcePath`、1-based 语句行与 `sourceLocation`（迁移 XML 引用位置 + SQL 文件路径 + 行）；文本 plan 有确定前缀。dry-run 渲染/校验零 SQL 执行、零账本写入。
9. 不误报失败归属：无外层事务时，多条语句已成功 k≥1 后失败、或单条执行结果未知（连接/提交确认丢失，无法证明无效果）必须归类 `ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE` 并让 history=DIRTY（即使前面已有成功的 change，也**不做**自动补偿）。只有同时具备已实测的方言保证、非不透明单元、此前零成功且异常链中**所有** SQLException 状态一致落在数据库证明拒绝的类别 21/22/23/42 时，才保持干净 FAILED：本 WI 仅把 **H2 的 split=true 单命令**列入安全集合（H2 要求顶层命令间有分号，splitter 消耗顶层分号，单元不可能再含第二条命令）。`split=false` 的整份不透明文本以及所有其他方言（含允许无分号相邻语句的 **mssql/sqlserver**，以及未知/null 方言）的 `executeUpdate` 执行期失败，即使报告 23/22、此前零成功，也一律按结果未知/DIRTY（外层事务整体回滚的既有情况除外）。已有外层事务时由外层整体回滚为干净 FAILED。inline 多语句/sqlFile/不透明单元同一规则，修复既有“已提交前缀却记录干净 FAILED”的缺口。
10. 终态度量严格按语义：sqlFile 只在读到源字节后填 `sourceBytes`（即使随后解析失败或方言过滤也如实反映已读字节），`dataRows/processedRows/insertedRows` 对 sqlFile 与 inline 恒为 null（SQL 文本中的语句数不是数据行，不塞入 row 槽）；`insertedRows` 永不伪造；读取失败前 sourceBytes 为 null。DDL 事务单元带 metrics 的成功事件仍延迟到外层提交后。
11. 完成注册/合同/预览矩阵与计数（21 类型、6 statement kind）、风险标志、错误/测试/文档/roadmap/MA 与独立 closure audit。`dbTypeFilter` 的 xdef 脚手架 refs 必须清理为与 scanner/handler 白名单一致；不为本 WI 交付 batchJob。

## Non-Goals

- 不实现存储过程/函数体解析、`BEGIN ... END` 嵌套、自定义 delimiter、dollar-quote、`#` 注释或反斜杠转义；`splitStatements=false` 只是不切分的不透明执行单元，不登记支持。
- 不新增 SQL 语法/语义校验器，不把数据库语法错误提前到解析阶段；只做上述词法结构预检/注释剥离。
- 不新增账本列/表/事件类型/自由 map 进度事件；不把 SQL 文本或数据值写进事件、错误 detail 与日志。
- 不改 `SqlHelper` 的公共实现/默认行为（已有 `SqlHelper.splitSql` 仍是唯一分号切分器）；不改 WI1 loadData 的正常行为；不改既有嵌套 `<dbTypeFilter>` 只支持 sql/customChange 的范围。
- 不新增 charset 属性；UTF-8 严格解码唯一。不做文件级事务包裹或改变 DDL 事务能力判定。

## Scope

### In Scope

- `migration.xdef` 的 sqlFile 定义/顶层引用与其生成模型；清理 dbTypeFilter 下误加的 sqlFile/batchJob refs；不提交 batchJob。
- `nop-db-migration` main：共享 SQL 脚本解析/分词结构检查、`SQL_FILE` statement/preview、SqlFile handler/provider、executor/validator/renderer、错误与部分/未知结果分类、`FailureDisposition`、contracts/scanner/registry/risk/meter、metrics 与 preview。
- tests 与 `_vfs` fixture（含全矩阵/计数、preview JSON、inline 回归、路径/漂移/部分失败/不确定结果、BOM/非法 UTF-8、backtick/bracket）。
- owner doc `docs-for-ai/03-modules/nop-db-migration.md`；design 02/03/04；daily log；WI2 analysis；roadmap WI2 与 MA 状态。

### Out Of Scope

- 真实 MySQL/PostgreSQL SQL Server 执行矩阵（WI5/既有 real-DB 流程；WI2 测试用 H2 + 方言判定单测/forced DDL 事务能力）。
- WI3 `<batchJob>` 与 WI4/WI6 的任何实现；不把未提交的 WI3 脚手架当作本计划范围。

## Decisions

- **D1（共享解析入口与载体）**：引擎内新增唯一 SQL 脚本解析入口，输出不可变结果：`effectiveText`（按需剥离注释后的同长文本）和有序单元（生效 SQL 文本、1-based 起始行、偏移、是否不透明整段）。先做全文词法结构检查（覆盖 `'`、`"`、backtick、方括号，双写转义；`--` 到换行；`/* */` 非嵌套），任何未闭合结构在任何切分/执行前失败。切分仍只调用既有 `SqlHelper.splitSqlText`：把 backtick/方括号区域在**同长假文本**中除换行外的字符替换为非空白惰性占位 `x`（保留换行）后交给 `SqlHelper`；不得替换为空格，否则仅含引号标识符的单元会被 SqlHelper 当成空白并在同一分号上重扫（closure audit 复现）。`SqlHelper` 只返回各 part 的文本、不返回起止 offset，因此按以下**偏移恢复合同**取回范围：按返回顺序遍历每个非空 `part.getText()`，在假文本中用单调递增的 `cursor` 做精确 `indexOf`（从 cursor 起找其后第一次出现），要求找到且该位置的等长子串与 `part.getText()` 完全相同，再令 `cursor=found+length`；若找不到/不匹配/长度不等，立即内部失败（不猜 offset、不 fallback 到第二 splitter、不静默丢弃）。该 `[found, found+length)` 同坐标切片 `effectiveText` 得原始生效 SQL（假文本与 effectiveText 等长同换行；backtick/bracket 内分号只存在于假文本占位符区，故不会改变切分）。跳过被 `SqlHelper` 丢弃的空白 part 不影响后续单调定位；comment-only part 仍需经首 token 判定后丢弃；重复语句文本由单调 cursor 保持顺序。随后在 effectiveText 该范围内找首有效 token 定行/空判定。不复制/不新增第二个分号 splitter。inline handler 在 render 时解析并把解析结果+`stripComments` 选项带入 `EscapeHatchStatement`；validator 与 executor 消费同一解析结果（直接构造的旧 API 只能经同一入口回退解析）。sqlFile 渲染产出预解析的 `SQL_FILE` IR，执行不再重解析。`splitStatements=false` 时 parser 不调用 splitter，整份 `effectiveText` 是唯一标记为**不透明**的单元（只有空白/注释/分号则零单元）。
- **D2（类型化错误、位置与零前缀）**：新增 `ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED`（参数 change id、filePath、line、detail；inline 的 filePath 固定为 `inline`）；line 是未闭合结构起始分隔符的 1-based 行（其他畸形为 1），detail 只描述结构类型（如 unclosed single quote/block comment），不含 SQL 文本。新增 `ERR_DB_MIGRATION_SQL_FILE_EMPTY`：在所选 split 模式下、剥离注释后没有任何可执行单元（含纯空白、纯注释、仅分号 `;;;`、`split=false` 的纯分号）都是此错误。新增 `ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG`（空/空白 dbTypeFilter 元素等）与 `ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE`。inline 零有效单元用 MALFORMED（detail=no executable SQL statement）。路径/缺失/读取分别沿用既有 `SOURCE_FILE_PATH_INVALID/NOT_FOUND/READ_FAILED`；非法 UTF-8 用 READ_FAILED 的 detail 标明。结构失败必须发生在任何 `executeUpdate` 与成功 ledger 行之前。
- **D3（stripComments 精确效果与 inline preview）**：`stripComments=true` 时只把引号/backtick/bracket 外的 `--`（到 LF/CRLF 的换行前）与 `/* */` 内逐字符换成空格，换行原样保留；不剥引号/backtick/bracket 内文本，不改变总长度/行号。`stripComments=false` 保留注释文本但仍做结构预检。切分与执行使用 `effectiveText`；空/注释-only 切片丢弃。inline 的 ESCAPE_HATCH preview/JSON key set 保持既有五项 `source/sql/multiStatement/unsafe/sourceLocation` 不变：`stripComments=false` 的 `sql` 是旧 raw payload；`stripComments=true` 的 `sql` 是 `effectiveText`（与执行器消费的相同），仍是一项 ESCAPE_HATCH、不把 inline 多语句拆成多个 preview 项。validator/executor 与 preview 都使用 render 得到的同一解析结果，因此 no stale preview/分歧。
- **D4（split=false 的无条件非目标）**：`splitStatements=false` 只是把整份文本作为一个执行单元交给现有 JDBC 单语句执行入口；不识别/不承诺 BEGIN-END、函数体、dollar-quote 或自定义 delimiter。文本仍过 D1 的结构检查与可选 D3 剥离，空的判定按 D2；内部剩余分号不在这里被解释为分隔符。没有真实存储过程 fixture 不是“待补证据”的未决项，而是明确 out of scope；替代是 `splitStatements=false`（不透明单执行单元）或既有 `<script>`。文档只写此边界，禁止写“支持 stored procedure/function”。
- **D5（校验/策略/方言/过滤的顺序）**：`validate` 检查必填 path、路径语法、dbTypeFilter 空元素等；**始终先过既有 `requireEscapeHatchAllowed`**（默认 `sql-escape-hatch=forbid`），再读取/判断方言。即使当前方言被 `dbTypeFilter` 排除，forbid 也必须拒绝（过滤不能成为绕过门控的路径）。允许时 render 解析安全路径、要求资源存在/是文件、读取并整份解析；随后若 `dbTypeFilter` 非空且不匹配当前规范化方言名，返回既有 `dialectFiltered`（零语句、无执行）。所以允许门控下，被过滤文件仍会做路径/存在/读取/UTF-8/结构/指纹验证；缺失/畸形即使被过滤也失败。缺省/空串/空集合都表示全部方言（生成模型不保留“是否显式给空串”的 presence，不造歧义断言）；集合中任何 trim 后为空白的元素是 INVALID_CONFIG；非空元素先 trim 再按 `DbTypeNames.normalizeDbType` 归一化、去掉重复后匹配，未知名字只是不匹配而非配置错误。
- **D6（读取/编码/指纹/证据）**：解析后的 VFS 路径由 WI1 resolver 产生，沿用绝对路径/反斜杠/`..`/scheme/迁移根防护。文件字节只读一次：原始字节 SHA-256、byteCount（含 BOM）、严格 UTF-8 解码（`CodingErrorAction.REPORT`；非法序列→READ_FAILED，零语句），随后最多移除解码视图开头的一个 U+FEFF（如存在）再做结构检查/preview/解析，后续行号基于该视图。`sqlFile` 的 `MigrationFileFingerprint.rowCount=可执行语句数`：split=true 为解析后的语句数，split=false 为 1（空文件无成功证据）；checksum/byteCount 始终指原始字节。render 把该指纹与解析后路径写入 context 的 verified 槽，现有 `captureSourceEvidence` 只持久化这组值，不重读。`currentResourcePath/currentFingerprint` 为漂移检查重新读取并使用同一解析/计数；结构/UTF-8 变化由既有 validator 捕获为 `SOURCE_FINGERPRINT_MISMATCH`，不伪装成已捕获 before-image。成功且指纹相同的重复 migrate 仍由既有 ledger exactly-once 跳过，不重复执行。
- **D7（执行、结果未知与 DIRTY 优先）**：共享执行辅助按 D1 单元顺序用 `jdbcTemplate.executeUpdate`（`querySpace`、name=`migration-sql`、无参数 SQL）执行，不再使用 `executeMultiSql`；每条成功后计数/（sqlFile）meter，成功全部完成才算该 change 成功。无外层事务时：若已成功 k≥1 后失败，总是抛 `ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE`（带 changeId/detail，无 SQL 值）。若 k=0，只有**同时满足**以下条件才可按原错误保持干净 FAILED：(a) 该单元来自 `split=true` 且不是不透明整段；(b) 当前归一化方言是本 WI **明确验证的安全方言集合，仅 `h2`**：H2 的顶层命令间必须有分号，且 splitter 已消耗顶层分号，所以该单元不可能夹带第二条已提交命令；此保证不外推到其他方言，尤其 T-SQL 允许无分号相邻命令的 `mssql/sqlserver`、未知/null 方言全部排除；(c) 该失败来自执行单命令的 `SQLException`，异常链（含 `getNextException`/`getCause` 可达的 SQLException；不得忽略内嵌或次级异常）中的**每一个** SQLException 都有非空 5 位 SQLState 且类别均为 **21/22/23/42**（数据库证明拒绝）。任一 SQLException 的 SQLState 空/类别为 08/40/57/其他、任一状态与允许集合冲突、无 SQLException、连接/超时/IO/未知 RuntimeException、提交或确认结果丢失，均为“结果未知”。`split=false` 的不透明整段和任何非 H2 方言（包括 mssql/sqlserver 的 split=true 单元）凡是 `executeUpdate` 执行期失败（即使异常是 23 约束或 22 数据，且此前没有完整单元成功）一律视为结果未知，因为驱动可能先提交了其中较早命令；不得据其错误码写干净 FAILED。结果未知在 k=0 时也抛 `ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE`（detail 说明 unknown outcome）。预解析、空文件、策略、路径等确定性错误不进入该分类；不透明单元能明确归因于进入 JDBC 执行之前的错误（D1/D2/D5）仍干净。已有外层事务（例如 forced `supportDdlTransaction=true` 打开的迁移单元）时不包 partial：原错误上抛，既有 coordinator 回滚整单元（数据、成功 change 行消失）并落干净 FAILED。inline 多语句与 SQL_FILE 共用执行辅助与同一分类，partial 错误不使用 `executeMultiSql` 旧路径。`FailureDisposition` 在 `postExecutionEvidenceFailure` 之后、`executedPrefix` 分支之前识别 `ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE`（以及既有 loadData partial）：一律 `finishDirty`、跳过自动补偿，即使前面已有成功 change；reason 分别说明 SQL 已提交前缀/未知结果或 loadData 部分效果，不把前序成功误报为可回滚干净 FAILED。
- **D8（终态度量）**：sqlFile 从成功读入字节起建立内部 `MigrationChangeMetrics`，只设 `sourceBytes=原始字节数`（解析失败/空文件/允许后的 dialectFiltered 均可带已读出的 sourceBytes），读取失败/策略拒绝/路径拒绝时无字节可得而为 null。sqlFile 的 `dataRows/processedRows/insertedRows/uncommittedInsertedRows` 恒 null；inline 的四个公开槽均 null（保持旧行为，不把语句数塞进 row 槽）；只有 loadData 继续报告数据行与已插入行。事件仍走现有 builder，`insertedRows` 永不伪造；带 metrics（即 sourceBytes）的 sqlFile 成功事件在 DDL 事务单元内仍由既有 deferred 机制延后到提交后；外层回滚失败事件不会声称成功或已提交行数。_not_ 在 `MigrationEvent`/账本加任何字段。
- **D9（SQL_FILE preview/sourceLocation 固定合同）**：每个 SQL_FILE 语句输出 `sql`=effectiveText 中该单元的原文（不额外 trim/重排/补分号）、`unsafe=true`；JSON key 固定为 `kind,sql,unsafe,resourcePath,line,sourceLocation`（`kind="SQL_FILE"`，`resourcePath` 为解析后的 VFS 路径，`line` 为整数）。`line` 是该单元第一个**有效 SQL token** 的 1-based 行：跳过空白/注释（即使 strip=false 也跳过注释），strip=true 时注释已被空格化；按 LF/CRLF 计行（CRLF 算一行，BOM 已在 D6 移除），同行的多个语句可同 line。`sourceLocation` = `<changeLocation.toString()> -> <resourcePath>:<line>`，changeLocation 缺失时用 `change:<changeId>`。文本 plan 在每个 SQL_FILE 的 SQL 前增加一行准确以 `-- sqlFile source: <sourceLocation>` 开头（然后才是 SQL）；其他 kind 的既有 JSON/text 输出版本不变。前端/对象映射按此固定集合验证，不应从任意字符串猜测。
- **D10（注册/声明/xdef/风险/计数）**：`SQL_FILE` 加入 `MigrationStatementKind`（6 个）、`ChangeTypes.ALL`（21）、scanner class→type、handler registry、默认声明（`GuardKind.NONE`、`ReplayClass.MANUAL`、`Atomicity.MULTI_STATEMENT`、`Reversibility.IMPOSSIBLE`、无 before-image 要求、无逆生成器，与 SQL 同）与风险标志（UNSAFE_SQL、MULTI_STATEMENT、MANUAL）。`<sqlFile>` 仍在默认 forbidden 的 sql-escape-hatch 策略下。xdef 仅在本 WI 交付顶层 `<sqlFile>` 定义/ref；从 `<dbTypeFilter>` 的 changes refs 移除误加的 sqlFile 与 batchJob（whitelist 仍只 sql/customChange），用 STRICT XML 负例/既有 parity 测试证明不再可被接受；不交付 batchJob 定义/生成类。meter（`nop.db.migration.unsafe-sql`）沿用：inline EscapeHatch 成功时仍**每次 ESCAPE_HATCH 语句只加 1**（其内部多个分号单元不增加次数，失败时不加，旧计数合同不变）；sqlFile 每个成功执行的 SQL_FILE 单元加 1（N 条成功=N，过滤/解析失败不计，后续失败前的成功单元仍计）。不新增 meter。preview/JSON/matrix/count/inverse/contract 测试同步到 6 kind/21 类型。

## Execution Plan

### Phase 1 — 独立 plan review 与合同固化

Status: completed
Targets: `ai-dev/plans/2693-wi2-sql-file-change.md`、review 记录
Item Types: Decision | Proof

- [x] 记录首轮独立 plan review 的 Blocker/Major 处置：R1（partial 前序 change）、R2（k=0 结果未知）、R3（forbid/filter 顺序与空过滤）、R4（inline strip 载体与 preview）、R5（metrics 语义）、R6（preview 精确合同）、R7（UTF-8/BOM）、R8（backtick/bracket）、R9（嵌套 xdef refs）、R10（plan 格式）、R11（空单元）、R12（meter 计数）、R13（无条件 non-goal）。
- [x] 修订计划并送独立 reviewer 复审（不同 task id）；通过后把 Plan Status 改为 active，未通过前不写实现代码。
- [x] 确认 xdef/模型脚手架的交付边界：WI2 只含 sqlFile，本 WI 移除嵌套误加 refs，batchJob 不进入交付/提交。

Exit Criteria:

- [x] 首轮 review 证据记录在案（R1–R13 见 Closure/Review Record），所有 Blocker/Major 在计划中有可执行处置。
- [x] 复审 verdict APPROVED（或所有 blocker/major 关闭后 APPROVED），不同 reviewer task id 可追溯。
- [x] 计划内每个 slice 有 Status/Targets/Item Types/Exit Criteria；Plan Status 是允许值并在通过后为 active。
- [x] **无静默跳过**：R1/R2/R3/R4/R5/R6/R7/R8/R9/R11/R12 的边界均写成显式错误/行为或测试，不留下“待实现时决定”。
- [x] 本阶段仅改计划/流程文档：No owner-doc update required；`ai-dev/logs/2026/12-28.md` 记录 review 结论。

### Phase 2 — xdef/模型、共享解析/执行与接线

Status: completed
Targets: `migration.xdef` + 生成模型、`nop-db-migration` main（parse/statement/handler/provider/executor/validator/renderer/preview/errors/registry/contracts/FailureDisposition）
Item Types: Feature | Fix | Decision

- [x] xdef 清理嵌套 refs、只保留/交付顶层 sqlFile；重生成后 `SqlFileChange` 属性与默认值正确，batchJob 脚手架未纳入交付。
- [x] 共享 SQL 脚本解析入口：全文结构预检（`'`/`"`/backtick/bracket、`--`、`/* */`、未闭合与位置）、同长假文本 backtick/bracket 处理 + 既有 `SqlHelper.splitSql`、注释空格化保留换行、`split=false`、零有效单元；inline 与 sqlFile 共用。
- [x] 严格 UTF-8 + BOM 处理；路径/存在/读取沿用 WI1 resolver 错误；`dbTypeFilter` 校验/归一匹配/`dialectFiltered`；策略门控优先且默认 forbid。
- [x] inline：`EscapeHatchStatement` 携带 strip 选项与 render 的同一解析结果；`SqlChangeHandler` 传递；validator 和 executor 消费该结果；默认 preview 形状不变，strip=true 显示 effective SQL。
- [x] sqlFile：handler/provider、`SQL_FILE` statement、raw-byte fingerprint（rowCount=语句数）、verified 值/证据接线、注册/声明/scan/risk/registry/statement/preview（D9 JSON+文本）、错误 code。
- [x] 共享 SQL 执行辅助：逐单元 executeUpdate、meter 规则、partial/unknown 分类（仅 H2 的 split=true 单命令且全部 SQLException 状态均属 21/22/23/42、k=0 才干净；opaque split=false 与非 H2 方言——尤其 mssql——执行期失败恒 unknown）、外层事务不分包；inline 行为切换。
- [x] `FailureDisposition` 的 partial 早分支（含既有 loadData partial）及 DIRTY reason；sqlFile metrics 仅 sourceBytes 的 wiring。

Exit Criteria:

- [x] 上述代码全部存在且 `~/nop-ib/bin/ib-run compile` 通过；新增类型/kind 无 switch 漏分支。
- [x] **端到端验证**：XML fixture 经扫描→render→validate→migrate 在 H2 执行，preview→execute 的 SQL/行/指纹来自同一次解析读取。
- [x] **接线验证**：handler registry、scanner、renderer boundary、preview、executor、validator drift provider 与 FailureDisposition 全链调用；无绕过（policy 先于 filter，partial 先于补偿）。
- [x] **无静默跳过**：空白/注释/分号/结构错误/过滤/缺失/key 不匹配均有类型化结果；未知执行结果不是干净 FAILED；`split=false` 不偷偷切分。
- [x] 相关 design 02/03/04 与 owner doc 的合同段已按实现更新（或明确仅由 Phase 4 完成最终核对，但在本阶段不得留假声明）。
- [x] `ai-dev/logs/2026/12-28.md` 记录本阶段变更、编译结果与未决项。

### Phase 3 — H2 正反例、失败分类、度量与全矩阵

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/**`、`_vfs` SQL fixtures、preview/contract matrices
Item Types: Proof | Fix

- [x] SQL_FILE parser/handler 正例：普通多语句、引号/注释内分号（`--`、`/* */`）、双写单引号、同/不同行、CRLF、注释前缀行号、前置注释/SQL 位置、backtick/bracket 内分号、BOM、`stripComments` 生效文本与行号、`split=false` 单单元；offset 恢复覆盖重复相同语句、首尾空白、comment-only gaps、CRLF/多换行。
- [x] 方言过滤命中/不匹配（含 sqlserver→mssql 别名、未知名不匹配、空白元素错误、缺省/空=全部）；不匹配零执行但路径/结构/指纹验证；默认 forbid 下即使被过滤也 FORBIDDEN。
- [x] 路径穿越/缺失/读取失败/非法 UTF-8/空（空白、仅注释、仅分号、split=false 分号）→类型化、零前缀；未闭合 `'`、`"`、backtick、bracket、`/* */`（inline+sqlFile）→ MALFORMED 定位文件+行、0 数据变化、无成功 ledger；数据库语法错误为执行阶段。
- [x] inline 回归：默认 preview JSON/text 逐字节既有形状、多语句仍一个 ESCAPE_HATCH、旧执行正例通过；strip=true preview=effective 文本并真实执行；inline 结构失败零前缀；inline 多语句第二条失败 partial/DIRTY；meter 旧计数仍 1，sqlFile N 条成功=N。
- [x] 指纹/证据：成功 sourceFingerprint 的 checksum/byteCount/rowCount(语句数)/路径；重复 migrate 无重复效果；改文件（含仅注释/仅空白）后 validate 报 SOURCE_FINGERPRINT_MISMATCH 并可恢复；过滤分支也写证据；来源只读一次。
- [x] 失败归属矩阵：无外层事务 k>=1 失败 → SQL partial、change FAILED、history DIRTY、保留前缀、事件 sourceBytes 正确且 row slots null；H2 split=true 单命令 k=0 的数据库语法/约束（全部 SQLState 21/22/23/42）→ FAILED；k=0 的模拟 lost-ack/连接异常 → partial/DIRTY；fake JDBC 的 **split=false opaque 单元**先真实提交第一命令、第二命令抛 class 23（SC 23000）→ 即使 k=0 也 partial/DIRTY 并保留已提交行；fake SQL Server-like 场景（context 方言归一为 mssql、split=true 单元、第一命令真实提交后第二无分号命令抛 class 23）→ class 23 也不能证明零前缀，必须 partial/DIRTY；多 SQLException 链中出现空/08 冲突状态 → DIRTY；前序 change 已成功后 sqlFile partial → 跳过自动补偿且 history DIRTY；forced `supportDdlTransaction=true` 的第二条失败 → 整单元回滚/干净 FAILED/无成功 change 行；inline 对应同规则。
- [x] 终态度量/事件：成功/解析失败/读取失败/过滤/部分失败/未知结果/DDL 事务提交成功与回滚的 sourceBytes 与 null row slots 断言；成功事件仅提交后可读，失败不伪装成功；账本不出现度量字段。
- [x] 更新全部 20→21/5→6 的声明、registry、scanner、statement contract、preview、inverse/no-silent/matrix/architecture 计数测试，新增 SQL_FILE 分支，保持既有断言不弱化。
- [x] 首轮 closure audit 回归：修复空白 part 前分号的重扫预判（quoted-identifier-only 不再挂死，inline/sqlFile 以类型化执行失败收口）；补 fake JDBC opaque 与 mssql split=true 两命令、inline strip=true preview/执行、过滤分支迁移证据、仅注释/仅空白漂移与恢复原字节测试。

Exit Criteria:

- [x] 上述每个正反例都有自动化断言，0 静默跳过；两个新测试类/fixtures 可通过 report 清单定位。
- [x] focused `ib-run test` 全绿，fresh Surefire XML 无 failures/errors/skips；记录类/测试数、新增测试名与基线差。
- [x] **端到端验证**：成功多语句 sqlFile 真实写入 H2 并回读；失败路径断言实际行/表与 ledger state，不只断言异常类型。
- [x] **接线验证**：parser 结果被 preview/validator/executor 同一对象消费，handler provider 被 engine 证据与 validator 漂移调用，FailureDisposition 实际写 DIRTY。
- [x] **无静默跳过**：全部删除/跳过分支都对应类型化错误或明确 dialectFiltered；无空白 catch/提前 return 假装成功。
- [x] design/owner-doc 合同与测试断言一致；分析记录开始填写。
- [x] `ai-dev/logs/2026/12-28.md` 记录测试命令、类/测试数、xfail/零发现与修复轮次。

### Phase 4 — 全量验证、文档、独立 closure audit 与收口

Status: completed
Targets: owner doc、design 02/03/04、analysis、daily log、roadmap 状态、plan Closure
Item Types: Proof | Documentation | Closure

- [x] 全模块 `~/nop-ib/bin/ib-run test -pl nop-db-migration --runner surefire --force --json` 全绿（`--paths` 传目录在本机 ib 版本被解释为空选择，实测 run=0）；清空 reports 后 fresh Surefire XML **149 类 / 1661 tests / 0 failures / 0 errors / 0 skipped**，相对 WI1 基线 147 类/1609 tests 新增 2 类/52 tests（证据 `_tmp/ib-wi2-audit-final-full-module.log`）。
- [x] WI2 analysis：解析语法范围/不支持项、共享执行与 inline 共存、路径/UTF-8/BOM、指纹/证据/漂移、失败三层分类、metrics/preview 合同、H2 限制与实测数字；明确 stored procedure/custom delimiter 未支持；首轮审计回归与最终数字。
- [x] owner doc、design 02/03/04、daily log、analysis 与 plan 一致；closure audit APPROVED 后 roadmap WI2/MA→done，不提前把 MB/WI3 标 done，不改无关状态。
- [x] 独立 closure audit（新 subagent，不同 task id）对 live 代码+测试+文档逐条核 exit criteria；首轮 CHANGES REQUIRED 的 3 Major 修复后复审 **APPROVED**；证据见 Closure/Review Record。
- [x] plan 所有 checklist 勾选、Phase Status 全 completed、Plan Status completed；Closure 写明 reviewer/verdict、测试数、已知非阻塞项；运行 `check-plan-checklist --strict`（exit 0）、anti-hollow（0 findings）、doc redundancy（exit 0）与 doc links（exit 1，15 个无关既有文件，WI2 0 error，如实记录不能谎称 exit 0）。
- [x] 仅把 WI2-owned 文件加入提交，核 staging diff 不含 WI3 batchJob、并发脏文件（AI auth action、vfs index、JUnitFork 等），按 `.agents/skills/nop-git/SKILL.md`/git skill 提交；实现+文档 commit `871725f731`，后续仅提交本计划/日志的 hash 记录。

Exit Criteria:

- [x] 全量验证通过并精确记录：至少 WI1 基线 147 类/1609 tests，加新增类/测试后全绿（数字以 fresh XML 为准）。
- [x] **端到端验证**：从 XML 入口的多语句 sqlFile 正例、结构零前缀负例、partial DIRTY、drift 四个路径都有独立可复跑测试和实际 DB/ledger 断言。
- [x] **接线验证**：engine registry/evidence/validator/preview/executor/FailureDisposition 全部在测试中覆盖；无死代码/孤立 handler/preview 分支。
- [x] **无静默跳过**：anti-hollow/scanner 零 Critical/High；文档不宣称未实现能力；错误消息无 SQL/数据泄露。
- [x] owner doc/design/daily log/roadmap/plan 五处文本一致；no overclaim；已知无关失败清楚归因且不等于 WI2 失败。
- [x] 独立 closure audit APPROVED 已记录；commit 只含本 WI2 范围。

## Exit Criteria（总体）

- `<sqlFile>` 可被 STRICT XML 解析、scanner/handler registry 接收；公开 change 类 21、kind 6；未交付 batchJob、未接受嵌套 sqlFile。
- inline 与 sqlFile 共用一条解析/执行路径；引号/注释内分号不误拆；strip 生效可观察；inline 默认 preview/执行回归通过。
- 多语句普通 SQL、dbTypeFilter、位置正例通过；路径/编码/空/未闭合结构均为类型化零前缀失败；数据库语法错误只属执行阶段。
- SQL_FILE 成功写 sourceFingerprint（raw checksum/bytes/statement count/路径），重复 migrate 不重复，文件字节漂移（含仅注释）触发 SOURCE_FINGERPRINT_MISMATCH；无 schema/SQL 文本/数据泄漏。
- preview sourceLocation 定位 XML 引用 + 文件 + 1-based 行；JSON key 固定；`split=false` 不宣称过程支持。
- partial/unknown/zero-prefix/DDL 事务失败三类归属与 metrics 全部有测试；前序成功后的 partial 仍 DIRTY；sourceBytes 规则和 row null 规则成立。
- 全模块测试及矩阵更新全绿；fresh XML 计数记录；docs/roadmap/MA/analysis/log 同步；独立 closure audit APPROVED。

## Closure Gates

1. focused + 全模块 `ib-run test` 全绿（H2），记录 fresh Surefire XML 类/测试/0 failure/0 error/0 skip。
2. 独立 plan review 与独立 closure audit（均不同 task id）记录在案并 APPROVED。
3. roadmap WI2/MA、owner doc、design、daily log、analysis 文本一致；checklist/anti-hollow 通过；doc link 全局结果如实记录已知无关基线。

## Review Record

- 2026-12-28 R1 独立 plan review（`wi2-plan-reviewer`）：**CHANGES REQUIRED**，R1/R2 Blocker、R3–R10 Major、R11–R13 Minor。处置：R1 写入 D7 `FailureDisposition` 早分支与前序成功测试；R2 写入 D7 SQLState 分类/unknown 与 lost-ack 测试；R3 写入 D5 顺序/空过滤；R4 写入 D1/D3 解析载体与 strip preview；R5 写入 D8 row slots 恒 null；R6 写入 D9 精确 JSON/text/行定义；R7 写入 D6 严格 UTF-8/BOM；R8 写入 D1/D3 backtick/bracket；R9 写入 D10 清理 refs/STRICT 负例；R10 本版改成模板化 slice 状态/Exit Criteria；R11 写入 D2 零单元集合；R12 写入 D10 inline/sqlFile meter；R13 写入 Non-Goals/D4 无条件。
- 第二轮复审（`wi2-plan-reviewer`）：**CHANGES REQUIRED**，确认 R1/R3/R4/R5/R6/R7/R9/R10/R11/R12/R13 已关闭；余 **R2-A**（`split=false` 不透明整段执行期即使 class 23 也不能证明无已提交前缀；多 SQLException 状态需保守规则）与 **R8-A**（SqlHelper 不暴露 offset，需明确从返回文本恢复区间的合同）。处置：D7 已改为仅 `split=true` 单命令且全部 SQLException 状态均在允许类时才干净，opaque 执行期失败恒 unknown，并加入 fake-JDBC 先提交后 class 23 与状态冲突测试；D1 已写单调 cursor 精确子串匹配/长度校验/内部失败的偏移恢复合同，并加重复语句、尾随空白、comment-only gaps 测试。
- 第三轮复审（`wi2-plan-reviewer`）：**CHANGES REQUIRED**，R8-A 关闭；R2-A 仍开——`split=true` 也非所有方言的单命令保证（T-SQL 可无分号相邻语句），H2 fake 不能证明 mssql。处置：D7 改为显式方言安全集合（本 WI 仅 H2；splitter 消耗顶层分号，H2 不能在该单元夹带第二命令），mssql/sqlserver 与未知/null 方言及 opaque split=false 的 execute 期失败一律 unknown/DIRTY；新增 fake SQL Server-like 两命令（第一真实提交、第二 class 23）负例。
- 第四轮复审（`wi2-plan-reviewer`，同一 task id）：**APPROVED**，无剩余 Blocker/Major，R2-A/R8-A 关闭；计划转 active。

### Closure audit（2026-12-28）

- **R1 — CHANGES REQUIRED**（`wi2-closure-auditor`，fresh read-only session）：无 Blocker、3 Major：① split=true 的 quoted-identifier-only 段在 SqlHelper 中可无限重扫；② roadmap/plan 提前声称 audit 通过与完成；③ Phase 3 若干勾选缺自动证明（fake JDBC 两命令、inline strip 执行、过滤分支迁移证据、仅注释/空白漂移恢复）。已修复：占位由空格改为非空白惰性 `x`（D1 同步；超时回归/混合单元证实无挂死无丢单元），撤销未获证据的 done/closure 声明，补齐上述自动断言与测试名证据。R1 暂存的 `1652`/`43` 回归口径作废，按新 fresh XML 重记。
- **R2 — APPROVED**（同一 auditor 复审修正后的 live 状态；无 Blocker/Major）：独立 jshell 探针确认四个输入即刻返回、单元数/文本正确；核验三 Major 全部关闭，新增断言真实走 H2/JDBC 替身与 ledger；fresh XML 149/1661 与 12:27:47 报告有效。仅两个非阻塞措辞 Minor（`sanitizeEmptySeparators` 注释/未用 effective 形参、D1 “空格区”字样）在审计后清理为 `x`/占位符区，纯注释/签名整理；清理后再跑全模块 fresh XML 仍 149/1661/0/0/0（12:32:40）；随后 anti-hollow 将 Java 注释中的 placeholder 字样误报为 P6b High，把该注释改为 inert 后再次全模块重跑仍 149/1661/0/0/0（12:36:13，`_tmp/ib-wi2-audit-final-full-module.log`），最终 anti-hollow 0/0/0/0。行政收口（本表/Closure/roadmap/commit）由主 agent 在 APPROVED 后完成。

## Deferred But Adjudicated

- **out-of-scope improvement**：真实 MySQL/PostgreSQL/SQL Server 服务端执行与性能/耗时矩阵不在 WI2 本地 H2 证据面，交既有 WI5 real-DB 流程；本 WI 只证明 H2 执行与方言归一/过滤逻辑，不声称这些数据库上的 DDL 事务或存储过程能力。
- **out-of-scope improvement**：SQL 文件没有 maxBytes 上限；全文结构预检必须先读完文本。资源文件是迁移包内受信且受路径防护（WI1 resolver）约束的版本化工件；若未来要限制不受信 SQL 文件大小，应作为 schema 变更新计划，不能用 0/负数伪造 unlimited。
- **out-of-scope improvement**：存储过程/函数体/自定义 delimiter/`#` 注释/dollar-quote/反斜杠转义不解；通过 `splitStatements=false` 作为不透明单执行单元或 `<script>` 替代，不将其列为待补支持。此分类不阻塞 WI2 exit。
- **watch-only residual**：DDL 事务 `supportDdlTransaction=true` 的能力判定与既有 coordinator 行为不在本计划扩展；外层事务结果未知/回滚失败按既有处置，不由 sqlFile 另造状态。已由带外层事务的失败/回滚测试覆盖本 WI 可断言范围。

## Non-Blocking Follow-ups

- 无 plan-owned 后续工作。WI5 的真实多数据库矩阵属 roadmap 后续里程碑，不是 WI2 的 live defect；不得用此 follow-up 关闭任何 WI2 blocker。
- 若后续单独计划增加 SQL 文件大小上限/存储过程 parser，必须重新过 schema/Protected-area plan-first，并不得回写本 WI2 为已支持。

## Closure

Status Note: completed — WI2 `<sqlFile>` implementation, tests, owner docs, roadmap status and closure evidence are closed. 独立 closure audit R2 APPROVED（R1 CHANGES REQUIRED 的 3 Major 全部修复）；提交 `871725f731` 仅含 WI2-owned 文件。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: independent read-only subagent `wi2-closure-auditor` (fresh task/session, no edits): R1 **CHANGES REQUIRED** (no Blocker, 3 Major) and R2 **APPROVED** (no remaining Blocker/Major). Full earlier verdicts and fixes are in Review Record / R1–R2 above.
- Evidence: R2 independently verified the parser probe for `` `foo`; ``, `[foo];`, mixed units and spaced form; roadmap/plan no premature claims; added fake JDBC/H2/ledger assertions; and re-summed fresh Surefire XML **149 classes / 1661 tests / 0 failures / 0 errors / 0 skipped** (ScriptRender 23, Execution 28, existing matrix 28). Logs: `_tmp/ib-wi2-audit-final-full-module.log` (also final rerun after Minor cleanup). R1's stale 1652/43 numbers were explicitly withdrawn.
- Plan review: `wi2-plan-reviewer` independent rounds R1–R4, final round **APPROVED**; all Blocker/Major closed before implementation. D1's fake-view decision was refined during closure audit from blank mask to inert non-whitespace `x` to preserve identifier-only units and avoid the splitter loop; recorded in Review Record.
- Test evidence: clean reports + `~/nop-ib/bin/ib-run test -pl nop-db-migration --runner surefire --force --json` exit 0; **149/1661/0/0/0** against WI1 baseline 147/1609 (+2 classes/+52 tests), +2 classes since WI1 (`TestSqlFileScriptRender`, `TestSqlFileExecution`), existing matrix +1; nop-dao helper `TestSqlExceptionStates` targeted 5/0. Final rerun after precommit lint cleanup: fresh XML 12:39:19, log `_tmp/ib-wi2-audit-final-full-module.log`. Core files cover parser/UTF-8/rows/DIRTY/drift/strip/filter metrics; all test names and exact counts are in daily log + analysis.
- Gates: independent plan review and closure audit APPROVED; checklist strict/anti-hollow/doc-link/redundancy results recorded in daily log and below; known unrelated doc-links baseline is not attributed to WI2; commit boundary verified after staging.
- Known non-blocking residuals: real MySQL/PostgreSQL/SQL Server matrices remain WI5, not claimed; stored-procedure/custom delimiter/dollar quote/`#` explicitly unsupported; no SQL maxBytes is a conscious non-goal. Two Minor wording findings from R2 were cleaned post-approval (comment/unused parameter and D1 wording), with fresh full reruns; precommit lint then flagged a raw `RuntimeException` in the new test helper, replaced it with the existing typed `sqlFailureRuntime` test helper and reran the full module (12:39:19). Test/comment-only edits changed no behavior or coverage.
- Commit: `871725f731` `feat(db-migration): deliver WI2 sqlFile change`; staged index was reviewed and contained 62 WI2-owned files, no BatchJob scaffold/unrelated dirty work. Generated `_SqlFileChange.java` retains generator-emitted trailing whitespace (not hand-edited); non-generated staged diff passed `git diff --cached --check`.

Follow-up:

- No remaining plan-owned work. WI5 real-DB matrix and any future SQL maxBytes/procedure parser need their own plans; not WI2 live defects. MB/WI3 remains `todo`, untouched except keeping scaffold out of commit.
