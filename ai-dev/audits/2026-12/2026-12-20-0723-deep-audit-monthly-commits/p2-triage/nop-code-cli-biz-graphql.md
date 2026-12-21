# nop-code-cli-biz-graphql — Minor 核查台账（2026-12-21）

统计：7 条 = fixed 5 / skip 1 / concurrency-analysis 0 / waived 0 / already-fixed 0（另 1 条 skip 内含并发性分析性 skip 子项）

### F-nop-code-cli-biz-graphql-03 边界 span 在主失败路径上不会 recordError
- 判定：fixed
- 处置：`GraphQLWebService.java`（nop-graphql-core）runGraphQL：`thenApply` 内按 `res.getErrorCode()` 非空新增 `recordError`（业务错误路径）；`exceptionally` 内在构造响应前新增 `recordError(e)`（执行失败路径）；`whenComplete` 仅保留 responseBuilder 再抛错的兜底 + close；同步注释修正（原注释「whenComplete 只 recordError+close」与实际不符）。
- 验证：TestGraphQLWebServiceTraceScope#testExecutionFailureRecordsErrorOnSpan / #testBusinessErrorPathRecordsErrorOnSpan（RecordingFacade 断言 recordError/close；ib-run job：见最终回复）

### F-nop-code-cli-biz-graphql-04 logGraphQLResult/logRpcResult 对 context==null 提前返回，解析期失败不进审计日志
- 判定：fixed
- 处置：`GraphQLWebService.java`：移除 `logGraphQLResult`/`logRpcResult` 的 null 守卫（恢复改造前 null context 也下发 IGraphQLLogger 的行为）；配套 `GraphQLAuditLogger.shouldAudit(IGraphQLExecutionContext)` 增加 null context 防御（return false，避免 NPE——该 NPE 本会被逐 logger 的 try/catch 吞掉但产生噪音错误日志）。`RecordingGraphQLLogger.resolve` 已有 Throwable 兜底，无需改动。
- 验证：TestGraphQLWebServiceTraceScope#testNullContextStillDispatchedToLoggers（RecordingLogger 断言 null context 仍下发）

### F-nop-code-cli-biz-graphql-05 MDC nop-module 只覆盖 action 类型，嵌套调用是「移除」而非「恢复」
- 判定：fixed（子项 3 skip(concurrency-analysis)）
- 处置：(1)(2) `BizObjectBuilder.java`：`wrapModuleScope` finally 改为保存旧值后恢复（`MDC.put(prev)`/`remove`），消除嵌套调用外层 module 丢失；新增 `wrapOperationModuleScope(moduleId, op)` helper 并在 `buildActionOperation` 接线——query/mutation 路径 serviceAction 同样包裹（此前仅 action 类型经 buildServiceAction 包裹）。(3) 异步段无 module：skip——MDC 为 ThreadLocal，异步传播需 scope capture/跨线程恢复改造（与 Plan 2627 WI8 trace 字段的入口捕获属同一机制面），本 Minor 项内改动风险大于收益，留待 observability 后续计划。
- 验证：TestBizActionModuleMdc#testNestedCallRestoresOuterModuleValue / #testWrapOperationModuleScopeWrapsFieldAction

### F-nop-code-cli-biz-graphql-06 CLI 引导期 InvalidPathException 未捕获，破坏单行诊断+退出码契约
- 判定：fixed
- 处置：新增 `NopCodeCliErrors.ERR_CLI_INVALID_PATH`（"Invalid path argument: {path}"，英文）；`BootstrapOptions.toAbsolutePath` 捕获 `InvalidPathException` 转 NopException（validate() 在 main 的 EXIT_USAGE try 内 → 退出码 2、单行诊断）；`IndexCommand.resolveProjectPath` 与 `ExportCommand.writeOutReceipt` 的 `Path.of` 同样处理。
- 验证：TestNopCodeCliExitCodes#invalidPathArgumentMapsToUsageExitCode（`--data-dir` 含 NUL → exit 2 + 单行 stderr 含 nop.err.code.cli.invalid-path）

### F-nop-code-cli-biz-graphql-07 --out 非覆盖写入的 TOCTOU 与 ATOMIC_MOVE 替换语义
- 判定：fixed
- 处置：`CliCommandSupport.writeOutputFile`：非 force 路径改走 `Files.move(temp, target)`（不带 ATOMIC_MOVE，目标已存在即 `FileAlreadyExistsException`）→ 转译为 `ERR_CLI_OUTPUT_EXISTS`，并回收临时文件；抽出包私有 `moveReplace(temp, target, force)` 供确定性单测。force 路径维持 REPLACE_EXISTING+ATOMIC_MOVE。
- 验证：TestExportCommand#moveReplaceNonForceFailsWhenTargetAppears / #moveReplaceForceOverwrites

### F-nop-code-cli-biz-graphql-08 batchModify Input 类型可能缺主键/chgType 标记键（待确认）
- 判定：skip(design-contract, evidence-based)
- 处置：核实为误报为主：(a) 主键在 Input 中——`TestGraphQLCrudSemantics#testCrudInputTypeExposedInSdl` 已断言 `TestIndexInput` 字段集含主键 `sid`（insertable 属性进入 Input，`TestEntityGraphQLInputTypeBuilder#testFilterProps` 同证）；(b) `_chgType` 缺失不破坏语义——`ai-dev/design/crud/graphql-crud-input-type-design.md` §运行时行为明确「类型替换只发生在 schema/introspection 视角，服务端参数仍以 Map 宽松灌入，`_chgType`/`_writeMode` 等动态键继续被吸收」，且有回归测试钉死（设计文档 76-80 行）；(c) `batchModify` 本身 `id` 非空即走 update、空即 save（CrudBizModel:1489），删除另有 `delIds` 参数——无 id 强制 add 场景在 GraphQL 文档面不可表达，属既有显式语义而非缺陷。(d) `typeRegistry==null` 造临时 registry：显式设计（schema 视角替换 + BizObjectBuilder 后处理二次物化），行为由上述 SDL 测试覆盖；改 direct-return 反而破坏物化。不修。
- 验证：不适用（既有测试 TestGraphQLCrudSemantics#testCrudInputTypeExposedInSdl 已覆盖）

### F-nop-code-cli-biz-graphql-09 biz action 热路径无谓分配；startSpan 在 try 之外
- 判定：fixed
- 处置：`TraceBizActionDecorator.java`：(1) no-op 门面（`== NoopTraceFacade.INSTANCE` 身份比较）直接透传原 action——跳过 HashMap 分配、3 次 put 与 tenantId ThreadLocal 读取；(2) `startSpan` 及属性构建移入 try，抛错仅 `LOG.warn("nop.trace.start-span-fail:...")` 后照常执行业务 action（追踪故障不阻断业务）。
- 验证：TestTraceBizActionDecorator#testFacadeFailureDoesNotBlockBusinessAction（stub 门面 startSpan 抛错，业务结果原样返回）；既有 testNoopFacadeTransparent 等回归不破。

## 备注
- 验证 job id：job-mxv73wn0-477（首轮，暴露缺 import）/ job-mxv73wn0-514（编译过 main）/ job-mxv73wn0-534（全量 check：nop-observability 33/33 绿含新增门面故障测试；nop-biz 188/10 失败全为已知 datasource 环境性失败（TestObservabilityE2E/TestDevTraceQuery/TestRpcServiceOnGraphQL/TestTraceRpcInterceptorWiring），TestBizActionModuleMdc 全绿；nop-graphql-core 3 失败 + nop-code-cli 2 失败均为本人新增测试的断言写法问题，已修正）/ job-mxv73wn0-551、job-mxv73wn0-561（复跑排队中，被无关并行改动阻塞：nop-wf-core TestIWorkflowStoreOverloadCompat 编译错、nop-spring-delta DslNodeLoader/XDslExtendResult 找不到符号——非本批文件，导致 reactor 编译门禁卡死，TraceScope/CLI 两个测试类的绿验证复跑未完成，待 lead 收口时重跑 `test --class nop-graphql-core:...TestGraphQLWebServiceTraceScope` 与 nop-code-cli 两类确认）。
- nop-biz TestObservabilityE2E/TestDevTraceQuery datasource 缺配为已知环境性失败，与本批无关。
- git 只读纪律遵守：未 add/commit；改动前逐文件确认无他人未提交改动（本批涉及文件均 clean）。
