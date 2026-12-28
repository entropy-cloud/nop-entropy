# 2692 WI1 — `<loadData>` CSV 批量加载变更（nop-db-migration v3）

> Plan Status: completed
> 载体：`nop-kernel/nop-xdefs/.../db-migration/migration.xdef`（Protected：xdef/生成管线，plan-first）+ `nop-persistence/nop-db-migration` + `nop-dao`（新增 JDBC batch 入口）。路线图：`ai-dev/backlog/nop-db-migration-v3-roadmap.md` WI1。

## Current Baseline

1. v3 路线图 WI1 要求：外部 CSV→分块批量插入；账本按文件指纹 exactly-once（checksum+行数+字节数）；缺省不可逆、显式 `deleteKey` 生成 delete 补偿；`dryRun="skip|execute"`；路径穿越防护；`InsertDataHandler.escapeValue` 复用；chunk 事务与 DIRTY/repair 挂钩。
2. xdef 变更类型清单当前注册 20 个公开类型（`ChangeTypes.ALL`；本轮加入 `LOAD_DATA`），`sqlFile`/`batchJob` 仅 xdef/生成模型骨架，未注册 handler（WI2/WI3 各自计划承载）。生成模型在 `model/_gen`，经 `nop-persistence/nop-db-migration/nop-ib.tasks.json` 的 precompile 任务再生成。
3. `MigrationHandlerRegistry.register` 要求 `ChangeDeclarations` 完整；`Reversibility.IMPOSSIBLE` 不得提供逆生成器，非 IMPOSSIBLE 必须提供。
4. `MigrationValidator.validateVersions` 只比较 history checksum；变更级 checksum 存于 `NopDbMigrationChange.checksum` 但 validate 不重比。漂移检测需新增校验路径。
5. 账本 `NopDbMigrationChange` 既有列族：`beforeImageStatus/Kind/Reason/beforeImage`（CLOB）。**F17 复核结论**：`beforeImage` CLOB 可存 JSON 证据；以结构化子键 `sourceFingerprint` 承载 `algorithm/checksum/rowCount/byteCount/resourcePath`，任务列 `beforeImageStatus=NOT_CAPTURED`、`beforeImageKind=FINGERPRINT`、reason 固定短语；不新增列，满足"零 schema 扩展"。
6. `INSERT` 执行面：`IJdbcTemplate` 无 batch API（`runWithConnection` 被零裸 JDBC 门禁禁止在 nop-db-migration 使用）。`nop-dao` 的 `JdbcBatcher` 是既有 batch 实现；在 `IJdbcTemplate` 增 `executeBatch(List<SQL>)`（默认循环回退，`JdbcTemplateImpl` 用 JDBC batch 覆盖）为本计划必要平台复用面。
7. H2 `supportDdlTransaction=false`（DDL 隐式提交），非事务路径失败按成功前缀判定。`FailureDisposition` 在 `executedPrefix==0` 时写 FAILED；loadData 在第 N 个 chunk 失败且前面 chunk 已提交时须显式标记"部分效果"，落在 DIRTY（不新增历史状态）。

## Goals

1. STRICT 档新增 `<loadData>`：`tableName/file`（必填）+ `charset/separator/quoteChar/header/relativeToMigrationFile/batchSize/maxBytes/maxRows/deleteKey/dryRun` + `<column name header index type optional>` 映射。
2. **严格列绑定（F2）**：`header=true`（缺省）只按文件表头标签绑定（`column.header`，省略=`name`；文件列顺序与 `<column>` 声明顺序无语义）；扣除起始 BOM 后原样匹配，不 trim/不改大小写；空标签、重复标签、重复绑定、缺必需列在首插前类型化失败；`optional=true` 且整列不存在时从 INSERT 列清单省略（数据库 DEFAULT 生效），表头存在但空单元格仍是值；`header=false` 每列必须显式 0-based `index`，声明顺序无语义，所有行字段数一致，越界类型化失败；`header`/`index`/`optional` 冲突或组合非法 fail-fast。
3. 流式 CSV 解析 + `InsertDataHandler.escapeValue` 类型转换/转义；`batchSize` 分块 JDBC batch；`header=true` 未声明来源列只进入 plan 诊断，绝不自动 INSERT/建列；失败在已提交前缀存在时留 DIRTY（可被既有 repair 处理）。
4. 账本 `beforeImage` JSON 证据记录文件指纹（sha256 + 数据行数 + 字节数），重复应用按指纹 exactly-once，指纹漂移为类型化 validate/migrate 失败。F17 专用指纹 codec，不把该 JSON 当 `BeforeImageDocument`。
5. 可逆性：缺省不可逆（validator 报 ROLLBACK_IMPOSSIBLE）；显式 `deleteKey` 声明可逆并生成 delete 补偿（按 CSV 中 key 列值、指纹校验后删除）。
6. dry-run：`dryRun=skip` 不读文件、不执行；`dryRun=execute` 用同一 parser/类型转换预检文件存在、指纹、列绑定、值类型、上限，零 INSERT、零账本写入、零 before-image。迁移级 dry-run 均不写账本。
7. 资源上限（F1/F13）：默认 `maxBytes=64 MiB`、`maxRows=1,000,000` 数据行（不含 header），显式覆盖不得为 0/负数；首插前预检，恰好等于成功、+1 类型化失败；截断引号/多行字段有正反例；不整份 rows 入内存。
8. 度量（F1/F13/F17）：既有 14 事件类型的 `MigrationEvent` 增量可选数值槽 `sourceBytes/dataRows/processedRows/insertedRows`（不适用为空）；成功 loadData `dataRows=insertedRows`，失败事件报已提交与已尝试行数，不伪装成功；更新 design 04 §九、字段白名单与负例测试；analysis 报告记录终态度量，账本不新增度量字段。
9. 路径防护：拒绝绝对路径、`..`、反斜杠、scheme；`relativeToMigrationFile=true` 以迁移 XML 所在目录为根，否则以 VFS 资源根为根（配置了 migrationPaths 时钉在其内）。
10. 新增 H2 测试：正例、上述全部绑定/上限/负例、指纹漂移、路径穿越、类型转换失败、chunk 失败 DIRTY、dry-run 零写、转义哨兵、回滚三分类、F17 codec 负例；XML 聚合计数达标。

## Non-Goals

- 不做 CSV 公式注入导出防护（F4 watch）。
- 不做多表/压缩 CSV、自定义日期格式、表达式列。
- 不改既有 change 类型语义；不新增历史状态或账本列。

## Scope

`migration.xdef` + 再生成模型；`nop-db-migration` main（resource resolver、fingerprint、LoadDataHandler、statement/executor/preview、errors、contracts、scanner、validator、engine evidence hook、inverse）；`nop-dao` `IJdbcTemplate.executeBatch` + `JdbcTemplateImpl` 覆盖；tests；owner doc `docs-for-ai/03-modules/nop-db-migration.md`；daily log。

## Decisions

- **D1**：`<loadData>` 列表列用元素体列表（`xdef:body-type="list" xdef:bean-body-prop="columns"`）+ `<column name header index type optional>`。`type` ∈ {STRING, NUMERIC, BOOLEAN, DATE, TIMESTAMP}，缺省 STRING；`header` 是 CSV 表头标签（省略=name；显式空串是类型化映射错误）；`index` 是仅 `header=false` 可用的 0-based 源字段号（非负 int，每列必填且不得重复）；`optional` 仅在 `header=true` 可用，缺省 false，整列不存在时省略 INSERT 列；`header=true`（缺省）与 index 同给、`header=false` 仍给 column header/optional 或缺 index 均 fail-fast。
- **D2**：`dryRun` 复用 `ScriptDryRun`（F3 两类载体一致）。迁移级 dry-run 下 skip=不读文件不执行；execute=全量校验文件+列映射+逐行类型转换但零插入；真实迁移忽略该属性（正常插入）。
- **D3**：指纹存 `beforeImage` JSON 文档子键 `sourceFingerprint`（D5），header 状态 `NOT_CAPTURED`/kind `FINGERPRINT`；sha256 对原始字节；rowCount 为数据行数（不含表头）。渲染预检单遍扫描产出期望指纹；执行流 `scanVerified` 对同一字节流校验并把执行指纹/资源路径存入上下文，证据捕获只写这组执行值，不在执行后重读文件。漂移检测在 `MigrationValidator`：对已应用版本按历史 `applyAttempt` 读指纹证据并与当前文件比对，problem code `SOURCE_FINGERPRINT_MISMATCH`（ERROR）；读方只经 `MigrationSourceEvidence` 专用 codec，负例证明该 JSON 不会被当作 `BeforeImageDocument`。证据写入失败按事务路径处置：无外层事务的独立 chunk 路径数据已提交，捕获异常进入失败处置，change 写 FAILED 摘要、history 强制 DIRTY（不落干净 FAILED，不假装 RUNNING），由 repair 显式处理；在 `supportDdlTransaction=true` 单元内证据写属于外层事务，失败回滚整个单元（数据与账本成功行消失），走既有 rollback→FAILED 摘要，是干净 FAILED 而非 DIRTY（与 D5 一致）。两条路径都不假装 RUNNING。
- **D4**：不可逆/可逆由静态声明 `EXACT` + 逆生成器运行期判定：缺 `deleteKey` 时生成器抛 `ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE`（与 script 无 compensate 同构），validator 对无 deleteKey 的 loadData 报 `ROLLBACK_IMPOSSIBLE`。有 `deleteKey` 时逆=同型 loadData 标志 `compensate=true`，重新读取 CSV 的 key 值生成 `DELETE FROM t WHERE k IN (...)`（key 唯一性作者契约）；逆变更继承 `maxBytes/maxRows`，执行前校验当前文件指纹与账本一致。补偿删除流经 `scanVerified` 消费并在单一 `REQUIRED` 事务内批量 DELETE：完整校验执行流到 EOF 后才允许提交，render 后改源文件即使行数达到一个或多个完整 batch 也全部回滚、零删除并抛类型化 `SOURCE_FINGERPRINT_MISMATCH`；该事务提交本身抛异常属提交结果未知，按 PARTIAL/DIRTY 处置。
- **D5**：chunk = `batchSize` 条 INSERT SQL，逐 chunk 经 `REQUIRED` 调 `executeBatch`。在 `supportDdlTransaction=true` 单元中已有外层事务，chunk 加入它：任何 chunk/后续变更/证据写失败回滚整个单元（数据与账本成功行一起消失），走既有 rollback→FAILED 摘要，是干净 FAILED，不产生已提交前缀；不得把 chunk 行数提前计作已提交。在 H2 等不支持 DDL 事务的方言上单元是挂起作用域、无外层事务，`REQUIRED` 为独立 chunk 事务：提交成功才累计已提交/已插入；语句失败只回滚当前 chunk，已提交前缀保留并抛 `ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE`（实际已提交行数入 `ARG_ROW_INDEX`/detail）；若该独立 chunk 的语句执行后提交本身抛异常（提交结果未知），即使此前零 chunk 也一律按 PARTIAL/DIRTY。`FailureDisposition` 对部分效果写 `DIRTY`（reason 含 chunk 序号，不含数据值）；无已提交 chunk 且非不确定提交的失败仍为干净 FAILED。
- **D6**：值一律通过 `InsertDataHandler.escapeValue`；错误消息/日志/账本不携带 CSV 数据值（只带文件路径、行号、列名、类型）。
- **D7**：资源解析只用 `VirtualFileSystem`（`/` 开头规范 VFS 路径），不读 OS 路径；`file` 必填非空、无绝对路径、反斜杠、scheme、`.`/`..` 段；配置了 migrationPaths 时解析结果必须在某个根内。

- **D8（F1/F13 上限）**：xdef `maxBytes="!long=67108864"`、`maxRows="!long=1000000"`；`maxBytes<=0` 或 `maxRows<=0` 为 `ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG`；超限为新增 `ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED`（带 changeId 与 detail，不含数据值）。上限在流式预检中逐字节/逐数据行计数，预检完整扫完才进入首插；执行流 `scanVerified` 也带同一上限复核。`maxBytes` 是原始字节数（含 header/BOM/行尾），`maxRows` 只计数据行；恰好等于成功、+1 在零插入前失败。常量内存证明用显式覆盖 `maxRows=801000`、`maxBytes=200 MiB`（800,000 行 53.6 MB fixture，留余量只为避免上限门禁遮蔽内存结论，默认值不变）。
- **D9（F2 未声明列）**：`header=true` 的未绑定来源表头不进入 INSERT；它们写入 `LoadDataStatement` 的 plan/预览 note（结构字段，不含任何数据行值），不自动建列或导入。
- **D10（F1/F13 度量）**：`MigrationEvent` 增加可选 Long 字段 `sourceBytes/dataRows/processedRows/insertedRows`；不适用为 null（不是 0），不新增事件类型/账本列。loadData 成功时 `sourceBytes=执行指纹 byteCount`、`dataRows=指纹 rowCount`、`processedRows=已尝试转换行数`、`insertedRows=已提交 chunk 行数`，成功终态四值相等；失败时 `dataRows` 为文件总行数、`processedRows` 为已尝试行数、`insertedRows` 只含已提交 chunk；不得把回滚/未提交 chunk 计为 inserted。DDL 事务单元中成功终态 CHANGE_SUCCEEDED 延迟到外层提交成功后发布：执行期行只记内部 uncommitted pending（不进入 insertedRows），单元失败/回滚丢弃事件不发布；成功提交后事件四值仍一致，listener 收到事件时行已可读。独立 chunk/部分失败路径仍只计各自已提交前缀。补偿（删除）不填 insertedRows；其他变更类型保持 null（不沿用上一变更）。已更新 design 04 §九与字段白名单/负例测试。
- **D11（F17 证据 codec 负例）**：`BeforeImageDocumentCodec.decode` 对指纹 JSON 必须类型化 `ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE`；`LedgerBeforeImageProvider.lookup/readDocument` 不得把 `FINGERPRINT` kind/该 JSON 当作已捕获文档。指纹 verdict 仅由 `MigrationSourceEvidence.fingerprintOf` 产出。
- **D12（F17 CLOB/长度/生命周期复核）**：沿用 `app.orm.xml:34-37` 的既有 CLOB domain 与 `:143-150` 的 `beforeImage` 列，不扩 schema；`MigrationLedgerStore.updateBeforeImage`（:1008）以 `state=RUNNING` 为 fencing 谓词且不改状态。`TestLoadDataExecutionSafety` 覆盖 RUNNING 行可写、RUNNING→SUCCEEDED 后 CLOB 仍可读、engine 成功终态可读、无外层事务路径证据写失败得到 DIRTY、DDL 事务单元内证据失败整单元回滚为干净 FAILED；未引入新列或变长规避。

## Execution Plan

### Phase 1 — 计划与 xdef/模型（含 codegen）

- [x] Plan 2692 创建，F17 证据列复核记录（D3）。
- [x] migration.xdef 新增 `LoadDataChange`/`LoadDataColumnModel`/`SqlFileChange`/`BatchJobChange` 类型定义（WI2/WI3 类型只是未注册骨架，不算交付）。
- [x] `nop-ib compile` 触发 precompile 生成模型；新增 `LOAD_DATA` 注册、`SqlFileChange`/`BatchJobChange` 未注册为 handler。
- [x] hand-written model wrappers `LoadDataChange`/`LoadDataColumnModel` 等。
- [x] 按 F1/F2 修订 xdef：loadData 增 `maxBytes/maxRows`，column 增 `index/optional`；重生成模型。
- [x] 修订后的 plan 独立复审通过（不同 task_id；2026-12-28 独立 plan review 记录：已吸收 chunk 事务、执行指纹、常量内存、转义、上限证据、生命周期/DIRTY 处置；本 Closure 记录 closure audit 结果）。

### Phase 2 — 资源解析/指纹/执行面

- [x] `MigrationResourceResolver` + `MigrationFileFingerprint`（流式 SHA-256 + 数据行数）。
- [x] `IJdbcTemplate.executeBatch(List<SQL>)` + `JdbcTemplateImpl` 覆盖（nop-dao）。
- [x] `LoadDataHandler` + `LoadDataStatement`（kind `LOAD_DATA`）+ executor/renderer/preview 分支。
- [x] ledger 证据写入（engine 成功执行后 hook）与读取；validator 漂移检测 + `SOURCE_FINGERPRINT_MISMATCH`。
- [x] 可逆：逆生成器（deleteKey）/validator 不可逆判定 / exec 前指纹校验。
- [x] F2 严格绑定：header 标签重排/异名、BOM、空/重复/歧义、optional 缺列省略、无 header 显式 index、字段数一致、越界 fail-fast。
- [x] F1/F13 上限：默认值/非法值/等值成功/+1 失败/截断引号/多行字段；流式预检在首插前。
- [x] F17 专用 codec 负例；未声明来源列进入 plan 预览 note。
- [x] F1/F13 事件数值槽、终态度量 wiring 与负例测试；design 04 §九更新。

### Phase 3 — dry-run、路径防护与测试

- [x] dry-run skip/execute 语义（`migrateDryRun` 临时置 `isDryRun`，loader 不读 skip 文件）、部分失败 DIRTY 初次实现。
- [x] H2 基础测试：正例/负例/rollback 三分类/路径穿越/类型转换/chunk 失败 DIRTY / dry-run 零写（Round 1 已有 1577 测试全绿）。
- [x] F2 绑定矩阵、F1 限制矩阵、转义哨兵（`'`, `\`, 换行, Unicode, `'); DROP ...`）、多行 CSV 负例（H2 真入回读 + MySQL 方言字面量比较）。
- [x] 全模块测试 + XML 聚合计数：清空 reports 后 like-for-like XML 聚合 147 类/1609 tests/0 failures/0 errors（基线 142/1564 → +5 类/+45 tests；其中 5 个新类含 44 个新测试，既有矩阵同步 +1）；常量内存 800,000 行/96 MiB。

### Phase 4 — 文档、审计与收口

- [x] owner doc `docs-for-ai/03-modules/nop-db-migration.md`（实现语义）、analysis（`2026-12-28-wi1-loaddata-limits-metrics-security-analysis.md`：吞吐/安全/终态度量）、daily log、roadmap 状态。
- [x] 独立 closure audit（不同 task_id）通过（R1/R2 CHANGES REQUIRED 修复后 R3 APPROVED，证据见 Closure）。

## Exit Criteria

- 正例（多类型/引号/分块/BOM/表头重排与异名/optional 缺列/无 header index）通过；负例（路径穿越/类型转换/指纹漂移/chunk 失败 DIRTY/表头重复冲突/越界/截断引号/超限）为类型化失败且在首插前失败。
- 账本 JSON `sourceFingerprint` 写入并可复核；重复 migrate 无重复插入；专用 codec 负例通过；未声明来源列不导入且进入 plan 预览 note。
- 不可逆/可逆/补偿三分类测试覆盖；dry-run 零插入、零账本、零 before-image 且 execute 全量校验；终态度量字段成功/失败/不适用三类有测试。
- XML 聚合 ≥ 基线 142 类/1564 tests 且全绿：实际 147 类/1609 tests/0 failures/0 errors（+5 类/+45 tests；`_tmp/test24-surefire.json`，reports 重建）。
- 三脚本退出码 0（仅有并发已知归因时记录归因）。

## Closure Gates

1. `ib-run test --paths nop-persistence/nop-db-migration/...` 全绿（含 F1/F2/F13/F17 新增测试）。
2. 独立 closure audit（不同 task_id）APPROVED；plan 修订复审记录在案。
3. roadmap WI1 状态与 daily log 记录；doc link/checklist 脚本通过（已知并发红单独归因）。

## Closure

Status Note: completed — WI1 `<loadData>` implementation, owner docs and closure evidence are closed. Independent R1 audit found DDL-transaction chunk boundary and post-render compensation fingerprint defects; R2 found multi-chunk compensation commit, outer-transaction metrics/event timing and doc semantics defects. All three rounds' findings were fixed and the R3 delta re-check returned APPROVED with no Blocker/Major.
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: fresh-session independent closure auditors `wi1-closure-auditor` (R1) and `wi1-closure-auditor-r2` (R2/R3 delta re-check); audit IDs `2692-WI1-CLOSURE-2026-12-28-01` (R1 CHANGES REQUIRED), `WI1-CLOSURE-R2-2026-12-28` (R2 CHANGES REQUIRED), `WI1-CLOSURE-R3-2026-12-28` (R3 APPROVED).
- Audit Session: subagent `wi1-closure-auditor-r2` (fresh session created for R2; read-only; R3 delta re-check in the same session). Initial independent session: subagent `wi1-closure-auditor` (read-only).
- Evidence:
  - Exit Criterion 1 PASS — `TestLoadDataChange` (12), `TestLoadDataBindingLimitsMetrics` (16), `TestLoadDataEscapeArchitecture` (2), `TestLoadDataExecutionSafety` (13) cover bindings, limits, escaping, paths, dry-run, drift, both transaction paths and compensation; 44 tests in the five LoadData classes plus `TestInverseRoundTripMatrix.testRoundTripLoadData` (+1).
  - Exit Criterion 2 PASS — `sourceFingerprint` dedicated codec/negative tests, execution-stream verified fingerprint and evidence capture in `TestLoadDataBindingLimitsMetrics` / `TestLoadDataExecutionSafety`; duplicate migrate no-op and preview note covered by the LoadData suites.
  - Exit Criterion 3 PASS — irreversible/exact/compensated three classes covered in `TestLoadDataChange` and `TestLoadDataExecutionSafety`; DDL-transaction forced-true success/failure, compensation atomicity and deferred metrics covered; success/partial/not-applicable metrics covered by `TestLoadDataBindingLimitsMetrics` and `TestLoadDataExecutionSafety` (1609 tests include all).
  - Exit Criterion 4 PASS — `ib-run test --paths .../TestLoadDataExecutionSafety.java --runner surefire --force --json`: exit 0, run=1609 failed=0 errors=0; fresh XML aggregate 147 classes / 1609 tests / 0 failures / 0 errors / 0 skipped (baseline 142/1564; +5 classes/+45 tests). `_tmp/test24-surefire.json`.
  - Exit Criterion 5 PASS (WI1 scope) — `check-plan-checklist.mjs --strict` on this plan exit 0 after closure fields; full-repo `check-doc-links.mjs --strict` exit 1 with 15 pre-existing error files, none WI1 docs; `scan-doc-redundancy.mjs` exit 0 with no WI1 doc hits.
  - Closure Gate 1 PASS — full nop-db-migration module `ib-run test` run=1609, failed=0, errors=0; tests include F1/F2/F13/F17 cases and forced `supportDdlTransaction=true` DDL-boundary cases.
  - Closure Gate 2 PASS — independent closure audit R3 APPROVED (`WI1-CLOSURE-R3-2026-12-28`), after R1/R2 findings were fixed; plan revision review record retained above.
  - Closure Gate 3 PASS — roadmap WI1 status/evidence and daily log finalized; this plan is completed and all checklist items checked.
  - Anti-Hollow PASS — end-to-end render/strict-binding -> scanVerified execution -> ledger/evidence -> inverse DELETE compensation chain traced; `scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` exit 0, 344 java files, 0 findings (Critical/High/Medium/Low 0/0/0/0).
  - Deferred classification PASS — no in-scope live defect deferred; MySQL real-server escaping/batch throughput remains WI5 real-DB matrix observation (not claimed as WI1 evidence); F4/F7 remain outside WI1; honest H2-only and deferred boundaries recorded in analysis.

Follow-up:

- No remaining plan-owned work. MySQL real-server escape/throughput observation stays in the WI5 real-DB matrix and is not a WI1 live defect; deferred F4/F7 classification is unchanged.
