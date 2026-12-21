# P2 Minor 批次台账 — nop-stream-core-a

统计：fixed=7，waived(exception-exempt)=2，skip(analysis)=1，skip(doc-clarified)=1，already-fixed=0，test=新增回归测试 2 个文件 10 例（红→绿验证）。

### F-nop-stream-core-part1-02 同一目标节点多条 HASH 入边时 key selector 相互覆盖
- 判定：fixed
- 处置：IrJobGraphCompiler 选择器改为按 stream id 键控（streamSelectors，边发射 :475 按 st.getId() 取）；chain 位选择器由 target 节点的 keyExpr 集合派生，多 keyExpr 且无显式 registered partitioner 时 typed-fail（"key-selector routing is ambiguous (fail-closed)"），join 分解（per-edge JoinSideKeySelector）不受影响。
- 验证：TestP2MinorAssemblyFixes#distinctKeyExprOnOneTargetWithoutRegisteredPartitionerFailsTyped / #sameKeyExprOnBothHashEdgesCompilesWithPerStreamSelectors（旧码红→新码绿）

### F-nop-stream-core-part1-03 map/filter/flatMap/reduce 共享 RichFunction 实例
- 判定：fixed
- 处置：StreamJobBuilder 新增 requireNonRichOrShared（复用 ShareableLeaves.declaresSharedSemantics 谓词），map/filter/flatMap/reduce 四分支 resolve 后统一 fail-closed，与 process 分支同契约。
- 验证：TestP2MinorAssemblyFixes#richMapFunctionWithoutSharedSemanticsFailsTyped

### F-nop-stream-core-part1-04 FieldAggregationReducer 反射元数据惰性缓存无同步发布
- 判定：fixed（含并发场景分析）
- 处置：并发分析——reducer 在装配期以 lambda 捕获单实例，多个 in-process 并行 subtask（EmbeddedDistributedExecutor/多线程 subtask）共享同一实例并发调用 reduce()，真实可冲突。修复：noArgCtor+instanceFields 合并为单个不可变 CopyMetadata holder，单次 volatile 发布；fieldAccessor 改 volatile；reduce() 入口新增 requireAccumulatorType（缓存类与实际类不符 typed-fail，先于任何缓存字段访问，杜绝裸 IAE/NPE）。
- 验证：TestFieldAggregationReducerCopyMetadata 2 例（含第二累加器类型 typed-fail，旧码红→新码绿）

### F-nop-stream-core-part1-05 window 装配：未类型化解析异常、null config NPE、SESSION gap 不一致
- 判定：fixed
- 处置：StreamJobBuilder#durationMillis 捕 NumberFormatException → StreamException(ERR_STREAM_INVALID_ARG)；assignerFor cfg==null 归一空 map；SESSION 与 SESSION-EVENT-TIME 统一 gap 来源（gap 优先、size 兜底）；window function 按 function 值在装配期类型校验（aggregate/apply/reduce 期望类型），裸 CCE 不再延迟到 subtask setup。
- 验证：TestP2MinorAssemblyFixes#malformedWindowDurationFailsTyped / #nullWindowConfigAssemblesAsEmptyMap / #windowFunctionTypeMismatchFailsTypedAtAssembly

### F-nop-stream-core-part1-06 装配层 IAE/ISE + 静态导入位置
- 判定：waived(exception-exempt)；导入顺序部分 fixed
- 处置：AssemblyContext/IrJobGraphCompiler/StreamJobBuilder/ContainerValueCodec 的 IAE/ISE 消息均为英文，按用户裁定豁免；IrJobGraphCompiler.java:18-19、StreamJobBuilder.java:26-27 静态导入移至导入块末尾。
- 验证：nop-ib compile ok（job-mxv73wn0-441）

### F-nop-stream-core-part2-01 JobGraph IR 指纹/chainProvider transient 跨 JVM fail-open（待确认）
- 判定：skip(analysis)
- 处置：分析结论——不构成实际缺陷。①指纹消费面（JobCoordinatorMain:171 / OpsJobManager:175 / GraphModelCheckpointExecutor:231）与 compile 同进程（coordinator 侧 artifacts 构建后立即注入 CheckpointCoordinator/EpochManifest；CheckpointSerDe:300/550 对指纹显式持久化），JobGraph 的 transient 指纹丢失不发生在该路径；②provider-held 顶点：RemoteGraphExecutionPlanBuilder:339/:376 在 coordinator 进程用 live 的 original.getChainProvider() 逐 subtask setup（SubtaskCtx 携带 TaskLocation），跨 JVM 的 TaskDeploymentDescriptor 携带的是已装配 invokable，不依赖 chainProvider 序列化；③legacy 路径无指纹时 IR 门跳过是 RestoreGates 记录的双读兼容设计（JobGraph.java:85-90 javadoc），非静默缺陷。
- 验证：不适用

### F-nop-stream-core-part2-02 SimpleStreamOperatorFactory 用 anonymous SubtaskCtx 装配
- 判定：skip(doc-clarified)
- 处置：anonymous() 是 WI5 记录的显式 sentinel（SubtaskCtx.java:44-52），旧 SPI 无部署坐标属延续契约；createStreamOperator javadoc 增补 Identity caveat：经此 SPI 的 provider setup 一律拿到 anonymous 上下文（index=-1），依赖 PerSubtaskFactory 身份的函数（2PC ledger 键、shard 路由）parallelism>1 时必须走 IrJobGraphCompiler 装配路径。
- 验证：不适用（文档面）

### F-nop-stream-core-part2-03 kind 族匹配默认 Locale toLowerCase
- 判定：fixed
- 处置：GraphIRFingerprint.structuralParams（:390-395）与 GraphIRRuntimeFace.stateFamily（:172）均改 toLowerCase(Locale.ROOT)。族判定两处列表差异为有意设计（fingerprint 版=全状态族门禁，stateFamily 版=按族分派后缀），维持 watch-only 注释不改。
- 验证：TestGraphIRRuntimeFace / TestGraphIRFingerprint 全绿

### F-nop-stream-core-part2-04 validateStateDecls 对 source/sink id 冲突静默放行
- 判定：fixed
- 处置：GraphIRContracts.validateStateDecls source/sink 循环改 containsKey 检查 + invalidState typed fail（"source id 'x' duplicates an already declared node id"），下游 owner 校验只 containsKey，无行为外溢。
- 验证：TestP2MinorAssemblyFixes#sourceIdCollidingWithOperatorIdFailsTyped

### F-nop-stream-core-part2-05 GraphIRBuilder/IR 数据类 null 输入裸 NPE
- 判定：fixed
- 处置：GraphIRBuilder.build() 入口校验 operator id 非空、stream id/from/to 非空、source/sink id 非空（IllegalArgumentException，消息英文，豁免规则内），null id 不再落为无上下文 NPE；GraphNode.setStates(null) 归一空集合（hashFace/derive/contracts 解引用面安全）。setter 逐个归一其余集合超出本项成本/收益，未做。
- 验证：TestP2MinorAssemblyFixes#nullOperatorIdFailsWithContextualMessage

### F-nop-stream-core-part2-06 纯 IR 包 IllegalStateException fail-closed
- 判定：waived(exception-exempt)
- 处置：GraphIRFingerprint:405/:440/:459 的 ISE 消息均为英文（unclassifiable param/connector param、SHA-256 unavailable），且包注释明确纯度门禁约定（类型化包装在调用面非纯层完成），按用户裁定豁免。
- 验证：TestGraphIRPurity#testNoExecutableDependencies 全绿（模块 cwd 下）

### F-nop-stream-core-part2-07 ProcessOperator 导入分组违反约定
- 判定：fixed
- 处置：两条 static import（ARG_OPERATION/ERR_STREAM_UNSUPPORTED）移至导入块末尾。
- 验证：nop-ib compile ok（job-mxv73wn0-441）

## 验证汇总
- nop-ib check 全 reactor 编译 ok=true，nop-stream-core 在 compiledModules 内：nop-ib job id `job-mxv73wn0-441`。
- 新增测试：`assembly/TestP2MinorAssemblyFixes.java`（8 例）+ `datastream/TestFieldAggregationReducerCopyMetadata.java`（2 例），10/10 绿（旧码先行验证 4 例红，红→绿成立）。
- 既有回归聚焦跑：TestStreamJobBuilder、TestGraphIRContracts、TestGraphIRRuntimeFace、TestGraphIRFingerprint、TestGraphIRPurity、TestFieldAggregationReducerCopySemantics、TestOperatorSubtaskIsolation、TestIrIdentityConsumptionFace，73 例 72 绿 + 1 例（TestGraphIRPurity）为 runner cwd 环境性失败、模块目录下单独复跑绿。
- 环境说明：会话期间 nop-kernel/nop-core 存在他人未提交的重构（ResourceHelper 移动），前两轮 nop-ib check 曾环境性失败（job-mxv73wn0-391/410），其后恢复；nop-ib test 快路径因 reactor 队列积压（pending=9）未跑模块测试，以上述 focused 结果为准。

## 冲突/遗留
- 未触碰 nop-kernel/nop-core（他人会话未提交改动，git status 非 clean 项均与本批次无关）。
- 遗留 watch-only：fingerprint/stateFamily 两处族判定列表有意不一致（part2-03 处置内说明）；JobGraph 跨 JVM 部署若未来改为反序列化后消费指纹/chainProvider，需重审 part2-01。
