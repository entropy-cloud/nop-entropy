# small-batch — P2 Minor 核查台账（2026-12-21）

统计：waived 0 / test 1 / fixed 5 / skip 0 / already-fixed 7 / concurrency-analysis 1（共 13 条）

## nop-actuator（4 条）

### F-nop-actuator-03 config 端点 shapeMask 本地正则与 ActuatorRedactor.INLINE_CREDENTIAL 重复且不一致
- 判定：fixed
- 处置：删除 `shapeMask` 的本地大小写敏感正则，改用 `ActuatorRedactor.INLINE_CREDENTIAL`（放宽为包内可见）做分类——单一事实源，不再随 Redactor 演进漂移。`ActuatorConfigCollector.java:202`；`ActuatorRedactor.java`（INLINE_CREDENTIAL 改 `static` 包可见）。截断后不复检问题审查时已核对无泄漏，未改动。
- 验证：`TestActuatorCollectSanitization.testMaskReasonUsesRedactorInlineRuleCaseInsensitively`（job 见文末）

### F-nop-actuator-04 ActuatorRateLimiter 双字段快照不一致 + destroy() 竞态
- 判定：concurrency-analysis（含修复）
- 处置：场景分析——(1) `cacheFor` 快照序不一致只会返回旧代 cache，下个请求自愈，无正确性影响；(2) 持旧 `DefaultRateLimiter` 引用线程 `tryAcquire` 不抛异常，无崩溃；(3) `destroy()`（IoC 生命周期终点）与并发 `acquire` 重建**可真实交错**（停机时在途请求可先 rebuild 后被 destroy 覆盖、或 destroy 新 cache），属真实冲突 → 修复：合并 `limiters`/`cacheMaxKeys` 为单个不可变 `volatile CacheSnapshot`（一次读保证一致），`destroy()` 与重建同锁（`synchronized(this)`）串行化。`ActuatorRateLimiter.java:30-100`。
- 验证：`TestActuatorRateLimiter` 全类（反射读取改为 snapshot.cache）复跑通过

### F-nop-actuator-05 errorInfo 透传底层异常 getMessage()（含路径/IO 细节）
- 判定：fixed
- 处置：`errorInfo` 改为：`NopException` → 消息经 `redactor.redactValue` + 去 `(jar:)?file:/\S*` URI 后截断 200；非 `NopException` → 统一返回英文固定消息 "Failed to load model"，不透传 `getMessage()`。`ActuatorModelCollector.java:452-465`（两处调用点传 redactor）。
- 验证：`testLoadErrorMasksNonNopExceptionMessage`、`testLoadErrorStripsFileUriAndRedactsNopExceptionMessage`

### F-nop-actuator-06 数值配置缺少启动期校验（静默 clamp / 首请求才暴露）
- 判定：fixed
- 处置：`ActuatorRuntime` 构造函数集中 fail-fast：`max-page-size`/`default-page-size`/`max-response-bytes`/`max-model-bytes` 必须 >0 且 `default <= max`，违例抛 `ERR_ACTUATOR_INVALID_ARGUMENT`（英文 detail）。动态改配置的运行时 clamp/校验行为保持不变。`ActuatorRuntime.java:45-65`。
- 验证：`testRuntimeFailsFastOnNonPositiveConfig`

## connectors-utils（2 条）

### F-connectors-utils-01 JavaParseTool JAVA_17 语言级修复无回归测试
- 判定：test
- 处置：`TestJavaParseTool` 新增 `testParseModernJava17Syntax`：record + pattern-matching instanceof 源码解析，断言 record 数=1、`Box` 类存在（钉住「现代语法可解析」，防升级/重构无声回退）。修复已在 HEAD（`JavaParseTool.java:49-50`），测试为钉定回归面（绿）。
- 验证：`io.nop.javaparser.TestJavaParseTool`（job 见文末）

### F-connectors-utils-02 user-guide 以 test-only 类作生产示例
- 判定：fixed
- 处置：`docs-for-ai/03-modules/nop-stream-user-guide.md:131` 改述为「fraud-example 测试场景包 `scenario/` 下的 `DirectoryFileSourceFunction`」，与代码实际位置一致（类确在 `src/test/java/.../scenario/`，main 已删）。
- 验证：不适用（docs）

## docs-core-guides（4 条）

### F-docs-core-guides-04 e2e-testing 引导读者去外部仓 plan 文件
- 判定：already-fixed
- 处置：`e2e-testing.md:70` 现文已无 `docs/plans/*plan.md` 出处、无日期 token，直接写当前契约（`--spec` 可重复/`--dir` 目录入口），核对无残留。
- 验证：不适用

### F-docs-core-guides-05 module-groups nop-actuator 行缺 owner doc 登记
- 判定：already-fixed
- 处置：`module-groups.md:31` 已标注「使用文档见 `03-modules/nop-actuator.md`」；owner doc 文件存在，INDEX.md:126 有路由条目，互链闭环。
- 验证：不适用

### F-docs-core-guides-06 incremental-build 命令白名单与 AGENTS.md 不一致
- 判定：already-fixed
- 处置：两处现均为 `status|plan|explain|compile|test|check|model|clean|mvn|classpath`（AGENTS.md:264 = incremental-build.md:47），且 AGENTS.md 已含 ib-run 说明，口径一致。
- 验证：不适用

### F-docs-core-guides-07 incremental-build「实测基线」时效性快照
- 判定：fixed（残留清理）
- 处置：主项（日期 2026-11-14）已在本日 SSOT 提交落地；残留「（…裁定表见 wave6 plan Evidence）」plan 引用本批删除（`incremental-build.md:132` 尾部），性能快照本体保留（自带「本机,勿外推」口径）。
- 验证：不适用

## docs-modules-reference（3 条）

### F-docs-modules-reference-05 nop-git.md 时间演化/变更历史表述
- 判定：already-fixed
- 处置：现文（§八、JDK 基线段）已无具体日期，为无日期结论表述（「legacy nop-utils/nop-git 模块…已删除…GAV…释放」，裁定过程引用标注为时效性文档），核对无残留。
- 验证：不适用

### F-docs-modules-reference-06 WI/plan 清理残留具体日期与审计措辞
- 判定：fixed
- 处置：本批逐一清理 5 个文档全部日期 token（grep `2026-xx-xx` 归零）：nop-stream-connectors.md（:5/:37/:39/:72/:87，含「2026-10-02 例外→2026-10-08 撤销」→「早期例外已撤销」）、nop-stream.md:201（去「MAINT-CLI-C，2026-12-01 审计」）、nop-stream-sql.md（:31/:72/:84）、nop-treesitter.md:321（JMH 快照去日期，保留定性倍数与 perf-closure 口径）、nop-stream-user-guide.md（:344/:415）。语义未改动，仅去时间化。
- 验证：grep 复核 0 命中；`check-doc-links.mjs --strict` 本批文件无新增 broken link（现存 3 error 均在 `ai-dev/backlog/orm-model-refactor-roadmap.md`，属另一并行批次的未提交文件，非本批引入）

### F-docs-modules-reference-07 nop-retry.md `**：**：` 残渣
- 判定：already-fixed
- 处置：`nop-retry.md:34` 现为 `- **OVERWRITE 输家分流**：原子替换失败后…`，无残渣。
- 验证：不适用

## 验证 job id（nop-ib 服务，均绿）
- `TestActuatorCollectSanitization`（4 tests, 0 failed）— job bash-849a54abc0fa4b11 / 服务 job-mxv73wn0-569
- `TestActuatorRateLimiter` 全类（7 tests, 0 failed，含 snapshot 反射改造后复跑）— job bash-849a54abc0fa4b11 / 服务 job-mxv73wn0-575
- `TestJavaParseTool`（2 tests, 0 failed，含新增 JAVA_17 回归）— job bash-d3a8641507d74807 / 服务 job-mxv73wn0-584
- 环境注：共享 reactor model 过期（他人并行改 pom）导致先跑 `model refresh`（job-mxv73wn0-560）后快路径恢复；上述 test 走 Maven 回退但 exit 0、结果为模块级 focused 权威。

## 冲突/遗留
- `check-doc-links --strict` 现存 3 error 来自 `ai-dev/backlog/orm-model-refactor-roadmap.md`（他人未提交文件），非本批范围。
- `incremental-build.md` 实测基线节仍保留具体性能数字（定性口径已注「本机,勿外推」）；如需彻底结论化可另立 follow-up。
