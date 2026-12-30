# 2694 WI3 — `<batchJob>` 大规模数据编排变更（nop-db-migration v3）

> Plan Status: active
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-db-migration-v3-roadmap.md` WI3 + `ai-dev/analysis/2026-12/2026-12-28-wi3-batchjob-evidence-analysis.md`
> Related: 2692 WI1、2693 WI2；路线图 F1/F13/F17/F18

## Purpose

交付一个一等 `<batchJob>`：零改动消费既有 import-db/export-db 配置，在同一迁移锁内运行后端工具；把“账本登记 exactly-once”和“数据效果 at-least-once”分开，用可复核的作业身份绑定 checkpoint，给静态配置无副作用 dry-run，并让已提交但未记 checkpoint 的 crash 窗口只能通过幂等目标显式恢复。完成后关闭 WI3。

## Current Baseline

1. WI2 已关闭并提交（HEAD `05964ca2c9`；全模块 149 类/1661 tests/0 failures/0 errors/0 skipped）。公开 change 类型 21 个，`MigrationStatementKind` 6 个；源码树里未提交的 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/BatchJobChange.java` 和 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_BatchJobChange.java` 是此前脚手架，不是批准模型/交付，当前 `migration.xdef` 没有 `<batchJob>`。不得手改生成文件，须按本计划 edef/model 后通过 ib-run 生成。
2. WI1 的 VFS 路径解析（`MigrationResourceResolver`）、原始字节指纹/漂移检查（`MigrationFileFingerprint`、`ISourceFingerprintProvider`）、`beforeImage` CLOB 的 `sourceFingerprint`（`MigrationSourceEvidence`）可复用。现有 `sourceFingerprint` 四字段针对一个源文件；batchJob 需要额外结构化 job evidence，且必须保持旧 codec 对既有值的行为。
3. `ImportDbTool.execute()`/`ExportDbTool.execute()` 都是 void，无 dry-run/返回值/预检钩子；工具自建 DataSource/线程池/chunk 事务。`ImportDbTool` 的 stateFile 是显式 setter，不在导入配置里；`ExportDbTool` 同。`EtlTaskStateStore` 的 JSON 无身份字段，按表 `saveTaskState` 在数据提交后写临时文件并 atomic move（不支持时非原子替换）。
4. 导入失败或 crash 后，工具可能已提交若干 chunk 而 checkpoint 尚未写入。`checkKeyFields && keyFields` 的导入才有后端重复过滤/按键更新；导出恢复在已有非空输出时由 `checkOutputOnRecovery` 明确 fail-closed。工具失败不证明无外部效果；migrate 的 RUNNING 恢复不能自动重放数据作业。
5. 现有 `MigrationTransactionCoordinator.runUnit` 在 `supportDdlTransaction=true` 时把整个单元放在 ledger JDBC 事务；外部工具提交不能加入该事务。`FailureDisposition` 目前仅给两类已有 partial 错误 DIRTY 早分支。`MigrationEvent` 已有四个可空数值槽，不新增事件/账本列。
6. H2-only 基线：WI3 的正例、真实子进程 kill/replay、输入/checkpoint 漂移、dry-run 零写和吞吐都在 H2 上做；真库事务/吞吐留 WI5，不作推断。

## Goals

1. **模型与注册**：新增 `<batchJob id="..." importConfig="..." exportConfig="..." stateFile="..." relativeToMigrationFile="false" dryRun="skip|execute" resume="never|keys" sourceWatermark="..."><compensate>xpl</compensate></batchJob>`（`stateFile/sourceWatermark/compensate/resume` 可选，`resume` 缺省 `never`，`importConfig`/`exportConfig` 必须严格二选一）。公开 change 类型 21→22；新 statement kind `BATCH_JOB` 6→7。配置引用必须是迁移资源空间相对路径（沿 WI1/WI2 的路径防护与 `relativeToMigrationFile` 根语义），不把 VFS 配置路径当本地文件。`stateFile` 是既有 CLI `-s` 的本地文件路径，规范化后进入身份；`inputDir/outputDir` 保留既有 CLITool 的本地文件语义，但配置中驱动文件名的 `from/name/format` 必须是受限相对文件名（无绝对路径、分隔符穿越、反斜杠或 symlink 逃逸）。`stateFile` 及其 `.tmp` 不得位于导入 inputDir 内。模型/JSON/XML/STRICT 解析拒绝两个或零个配置引用、空值、非法 enum、空文件路径/穿越文件名。
2. **执行与资源归属**：把配置按既有 import-db/export-db schema 装载成原 `ImportDbConfig`/`ExportDbConfig`，调用原 `ImportDbTool`/`ExportDbTool` 的 `setConfig`/`setStateFile` 和 `execute`；使用后端原有流式/并行/每表 checkpoint/事务。工具必须由本次调用拥有并关闭其 DataSource/连接资源（ExportDbTool 现无 close 路径，须补所有权 API），不得关闭 `GlobalExecutors` 共享池；表内并行不得借共享池遗留任务，改成每次作业自有 executor 并在返回前 shutdown+有界等待。迁移持锁时同步等待所有工具线程终止后才结算；工具失败后不得遗留继续写的后台任务。正常 export 的成功语义不变。
3. **事务边界与失锁中止**：任何 changeset 含 batchJob 时，整个 changeset 采用现有 suspended/non-transactional unit 协议，即使方言声明 `supportDdlTransaction=true`；不得在 ledger 的 DDL 单元事务中调用会独立提交的工具。迁移外层只做锁内账本前置/后置与结算，不把工具的数据提交并入 ledger 事务。批前/批后的普通 change 仍受既有逐 change 记录/补偿/DIRTY 规则约束，不宣称整个 changeset 原子。把命令锁 session 的续租/持有状态转成线程安全的取消信号交给工具；工具在取得下一 chunk/提交前轮询，发现丢失立即停止提交并异常退出。终止升级不能只靠有界等待：取消后关闭本次作业独占且可 fence 的数据源/连接（先拒绝新连接、再关闭全部 open connection 以解除卡住的 JDBC 调用），shutdown 作业 executor 后不设超时地等待真实线程终止；只有真实终止才写终态/释放锁。若已停止提交但仍有无法终止的线程，保持当前命令阻塞并继续持有/续租锁（fail-stop，不结算），由操作员终止该进程；已真正进入提交的 in-flight chunk 只能按 at-least-once/DIRTY 处理。正常长作业期间续租线程继续生效。
4. **作业身份**：生成版本化 canonical 身份并计算 SHA-256；至少覆盖：作业类型、解析后的配置 VFS 路径、配置原始字节 SHA-256 与长度、解析后的完整有效执行参数（含缺省值、字段/表/并发/批量/格式等，且不把运行时插入的数据库元数据当作者输入）、`relativeToMigrationFile`、规范化 `stateFile`、作者 `sourceWatermark`、输入清单。导入输入清单覆盖配置 inputDir 下所有常规文件的相对路径+字节数+SHA-256（按路径排序；被引用但缺席的文件也有显式项）；导出的输入是 DB，没有文件清单，只用作者声明水位/前置条件且它不伪称快照。所有结构和值只进入身份/证据，不写数据值。
5. **checkpoint 绑定与 resume**：checkpoint state JSON 带迁移身份（及作业类型/身份版本）和 **ledger 归属绑定** `{migrationVersion, changeId, originalLedgerAttempt, phase}`。非空状态启动时必须属于本版本本 change 的明确 attempt：正常新 attempt 不复用任何既有 checkpoint（无论完成与否），身份匹配也不够；显式 repair 的继续分支只可接收该旧 ledger attempt 留下的同身份未完成 checkpoint，并将其归属重绑到新 repair attempt；终态核对只能接受 `completed=true` 且归属确为本次被修旧 attempt（版本+changeId+原 attempt 全部相等）的 checkpoint。身份/归属缺失或不等于当前完整预期时在读任何 loader/写目标前类型化拒绝，旧 checkpoint 不得被覆盖或复用。无身份调用的原 CLI 可以继续读写无身份旧文件，但遇到带身份的新文件必须 fail-closed，绝不忽略身份改 checkpoint。身份可改变于任一输入文件新增/缺失/字节/哈希、配置字节、有效参数、stateFile、sourceWatermark。completed checkpoint 在普通重入、changed repeatable 的新 attempt、另一版本共享 stateFile 的 attempt 中都拒绝，不能把旧 attempt 的完成事实拿来证明新 attempt；唯一例外是 D6 的显式 repair 对归属一致的旧 attempt 做终态核对，不重新调用工具。
6. **可续跑边界**：
   - 仅 `resume="keys"` 的导入可续跑/自动重放，且必须同时满足：旧 checkpoint 的 ledger 归属满足 Goal 5、身份匹配、`checkKeyFields=true`、每个将运行表有非空 keyFields、静态表/字段声明（`isNeedDatabaseMeta()` 等价物为 false）、无 XPL 过滤/转换/前后钩子/动态可导入谓词；并在调用前从目标 DB 元数据证明每组有效 key 的每列都 NOT NULL 且恰有一组主键/唯一约束覆盖完全相同的 key 列集。还必须证明数据库比较语义与后端 duplicate filter 的 Java `String.equals` 相同：本 WI 的安全证明面仅 H2 普通 `VARCHAR`（非 `VARCHAR_IGNORECASE`、非定长 `CHAR` 补空格、非数值/日期隐式规范化类型、非自定义/非确定 collation）且 H2 的 `COLLATION_NAME` 为可核验的默认 exact collation；任一类型/排序规则无法证明即拒绝续跑（其他数据库交 WI5 建证明后再开放，不是宣称支持）。`allowUpdate=true` 也是按键的幂等结果；只有 null/重复键/collation 不成立或无法证明时均拒绝。`resume=keys` 同时是作者契约：源行/键值在恢复期间不变、目标键没有会被触发器/其他写入者改成重复值的副作用；违反该契约不属于引擎能检测的 SQL 快照保证。例外/错配时预检拒绝，不调用后端。
   - 无 checkpoint（首次运行）不要求幂等；但一旦调用工具后失败，一律 DIRTY，绝不自动重试或宣称效果 exactly-once。无幂等目标时对已有 checkpoint 自动拒绝并交 repair。
   - 导出既没有文件目标幂等证明，又有现有 `checkOutputOnRecovery` fail-closed，因此任何既有导出 checkpoint 都不自动/显式续跑（`resume=keys` 对导出无效或直接类型化拒绝）；首次导出成功是正常交付。DB 源没有 `sourceWatermark` 时也不得称“可稳定重放”；有声明也仍需作者承担前置条件语义，WI3 不发明 DB 快照。
7. **显式 repair 与已完成 checkpoint 核对**：普通 `migrate` 对崩溃残留仍走既有恢复（不自动重放 batchJob）。仅操作者显式 `repair RESUME` 可新开 attempt：仅当首个未完成 change 是 batchJob、之前成功 change 全部满足既有 guard 要求，且同身份导入满足 D6 的全部条件（completed 核对无需幂等证明，因为不再执行 loader）时才允许；其他 change 的 retry 规则不扩大。若该 checkpoint 已 `completed=true`、身份匹配，且 `completionBinding` 的版本、changeId 和原 ledger attempt 恰好等于本次被修的旧 history attempt（不是要新开的 repair attempt），则 repair 只为 ledger 登记该完成事实/证据，不重绑也不调用工具；新 attempt 只承载登记，不成为工具执行者。若归属不匹配（例如 earlier attempt 的成功 checkpoint 被新 changed repeatable version 复用时）一律拒绝，不能拿旧完成给新 attempt 作证。完成标志/归属由工具只在全部表任务和 after 钩子成功后写入。没有幂等/身份证明时 repair 返回可用性/detail 而不是静默跳过。repair 的 suspended-unit 选择与普通执行共用同一判定，不因方言声明支持 DDL 事务而被旧的方言硬拒。
8. **dry-run**：模型 `dryRun` 只影响命令级 `migrate --dry-run`；正常 `migrate` 无论 `dryRun=skip`（缺省）还是 `execute` 都必须真实执行作业（与 loadData 先例一致）。命令级 dry-run 下 `skip` 不读 config/manifest、不调用工具；`execute` 在调用工具前分支到迁移层独立只读预检，验证配置模型、VFS 路径、检查输入/输出目录、目标/来源表列可读、输入可读性和行数（导入流式计 CSV 记录，导出只读 SQL COUNT），并且不调用工具 execute、不跑 loader 写入路径。为让“只读”可证，execute 只接受静态配置子集：显式表与显式字段/格式，无 XPL 钩子/filter/transform/自定义 sql/动态可导入/可导出判断，无 all-tables/all-fields 元数据注入；导出 `from` 只允许单表受限标识符，避免 COUNT 执行配置注入 SQL。不满足时返回类型化“dry-run 不支持此配置”而不是求值/搬运。此限制只作用于命令级 dry-run，不约束原工具正常执行。成功命令级 dry-run 必须证明：目标表未变、导出输出文件未建/未改、stateFile（含 .tmp）未建/未改、无历史/change 行或其他 ledger 写（除已有锁租约）。
9. **失败归属与补偿**：工具调用抛出任何异常（含包装的写/状态失败、并发关闭失败）都包成专用 batchJob 失败错误并令 history DIRTY，即使此前零 change 成功；不得误进自动补偿前缀。预检/身份/参数错误发生在前置、调用前时是干净 FAILED（无效果才可用 FAILED；已有失败历史按既有规则）。默认不可逆；只有模型声明 `<compensate>` 的 batchJob 才有 inverse，沿用 script 的显式 XPL 作者契约，生成反向 script 并走既有 rollback 规则；无 compensate 的类型化拒绝不得声称可逆。
10. **证据与度量**：成功后在既有 `beforeImage` CLOB 记录结构化 batchJob evidence（身份版本、作业类型、配置路径/摘要、作者水位、文件清单条目/缺席项的结构字段和路径）以及可兼容旧消费者的 `sourceFingerprint` 子键（作业身份摘要作为 checksum；byteCount/rowCount 只用清单可证汇总，无文件用 -1/null 而非伪造 0）。已应用版本再做 validate 时，config 字节或导入清单漂移归为 fingerprint mismatch；DB 变化只按作者声明契约，不能声称检测了全量 DB 快照。不得改账本 schema、不得泄露密码/连接串/数据值。`MigrationEvent` 只在终态事件上可填既有四槽；batchJob 不增加 chunk 进度事件。没有可靠逐轮汇总时四槽为 null；若实现实际流计数，只能填可证事实（计划以导入成功 `sourceBytes=实际被读源字节`、`dataRows=实际读入记录` 为候选，失败/续跑/导出不能溢出或借上一轮累计，不能证实则 null）。`insertedRows` 在本次没有后端逐轮精确插入回执时恒 null，不拿 processed/history/updated 数代替。
11. **证据面与文档**：owner `docs-for-ai/03-modules/nop-db-migration.md`、design 02/03/04、roadmap、daily log、analysis 与本计划一致；明确 at-least-once、不可自动导出续跑、静态 dry-run/续跑子集与真库限制。

## Non-Goals

- 不改 import-db/export-db 的 CLI 配置格式、默认值或正常执行语义；不新增 dry-run 到原 CLI；不把原工具的 chunk 提交变成全局原子事务。
- 不把导出改成原子临时文件+rename 引擎，不为文件输出编写幂等 append/去重协议（现有实现明确 fail-closed）。这是非目标而不是待补承诺。
- 不提供 DB 源快照、数据库 CDC/水位自动检测、自动行级去重、跨数据库 exactly-once，也不对非键导入失败后的自动重放背书。
- 不为已应用的普通 SQL/其他类型扩大 repair 重试；batchJob 的显式 repair 窄口不影响它们。
- 不变量化外部工具的全部运行时元数据到身份；动态/元数据注入配置可以正常首次运行，但不是自动续跑/静态 dry-run 的候选。
- 不在本 WI 起 MySQL/PostgreSQL/SQL Server 服务或报真库吞吐。

## Decisions

### D1 — 模型契约与注册面

`<batchJob>` 的非生成 `BatchJobChange extends _BatchJobChange` 薄模型与既有 `LoadDataChange`/`SqlFileChange` 同形，保留在 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/BatchJobChange.java`；只有 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_BatchJobChange.java` 是 `migration.xdef` 的生成物，必须经计划批准后用 ib-run 重新生成，绝不手写/删除生成物。从模型、scanner、handler registry、`DefaultChangeContracts`、`ChangeTypes.ALL`、`MigrationStatementKind` 同点接线。声明沿用显式表：默认 `GuardKind.NONE`、`ReplayClass.MANUAL`、`Atomicity.MULTI_STATEMENT`、`Reversibility.IMPOSSIBLE`（或等价保守声明）；有 `<compensate>` 的反转由 inverse generator 产出。不要接受 `<batch>`、嵌套 batchJob 或把 batchJob 放进现有 `<dbTypeFilter>` 的隐藏 refs（WI2 已把那里收回）。预览要报告为计划的 BATCH_JOB 态（配置资源、目标 schema 结构、dry-run 策略、状态文件路径），不显示密码或 CSV 值；命令级 dry-run 不生成 ledger。

### D2 — 配置装载与路径

配置引用经 `MigrationResourceResolver` 校验相对 VFS 路径；按现有 import/export schema 严格装载原始配置对象，不用本地 `new File(configPath)`。同一路径读到同一份字节用于身份/装载，避免缓存旧模型与字节漂移。`stateFile` 与 `inputDir/outputDir` 是既有工具契约的本地路径；迁移 wrapper 只在调用工具前规范化，不能把它们重新解释为 VFS。配置内参与文件定位的 `from/name/format` 必须通过入口相关目录的 containment 检查（规范化后仍位于根内，拒绝绝对/`..`/反斜杠/symlink escape），不能借 `inputDir` 越界读文件或借 outputDir 覆盖任意文件。`stateFile` 及其临时替换路径必须解析在 inputDir 外，避免 checkpoint 自破导入清单。配置结构错误（缺 jdbc-connection、空必需字段等）在预检/H2 正例前给出类型化错误；不以工具 `syncConfigWithDb` 的改写入参作为身份来源。模型 `relativeToMigrationFile` 只影响迁移资源空间里配置引用的解析。

### D3 — 身份字节、清单、状态归属与状态文件

身份结构有固定版本号和类型标签，字段排序/长度编码确定，不做 Java 默认 `toString`/HashMap 顺序或平台默认 charset；输入清单按规范化相对路径排序，路径分隔统一、拒绝 symlink 或不可读目录，不改写原工具读取的文件。计算身份时读配置/文件各一次；执行时还要在调用工具前再一次验证当前身份仍等于本次预检身份，任何改变即类型化拒绝。若后端读取与预检之间仍存在外部竞态，只承诺“调用前 mismatch 拒绝、调用后数据效果 at-least-once”，不宣称数据库/文件系统快照隔离。

checkpoint 身份进入 `EtlTaskState`/`EtlTaskStateStore` 的兼容扩展：无身份调用的原 CLI 仍能读**无身份旧文件**并保持行为；若文件含非空 `jobIdentity` 而调用者未提供身份，必须 fail-closed 类型化拒绝，不能忽略后跳过或改 progress。迁移调用必须有身份；迁移遇到非空旧状态缺身份是错配，不降级为允许；无 checkpoint 的原 CLI 新建仍是无身份旧文件。state JSON 还要保存作业类型/身份版本以拒绝跨 import/export 同路径复用，并单独保存不属于 job identity 的 ledger 归属绑定。迁移**任何前行开始前**先只读核验归属：新 attempt 只有“无状态文件”可通过（同 job 身份但已存在任何状态也不自动拿来续）；repair 的继续分支才允许同 job 身份且未 completed 的旧 attempt 状态，通过后先写归属到新 attempt（只写 checkpoint 元数据）再调用 loader；completed 核对只接受归属完全等于被修旧 attempt 的完成标记。`EtlTaskStateStore.complete()` 必须同时写 completed 和 completionBinding，普通 save 只写 progress/当前归属；不能出现 completed=true 但归属仍是另一个 attempt 的混合状态。普通迁移 attempt 遇到 completed checkpoint 不能直接执行工具的 “already completed skip” 并记一次新 SUCCEEDED；只有 D6 归属一致的显式 repair 完成核对分支可以登记，且核对只读状态，不改 checkpoint。

### D4 — 事务/锁与执行顺序

engine 在构成 unit 前识别 batchJob 并强制采用既有 non-transactional unit（等价于不改数据库方言能力的 per-changeset suspended scope），随后才写 RUNNING/change 行；工具执行期间不释放迁移锁，不在工具未终止时写 change SUCCEEDED。锁丢失/边界检查沿用既有 help；不得以后端内部并行线程当作脱离迁移锁的并行命令。工具关闭 DataSource/线程池后再做终态结算；关闭失败也按调用后失败处理。

`repair RESUME` 也必须用同一个 `usesSuspendedUnit(changeset)` 判定：含 batchJob 的 changeset 即使方言 `setSupportDdlTransaction(true)` 或强制 dialect capability 返回 true 也进入 suspended resume，并从恢复判定中移除仅按方言能力的整类拒绝；不含 batchJob 的既有 changeset 仍沿用原限制。工具每表内部并发改为本次调用自有 executor，绝不 destroy `GlobalExecutors`。本次调用独占的数据源/连接由工具自身拥有并能在取消时 fence：先置 closed 拒绝新连接，再关闭全部已借出/open JDBC Connection，随后 shutdown executor。正常完成、失败和取消的 finally 都关闭资源；关闭连接/数据源失败本身是在完成前的 post-execution 失败（只有真实完全关闭才能算资源清理成功）。关闭后用**无超时**等待所有提交任务和线程实际终止；任何线程仍活时 wrapper 不得写 SUCCEEDED、不得写 DIRTY 后假装释放（保持锁与续租，命令不返回，fail-stop）；实际线程终止后才继续结算。连接关闭必需先于等待，因为卡住的 JDBC 调用可能忽略 interrupt，只有关闭其连接/fence 才能阻止后续提交并让其退出；测试用故意忽略 interrupt 的 worker 证明等待确实发生且关闭已 fence。取消令牌从当前 `MigrationLeaseRenewer`/lease registry 的线程安全状态导出：续租失联、显式 lease lost 或 worker 的 `checkHeld` 失败都使下一次提交闸门闭合；loader/consumer 在每个待提交 chunk 入口检查并抛专用取消错误。无法撤回的已进入提交 chunk 如实作为 at-least-once 残留，不声称失锁后的数据原子性。

### D5 — 只读预检与 dry-run 结果

预检代码放在迁移层，不复用 `ImportDbTool.execute`/`ExportDbTool.execute` 的任何写入阶段；可复用的仅有配置 POJO、并发参数静态校验和只读 JDBC 元数据/计数。只读连接设置/关闭严格 try-with-resources；只用 SELECT/元数据，不调用 loader/consumer/state store；不创建输出目录或文件。静态 allowlist 按 D8 实现，检测到未知/动态属性或表达式时 fail-closed 并带结构化字段名，不执行表达式、不静默变 skip。预检返回只读摘要供 preview/report/tests（表名、计划读介质量、输入文件/缺失项、行数/不可用说明），但不把整行数据或凭据放进事件/错误。

成功 `dryRun=execute` 事件可走既有 skipped/终态语义并保持四个数值合理；任何 ledger/state/output/目标表写入断言必须独立采集前后快照。锁租约内部 bookkeeping 不作为违反零账本写（与 WI1 一致）。

### D6 — 幂等证明、边界失败与显式继续

自动续跑的条件由静态配置、目标 DB 元数据和已存在的 checkpoint 身份共同证明：模型 `resume=keys`；每个会执行的导入表有非空 key field 且该表实际插入路径启用 duplicate filter/update（全局 `checkKeyFields=true`），无过滤/转换/钩子和无元数据注入；并且实际查询到的每组有效 key 的每列都 NOT NULL，且该列集被目标表主键或唯一约束**恰好**覆盖（唯一超集不证明 key 子集唯一）。metadata 不可读/约束不匹配/含有无法判定的虚拟或生成列时拒绝；`allowUpdate=false/true` 本身不算幂等。`resume=keys` opt-in 还是作者对恢复期间源行/键不变、没有触发器或并发写入者改 key 的声明；引擎只可验证 schema 约束，不能假装验证数据/触发器不变。判断应在调用工具前完成并用于选择“传现有 stateFile 并续跑”或“类型化拒绝”。新作业第一次无 checkpoint 可用同一工具执行；其失败统一 DIRTY，由操作员决定 repair。负例必须包含 nullable/无唯一约束的 keyFields（不能因为 field 名相同就允许），证明即使 replay 发生 NULL 键重复也不会被当作幂等目标接受。

`EtlTaskStateStore` 已有“数据先提交、checkpoint 后写”的窗口不能修成 at-most-once；本 WI 通过身份+幂等键+检查点前后断言证明**至少一次重放是安全的**，不宣称数据 exactly-once。非幂等/无键/动态配置的 checkpoint 不传给工具，不自动清理旧文件；错配诊断只报告类别和结构摘要，不回显旧文件内容/secret。

显式 repair 的窄口应让 `recoveryGate` 能描述可用性并在 `repair RESUME` 写入前验证同一套 D6 证明，只有此前已成功 change 全部 guard SATISFIED 时才走新 attempt。普通 migrate 的自动恢复不得因引入 batchJob 而放宽。若实现不能用现有 credit 证明，不允许把 `Atomicity` 改为单语句或伪造 guard SATISFIED 来绕过。

**完成但未登账窗口**：工具 `stateStore.complete()` 在 ledger SUCCEEDED 之前。若子进程在两者间被 kill，或 ledger/证据写失败，则 history 是 RUNNING/DIRTY 而 checkpoint 已 completed。普通 migrate/validate 不自动把它变 SUCCEEDED；操作者显式 `repair RESUME` 时，仅当该版本/change 的旧 attempt 存在、checkpoint 类型和完整身份匹配当前模型/输入、JSON 完整且工具完成标志已设时，走“completed checkpoint 核对”分支：不调用工具、不写/删 checkpoint、不重新搬运，只补记该 change 的 SUCCEEDED 证据并完成 ledger 终态；如果身份/模型漂移或历史不是同一次作业，则拒绝，必须由操作者走人工证据/其他 repair。核对分支不能把任何 `completed=false` 或仅有 `.tmp` 的状态当完成；要覆盖“完成标记写后即 kill”和“证据写失败”两测试。

### D7 — 失败分类、补偿和事件

调用工具的 try/catch 边界必须覆盖同步 execute、状态提交、工具线程终止和数据源/连接关闭。任何调用后失败（包括已知部分提交、连接丢失、状态写错、关闭失败）都包成带 change id/version/原因类别的 `ERR_DB_MIGRATION_BATCH_JOB_PARTIAL_FAILURE` 类错误并让 history DIRTY，不让已有 loadData/SQL 的旧错误码混用。锁丢失是 blocking 错误，不转为可结算的 DIRTY/SUCCEEDED（没有有效租约不写账本）；工具取消后不得再开新提交，等待线程终止后向上抛 LOCK_LOST。调用前类型化 guard 错误按零效果 FAILED（or no history write in dry-run）。`FailureDisposition` 的早分支要识别 batchJob 错误，即使 `executedPrefix==0` 也不能清理为 FAILED/自动补偿。成功项之后后续 change 失败时，batchJob 仍默认不可逆并照常参与不可补偿 front 判定；有 compensate 则按既有 inverse 契约。

状态证据写入在工具成功之后、history SUCCEEDED 之前；证据写失败按 post-execution evidence 失败既有规则变 DIRTY 而不是假 SUCCEEDED。`sourceFingerprint` 旧四字段 codec 不变；新增根键名固定，记录 identity version/type/config path+checksum+byteCount、watermark（如有）、清单的 path/byteCount/checksum/缺席结构标记。不得放配置全文、password、JDBC URL、数据值或文件内容。metrics 规则见 Goal 10；失败/未调用不改写上一事件值，不发布 chunk 事件，不为不适用写 0。

### D8 — dry-run/续跑静态子集

接受 `dryRun=execute` 或授予自动续跑资格前，对读出的强类型模型和 XPL 节点做结构检查：所有条件/前后钩子/每表 filter/transform/自定义 sql 必须为空；表集合和字段集合必须由配置显式给出（`importAllTables/exportAllTables=false`；所有 `importAllFields/exportAllFields=false`；表有显式字段/列声明）；参数不能是待求值表达式。输入文件按 config 的既有命名规则读取，导入逐条解析计数、导出只读 `COUNT`，均不得触发 `before*/after*`。缺失必需源文件在 dryRun=execute 报可达性错误；正常执行仍保留工具的“缺文件跳过表”语义并在身份中记缺席项。动态配置正常执行可以，但必须拒绝无证明续跑；其首次失败 DIRTY。

### D9 — 吞吐与验证口径

吞吐只测 H2 下真实 `<batchJob>` 经迁移入口执行（不用伪造对象绕过），至少一条 **1,000,000 行**级导入测量（生成稳定 CSV，记录行数/字节数/batchSize/并发/耗时/heap 参数），用相同机器/口径记录 rows/s 与 MB/s，并与同 H2 直接工具执行或 WI22 基线口径对照；结果写 analysis，不把磁盘/CI噪声差异当承诺。必须自动测试的不只是慢 benchmark：至少一个普通的 H2 批量导入（可并行、每 chunk commit）与一个 H2 导出正例，且测试断言最终 DB/文件内容/计数。

**确定性真实 kill**：后端回调 SPI（观察与提交前取消检查的接口）定义在 **`nop-batch-exp`** 这一下层，不能由工具反向依赖 migration 的接口；迁移层实现适配器把许可/取消委托给当前 lease，另把测试观察器交给它，再从迁移引擎的测试扩展点经工具 setter 注入。生产无观察者且回调默认 inert，零行为变化。工具把完成回调放在 backend 的 chunk 提交完成之后、`EtlTaskStateStore.saveStateFile()` 之前；测试子进程到达“提交后 checkpoint 前”点写一行 ready 信号并阻塞等待，父进程看到信号后对其发 SIGKILL（不是模拟异常/normal exit）。观察点只用于证明真实窗口，不是数据路径的一部分。另用 `executeChange` 完成后的 crash 注入点覆盖 completed-checkpoint-before-ledger；失锁测试可在工具运行中通过同一观察/阻塞点令 lease 过期并验证取消闸门。所有 kill 断言检查非零/信号退出、state 仍落后于已提交 DB 行、`.tmp` 不被当已确认 checkpoint。这样 kill 测试不靠 DB polling 猜微秒窗口，也不靠固定 sleep。

## Execution Plan

### Phase 0 — 计划与 review
- [x] R1 独立 plan reviewer 全文评审（`wi3-plan-reviewer`，read-only，不同 task id）返回 1 Blocker + 10 Major；已按下表 Review Record 逐项写入修订。
- [x] R2 复审 R1 全部关闭；`wi3-plan-approver` 独立窄范围核实 R2-B1/M1/M2/M3 全部关闭并给出 APPROVED。Plan Status 转 active，开始实施。

### Phase 1 — 模型、注册、声明与预览（无执行副作用）
- [ ] 按 D1 修改 `migration.xdef` 源模型，加入仅批准属性的 `<batchJob>`；经 ib-run 重新生成 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_BatchJobChange.java`，保留并演进非生成薄模型 `BatchJobChange.java`；不改其他生成文件。
- [ ] 保留并演进非生成 `BatchJobChange extends _BatchJobChange` 薄模型（与 `LoadDataChange` 同形），只经 ib-run 重新生成 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_BatchJobChange.java`；不得删除生成物/手写生成物。新增 Handler/注册：`ChangeTypes.ALL` 含 22 类，statement kind 有 BATCH_JOB；scanner、`DefaultChangeContracts`、registry、render/preview、inverse 接入。strict XML/JSON 错误/二选一/空值/未知属性测试。
- [ ] D2 配置解析测试：非 VFS/绝对/穿越路径拒绝，relative-to-migration 子目录根正确，原 import-db/export-db schema 配置不变；预览不泄露密码、不执行。

### Phase 2 — 身份、manifest 与 checkpoint 绑定
- [ ] 实现版本化 canonical 身份/输入清单/状态绑定（迁移层+BatchExp 状态兼容扩展），生成/加载同一原始字节；类型化错误码在 owner 文档列全。
- [ ] 测试：配置字节/有效参数/路径/stateFile/类型/水位/清单字节/新增/删除/缺席→出现全部改变身份；canonical 排序/长度/编码稳定；无身份旧 checkpoint 和异身份拒绝且不改目标/不清旧文件；CLI 读无身份旧文件正例、读带身份新文件 fail-closed 负例。
- [ ] 状态 ledger 归属绑定：新 attempt 拒绝任何既有状态（同身份也不复用），只有显式 repair 继续分支可绑定未完成旧状态到新 attempt；完成时原子写 completed+version/change/original attempt 归属；changed repeatable 新 attempt、另一版本共享 stateFile、旧 attempt completed 的事实都不能通过新 attempt 的核对；旧 attempt completed 的 repair 核对不重绑/不写 checkpoint。覆盖 stale completed checkpoint 负例。
- [ ] 导入清单覆盖 inputDir 全部常规文件并包含缺席引用；symlink/不可读输入/文件名逃逸 fail-closed；stateFile 及其 `.tmp` 落在 inputDir 的任何形式在调用前拒绝（含测试）。记录结构证据不含 secret/data。

### Phase 3 — dry-run 与静态证明
- [ ] 实现迁移层独立只读预检/COUNT/CSV 流计数，未调用后端 execute；静态 allowlist/unsupported 类型化；缺失必需输入/目标或来源不可达失败前零写。
- [ ] H2 import/export dryRun=execute/skip 测试：目标表行集、输出文件不存在且内容不变、stateFile 及 .tmp 不创建/不变、ledger/history/change 无新写；动态 XPL/all-fields 等负例不求值不搬运。
- [ ] 证明 dry-run 仍能计划合法静态 import/export（含并行/字段/格式配置）且 preflight 行数与实际执行成功结果一致（只比数量，不泄露值）。
- [ ] 正常 `migrate` 对 `dryRun=skip`（默认）和 `dryRun=execute` 都实际搬运；仅 `migrate --dry-run` 下 skip=零读/零搬运、execute=只读预检零搬运。所有三种路径有独立回归。

### Phase 4 — 执行、锁、失败与证据
- [ ] 接 engine 执行入口：生成同步语句、非事务 changeset 分派、runSuspended/lock 保持、工具完毕后结算；阶段外置错误捕获。加入成功 H2 导入/导出经 XML 的端到端测试（实际读取/插入/写出）。
- [ ] 工具资源归属：ExportDbTool 补 owned DataSource close；两工具将表内并发改为本次调用自有 executor，数据源加可 fence 的 managed close（拒绝新连接+关闭全部已借出连接）；不关闭 GlobalExecutors。测试连接/线程关闭、取消时连接先行关闭解除卡住 JDBC、故意忽略 interrupt 的 worker 使 wrapper 不提前结算；关闭/终止失败在结算前报错，若线程真实终止无法证明则保持锁不结算（fail-stop）。补齐 `nop-batch-exp` 回调 SPI + 迁移适配器，生产默认 inert。成功写 D7 结构化证据 + sourceFingerprint；validate 捕获配置字节/导入清单漂移；旧 codec/无 schema 扩展/不发 chunk 事件/成功与失败 metrics 语义测试。失败（模拟首个/后续 chunk 已提交、状态写失败、工具抛错、关闭失败）DIRTY；调用前错配 FAILED 零写；错误/日志不带 secret/值。
- [ ] 默认不可逆测试；声明 `<compensate>` 的 H2 rollback 成功及失败类型化；repair 对非幂等/缺身份/动态 config 不适用，对其他 change retry 规则回归；成功前 change guard 要求不退化。
- [ ] 验证 contains-batchJob 的 `supportDdlTransaction=true` 也不进外层 ledger 事务，且不把工具提交说成 ledger 回滚；同方言的 repair RESUME 也走 suspended 而不是被旧方言硬拒；并发第二个迁移在作业期间拿不到锁。
- [ ] 失锁测试：作业运行中令 lease 丢失/过期，确认提交闸门在下一 chunk 前闭合、无新增数据提交、工具线程真实终止、history 不写 SUCCEEDED；已进入提交的 in-flight 残留按 at-least-once/DIRTY 说明。断言正常长作业续租保持锁。独立测试故意阻塞/忽略 interrupt 的 worker 与关闭连接的 fence，证明不是仅靠超时返回。

### Phase 5 — 真实 crash 窗口、续跑与吞吐
- [ ] 独立子进程真实 `<batchJob>` 导入首次执行，在一次数据 chunk 已提交后、对应 checkpoint 替换前由父进程 SIGKILL；检查 history 残留/恢复不自动成功、checkpoint 旧值落后 DB、.tmp 不充当已确认状态。
- [ ] 用 `resume=keys` + NOT NULL/唯一约束、同身份显式 repair RESUME：最终目标按预期键集合唯一且行数正确，证明已提交 chunk 被安全重放；nullable/无唯一/NULL 键、无键、异身份、输入变体、动态 config 均不得继续。Collation 负例：H2 `VARCHAR_IGNORECASE`/定长 CHAR/非文本 key 或无法证明 exact collation 一律拒绝且不调用 loader；准备含大小写/尾空格既有 key 的测试数据证明不接受非 exact 比较，而不是让 duplicate filter 漏判后撞唯一键。另测 kill/证据失败发生在 checkpoint completed 之后、ledger SUCCEEDED 之前：普通恢复不 SUCCEEDED；显式 repair 只核对**归属为被修旧 attempt**的完成、不再调用工具（目标行/工具计数观察）并补齐证据；旧 attempt 成功 checkpoint 被新 repeatable attempt/另一版本共享 stateFile 企图当完成证明时拒绝。记录“N 行数据可能执行 >N 次底层 INSERT，只有最终键集合/幂等效果唯一”，绝不写效果 exactly-once。
- [ ] 导出失败/半输出不续跑（现有拒绝保持）且 history DIRTY；正常导出正例从 XML 通过。记录真 kill 的进程退出信号/产物/状态快照。
- [ ] H2 吞吐 measurement 与 analysis：至少 1,000,000 行导入（数据规模、耗时、rows/s、MB/s、参数、heap/CPU 范围），可复跑命令/脚本与原始输出入 `_tmp/`/analysis；不做真库结论。

### Phase 6 — 文档、门禁、独立 closure audit 与提交
- [ ] owner doc/design 02/03/04/roadmap/analysis/daily log 同源同步：模型属性、二选一、静态子集、resume/repair 边界、at-least-once、证据/度量、非目标与真库限制。roadmap 仅 WI3 状态变更，WI6/WI4/WI5 保持未做。
- [ ] 只清理本 WI 的临时/旧脚手架；不碰其他 dirty/untracked 工作（保留 BatchJob 以外无关修改）。
- [ ] focused 测试 + `nop-persistence/nop-db-migration` 全模块经 ib-run/surefire fresh XML 记录类/测试/0/0/0；若改 batch-exp/state 则相应模块/focused 回归，记录不把无关基线失败算成功。运行 `check-plan-checklist --strict`、anti-hollow、doc-link/redundancy。fresh XML/log 与 plan/roadmap 文本核对。
- [ ] 独立 closure auditor（不同 task id，只读）核验实现、测试、证据、文档、退出条件；修完所有 Blocker/Major 后最终 APPROVED。只有取得 APPROVED 才标 Plan completed/roadmap WI3 done。
- [ ] 审查 staged diff（只 WI3-owned 文件），提交代码与文档（或合理拆成 code + docs 两个提交，均只含本计划范围）；记录 commit hash 与闭环证据，结束 WI3。

## Exit Criteria（总体）

- `<batchJob>` strict XML/JSON 可解析、22 个公开 change/7 个 kind/scanner/registry/preview 全部接通；importConfig/exportConfig 严格二选一；旧 CLI 配置格式和正常工具语义无回归；生成文件只由源模型生成。
- H2 经迁移入口的导入/导出正例实际生效；并发/批量/流式由原工具保持；每作业自有 executor/连接资源真正关闭，Data Source 可 fence；batchJob changeset 不进 ledger 可回滚事务；工具未终止/失锁/关闭失败不写 SUCCEEDED，无法证明终止时不结算并保持锁。
- 全量身份覆盖 config/有效参数/输入清单/state/水位；错配 checkpoint、类型错配、输入增删改、配置漂移均类型化拒绝，目标与旧 checkpoint 不改；无身份旧状态不降级接受。checkpoint 独立绑定 version/changeId/original ledger attempt，新 attempt 不复用任何旧状态；stale completed 旧 attempt 不能为新 repeatable/共享 stateFile attempt 作证。
- dryRun=execute/skip 对目标表、输出文件、stateFile/.tmp、ledger/history/change 零新写可测；动态配置明确拒绝而非静默 skip；行数/可达性预检来自无副作用的静态只读路径。
- 确定性回调真实 SIGKILL 落在数据提交后 checkpoint 替换前；checkpoint 旧值可证、恢复不假 SUCCEEDED；相同身份+归属+幂等键/DB 约束与 exact H2 collation 证明后显式续跑，最终键集/行数正确；completed 但未 SUCCEEDED 的旧 attempt 仅能由归属一致的 repair 核对登记；无键/动态/错配/NULL/非 exact collation 不续跑并 `repair` 准确不适用；导出 half-output 不续跑；所有调用后失败 DIRTY。
- 默认不可逆与显式 `<compensate>` 契约有正负测试；结构化证据在既有 CLOB 且 config/清单漂移被发现，无 schema 扩展、无 password/值泄露；终态 metrics 遵守可证/null/无 chunk 事件规则。
- H2 吞吐记录在 analysis 且有可复跑测量口径；owner/design/roadmap/log/plan 文本一致；focused+全模块 fresh XML 达标；plan checklist/anti-hollow/doc gates 记录真实结果；独立 closure audit APPROVED；提交只含本计划范围并记录 hash。

## Closure Gates

1. 先有独立 plan review APPROVED；实施后所有 Blocker/Major 关闭且计划状态实时更新。
2. fresh XML 类/测试/0 failure/0 error/0 skip 和日志；batch-exp/state 涉及模块绿色或明确 unrelated baseline（不得算作 WI3 成功面）。
3. 真实 kill 子进程证据、幂等续跑结果、dry-run 前后快照和吞吐原始记录都可复跑。
4. 独立 closure audit（不同 task id）最终 APPROVED；文档/roadmap/commit hash 同一真实状态。
5. staged diff 与 commit 边界核对；不夹带既有 scaffold 以外的无关 dirty/untracked 工作。

## Review Record

- **R1（2026-12-28，`wi3-plan-reviewer`，read-only）：NOT APPROVED，1 Blocker + 10 Major。修订如下，待 R2 复审；当前仍为 draft，不实施产品代码。**

| # | 判定 | 修订落点 |
|---|---|---|
| R1-B1 | `completed=true` 后、ledger SUCCEEDED 前 crash 无合法恢复 | Goals 5/7、D3/D6/D9、Phase 5：显式 repair 的同身份 completed 核对分支，登记不重跑；completed 后 kill/证据失败测试 |
| R1-M1 | DDL 方言的 repair RESUME 被原生能力门拒绝 | Goals 3/7、D4、Phase 4：普通/repair 共用 suspended 判定，移除 batchJob 的方言硬拒，强能力方言测试 |
| R1-M2 | 长作业失锁无取消/fail-safe | Goals 2/3、D4、D7、Phase 4：线程安全取消闸门在每 chunk 提交前，等待终止、blocking LOCK_LOST、失锁测试与 in-flight 残留诚实边界 |
| R1-M3 | 仅 keyFields 不证明幂等（NULL/重复/非唯一） | Goals 6、D6、Phase 5：`resume=keys` opt-in + 实际 DB NOT NULL/唯一约束同列集证明 + 触发器等作者契约；nullable/无唯一/NULL 负例 |
| R1-M4 | stateFile/.tmp 在 inputDir 内自破清单 | Goals 1/5、D2/D3、Phase 2：规范路径 containment 拒绝并测试两路径 |
| R1-M5 | dryRun=skip 被写成会禁用正常迁移 | Goal 8、D8、Phase 3：dryRun 仅约束命令级 `migrate --dry-run`；正常 migrate 始终执行的 3 路径回归 |
| R1-M6 | 假设工具自行关闭 Export DataSource/共享池 | Goals 2、D4、Phase 4：补 Export owned close，表内并发改每作业自有 executor，绝不关闭 GlobalExecutors，关闭失败测试 |
| R1-M7 | 无确定性数据提交后/checkpoint 前 kill 点 | Goal 9、D9、Phase 5：默认 inert observer 经测试可注入 runner 到工具，提交后 checkpoint 保存前 barrier，SIGKILL 真进程；completed/ledger 与失锁复用其他点 |
| R1-M8 | 无身份旧 CLI 可读并改带身份新 checkpoint | Goals 5、D3、D6、Phase 2：调用无身份遇带身份文件 fail-closed；无身份旧文件读正例与带身份文件负例 |
| R1-M9 | 把非生成薄模型说成生成物 | D1、Phase 1、文件清单：仅重新生成 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_BatchJobChange.java`，保留并演进非生成 `BatchJobChange.java` |
| R1-M10 | 100k–200k 吞吐不够百万元级证据 | Goal 9/D9/Exit、Phase 5：至少 1,000,000 行 H2 导入测量、参数与原始输出可复跑，不作真库结论 |

- R1 的 1 Blocker + 10 Major 均已在模型、执行/恢复设计或验证清单中给出明确机制，无仅口头描述；R2 需核对实现边界可落地，尤其 completed 核对、失锁取消和每作业 executor/连接关闭。

- **R2（2026-12-28，`wi3-plan-reviewer`，read-only）：R1 的文本修正已确认，但仍 NOT APPROVED（1 Blocker + 3 Major）；本轮按该 reviewer 为最终完整审查轮，以下修订由实现前独立窄范围确认与 closure audit 复核。**

| # | 判定 | 修订落点 |
|---|---|---|
| R2-B1 | completed checkpoint 未绑定 ledger attempt，旧成功可替新 repeatable/共享 stateFile attempt 证明 | Goals 5/7、D3/D6、Phase 2/5：新增独立 ledger 归属绑定 version+changeId+original attempt+phase；新 attempt 不复用任何已有状态，只有 repair 继续可重绑旧 incomplete；completed 核对必须归属等于被修旧 attempt，新 attempt 只登记，stale 负例 |
| R2-M1 | 观察回调接口放 migration 会把依赖指向 batch-exp，形成反向依赖/环 | Goal 9、D4/D9、Phase 4/5：SPI 放 `nop-batch-exp`（cancel gate + after-commit observer），migration 实现适配器并注入，无反向依赖 |
| R2-M2 | bounded wait 超时后可仍有写线程却释放锁/结算 | Goals 2/3、D4/D7、Phase 4：取消先 close/fence 自有 DataSource（拒绝新连接并关 open connections），再 shutdown executor并无超时等待真实终止；线程仍活则保持锁/不结算 fail-stop；故意忽略 interrupt worker 测试 |
| R2-M3 | key 约束证明忽略数据库 collation/Java 字符串比较差异 | Goal 6、D6、Phase 5：本 WI 仅证明 H2 普通 VARCHAR + 可核验 exact collation，拒绝 VARCHAR_IGNORECASE/CHAR padding/数值日期/不明排序；负例含大小写与尾空格 |

- **R2 关闭确认（2026-12-28，`wi3-plan-approver`，read-only，独立 task id）：APPROVED。** B1 的 completed 核对归属为被修旧 attempt、新 attempt 不复用旧状态；M1 的 SPI 在 `nop-batch-exp` 由 migration 适配；M2 的连接 fence+无超时等待+fail-stop 保持锁；M3 H2 普通 VARCHAR 可核验 exact collation 限制均已落实。允许进入实施。

## Deferred But Adjudicated

- **真库事务/吞吐**：不在本 WI 本地 H2 证据面，交 WI5 真库矩阵；不能用本 WI 结果宣称 MySQL/PostgreSQL/SQL Server 上的原子性或速度。
- **导出续跑**：现有输出 consumer 明确 fail-closed 且没有幂等文件目标协议；WI3 记录拒绝与 DIRTY，不用删除旧输出来伪造续跑。
- **数据库快照/自动水位检测**：不会以迁移层生成快照作为承诺；作者 `sourceWatermark` 只是身份/前置声明，不证明 DB 内容未变。
- **精确 insertedRows**：原工具没有逐轮插入回执，保持 null 比把 processed/history/update 混数冒充插入数更准确；如未来工具有结果 API 再另计划。
- **动态 XPL 配置 dry-run/自动续跑**：当前没有工具级只读求值沙箱，类型化拒绝；正常首次执行仍可用，未来如需支持必须先设计无副作用求值并重审。

## Non-Blocking Follow-ups

- WI5 真库矩阵、WI6 `<batch>`、WI4 收口、WI5 审计均不是本计划完成的前置；本计划不替它们改状态。

## Closure

待实施与独立 closure audit。当前未完成。
