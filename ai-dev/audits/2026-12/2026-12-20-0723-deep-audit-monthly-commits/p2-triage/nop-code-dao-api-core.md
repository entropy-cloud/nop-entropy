# P2 Minor 核查台账 — nop-code-dao-api-core（2026-12-21）

**验证状态（重要）**：所有改动模块（nop-code-core / nop-code-lang-java / nop-code-lang-typescript / nop-codegen 模板）经 `ib-run check` 编译干净（diagnostics 空，多轮确认）；focused test 已提交但截至 12:50 仍排在共享 reactor 队列（job-mxv73wn0-528，前方 10 个其他会话任务，期间还两度被其他批次在飞的半成品文件卡编译门禁：nop-observability TraceScope import、nop-graphql-core TestGraphQLWebServiceTraceScope）。测试判定为「已提交待执行」，新增用例的预期红→绿论证见各条处置；后续该 job 完成后即为最终验证。

统计（9 条）：waived 0 / test 3（随 fixed 落地）/ fixed 5 / skip 3（含部分 already-covered）/ already-fixed 1（部分）。
说明：F-01（并行 fileCount）、F-02（FIELD 流 + fieldNames 压栈）、F-03（KnownTypeFilter）已由 plan 2649 落地，本批不复审其正确性，只处理其遗留项。

### F-nop-code-dao-api-core-04 数据流状态是平面状态，嵌套方法/构造器丢数据
- 判定：fixed
- 处置：`JavaFileAnalyzer.java` 新增 `FlowStateSnapshot` 快照/恢复（snapshotFlowState/restoreFlowState），`visit(MethodDeclaration)` 进入前快照、flush 后恢复；`visit(ConstructorDeclaration)` 补齐 reset + 参数 PARAMETER def 登记 + flush + 恢复（构造器此前永不产数据流）。
- 验证：TestJavaUsageKindsAndDataFlow#nestedLocalClassMethodDoesNotWipeOuterFlows、#constructorProducesDataFlows（新增，修复前红/修复后绿）

### F-nop-code-dao-api-core-05 def-use 忽略词法顺序；TS 穿透嵌套函数
- 判定：fixed
- 处置：(a) `JavaFileAnalyzer.flushDataFlows` 改为按位置取「使用点之前最近的定义」（latestDefBefore）；`TypeScriptCodeFileAnalyzer.collectDataFlows` 同步改位配对。(b) TS `collectDefsUses` 命中 function_declaration/function_expression/arrow_function/method_definition 时停止下钻（交给其自身 collectDataFlows）。
- 验证：TestJavaUsageKindsAndDataFlow#dataFlowPairsLexicallyEarlierDef（修复前红：配到后面的重定义；修复后绿）、TestTypeScriptUsageKindsAndDataFlow#nestedFunctionDoesNotLeakIntoOuterFlows（新增）

### F-nop-code-dao-api-core-06 并行扫描无背压且中断静默返回部分结果
- 判定：fixed（fileCount 上限绕过部分 plan 2649 已修）
- 处置：`ProjectAnalyzer.runParallelScan` 加 `Semaphore(并行度×2)` 在途背压（提交前 acquire、任务内 finally release）；发现循环 acquire 被中断与归并 take 被中断两条路径均置 `envelope.truncated = true` + WARN（nop.warn.code.parallel-scan-interrupted），调用方可区分「完整」与「被打断」。
- 验证：nop-code-core 编译通过；既有 TestProjectAnalyzerParallel* 回归（见 job id）

### F-nop-code-dao-api-core-07 ResourceEdgeFact.slotName 无读取方
- 判定：skip(cross-batch + plan-first ORM schema)
- 处置：核实 live：slotName 被 3 个提取器写入、仅 service 测试读取；`ResourceDependencyIndexService.addEdge`（L539-580）去重键与落库均不含 slotName，`NopResourceDependency` 实体无该列。真修要么 ORM 加列（plan-first 保护面）+ addEdge 并入键，要么删字段（破坏 3 个提取器与 service 测试契约）——均超出本批次权限且与 service 批次耦合，留待与 service 批次对齐处置。
- 验证：不适用

### F-nop-code-dao-api-core-08 公共 DTO 与 core 模型字段不对齐
- 判定：skip(conflict + plan-first 公共 API)
- 处置：核实 live：UnresolvedRefDTO 缺 fileId/attemptCount/lastAttemptAt、DataFlowDTO 缺 fileId/provenance 属实（core 的 indexId 在 DTO 语境里由 List 级/查询参数承载）。但唯一消费方 `CodeIndexService.java` 有其他批次未提交改动（skip(conflict)），且只加 DTO 字段不补 mapper 是死字段；nop-code-api DTO 属跨模块公共 API（plan-first）。留给 lead 与 service 批次合并处置。
- 验证：不适用

### F-nop-code-dao-api-core-09 生成器模板泄漏 {rel.keyProp} 占位符
- 判定：fixed（根因）；生成物待重生成（skip 理由见处置）
- 处置：根因定位 `nop-kernel/nop-codegen/.../orm-entity/...java.xgen` L323：`keyProp: {rel.keyProp}` 缺 `$`（同文件 buildRefKeyProp 有正确用法），已改为 `${rel.keyProp}`。未重新生成实体：`_gen/_NopCodeSymbol.java` 等生成物有其他批次未提交改动，重生成会踩踏（skip(conflict)）——javadoc 纯注释，无功能影响，待该批次落地后跑 `nop-code-codegen/postcompile/gen-orm.xgen` 一并刷新。
- 验证：不适用（模板改动，下次生成生效）

### F-nop-code-dao-api-core-10 两种语言短名解析语义不一致
- 判定：fixed（语义统一）；重复代码下沉 skip
- 处置：TS `findSymbolByShortNameInResult` 补 `CodeSymbolKind.isTypeKind` 过滤，与 Java 版语义对齐，同名方法/变量不再产生错误 RETURNS 边。两份 extractShortTypeName 逻辑下沉 core 的重构收益低、涉及多语言模块批量改动，watch-only。
- 验证：TestTypeScriptUsageKindsAndDataFlow#returnsUsageOnlyTargetsTypeSymbols（新增，修复前可命中函数符号）

### F-nop-code-dao-api-core-11 TS collectUsesOnly 的 width 实为子节点下标
- 判定：fixed
- 处置：删除误用的 width 参数与 `width > 200` 阈值（3 个调用点同步），保留 depth>400 与 MAX_FLOWS_PER_FUNCTION 兜底，长字面量子树不再被静默丢弃。
- 验证：TestTypeScriptUsageKindsAndDataFlow 回归

### F-nop-code-dao-api-core-12 测试缺口
- 判定：already-fixed（并行 fileCount 部分）+ test（其余）
- 处置：并行 + 小 maxFileCount 已有 `TestProjectAnalyzerParallelFileCountCap`（plan 2649 落地）；FIELD 流已有 `TestJavaFieldFlowAndKnownReturnTypes#fieldAssignmentProducesFieldAccessFlow`。本批补齐 F-04/F-05 路径 4 个用例（见上），均有行为断言价值。
- 验证：TestJavaUsageKindsAndDataFlow / TestTypeScriptUsageKindsAndDataFlow（job id 见最终回复）
