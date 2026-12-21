# kernel-observability 批次核查台账（2026-12-21）

统计：fixed 6 / test 6（含修复项守卫）/ skip 3 / already-fixed 0 / waived 0 / concurrency-analysis 1（含于 skip）

### F-kernel-observability-06 captureScope 语义陷阱（close 弹线程状态）
- 判定：fixed
- 处置：`NoopTraceFacade.captureScope` 改为返回只读快照句柄（close/detach 均不触碰线程状态，getTraceId 返回捕获值）；`NoopTraceFacade.attachTraceId(null)` 返回空 scope；`TraceFacade.captureScope`/`attachTraceId` javadoc 重写（去除「任意线程 open 后恢复」错误表述，固化 null 契约）。位置 nop-kernel/nop-api-core/src/main/java/io/nop/api/core/trace/NoopTraceFacade.java:43-79、TraceFacade.java:79-99
- 验证：TestNoopTraceFacade#testCaptureScopeIsReadOnlySnapshot（新增守卫，绿）+ 原有 detach/SPI 面测试全绿

### F-kernel-observability-07 InMemoryErrorStatsRegistry computeIfAbsent 内改写 CHM + 注释不实
- 判定：fixed（并发分析：`record` 为全局 `synchronized`，映射函数实际不会并发进入同 bin——`Recursive update` 在当前代码不可触发；但 CHM 契约禁止 mapping function 内改写本 map，属一触即坏的脆弱结构，修复成本一行）
- 处置：`evictIfOverflow()` 移到 `computeIfAbsent` 之外（InMemoryErrorStatsRegistry.java:86-89）；类 javadoc「无锁热路径」改为如实描述「record 全局单锁串行」（InMemoryErrorStatsRegistry.java:24）；`TraceIdIndexEntry` 删除 3 个未使用 import（ArrayList/Collections/List）
- 验证：TestErrorStatsRegistry 全套 13 测试（含 testEvictionKeepsBound）绿

### F-kernel-observability-08 no-op 热路径开销（SecureRandom×2 / getTracer / baggage 重解析）
- 判定：skip(perf-tradeoff)
- 处置：不改码。(a) `OpenTelemetrySdk.getTracer` 内部按 instrumentation name 缓存 Tracer 实例，重复调用非每次新建；(b) `TraceIds` 用 SecureRandom 是 W3C traceId 唯一性的正确保守选择，换 ThreadLocalRandom 省不了可测开销且降低随机质量；(c) `filterBaggage` 在 baggage 为空时早退（`Baggage.fromContext` 后 isEmpty return），纯 no-op 出站路径不解析白名单。剩余为微常数级开销，改缓存反而引入配置刷新失效面。
- 验证：不适用（分析性 skip）

### F-kernel-observability-09 OtelTraceFacade 吞 Throwable / 探测 span 不 end / null 无防护
- 判定：fixed
- 处置：`isRecording` 探测 span 在 finally 中 `end()`（OtelTraceFacade.java:219-232）；`resolveOtel` 全局探测失败改为 `LOG.warn`（带堆栈，OtelTraceFacade.java:157-159），退化 no-op 时限频 warn 一次（otel() 内 loggedDegraded，OtelTraceFacade.java:126-131）；`attachTraceId(null)`/`extractFromHeaders(null)` 委托 no-op 实现（与 no-op 行为对齐，OtelTraceFacade.java:304-306,335-337）；null 契约固化进 `TraceFacade.attachTraceId`/`extractFromHeaders` javadoc
- 验证：TestOtelTraceFacade 8 测试 + TestOtelTracePropagation + TestSpanSummaryBuffer 共 19 测试绿

### F-kernel-observability-10 SpanSummaryBuffer 仅挂自建 SDK，全局 OTel 下摘要恒空
- 判定：skip(infeasible-otel-api) + 文档明示限制
- 处置：建议的修复路径不可行——本仓 OTel 为 1.63.0，`SdkTracerProvider.addSpanProcessor` 已在该版本移除（javap 证实无此方法），processor 只能在 builder 构建期挂接，而运行时全局实例不可重建/替换。已按建议另一分支处理：`resolveOtel` 全局复用分支 javadoc 明示「该形态下 DevTraceBizModel.spanSummaries 恒为空，span 摘要观测仅自建 SDK 路径可用」（OtelTraceFacade.java:150-156）。若需 Quarkus 形态摘要，须升级为运行时全局 OTel 的扩展点接入（后续 plan）
- 验证：不适用（附 javap 证据；期间发现并撤回了一次不可编译的 addSpanProcessor 尝试）

### F-kernel-observability-11 默认 userId 入 baggage / tenantId 入 span 属性
- 判定：skip(design-adjudicated)
- 处置：设计已裁定——`ai-dev/design/nop-api-core/trace-observability-design.md` §4（L99）：出站 baggage 键「仅平台键：tenant/user 等经显式允许的键」，白名单治理 + 4KiB 上限 + 多租户外泄约束均为设计要求；`DEFAULT_BAGGAGE_KEYS="tenantId,userId"` 与设计一致。合规说明属设计文档既有内容，不改码。
- 验证：不适用

### F-kernel-observability-12 loadComponentModel transform 失败路径重复记录耗时；instanceAsManager 裸异常
- 判定：fixed
- 处置：`loadComponentModel` 重构为单外层 `finally` 记录耗时（成功/失败各路径恰好一次），删除早退分支手动 log、内层 finally 与外层 catch 双记（ResourceComponentManager.java:369-414）；`instanceAsManager` 的 `UnsupportedOperationException` 改为 `NopException + CoreErrors.ERR_COMPONENT_MANAGER_NOT_RESOURCE_MANAGER`（新增错误码 nop.err.core.component.manager-not-resource-manager，CoreErrors.java:392-395）
- 验证：nop-core 变更文件经 javac（--release 21，含 sourcepath 全量闭包）编译通过；模块级 test 因共享 reactor 被并行会话破坏（nop-stream 编译错误 + orm-render codegen stale classpath，均非本批次改动）无法执行，见「遗留」

### F-kernel-observability-13 XLang 类型推导缺省开启 + arity 跳过参数类型检查 + functionArity 无作用域
- 判定：skip(plan-first-core-engine)
- 处置：核实属实（XLangConfigs.java:44 默认 true；TypeInferenceProcessor.java:1493-1496 arity 命中即 return 跳过类型校验；L128/2072 functionArity 为实例级 HashMap、同名内层函数覆盖登记）。但 arity 校验行为变更位于 nop-xlang 编译引擎内部（Protected Area：plan-first），需设计文档 + 启动基准 + 全量 XDSL 回归面才能动；缺省开启仅增加 WARN-only 编译期开销，非正确性缺陷。留给后续 plan。
- 验证：不适用

### F-kernel-observability-14 BaseContext 无效 catch；getTraceId null 行为变更未登记
- 判定：fixed（第一半）+ skip(design-adjudicated)（第二半）
- 处置：`executeWithContext` 删除 `catch (Exception e) { throw e; }`（方法已声明 throws Exception，纯噪音，BaseContext.java:277-283）；getTraceId 语义变更已由设计裁定并文档化——设计文档 L96 明示旧私有头 `nop-trace`/`ApiHeaders.setTrace/getTrace`/`MDC_NOP_TRACE` 直接移除不做兼容期，IContext.getTraceId javadoc 已固化只读视图语义；台账原 finding 亦确认 grep 全仓无残留引用
- 验证：BaseContext 相关 5 个测试类（TestApiCoreSpiSurface/TestBaseContextClosedResidueGuard/TestContextProvider*/TestContextTaskQueue*）全绿

### F-kernel-observability-15 escapeCell 先还原再转义破坏幂等与字面反斜杠
- 判定：fixed
- 处置：`MarkdownHelper.escapeCell` 改为按字符扫描，仅转义未被反斜杠保护的 `|`（已转义 `\|` 原样保留=幂等；字面 `\|` 如正则不被改写），换行替换空格、回车移除语义不变（MarkdownHelper.java:41-58）
- 验证：MarkdownHelperTest#testEscapeCell（新增，覆盖 null/空/裸 |/幂等/\| 字面/\r\n）+ TestMarkdownTableHelper 绿

## 遗留 / 环境备注
- 共享 worktree 构建面当前被并行会话破坏：nop-stream 多文件未提交修改导致 reactor 编译失败；任何 `ib-run check` 均触发 nop-code-codegen `orm-render` 任务报 `NoClassDefFoundError: io/nop/core/resource/ResourceHelper`（nop-core target/classes 处于半重建状态）。按规则以模块级/focused 结果为准：本批次全部验证经定向 javac + JUnit console 完成，共 61 测试全绿（nop-api-core 21、nop-observability 19、nop-markdown 14、错误统计 13 等，含 2 个新增守卫测试）。nop-core ResourceComponentManager 变更仅有编译级验证，测试面待 reactor 修复后由 lead 补跑 `test -pl nop-core` 相关用例。
- 未触碰 git（无 add/commit）；改动文件均无他人未提交改动（改动前已核对）。
