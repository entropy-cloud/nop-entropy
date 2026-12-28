# nop-db-migration v3 能力补全路线图（loadData / sqlFile / batchJob / DML batch / 定位收口）

> Status: open · Updated: 2026-12-28

## 路线图目标与背景

v2 路线图（`nop-db-migration-v2-roadmap.md`）已于 2026-12-27 全局收口（23 WI + M1-M4 全部 done，提交 `fb9602f300`）。本路线图承接其后经对标分析初稿（`ai-dev/analysis/2026-12/2026-12-28-db-migration-loaddata-and-gap-analysis.md`；2026-12-28 源码复核后已标 superseded，仅保留发现过程）与用户逐条指正确认的能力补全集：

1. **数据面补全**：外部数据/脚本文件引用（对标 Liquibase `<loadData>`/`<sqlFile>`，以严格列绑定、流式分块、原始字节指纹和可验证的 dry-run 语义形成增量）。
2. **大规模数据编排**：百万行级迁移——以既有 `import-db`/`export-db` 工具（nop-batch-exp `ImportDbTool`/`ExportDbTool`：流式/`threadCount` 并行/`concurrencyPerTable`/`batchSize`/状态文件断点续跑）为执行后端，做成一等变更类型。
3. **DML 原子组**：`insert`/`update`/`delete` 放入一个显式 DML batch 内，作为一个原子提交组执行，并使用 JDBC batch 优化。
4. **产品定位收口**：dropAll 刻意不做（定位声明）、既有 Deferred 指向收口、文档同步。

已有用户裁定：loadData 缺省不可逆（显式声明可逆才生成补偿）；batchJob 进第一批；dropAll 刻意不做写入定位声明。初稿分析的源码判断或方案表与本图冲突时，以本图 2026-12-28 源码复核后的“对标基线与反超判据”和 WI 验收为准，不按初稿实施。

## 对标基线与反超判据（2026-12-28 源码快照）

快照：Liquibase `f58ccf2`（2026-10-09）、Flyway `b4251cd` / 13.10.0（2026-10-08）。基线只写源码可证实的行为；“增量”是必须由 WI 测试证明的合同，不是营销结论。

| 主题 | 源码基线（不是功能缺席声明） | v3 必须证明的增量 |
|------|-------------------------------|-------------------|
| CSV 列绑定 | Liquibase `LoadDataChange` 以 `name`/`header`/`index` 选列；`header` 与 `index` 同给只告警并忽略 `index`，未声明列可由表头自动补；matching 不区分大小写。Flyway 不是 CSV loader。平台 `CsvRecordInput` 的 `headerLabels` 仍按 `normalizedHeaders` 的序号读 `record.get(i)`，且 `ImportDbTool` 不设置 `headers`/`headerLabels`，只有“CSV header → Map key → field.from”的改名链。 | `header=true` 只按文件表头名绑定，文件列顺序和 `<column>` 声明顺序都无语义；`header=false` 必须显式 0-based `index`，永不用声明顺序；`header` 与 `index` 互斥且类型化报错；`optional` 按“表头整列不存在”省略 INSERT 列；重复/歧义/越界在首行写入前失败。 |
| 大文件内存 | Liquibase `LoadDataChange.generateStatements` 先把全部 rows 收进 `List<LoadDataRowConfig>` 再生成语句；它有 batch/prepared，不能写“Liquibase 不支持 batch”。 | 流式分块而非 rows 全量驻留；先预检字节数/数据行上限和列映射，再首插；常量内存测试与超限负例。 |
| 文件指纹 | Liquibase loadData checksum 跳过空行/注释行并标准行尾后计算；Flyway 使用逻辑行的 CRC32，BOM/行尾不敏感；两者都不是原始字节身份。 | 原始字节 SHA-256 + byteCount + dataRows；编码、映射、开关等由 migration change checksum 一并覆盖。任何字节或属性变化都是类型化 drift，不静默。 |
| SQL 文件 | Liquibase/Flyway 已有 SQL 文件、拆分、注释和方言能力；不宣称它们缺失。 | 只保留引擎既有 splitter 的一处实现；执行前全文预解析、解析失败不执行任一前缀语句；每条 statement 定位到文件+行；原始文件指纹与源位置进入 plan。存储过程/嵌套分隔符正例必须先过测试，未过不能写“反超”。 |

复核锚点（本地 `~/sources` checkout，不是仓库依赖）：Liquibase `LoadDataChange`、`SQLFileChange`、`LoadDataColumnConfig`（以类名检索，快照见上）；Flyway `ChecksumCalculator` 与 `SqlMigrationResolver`。本仓库未发现名为 `nop-etl-tool` 的独立模块；对应的 ETL 实现是 `nop-batch-exp` 的 `ImportDbTool`/`ExportDbTool` 和通用 batch CSV IO。

## 执行纪律（沿 v2 收口口径，全计划沿用）

- **H2-only 测试纪律**（lead 2026-12-25）：真库不做常规门禁；大批量场景在 H2 上验证（行数规模照测，方言面由 nop-orm/xlib 承担）。
- **计数口径**：plain surefire per-class XML 聚合；v2 基线 **1564/0/142 类**（2685 audit 修正口径），WI1 closure 为 **147 类/1609 tests/0**，WI2 closure 为 **149 类/1661 tests/0 failures/0 errors/0 skipped**；控制台 aggregate 不得作为门禁。
- **独立审计**：每 WI 独立 closure audit（不同 task_id）；plan-first 载体（migration.xdef 在 Protected 区）。
- **账本 schema 载体裁定（F17；2026-12-28 复核补 WI2/WI3）**：v2 已冻结账本 schema（2684 Non-Goal：不扩面；归 G-1），WI1/WI2/WI3 的源指纹与执行度量都**不得扩账本 schema**。指纹只写入既有 `beforeImage` JSON 证据列的 `sourceFingerprint` 子键，头列固定 `beforeImageStatus=NOT_CAPTURED`、`beforeImageKind=FINGERPRINT` 与固定 reason；读方只能走指纹专用 codec，必须有负例证明它不会被当作 `BeforeImageDocument`。证据覆盖 WI1 的 CSV、WI2 的 SQL 文件、WI3 的作业配置/输入清单；除结构字段与资源路径外不写数据行值。WI1 plan-first 时仍须复核既有 CLOB/长度/生命周期是否足载——不足则停下报 Protected，**不得先行假设扩 schema**。
- **执行度量（F1/F13/F17）**：只走终态事件 + 各 WI 的 analysis 报告，不写账本。`MigrationEvent` 当前只有 `durationMs`，没有行数/字节数/进度字段；因此 WI1/WI2/WI3 只在 WI20 既有 14 种事件类型上**增量增加可选数值字段**（源字节、数据行、已处理/已插入行；不适用的场景为空，不造 0），并在同 WI 更新 design 04 §九、字段白名单与负例测试。这不是新的账本 schema，但确实是对 WI20 冻结字段集的修订，不能假装字段已存在。chunk 进度不新增事件类型，也不把 `CHANGE_*` 的状态边语义改成进度心跳：终态事件只报终态聚合；逐 chunk 进度只由 batch 后端的现有状态/普通日志及 analysis 测试证据体现，不凭空承诺一个目前没有的结构化日志契约（统一 MDC 仍是 F7 Deferred）。禁止自由 map、SQL 文本或任何数据值。
- **已知并发归因（不吸收）**：doc-links --strict exit 1 有 15 个 unrelated pre-existing 错误（本轮改动不在列表）；doc-redundancy baseline strict 也因既有并发文档面新增命中失败（本轮 roadmap/analysis 改动 0 命中）；TestMigrationLockRenewal 已由并发会话重写落库（`1f627ef2ed`）。

## 平台复用表

| 复用行 | 用途 |
|--------|------|
| `InsertDataHandler.escapeValue`（类型化转义） | loadData 值转换/转义必须复用，禁止第二套转义实现 |
| 账本 guard / 三分类回滚判定表 / ROLLBACK_IMPOSSIBLE 证据规则 | loadData/batchJob 的可逆性与防重入 |
| WI20 事件面（14 类型）/ 哨兵门禁 / 载荷白名单 | 终态事件复用既有类型并增量计数槽（须先按 F17 修订 04 §九）；chunk 进度不入事件、只读后端现有状态/日志，禁止数据值 |
| WI19 漂移闭环（H2SchemaProjector + aspect-filter + 独立性口径） | 接管/加载往返验证器 |
| `JdbcMetaDiscovery`（2686） | --from-db-url 反向基线（既有，已交付） |
| nop-batch-exp `ImportDbTool`/`ExportDbTool` + CLI `import-db`/`export-db` | WI3 执行后端；`stateFile` 只是 Java setter / CLI `-s`，不在 import-db config 中，batchJob 必须自行暴露持久断点路径；`CsvRecordInput.headerLabels` 不能充当 loadData 的列绑定层 |
| `MigrationFileScanner`/ParseMode STRICT-LEGACY | 资源空间解析与 v1 兼容口径 |
| `IOrmTemplate.batchSaveOrUpdate` / JDBC batch | loadData 分块插入执行面 |

## 依赖矩阵

```
WI1(loadData) ──┬──> WI2(sqlFile)   [同族三件套机制：资源解析/指纹/路径防护]
WI1 ────────────┴──> WI3(batchJob)  [指纹门禁机制复用；后端独立]
                    ⚠ WI2、WI3 都必须等 WI1 closure（不只是“指纹接口可用”）后才开工（F12）
WI1/WI2/WI3 ───────> WI4(定位收口) ──> WI6(DML batch) ──> WI5(全量回归+审计)
```

> **F12 现状闸门（2026-12-28，WI2 closure 后更新）**：2692 `completed`（R3 `APPROVED`）WI1 `done`；2693 `completed`（closure 独立审计 R2 `APPROVED`）WI2 `done`，MA 收口。WI3 仍需自身 plan review 后才可启动；worktree 中残留的 `batchJob` model/xdef 脚手架仍是非交付内容，不改变 WI3 的 `todo`，也不能据此声称该变更已可工作。

> **WI6 启动闸门（2026-12-28，WI1 closure 后更新）**：WI1 closure 已完成；WI6 仍须先立 plan，不在共用 xdef、渲染和事务执行面并行起改。其事务契约必须先进入 design 04 §4 的 DML 分支，不能只加一个 XML 标签。

## Work Item Status

- ★ **里程碑：MA 数据面补全**（WI1 + WI2 全部 done）: `done`
- ★ **里程碑：MB 大规模数据编排**（MA + WI3 全部 done）: `todo`
- ★ **里程碑：MC 产品化收口**（MB + WI4 + WI6 + WI5 全部 done）: `todo`

- **WI1** `<loadData>` CSV 批量加载变更（plan：[2692](../plans/2692-wi1-load-data-change.md) closure R3 `APPROVED`，证据见 plan Closure）: `done`
- **WI2** `<sqlFile>` 外部 SQL 文件变更（plan：[2693](../plans/2693-wi2-sql-file-change.md) closure R2 `APPROVED`，证据见 plan Closure）: `done`
- **WI3** `<batchJob>` 大规模数据编排变更（import-db/export-db 编排）: `todo`
- **WI4** 产品定位收口与 Deferred 归档: `todo`
- **WI6** `<batch>` DML 原子批处理（2026-12-28 追加；先于 WI5 收口）: `todo`
- **WI5** 收口：全量回归与独立审计: `todo`

#### WI1 — `<loadData>` CSV 批量加载变更

- 外部 CSV（迁移资源空间内）→ 分块批量插入：`file/tableName/charset/separator/quoteChar/header/relativeToMigrationFile/batchSize/maxBytes/maxRows` + `<column name header index type optional>` 映射。
- **CSV 列绑定（F2；用户 2026-12-28 明确：header 模式不得依赖顺序，必须有可选列和异名映射）**：
  - `header=true`（缺省）时 `name` 是目标表列、`header` 是来源 CSV 标签（省略即 `name`，这是显式异名映射，不是按位置改名）。文件表头按标签绑定：**文件列顺序与 `<column>` 声明顺序都无语义**。扣除文件起始的一个 UTF-8 BOM 后按标签原样匹配，不隐式 trim/大小写折叠；空标签、重复标签、同一来源/目标被重复绑定均为类型化映射错误，在首行 INSERT 前失败。未声明的来源列只进入 plan 诊断，绝不自动 INSERT 或自动建列。
  - `optional="false"`（缺省）要求表头存在；`optional="true"` 且表头整列不存在时，该目标列从 INSERT 列清单**省略**，让数据库 DEFAULT（含生成列/默认表达式）生效，不得改写为显式 NULL 或字面量。表头存在但单元格为空是“有值”：STRING 为空串，其他既有类型转换规则为 NULL；不能和“整列不存在”混为一谈。
  - `header=false` 时每个 `<column>` 必须给显式、0-based `index`，目标列仍由 `name` 指定；与 `header`/`optional` 互斥。声明顺序不用于绑定；所有行字段数必须一致，`index` 越界是类型化错误。任何模式下 `header` 与 `index` 同给、`header=false` 缺 `index`、`header=true` 带 `index` 都 fail-fast，**不得像 Liquibase 那样告警后忽略 index**。
  - loadData 自己实现这张严格绑定表，不复用 `CsvRecordInput.headerLabels`/`ImportDbTool` 的 `from` 链：前者的“选中 subset”仍按 normalizedHeaders 序号读取 record，后者只有精确的 header key 改名，且不设置这些属性。不得为此顺手改 nop-batch 的公共 CSV 语义；如发现其缺陷另立 issue。
- **账本按文件指纹 exactly-once 登记**（原始字节 SHA-256 + byteCount + dataRows；指纹变化=类型化失败不静默）。这里的 exactly-once 只指迁移登记，不是数据效果的 exactly-once；数据效果由 chunk 事务与 DIRTY/repair 证据规则承担。
- 可逆性：缺省不可逆（ROLLBACK_IMPOSSIBLE 证据面）；显式 `deleteKey="..."`（按加载键范围生成 delete 补偿，声明可逆）——key 唯一性由作者契约。
- **明确非目标（F18）**：不做 Liquibase `loadUpdateData`/`primaryKey`/`onlyUpdate`/`allowUpdate` 式 upsert。它把数据库相关的冲突语义、并发竞争和“哪些列可更新”塞进加载器；需要时用既有 `<eql>` 的 upsert 或显式 SQL，由作者声明目标键与冲突行为。STRICT xdef 对未知 change 元素拒绝；本图不得用同名属性或“兼容模式”变相引入它。
- dry-run：`dryRun="skip|execute"` 属性沿 2685 枚举/注入机制（F3，两类变体语义载体一致）。`execute` 用同一个 parser/类型转换器预检文件存在、指纹、列绑定和值类型，**零 INSERT、零账本写入、零 before-image**；`skip` 不读文件、不执行。该零写断言必须有计数器/记录快照证据，不能只看返回码。
- 执行：JDBC batch / `batchSaveOrUpdate` 按 `batchSize` 分块；chunk 事务；失败 → 既有 DIRTY/repair 证据规则挂钩。
- **资源上限与大文件（F1/F13）**：默认 `maxBytes=64 MiB`、`maxRows=1,000,000` 数据行（不含 header），两者可显式覆盖但不得用 0/负数表示 unlimited；上限在首插前预检，超限类型化失败。边界测试用显式小上限覆盖恰好等于成功与 +1 失败，另测截断引号/多行字段；不得把整份 rows 读入内存。显式覆盖值及依据必须写进 WI1 plan/analysis。
- **度量与转义验收（F1/F13）**：终态事件只带经 F17 修订的数值槽，至少能核对 `sourceBytes`、`dataRows`、已尝试/已插入行与 `durationMs`；成功时 dataRows=insertedRows，失败事件不得伪装成功。所有 loadData 渲染值必须经 `InsertDataHandler.escapeValue`，源码扫描/架构测试证明没有第二套 quote/escape；哨兵数据（单引号、反斜杠、换行、Unicode、`'); DROP ...`）必须按值往返且不被解释为 SQL。分析报告记录终态度量，账本不出现度量字段。
- 威胁模型第 10 面：路径穿越（`relativeToMigrationFile` 钉资源空间）/大文件与畸形 CSV 的资源上限/值注入（复用 escapeValue）。
- 出口：对标功能全正例 + 负例（表头重排与异名、缺必需列、缺失可选列 vs 空值、额外列、重复/冲突/越界映射、指纹漂移、路径穿越、类型转换失败、超大/畸形 CSV、chunk 失败 DIRTY）+ dry-run 零写 + 转义哨兵 + 回滚三分类 + F17 专用 codec/负例 + XML 聚合计数达标。

#### WI2 — `<sqlFile>` 外部 SQL 文件变更

- 迁移资源空间内的 SQL 文件引用：`path/splitStatements/stripComments/dbTypeFilter`（沿 SqlChange 既有属性语义）。
- **解析能力先核实（2026-12-28）**：inline `sql` 现在走 `SqlHelper.splitSql`，能跳引号/普通注释，但没有存储过程 BEGIN/END 嵌套与自定义分隔符概念；`stripComments` 目前只有模型字段，没有执行消费者。WI2 必须先给出与 inline 共用的一条解析/执行路径并说明 `stripComments` 的真实效果（不能增加一个 README 承诺）。全文结构预解析在首个语句执行前完成；尾部未闭合引号等结构失败必须零前缀执行，定位到文件+行（数据库语法错误仍由执行阶段报）。多语句普通 SQL、dbTypeFilter 是必须交付；存储过程/函数只有在内部含分号的真实 fixture 通过后才可登记“支持/反超”，否则明确 non-goal 并给 `splitStatements=false`/`script` 的替代，不能把现有能力写成已具备。
- 复用 WI1 三件套机制（资源空间解析/指纹 exactly-once 登记/路径防护）；可预览（sourceLocation 指向引用位置 + SQL 文件，statement 可定位到文件内行）。
- 出口：正例（引号/注释内分号不误拆、多语句、方言过滤、statement 位置）+ 负例（路径穿越、指纹漂移、未闭合引号/尾部结构解析失败的零前缀执行）+ 与 `sql` inline 共存回归 + XML 聚合计数达标（新增另列，与 WI1 口径一致——F6）。

#### WI3 — `<batchJob>` 大规模数据编排变更

- 变更体 = **import-db/export-db 配置引用**（既有 CLI 工具配置文件格式，零改动消费 `ImportDbTool`/`ExportDbTool`）：`importConfig="..."` 或 `exportConfig="..."`（二选一）。
- 同步持迁移锁执行（数据迁移窗口固有代价）；作业内流式+并行+断点续跑为既有能力；迁移外层只做账本前置校验 + 持锁 + 后置结算。
- **作业身份与 exactly-once 边界**：账本只保证“这次迁移登记的 exactly-once”，不保证数据效果。身份除配置原始字节外还必须覆盖所有会影响执行的参数、输入文件清单（路径+字节数+SHA-256）；DB 源无法廉价稳定做全量快照，只能要求作者声明源水位/前置条件，没有就不能自动续跑。变更任一项都是类型化 guard 失败，不得复用旧 checkpoint。
- **断点续跑**：`stateFile` 必须由 batchJob 模型显式暴露（它是 `ImportDbTool.setStateFile`/CLI `-s`，不进 import-db config），且 checkpoint 与完整作业身份绑定；错配 checkpoint 类型化拒绝。现有 `EtlTaskStateStore` 用临时文件 + `ATOMIC_MOVE`（平台不支持时退化为非原子替换），提交与 checkpoint 文件不是同一原子事务；crash 窗口可重放已提交 chunk。因此 WI3 必须证明“重放要求目标键/幂等 upsert”这一至少一次语义（不能宣称效果 exactly-once）；无幂等目标时不自动续跑，失败 → DIRTY 交 repair（M4(b) 规则同构）。CHANGE_* 事件仅报终态聚合，chunk 进度不进入事件（见 F17 度量裁定）。
- 可逆性：缺省不可逆（数据搬运不可自动逆）；显式 compensate 按作者契约。
- **dry-run（2026-12-28 核实）**：现有 `ImportDbTool`/`ExportDbTool` 及 CLI 没有 dryRun 模式；只把 `isDryRun=true` 注入配置求值并不能阻止搬运。WI3 必须在调用后端前分支，实现只读的配置/源可达/目标校验与行数预检（可复用模型只读 API，不得调用任何 loader 写入路径），并在工具写文件、改 `stateFile`、写目标表之前返回；没有无副作用的行数路径就停报并修改 design，不能静默删掉验收。成功 dry-run 必须有目标表/输出文件/stateFile/账本零变化断言。
- H2-only：批量数据场景在 H2 上验证（吞吐记录照 WI22 性能基线口径，analysis 报告）。
- 出口：编排正例（导入/导出各一）+ 真实 kill 点后的续跑/重放测试（提交后 checkpoint 前窗口；幂等目标最终一致，非幂等不得假称 exactly-once）+ 错配 checkpoint/输入漂移负例 + dry-run 零搬运断言 + 吞吐 analysis。

#### WI4 — 产品定位收口与 Deferred 归档

- owner doc 定位声明："引擎不提供 dropAll/clean 类环境销毁命令——环境重置属部署编排职责"。
- Deferred 归档（F16）：本图 Ledger 是唯一登记处；WI4 只核验 Ledger 与 v2 各 plan（2679-2686）的 Deferred/Follow-up 链接与判据闭合，不在 owner doc/design 复制状态。F7/F8/F9/F10 的内容、successor 与判据见本图 Ledger。
- design 04 §8.2 语法全集与 §九注记核对（script/loadData/sqlFile/batchJob 四类型齐；WI6 的 `<batch>` 在 WI6 内补）。
- 出口：owner doc/design 一致（锚点抽查）+ Deferred 全部带判据。

#### WI6 — `<batch>` DML 原子批处理（2026-12-28 用户追加）

- **模型与边界**：在 `changeset` 内新增 `<batch id="..." batchSize="...">` 复合 change，首期只接受 `insert`/`update`/`delete` 子操作；不能声明 `transactional=false`，不嵌套。DDL、`sql`、`script`、`eql`、`loadData`、`batchJob` 暂不能进入：它们各有事务/提交、解析或补偿契约，不能借 batch 的标签被误认为具备同一语义。顶层旧 DML 仍兼容，但不自动获得新的原子组保证；新写迁移使用 `<batch>`。`batch` 是 DML 原子组，不是 WI3 的 `<batchJob>`。
- **事务契约**：一个 batch 的数据效果是一个不可分割的提交组。`supportDdlTransaction=true` 时加入当前 changeset 事务，**不得**用 `REQUIRES_NEW` 关起门来提前提交；`supportDdlTransaction=false` 时也必须为 batch 显式开启一个 DML 事务（由引擎事务入口管理，覆盖全部子操作），不能再走逐语句自动提交。batch 仍不是独立迁移版本，也不保证包含它的整个 changeset 原子：在非 DDL 事务方言上，batch 之前的 DDL/已提交 batch 不会被它回滚；batch 之后失败若留下成功前缀，按现有补偿/DIRTY/repair 规则处理，不能宣称整个 changeset exactly-once。
- **批处理只是执行优化**：使用同一连接、同一事务内的 `IJdbcTemplate.executeBatch`/`JdbcBatcher`；`batchSize` 只是 flush 阈值，**绝不是提交频率**，不提供中间 commit。原子性保证不依赖 `batchSize`、驱动批量能力或全局 batch 开关；批量不可用/被禁用时仍逐条执行在同一事务中，原子性不变。不要用 `JdbcBatcher.forceTxn` 充当 batch 边界——它在自动提交连接上按每次 flush 开合并提交，只能覆盖一个 flush；应由外层事务管理器开事务，batcher 只加入。保持声明顺序，不按 SQL 文本重排；`JdbcBatcher` 在 SQL 文本变化时会 flush，因此异类 DML 可以是多个 JDBC batch，但仍必须是一个事务。沿用子处理器的绑定/转义，不另拼 SQL，`stopOnError` 为 true。
- **账本与结果**：一个 batch 只形成一个 change id/一个终态判定；子操作不得在事务提交前单独宣告 SUCCEEDED。batch 必须有可判定的提交结果：数据与 batch 终态记录须同事务提交；若能力不允许，必须明确提交未知并走既有“新连接重读再分支/恢复”，不得数据已提交却直接记 FAILED。失败先整组回滚，再走既有失败/补偿协议；提交结果未知不凭空写 SUCCEEDED 或 FAILED。成功/插入数按现有执行度量口径记录，驱动返回 `SUCCESS_NO_INFO`/`EXECUTE_FAILED` 时不得伪造精确行数。
- 出口：H2（`supportDdlTransaction=false`）上成功 batch 全提交；末条抛出失败时前缀全部回滚、batch 无 SUCCEEDED 子记录；`supportDdlTransaction=true` 时后变更失败能回滚整个外层事务；批处理禁用和不同 SQL 序列下语义相同；混合 DDL 后段失败留下既有 DIRTY/补偿证据；dry-run 零写入。

#### WI5 — 收口：全量回归与独立审计

- 全量回归三面（nop-db-migration XML 聚合 ≥ 基线+新增；nop-orm；nop-cli-core db-migration 家族）；LEGACY fixtures 回归。**基线记法（F14）**：收口时声明 like-for-like 新基线（前值 1564/0/142 + 各 WI 新增分别列列），沿 2685 audit 修正口径（清空 reports 后实测，排除 docker 门控类残留）。
- 每条“反超/增强”结论都要指向本图内测试、基准或独立 audit 的具体证据；源码阅读本身不算交付证据。对标表只允许保留实测、可复现的增量，无法证明的句子删除。
- 三脚本退出码；Closure Gates 复核；**独立 closure audit**（不同 task_id）通过；里程碑证据索引更新（沿 v2 roadmap 尾部先例）。
- 出口：独立 audit APPROVED；本图全部 WI `done` + 里程碑全 `done`。

## Closure Gates（图级）

1. 对标缺口（loadData/sqlFile）关闭且有对标增强证据：表头重排/异名/optional 矩阵、原始字节指纹、dry-run 零写、解析失败零前缀、分块及逃逸哨兵均有测试。
2. 百万行编排（batchJob）经真实中断续跑、输入/checkpoint 漂移负例验证；“登记 exactly-once”与“数据效果至少一次”边界有审计。
3. dropAll 定位声明与 Deferred 归档完成。
4. H2-only 纪律保持（无真库门禁回归）。
5. 独立 closure audit 通过 + 里程碑证据索引更新。
6. WI6 `<batch>` 事务/batch 语义在 `supportDdlTransaction=false` 与 `true` 两端均有正反例；不得把批处理禁用、异类 SQL flush 或部分提交当成原子性失败或成功。

## Risks

- xdef 新增三类元素触发 codegen 再生成面（2685 先例：nop-ib.tasks.json precompile 管线已跑通）。
- `<loadData>` 大 CSV 的内存有界性（streaming 解析 vs 全量装载——实现选 streaming；但预检和插入会读两遍，持锁时长与 I/O 翻倍，必须测；超默认上限导流到 batchJob）。
- 两个 CSV/列绑定语义并存（新 loadData 严格 header 绑定 vs nop-batch 现有 header→Map key/field.from）；本图不把二者伪装成同一复用面，未来归一是独立计划。
- `<batchJob>` 与并发会话对 nop-batch-exp 的潜在触碰（P1 git 面复核）。
- `<batchJob>` 的 dry-run 不能靠后端现有能力：ImportDbTool/ExportDbTool 没有 dryRun 钩子；WI3 必须在调用前实现只读预检并证明零写，不能只注入一个变量。
- `<batchJob>` 的 checkpoint 提交不是与 DB 提交同一原子事务；若无法约束幂等目标/源水位，不能宣称续跑不重复。该风险必须在 WI3 设计评审前变成明确 API/前置条件，不能留到 exit 才处理。
- `<batch>` 不能把“批处理 API 可用”冒充事务可用：`JdbcBatcher.forceTxn` 按 flush 提交，驱动可能返回不可知行数，外层 DDL 方言也可能没有 DDL 事务。必须分别证明事务边界、flush 触发和回滚范围；失败后的 DDL/先前已提交 batch 不会消失。

## 已裁决 / 暂缓（Ledger）

- 全局生命周期 callbacks 通道：Deferred（判据：跨迁移集全局协调诉求且 script change 无法表达）。
- xpl 之外脚本方言（`lang` 移除后由 c:script 模板体承载——表达式体不支持已实测记录）。
- xpl 沙箱化：作者信任模型（迁移文件来源不可信时再评估）。
- DB→DB 双活库 diff：`--from-db` 已覆盖接管；双库同步属另一工具域。
- 标签批量启停（Liquibase contexts/labels 批量形态）：watch（preconditions 族覆盖主用例）。
- `dropAll` 命令：**刻意不做**（定位声明，WI4 落地）。
- `loadUpdateData` / `primaryKey` / `onlyUpdate` / `allowUpdate`：**v3 刻意不做**（F18；upsert 用既有 `<eql>` 或显式 SQL；STRICT 拒绝测试）。
- `--from-db` config 引用键形态 / 真库接管实测：H2-only 纪律下 Deferred。
- 迁移侧 xdef 扩展（addUniqueKey/FK/createSequence）：Deferred（WI15 Deferred Protected successor 链条，F9 登记闭环；需求出现且经 Protected 判定再立 plan）。
- MDC 结构化日志面：Deferred（2682 D3；Successor=平台日志面统一改造，F7）。
- nop-dbtool-core gen 依赖搬移：Deferred（2683/2686 评估报告 open 判据；lead 批准后实装，F8）。
- CSV 公式注入导出面：watch（F4——本引擎不做导出；导出经 batchJob/export-db 时由消费方防护）。
- v2 图 Ledger 移交：v2 Ledger 各项维持 Deferred，不在 v3 重启；历史状态以 git 为准（F10）。

## Closure

Status Note: （全部 WI done 后由 lead 回填）

Completed: （待收口）

Closure Audit Evidence:

- Reviewer / Agent: （待 audit）
- Audit Session: （待 audit）
- Evidence:
  - （待 audit 后回填）

Follow-up:

- （收口时登记）
