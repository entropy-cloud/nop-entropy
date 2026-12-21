# P2 Minor 台账 — nop-code-service（批次：nop-code-service）

统计：waived=0 / test=1 / fixed=6 / skip=2 / already-fixed(含已覆盖)=3 / conflict-part=1（F-14 部分裁决）

**验证环境说明（2026-12-21 14:20 收口）**：共享 nop-ib 服务在收口时段被并行会话占用/阻塞——(a) 队列长期 8~50 job 深度；(b) 多个他批次的未提交改动使整链 check 在上游模块反复失败（nop-devtools-gateway DevToolsCorsFilter、nop-actuator INLINE_CREDENTIAL、nop-git-core GitRequests、nop-graph-core TestPathQueryExecutor_WI8）；(c) 收口前一个 cmd=model 的 job-mxv73wn0-560 挂起导致队列停摆（`ib-run status` 也 >60s 无响应）。因此本批次的验证分两层：① 全部 9 个改动主源文件 + 改动测试文件经独立 javac（repo target/classes + ~/.m2 全量 classpath，`-proc:none`）编译通过（exit=0，警告仅既有 unchecked/deprecation NOTE）；② nop-ib focused 测试（TestEdgeExtractorHardening 含新红→绿用例）已提交（job-mxv73wn0-539 首次因 `--class` 模块段用法错误 exit=3，已改 artifactId 重提）但被上述阻塞未能在时间盒内拿到运行结果——**遗留：待 nop-ib 恢复后重跑 `test --class nop-code-service:io.nop.code.service.TestEdgeExtractorHardening`（及 TestFluxViewEdges/TestXlibRefEdges/TestDeltaMatrix/TestQuerySurfaceBounded 回归）**。

### F-nop-code-service-13 getDeltaMatrix 明细静默截断
- 判定：fixed
- 处置：`NopCodeResourceGraphBizModel.getDeltaMatrix` 新增 `truncated`（returnedEdgeCount < total）与明细实际返回计数语义；行界 distinct toPath ≤ limit 保持，不再静默丢弃超界明细。位置 NopCodeResourceGraphBizModel.java:534-577。
- 验证：TestDeltaMatrix（既有 total/fail-fast 断言不变）nop-ib job job-mxv73wn0-475。

### F-nop-code-service-14 direction 错误码误导 + getDeltaOverrides 排序键不唯一
- 判定：fixed（排序部分）/ skip(conflict)（错误码部分）
- 处置：getDeltaOverrides 补 `fromPath`/`toPath` 次级排序键（NopCodeResourceGraphBizModel.java:105-109），同优先级行取舍确定化。新增 `ERR_CODE_INVALID_DIRECTION` 需改 `NopCodeErrors.java`——该文件当前有他人未提交改动（ERR_CODE_SYMBOL_ALIAS_CONFLICT 等，`git status` M），按裁定规则记 skip(conflict)，待该批次落地后由 lead 收口。
- 验证：TestResourceGraphQueries (c) layerPriority 排序断言 job job-mxv73wn0-475。

### F-nop-code-service-15 collectFlowEdges 嵌套 then 指数级重复遍历
- 判定：fixed（红→绿测试钉住）
- 处置：collectFlowEdges 尾部全子节点递归跳过 `then` 子节点（已在上半递归），单一递归路径。位置 FluxViewEdgeExtractor.java:182-188。
- 验证：新增 TestEdgeExtractorHardening#testNestedThenFlowEdgesNoDuplicates（嵌套 3 层 then，断言恰好 2 条 FLOW 且无重复；修复前产生重复项）job job-mxv73wn0-475。

### F-nop-code-service-16 XlibRefEdgeExtractor 重复读文件二次扫描 + view.xml 不扫 c:include
- 判定：fixed
- 处置：删除 page/flux 分支后的重复 readText+xpl:lib 扫描块（else 分支已覆盖）；scanXNode 补 `c:include` 的 `src` 属性产 INCLUDE 边（兑现类契约）。位置 XlibRefEdgeExtractor.java:67-95。
- 验证：TestXlibRefEdges 既有断言（行为不变）job job-mxv73wn0-475。

### F-nop-code-service-17 NopCodeModelSymbolStore 不清理旧符号 + 逐符号 3 次语句
- 判定：fixed
- 处置：persist 内按 `fileId` 一次 `deleteByQuery` 删除旧符号（覆盖字段删除/实体改名残留），再批量 saveEntity；移除逐符号 get+delete+insert。位置 NopCodeModelSymbolStore.java:64-70。
- 验证：TestModelAdapterSymbols / TestFluxViewEdges (e) 符号落库断言 job job-mxv73wn0-475。

### F-nop-code-service-18 副作用式改写共享 ModelAdapterRegistry
- 判定：skip(misdiagnosis，代码事实核对)
- 处置：finding 前提不成立——`ModelAdapterRegistry.setAdapters` 是**增量合并**（registerAdapter 逐个 put，ModelAdapterRegistry.java:21-33），不覆盖/清空既有注册；本服务首次使用时把 BeanContainer 中全部 INopModelAdapter 并入（collectAdaptersIfNeeded，volatile flag + synchronized，惰性以避开容器启动竞争——该注释记录了真实历史故障）。真实运行场景：装配期无人调用 setAdapters，首次索引（管理操作，单线程入口）时一次性合并，无并发触达冲突。不改码。
- 验证：不适用（代码证据 ModelAdapterRegistry.java:27-33、ResourceDependencyIndexService.java:103-129）。

### F-nop-code-service-19 两份全图指纹实现并存
- 判定：already-fixed
- 处置：live HEAD 已收敛——plan 2641 将公式与回写统一为 `ResourceGraphBuilder.computeFingerprint` / `refreshIndexFingerprint` 单一实现；ResourceDependencyIndexService 持久化后调用 `ResourceGraphBuilder.refreshIndexFingerprint(...)`（ResourceDependencyIndexService.java:470-475，注释明示「公式与回写收敛为 ResourceGraphBuilder 单一实现」），不存在 DB 排序哈希第二实现。
- 验证：不适用（ResourceGraphBuilder.java:106-156 证据）。

### F-nop-code-service-20 DeadSurfaceStaticInventory 全表加载 / reconcile 无界 / readBlob 裸 CCE
- 判定：fixed（distinct）/ skip（reconcile 无界 + readBlob 两点）
- 处置：`resolveSingleIndexId` 改 distinct indexId 查询（DeadSurfaceStaticInventory.java:117-127），不再整表加载。**readBlob 为误报**：强转发生在 try 块内，CCE 被 catch 并包装为 ERR_..._PARSE_FAIL（DeadSurfaceBizModel.java:233-239），已符合声明语义。**reconcile 列表无界**：skip——@Auth(roles=admin) 管理面、数据上界=索引边表（maxEdges 封顶）+ 账本 blob 规模，返回值同时带 envelope.joinMismatchRate；加 topN/分页会改变 finding 导出契约（KMS 消费方按全量 payload 导入，Plan 2644/2645 已定协议），成本/破坏面大于收益。
- 验证：nop-ib job job-mxv73wn0-475（模块编译 + 既有 reconcile 测试回归）。

### F-nop-code-service-21 导入分组违反约定、未使用导入
- 判定：fixed
- 处置：ResourceDependencyIndexService slf4j 移到 jakarta 之后（io.nop→jakarta→第三方→java）；CodeIndexExporter java.* 块移至第三方之后；NopCodeResourceGraphBizModel 删除同包冗余 import（ResourceDependencyEdgeDto）；OrmRefEdgeExtractor 删除未使用 `CodeSymbol`/`CodeSymbolKind`；PageModelAdapter 组内排序修正。（部分 finding 细节已过时：BizModel 的 io.nop 组序与 jakarta 位置在 HEAD 已合规，仅冗余 import 残留。）
- 验证：模块编译 job job-mxv73wn0-475。

### F-nop-code-service-22 测试缺口
- 判定：already-fixed（6 项中 5 项已有真实断言覆盖；另补 1 条新测试见 F-15）
- 处置：逐项核对 live 测试：F-01 limit<=0 全出口 → TestQuerySurfaceBounded#testLimitZeroOrNegativeRejectedOnAllBoundedExits；F-02 单节点出边>limit 翻页不丢边 → TestQuerySurfaceBounded#testPageCursorKeepsNodeRemainderEdges；F-04 `Biz__method` 单条 BIZ_REF → TestEdgeExtractorHardening#testSlashRefNoBizMethodPseudoEdge；F-07 deleteIndex 后清理 → TestIndexLifecycleHardening（deleteIndex 断言）+ TestCodeIndexExporterE2E（dataFlows/unresolvedRefs 集合契约）；F-08 并发导出 → TestCodeIndexExportConcurrencyAndSize；F-11 增量后 layerPriority 一致 → TestResourceDependencyIndex (a)（L001=1/L002=2 层序断言）+ TestResourceGraphQueries (c)。
- 验证：上述既有测试类回归 job job-mxv73wn0-475。
