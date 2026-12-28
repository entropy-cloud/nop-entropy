# WI1 loadData：资源上限、安全边界、常量内存与终态度量证据

> Status: resolved
> Date: 2026-12-28
> Scope: nop-db-migration v3 WI1 `<loadData>` 的 F1/F13 资源与吞吐证据、F17 指纹证据生命周期与终态度量；H2-only。
> Conclusion: 默认上限 64 MiB / 1,000,000 数据行保持；800,000 行、53.6 MB CSV 在 96 MiB 子堆内经两遍流式扫描（校验+执行指纹校验）成功；原始字节指纹与四项终态度量按 design 04 落地，不扩账本 schema。

## Context

- 来源：`ai-dev/backlog/nop-db-migration-v3-roadmap.md` WI1 与 `ai-dev/plans/2692-wi1-load-data-change.md`。
- 回答三个问题：大文件是否在全文件预检和执行两遍都保持常量内存；上限/路径/字面量/证据是否存在可证明的边界；终态度量是否只报已提交事实且不泄露数据值。
- 运行环境：本机 H2-only，`ib-run test` 模块测试 1609 run / 0 failed / 0 errors（closure 修复后 `_tmp/test23.json`；最终 Surefire 证据见 Plan Closure）；真库矩阵不由本轮常规门禁执行。

## 资源上限（F1/F13）

- 默认值：`maxBytes=67108864`（64 MiB 原始字节，含 BOM、表头、换行与引号）、`maxRows=1000000` 数据行（不含 header）。显式覆盖必须 >0，否则配置校验类型化失败。
- 边界证据：`TestLoadDataBindingLimitsMetrics` 的 `testMaxBytesBoundaryRejectsBeforeFirstInsertAndDoesNotLeakValues` / `testMaxBytesExactBoundarySucceeds`、`testMaxRowsBoundaryCountsDataRowsOnly` / `testMaxRowsExactBoundarySucceedsAndHeaderIsNotCounted`。恰好等于上限成功；+1 在首插前抛 `ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED`，零行写入、历史为 FAILED（无数据效果需修复），错误不带数据值。
- 测试用显式小上限只用于快速边界；常量内存测试为避免上限门禁掩盖内存结论，显式设 `maxRows=801000`（800,000 数据行 + 1,000 余量）与 `maxBytes=200 MiB`（53.6 MB 文件的约 4 倍），只在该证明中生效，生产默认值未改。
- 不是整份读入：`LoadDataCsvSupport` 以 `HashingInputStream` 计数/摘要原始字节并逐条读 CSV，单遍扫描既算上限又产指纹；渲染预检与执行验证都走流式读取。

## 常量内存与吞吐（F1/F13）

- 自动门禁：`TestLoadDataConstantMemory.testEightHundredThousandRowsStreamThroughNinetySixMegabyteHeapTwice` 生成 53,600,008 字节、800,000 数据行的 CSV；子 JVM `-Xmx96m -XX:+ExitOnOutOfMemoryError`，先 `scanDetailed` 预检，再 `scanVerified` 带期望指纹执行校验扫描。两遍均读完 800,000 行且退出 0。若保留全部解析行/字段，单行 `name` 已是 64 字符字符串加记录/列表开销，800,000 行远超 96 MiB。脚本最终删除临时 CSV。
- 手工测量（同一 CPU/同一 800,000 行文件、同一 96 MiB 参数）：
  - 子进程内两遍扫描 `scanMs=2826`，约 **566k 行/秒**、输入吞吐约 **38 MB/秒**（53.6 MB × 2 遍 / 2.826 s 为扫描字节吞吐口径的近似；单遍约 19 MB/s）。口径是单线程 H2 兼容方言渲染前置流扫描，不含 JDBC 插入等待。
  - 整个子 JVM 含 Nop 初始化与销毁 `real 5.02s`、user 2.72s、sys 0.28s（GNU time）；因此初始化不是内存结论的噪声来源。
- 限额与并发：单变更仍受迁移锁覆盖，吞吐不代表可并行；未测真库网络/序列化成本（H2-only 纪律）。

## 安全边界

- 路径：`MigrationResourceResolver` 拒绝 `..`、绝对路径、反斜杠与不合法 VFS 路径；`relativeToMigrationFile` 以迁移 XML 目录为根，否则以 VFS 根并按 migrationPaths 钉住。`TestLoadDataChange` 覆盖路径穿越负例。
- 列绑定：`header=true` 按原始表头标签（去 BOM 后不 trim、不改大小写）绑定；`header=false` 强制显式 0-based `index`；重复/空缺/越界/冲突 fail-fast 在首插前。`optional=true` 只在实际列不存在时省略 INSERT 列；存在但空单元格仍是值。
- 转义单一来源：`InsertDataHandler` 字符串值只调用方言 `getStringLiteral(value)`；loadData 执行器不手写第二套 escaper。`TestLoadDataEscapeArchitecture` 源码扫描禁止 loadData 路径出现手工替换/`StringHelper.escapeSql`，并用 `TestLoadDataEscapeArchitecture.testBackslashEscapingDialectGetsDialectLiteralForSecuritySentinel` 比较 MySQL 方言字面量（引号加倍且反斜杠加倍）。有引号/反斜杠/换行/Unicode 哨兵的 H2 真实插入回读在 `TestLoadDataBindingLimitsMetrics.testMultilineQuotedFieldAndEscapedSentinelAreStoredLiterally` 覆盖；MySQL 仅方言字面量层验证，未在常规门禁起 MySQL 容器，故登记为 watch 而非“真库反超已证”。
- 指纹/证据：SHA-256、byteCount、dataRows 取自执行流实际消费的原始字节；`MigrationSourceEvidence` 专用 codec 写入既有 `beforeImage` CLOB 的 `sourceFingerprint` 子键，`beforeImageStatus=NOT_CAPTURED`、`beforeImageKind=FINGERPRINT`、固定 reason，不新增列。`TestLoadDataBindingLimitsMetrics.testFingerprintEvidenceIsNotReadableAsBeforeImageDocument` 证明它不能被当 `BeforeImageDocument` 读取（专用 codec 负例）；`TestLoadDataExecutionSafety` 覆盖执行后改文件的漂移、证据只取执行流指纹、RUNNING→SUCCEEDED CLOB 可读生命周期，以及两条事务路径的证据写失败：无外层事务的独立 chunk 路径 history 为 DIRTY，DDL 事务单元内整单元回滚为干净 FAILED、无 change 行。删除补偿在单一 `REQUIRED` 事务中消费并校验到 EOF 后才提交；执行器 `scanVerified` 的 DELETE 流与 forward 同源，不另取一条绕过指纹的扫描路径；render 后修改源文件即使删除行数达到一个或多个完整 batch，也先回滚零删除并返回类型化 mismatch。
- 错误/日志/事件：超限、类型错误、指纹错误均类型化且不包含 CSV 数据值；`TestMigrationLogFieldContract` 与 `TestLoadDataExecutionSafety` 的计数/快照覆盖 dry-run 零账本写（仅 lock carrier 自身的 lease bookkeeping 可写）。

## 终态度量（F1/F13/F17）

- `MigrationEvent` 只在既有 14 类事件上增加四个可空非负字段：`sourceBytes`、`dataRows`、`processedRows`、`insertedRows`；不适用为 null，不新增事件/账本列，不承载数据值、SQL 或 chunk 进度。
- 成功（`TestLoadDataBindingLimitsMetrics.testLoadDataSuccessMetricsAreReportedOnTheTerminalChangeEvent`）：2 行 fixture，`sourceBytes` 等于文件字节、`dataRows=2`、`processedRows=2`、`insertedRows=2`。
- 部分失败（`testPartialFailureMetricsNeverClaimTheFailedChunkWasInserted`，batchSize=1，第二行冲突）：`dataRows=3`、`processedRows=2`、`insertedRows=1`；库中仅第一行存在，失败 chunk 不被计为插入。
- 不适用（`testNonLoadDataChangeAfterLoadDataReportsNoMetricsInsteadOfStaleValues`）：后续 createTable 的 CHANGE_SUCCEEDED 四字段全 null，不沿用上一变更的值。补偿/删除路径不填 insertedRows。
- DDL 事务路径（`supportDdlTransaction=true`，`TestLoadDataExecutionSafety.testDdlTransactionSuccessPublishesLoadDataMetricsOnlyAfterOuterCommit`）：外层提交后才发布成功事件，listener 收到事件时库中已可读到全部 3 行，事件四值为源字节/3/3/3；后续 chunk、后续 change 或证据写失败时整单元回滚并**不发布** loadData 成功事件（内部未提交计数不进入 insertedRows）。非事务路径的成功/部分失败/空值证据保持前述四值语义。
- 补偿原子性（`testCompensationMutationBetweenRenderAndExecuteIsRejectedBeforeAnyDelete`）：12 行/batchSize=2 与 6 行/batchSize=6 两种 render 后改文件场景均返回 SOURCE_FINGERPRINT_MISMATCH，原表行数不变（零 DELETE 提交），证明不会在 EOF 校验前提交完整 batch。

## Conclusion

- 选用：流式原始字节指纹 + 方言感知的 chunk 事务（DDL 事务方言并入外层单元；非事务方言逐 chunk 提交）+ 指纹校验完成的单一事务删除补偿 + 既有 CLOB 证据 + 提交后发布的四项终态度量；实现锚点与契约归 design 04 §4.2/§4.3/§九，不另造存储。
- 未选择：扩账本 schema 存指纹/进度（违反 F17 冻结）、全文件先读入内存（无法过 96 MiB 证据）、复用 `BeforeImageDocument` 承载指纹（语义混用，已有负例证明必须分离）。
- 后续工作：WI1 计划 `ai-dev/plans/2692-wi1-load-data-change.md`；真库 MySQL 转义与批量吞吐在 WI5/后续真库矩阵观察，不污染本轮 H2-only 结论。
