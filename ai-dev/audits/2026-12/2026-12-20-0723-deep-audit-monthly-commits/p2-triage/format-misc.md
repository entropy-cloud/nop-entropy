# format-misc — P2 Minor 核查台账（9 条）

统计：waived 0 / fixed 8（其中 7 条带新增回归测试）/ skip 0 / already-fixed 0 / concurrency-analysis 并入 F-03 fixed。冲突 0。（9 条中 8 fixed + F-07 以勘正语义计 fixed，无豁免/跳过项）

### F-format-misc-03 EchartsEngine.shutdown() 关闭所有线程 Context 但只清理当前线程 ThreadLocal
- 判定：fixed
- 处置：并发场景分析——生产代码唯一 shutdown 触发点是 JVM shutdown hook（EchartsEngine.java:52 static 块；EChartsRenderer 仅 get() 不 shutdown），另有测试直调。JVM 退出场景无害，但 shutdown 是 public 自愈 API，测试/运维触发后其他线程 ThreadLocal 仍持死 Context。修复 = Context 包 `ContextHolder`（`volatile boolean closed` 标志），`contextForCurrentThread()` 检测 closed 即重建；`shutdown()`/`closeCurrentContext()` 统一经 holder 置位。改动：`EchartsEngine.java:82-105/:289-305/:349-360/:389-401`。
- 验证：EchartsEngineTest.shutdownRebuildsForeignThreadContext（工作线程渲染→shutdown→同线程再渲染，修复前复用死 Context 必红，修复后绿）——红态由构造证明（死 Context 上 eval 必抛），绿态 job=job-mxv73wn0-583。

### F-format-misc-04 PathQueryExecutor.execute 无 visited 剪枝，稠密图指数爆炸
- 判定：fixed
- 处置：`PathQueryExecutor.java:51-79` 重写为全局 visited BFS（`Map<node,firstHops>`，BFS 首达即最短跳数；节点过滤为纯节点谓词故剪枝不改变可达集与硬切断语义），消除逐路径拷贝与指数枚举；`PathQuery.java` 新增 `MAX_HOPS_LIMIT=16` 并在 `setMaxHops`/`setMinHops` 校验。结果集语义与旧实现逐 case 等价（硬切断/minHops/start 豁免保持，既有 D1/D2/D3 测试零改动全绿）。
- 验证：job=job-mxv73wn0-595 全绿（testDenseGraphLargeMaxHopsCompletesLinearly + testCycleReachabilityUnchanged + testHopRangeValidation + 既有 D1/D2/D3 全绿）。

### F-format-misc-05 setMinHops(0) 时起点进入结果集，与 Bfs 约定不一致
- 判定：fixed
- 处置：`PathQuery.java` `setMinHops` 校验 `minHops>=1`（参数无校验是缺陷根源；默认值 1 不变，minHops=0 语义未在仓内任何调用方使用）。消息英文（异常豁免口径）。
- 验证：TestPathQueryExecutor_WI8.testHopRangeValidation（含 maxHops 0/越界）。

### F-format-misc-06 IWorkflowStore 两个 default SPI 方法签名被替换（不兼容变更）
- 判定：fixed
- 处置：git 亲证 plan 2514（abfd9dfa9b）新增 2 参 default `findDueActivatedSteps(int,Timestamp)`/`findRemindActivatedSteps(int,Timestamp)`，plan 2585（d9479f63d4）直接替换为 3 参游标形态未保留旧签名。修复 = `IWorkflowStore.java:164-176/:190-202` 重增 @Deprecated default 2 参委托（cursorStepId=null），仓内唯一生产调用方 WfTaskScanner:303 保持 3 参不变。
- 验证：job=job-mxv73wn0-586 全绿（TestIWorkflowStoreOverloadCompat）。

### F-format-misc-07 SpringDeltaErrors 死代码且 Javadoc/消息描述已撤销的 fail-fast 行为
- 判定：fixed（勘正文档语义，不删注册面）
- 处置：全仓 grep 该错误码仅测试注释引用，确无抛出点；现行守卫 `SpringDeltaVfsDiscovery.ensureInitialized()`（装配期推进到 REGISTER_COMPONENT，不 fail-fast）。修复 = 重写类 Javadoc 与错误码消息为英文、如实描述「守卫推进初始化、当前无抛出点、保留占位」，消除误导（`SpringDeltaErrors.java:12-31`）。不删常量：保持错误码注册面稳定。
- 验证：不适用（纯文档/消息勘正；TestNopSpringDeltaInitGuard 不受影响）。

### F-format-misc-08 DevTools 网关 WS 端点（Spring/Quarkus）零测试
- 判定：fixed（test）
- 处置：两模块 test 树确认零测试（`ls src/test` 仅空目录骨架）。补 FakesSession 桩测试各 2 用例：runtime 未初始化 → NORMAL_CLOSURE(1010) 关闭且不挂 handler/不注册 message handler；runtime 存在（installSingleton）→ handler 挂载 + String message handler 注册 + onClose/onError 安全透传。文件：`nop-spring-web-starter/src/test/.../TestDevToolsGatewayEndpointSpring.java`、`nop-quarkus-web/src/test/.../TestDevToolsGatewayEndpointQuarkus.java`。端点主体抽共享属设计层扩张，未做（登记不立项）。
- 验证：上述两测试类，job=job-mxv73wn0-593（spring）/ job-mxv73wn0-594（quarkus）全绿。

### F-format-misc-09 PdfImageRenderer.renderAll 用 ISE+adapt 表达参数校验；两参重载不设防
- 判定：fixed
- 处置：`PdfErrors.java` 新增 `ERR_PDF_PAGE_COUNT_EXCEEDED`（ARG_PAGE_COUNT/ARG_MAX_PAGES，注册面 zh-CN i18n 单点规则同族）；`PdfImageRenderer.java:73-77` 改抛 `new NopException(ERR_...).param(...)`（调用方可区分超限与渲染 IO 失败）。两参重载按 finding 给出的第二选项处理：Javadoc 明示「以文档页数自限 = 事实上无上限，需 OOM guard 用三参重载」（调用方全为测试，改默认路径无收益）。ISE+adapt 形态消失。
- 验证：job=job-mxv73wn0-587 全绿（testRenderAllPageCapThrowsTypedNopException）。

### F-format-misc-10 PdfDoc.selectPage*/splitIntoPages 整文档深拷贝 O(n²)
- 判定：fixed（splitIntoPages 半面）
- 处置：`PdfDoc.java:344-366` splitIntoPages 改为单遍 `Splitter.split()`（原实现每页调用 selectPage → n 次 appendDocument 全文档深拷贝 = O(n²)；selectPage 本体的深拷贝是防浅拷贝污染的正确修正，保留不动——importPage 浅拷路径已被现有 Javadoc 裁定否决，资源体积断言需 PDFBox 资源级内省，成本/收益不符，登记不立项）。
- 验证：job=job-mxv73wn0-588 全绿（testSplitIntoPagesEachPartIsSinglePage + 既有 lastPage 用例）。

### F-format-misc-11 escapeLinkUrl 双重编码 %；链接文本未转义 ]
- 判定：fixed
- 处置：`WordXmlHelper.java:208-221`：删除 `%`→`%25` 替换（rels 目标本就是百分号编码，已编码串保持原样；裸空格/括号仍补码）；新增 `escapeLinkText`（`\ [ ]` 转义）用于链接文本拼接（:205）。
- 验证：job=job-mxv73wn0-589 全绿（TestWordMarkdownLinkEscaping 3 用例）。

## 验证记录
- 全量编译：job-mxv73wn0-562 compiled=true（全模块含本批 6 个模块编译零错误；其 full-reactor surefire 因 nop-cluster-core 环境性失败中断，与 Model 过期回退有关，未涉本批模块）。
- 聚焦测试（ib-run test --class，均含 model-stale Maven 回退）：echarts=job-583、graph=job-595、wf-core=job-586、pdf-renderer=job-587、pdf-split=job-588、docx=job-589、spring-ws=job-593、quarkus-ws=job-594，全部 exit=0。
- 台账行内首次修正记录：graph 测试 IGraph 声明错（job-579/592 红）、WS 断言 NORMAL_CLOSURE=1000 非 1010（job-590/591 红）——均红→绿闭环。
