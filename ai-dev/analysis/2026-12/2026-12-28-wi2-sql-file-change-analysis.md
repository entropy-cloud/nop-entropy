# WI2 `<sqlFile>`：共享脚本边界、失败分类与原始字节证据

> Status: resolved
> Date: 2026-12-28
> Scope: nop-db-migration v3 WI2 `<sqlFile>` 的解析、路径/UTF-8/BOM、方言过滤、共享执行、失败归属与指标；H2-only 实测，其他方言只做类型化能力/执行分支的替身验证。
> Conclusion: `<sqlFile>` 采用顶层变更、一次原始字节读取、严格 UTF-8/单 BOM、同进度结构预检与共享切分；执行期只有“H2 + split=true + 可证单命令 + 全部可达 SQLState 属于 21/22/23/42”的 k=0 失败是干净 FAILED，其余失败保留已提交前缀并进入 DIRTY，且先于任何自动补偿判定。

## Context

- 来源：`ai-dev/backlog/nop-db-migration-v3-roadmap.md` WI2 与获批准的 `ai-dev/plans/2693-wi2-sql-file-change.md`（D1–D10）。
- 要回答：外部 SQL 文件如何与内联 `sql` 共用唯一解释、如何避免过滤/策略/空脚本被静默当作成功、如何证明哪些执行期失败是干净失败，以及指纹与终态度量如何在不泄露 SQL/数据的前提下记账。
- 拒绝扩账本 schema：源字节指纹继续存既有 beforeImage CLOB 的 `sourceFingerprint` 子键；原始字节数只作为终态事件可选数值槽，行装载三槽对 `sqlFile` 保持 null。

## 解析与来源契约

- 顶层 `<sqlFile path>`，不是 `dbTypeFilter` 的子变体；内联 `<sql>` 的 strip 选项也得到同一解析结果。`splitStatements` 缺省 true、`stripComments` 缺省 false、`relativeToMigrationFile` 缺省 false；`dbTypeFilter` 归一大小写并把 SQL Server 别名归一为 `mssql`。
- 一次读取原始字节并先做严格 UTF-8 解码，只去掉一个前导 BOM；重复 BOM 仍留在内容中。结构预检先于切分，支持单/双引号、反引号/方括号、双写引号转义、行/块注释和 CRLF，结构错误带起始行且不执行任何语句。
- 同长视图供既有 `SqlHelper.splitSql` 使用后，通过单调 offset 从原文恢复单元；重复语句、尾随空白和注释间隙不会错位。backtick/方括号内的非换行字符在扫描视图里换成非空白惰性占位 `x`，既让分隔符和注释标记不对 splitter 可见，也避免仅含引号标识符的 part 被视为空白后在同一分号上循环；单元文本仍从 effective 原文切片，混合脚本中的每个标识符/普通语句边界均保留（closure audit 首轮的空白占位方案在 `` `foo`; `` 上挂死不取，已由超时回归与 mixed-unit 测试固定）。
- 注释 strip 用空格保持换行，行号不漂移；不支持存储过程内部的分号、自定义 delimiter、`GO` 等方言专用语法（作者用不透明整脚本来承载，或改用 `customChange`）。空白、仅注释/仅分号脚本（含 `split=false`）是类型化空脚本错误；方言过滤命中不是错误也不是执行成功，它零语句但不跳过路径读取、结构校验与零单元原始字节指纹记录。

## 安全与指纹

- 逃生舱策略先于路径解析/存在性/方言过滤；默认 forbid 时即使方言不匹配也拒绝。空白路径、路径穿越和缺失资源均类型化；读取/UTF-8/结构失败发生在首条执行前。
- 原始字节 SHA-256、`byteCount`、`rowCount`（实际执行单元数）写入既有证据；过滤分支 rowCount=0，校验和不取 strip/规范化后的 SQL。证据在成功后可用专用 codec 读取；已应用版本改文件（即使只加注释）会由校验报 `SOURCE_FINGERPRINT_MISMATCH` 并阻止 migrate 重跑，恢复原字节后仍可幂等跳过。
- 终态详情只含异常类名、计数与脱敏摘要，不含 SQL 文本、驱动消息、绑定值或数据。

## 执行与失败三层分类

- 内联与 `sqlFile` 的每个执行单元都调用一次 `executeUpdate`（名字 `migration-sql`）；`sqlFile` 每个成功单元推进执行计数（无外层事务时已自动提交，有外层事务时留待整个单元提交），内联 all-success 仍只计一次 `unsafe-sql`，失败均不计。
- 外层已打开事务（强制 `supportDdlTransaction=true` 替身）时整脚本回滚并保留原异常，history 干净 FAILED、无成功 change 行；这与无外层事务的 DIRTY 前缀分类分流。
- 无外层事务时，只有 H2、split=true、失败单元是单条可执行命令、且失败及其 cause/`getNextException` 可达的所有 `SQLException` 状态类都在 21/22/23/42 且至少有一个 SQLException，才可把 k=0 失败记为干净 FAILED。`SqlExceptionStates` 位于 nop-dao，迁移模块不直接引用 `java.sql.SQLException`。
- 以下均已用真实 H2 加 JDBC 边界替身/状态注入证明进入 DIRTY：已有 k>0 成功前缀、首条约束/语法拒绝对应的 H2 单命令为干净 FAILED、状态 08、混合 23+08 链、普通非 SQL 异常、split=false 不透明整脚本、非 H2（mssql 名）单命令的 23 失败、以及 H2 已真实执行后丢失确认。mssql 场景不引用真库结果，只证明执行期分类不把 H2 的安全证据外推。
- `loadData` 和 `sqlFile` 的 partial/unknown 结果优先于成功前缀自动补偿；即使允许破坏性回滚，前序成功 change 与已提交数据都保留，history 为 DIRTY、change 为 FAILED。

## Preview、事件与指标

- handler/registry 注册 `SQL_FILE`、风险与颜色/摘要/statement scan/contract 声明，不绕过策略或校验。预览与执行由同一 handler 读一次产生：preview SQL 来自执行单元原文与起始行；JSON 键序固定 `kind, sql, unsafe, resourcePath, line, sourceLocation`，过滤变更为零语句而不是占位。
- `CHANGE_SUCCEEDED`/`CHANGE_FAILED` 的 `sourceBytes` 取原始文件字节，`dataRows/processedRows/insertedRows` 均 null；内联 sql 仍为 null。策略先于读取失败时 sourceBytes 为 null。
- DDL 事务单元的成功事件在提交后才发布；提交确认丢失（history 重读已 SUCCEEDED、数据已提交）也不发布成功事件。独立路径每个成功 `sqlFile` 单元使 `nop.db.migration.unsafe-sql` 加一，失败单元不加。

## 实测与限制

- 自动测试：首轮 closure audit 后修正再清空 reports，`ib-run test -pl nop-db-migration --runner surefire --force --json` 全绿，fresh XML 为 **149 类 / 1661 tests / 0 failures / 0 errors / 0 skipped**（WI1 基线 147/1609，增加 2 类/52 tests）；`TestSqlFileScriptRender` 23 tests、`TestSqlFileExecution` 28 tests，另有既有矩阵新增 1 test。nop-dao `TestSqlExceptionStates` 独立 targeted run 5 tests/0 failures。
- 首轮 closure audit 新增证明固定：quoted-identifier-only 解析/执行不挂死且 mixed 单元不丢失；fake JDBC 的 opaque 与 mssql split=true 两命令均以第 23 类失败保留首命令提交并 DIRTY；inline `stripComments=true` 的 preview 与真实执行同一 effective 文本；方言过滤迁移写零语句原始指纹；仅注释/空白字节漂移均报 `SOURCE_FINGERPRINT_MISMATCH`、恢复原字节后可幂等跳过。
- H2 上真实写入/回读覆盖：多语句建表+插行、第二语句冲突保留首行、首条被拒零表、外层事务回滚零表、提交丢失仍两行但无成功事件、前序成功变更自动补偿被阻止、先前已成功版本源文件漂移被拒。
- 限制：真库 MySQL/PostgreSQL/Oracle/SQL Server 的解析行为、权限错误和驱动多异常链未在常规门禁实测；mssql 替身仅证分类分支。数据库语法错误在执行阶段，不伪装成结构预检。存储过程/自定义 delimiter 不支持。H2 安全分类是对驱动状态链的保守门面，不是对所有驱动实现一致性的承诺。

## Conclusion

- 选择：顶层 `sqlFile` + 原始字节单读指纹 + 既有切分器同长视图 + 逐单元执行与最小 H2 证明面 + partial 先于补偿 + `sourceBytes`-only 事件。
- 拒绝：把 `sqlFile` 当 `dbTypeFilter` 下的嵌套节点、预读后归一化再算指纹、split=false 仍猜测多语句、把已知成功前缀交给自动补偿、对外部 SQL 失败一并声称零前缀、或把行装载度量复用到 SQL 文件。
- 后续：真库矩阵与更广驱动状态分类属于后续真库验证范围；过程体/delimiter 明确不支持，不列为静默 TODO。
