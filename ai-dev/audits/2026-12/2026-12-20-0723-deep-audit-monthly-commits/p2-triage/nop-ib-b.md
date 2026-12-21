# nop-ib-b — Minor 批量核查台账（16 条）

统计：waived(exception-exempt)=1 | test=3 | fixed=4 | skip=5（conflict 4 / Windows-unverifiable 1）| already-fixed=3（均为部分性，详见条目）

核查基线：live working tree @ master 681773a20c。注意：nop-ib 存在另一 agent 的大量未提交修复（IncrementalCompileExecutor / MavenFallback / IbJUnitRunner / JUnitForkExecutor / ServiceCore 等均为 M 状态），按裁定规则 6，凡需修改这些脏文件的条目一律 `skip(conflict)`，不与他人改动交叉。

### F-nop-ib-part3-02 generatedJavaFilesCache key 与失效 key 不一致
- 判定：skip(conflict)
- 处置：核查确认仍未修复——`IncrementalCompileExecutor.java:949` 仍以 `genRoots.toString()` 为 key，`:1217` `invalidateFreshnessCaches` 仍 `remove(m.getArtifactId())`（同 map 的 `generatedSourceRootsCache` 按 artifactId 键控、失效正确，仅此一个 map 键型不匹配）。实际影响确如 finding 所述很小（Maven codegen 分支走整体 `clear()`）。修复需改 IncrementalCompileExecutor.java，该文件存在他人未提交改动 → 按规则跳过并登记。
- 验证：不适用

### F-nop-ib-part3-03 refreshMavenReactorOutputs 非关键路径抛异常可炸掉无关模块
- 判定：skip(conflict)
- 处置：核查确认仍未修复——`refreshMavenReactorOutputs`（`IncrementalCompileExecutor.java:~1322`）对"Maven 成功但无 output 目录且有 sourceDir"仍无条件 `throw NopIbException`，未区分 critical / 非 critical 路径。建议的降级（critical=false 时 LOG.warn + 跳过）需改该脏文件 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part3-04 #sweep-failed 伪 key 在 pass 1 路径泄漏
- 判定：skip(conflict)
- 处置：核查确认仍未修复——`IncrementalCompileExecutor.java:254` 仍 `diagnostics.getOrDefault(moduleId + " #sweep-failed", ...)` 后未 remove（对照 `:1080` 已用 `remove`）。一行修复（先 remove 再 put），但文件脏 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part3-05 ResourceSync.reconcileModule 吞 IOException 只计数不记名
- 判定：fixed
- 处置：`ResourceSync.java` 引入 slf4j Logger；逐文件 `catch (IOException)` 现以 `LOG.warn("resource copy failed: {source} -> {target}: {msg}")` 记录具体文件与原因；外层 walk 失败同样记 `LOG.warn`（ResourceSync.java:107-125）。调用方 diagnostics 契约不变。
- 验证：TestResourceSync 随全模块验证绿（job-mxv73wn0-441）

### F-nop-ib-part3-06 每次 compile 全 reactor 资源树 walk（性能）
- 判定：skip(conflict)
- 处置：核查确认现状即 finding 描述——`IncrementalCompileExecutor.java:222` 仍对全部模块 `reconcileModule`（注释自述 "Reconcile every module so an out-of-scope copy failure stays visible"，plan 42 的有意行为）。按建议限定为 requiredResourceModules 会改变 out-of-scope 失败可见性契约且需改脏文件 → skip(conflict)；建议后续批处理时连同契约确认一并收敛。
- 验证：不适用

### F-nop-ib-part3-07 MavenFallback.delegate 启动后非 Interrupted 异常路径孤儿进程
- 判定：skip(conflict)
- 处置：核查确认窗口仍存在——`MavenFallback.java:183-193`（register / pump 创建/启动）若抛 RuntimeException，外层仅 catch IOException（process==null）与 InterruptedException（会 kill），孤儿+gate 提前释放的风险路径未补。修复建议（外层补 `catch (RuntimeException)` → killProcessTree + unregister 后重抛）需改脏文件 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part3-08 IbJUnitRunner 用任意 Throwable 判定"类缺失"
- 判定：skip(conflict)
- 处置：核查确认仍未修复——`IbJUnitRunner.java:136、:486、:496` 仍 `catch (Throwable)` → missing；`:451-461` discovery 分支仍仅特判 ClassNotFoundException。按建议收窄为 ClassNotFoundException + LinkageError 记 failure 需改脏文件 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part3-09 测试缺口（JsonIn / GitChanges / IbJUnitRunner）
- 判定：test（部分 already-covered）
- 处置：JsonIn 部分已闭合——`src/test/java/io/nop/ib/json/TestJsonIn.java`（已提交，clean）覆盖 silentParseSequence 单文档/多文档/换行分隔/转义/空输入/坏尾段，符合建议；本次补齐 `GitChanges`：新增 `src/test/java/io/nop/ib/engine/TestGitChanges.java`，以真实临时 git 仓库钉住 NUL 解析 + 未跟踪文件检测 + `_tmp/`/`.nop-ib/` 根/嵌套过滤 + 排序去重。`parseWorkerRequest` 为 IbJUnitRunner 私有方法且该文件脏 → 随 F-part3-08 一并留待冲突解除。
- 验证：TestGitChanges（新增，job-mxv73wn0-441）

### F-nop-ib-part4-03 DEFAULT_BATCH_TIMEOUT 静态缓存与 IbTimeouts 动态读契约矛盾
- 判定：skip(conflict)
- 处置：核查确认仍未修复——`JUnitForkExecutor.java:38,41` 仍 `static final DEFAULT_BATCH_TIMEOUT = IbTimeouts.forkTimeout()` 且 `timeout` 字段以其初始化，类加载固化。修复（字段初始化直接调 `IbTimeouts.forkTimeout()`）需改脏文件 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part4-04 argfile 反斜杠转义与 JDK 启动器解析一致性（Windows）
- 判定：skip(cost>benefit, unverifiable)
- 处置：`quoteArgFileToken` 的转义（引号内 `\\`→`\\\\`、`"`→`\"`）与 JDK java 启动器 argfile 规范一致（引号内反斜杠后跟 `\` 或 `"` 时为转义序列），理论可正确还原；本机 macOS 无法实测 Windows 行为，回退不用 argfile 的方案反而增加平台分叉。风险低、无本机验证手段 → 不改码；留待有 Windows CI 时补含空格/反斜杠路径单测。
- 验证：不适用

### F-nop-ib-part4-05 fork stdout 临时文件与 fork-logs 无大小上限
- 判定：skip(conflict)
- 处置：核查确认 `JUnitForkLog`（dumpForkLog ~:432-470）仍全量 copy 到 `_tmp/nop-ib/fork-logs`、无 retention（javadoc 自认）。仅失败路径写、成功不写，量级可控但确会累积。需改脏文件 → skip(conflict)。
- 验证：不适用

### F-nop-ib-part4-06 ProcessTracker.LIVE 空 Set 永不回收
- 判定：fixed
- 处置：并发分析——LIVE 为 static map，服务 JVM 常驻、多项目多 worker 并发 register/unregister 同 root。`unregister` 改为 `LIVE.computeIfPresent(key, ...)` 原子地移除进程并在 set 空时移除 map entry（ProcessTracker.java:38-47）；computeIfPresent 与 register 的 computeIfAbsent 同桶互斥，杜绝"并发 register 的进程留在被摘除的 set"竞态。新增 `TestProcessTrackerRecycle`（反射读 LIVE，钉住：最后一个 unregister 回收 entry；仍有活进程时 entry 保留）。
- 验证：TestProcessTrackerRecycle（新增，job-mxv73wn0-441）

### F-nop-ib-part4-07 IbTimeouts 非正数值无校验
- 判定：fixed
- 处置：`IbTimeouts.java` 新增私有 `positiveOr(prop, dflt)`，`mavenDelegationTimeout / mavenGateTimeoutMillis / forkTimeout / taskTimeout / refreshMavenTimeout / mavenBatchTimeout` 六个读点全部 clamp（0/负 → 默认值，与 jobStall 既有语义对齐）；sysprop 名与默认值保持逐字节不变。`TestIbTimeouts` 新增 `nonPositiveValuesFallBackToDefaultsForEveryTimeout`（0 与 -1 × 五个 Duration 方法 + gate clamp）。
- 验证：TestIbTimeouts（focused job-mxv73wn0-448 run=6 failed=0；含新增 nonPositiveValuesFallBackToDefaultsForEveryTimeout）

### F-nop-ib-part4-08 RunTelemetry 线程/进程安全假设不成立
- 判定：fixed（JVM 内并发；跨进程 best-effort 已注明）
- 处置：并发分析——ServiceCore 每次 `new RunTelemetry(job.repoRoot)`（:535/:916），并发 job 线程持不同实例锁写同一目录，append 的"读末字节再追加"确可交错 → 真实冲突，需修。`RunTelemetry.java` 增加静态 per-directory 锁表 `LOCKS`（key=dir 归一路径），`append/tail/summary/prune` 全部改为 `synchronized (lock())`；跨实例、同 root 互斥。跨进程仍 best-effort（单写者拓扑为受支持形态，javadoc 注明，末字节换行守卫仍兜底撕裂片段）。不改调用方（ServiceCore 脏，避免冲突）。新增 TestRunTelemetry 并发用例：8 线程 × 50 条、每线程独立实例，断言行数与每行可解析。
- 验证：TestRunTelemetry.concurrentAppendsFromDistinctInstancesStayPerRootSerialized（job-mxv73wn0-441）

### F-nop-ib-part4-09 QueueFullException 继承 IllegalStateException 未复用 NopIbException
- 判定：waived(exception-exempt)
- 处置：类型化 ISE 子类、英文消息、携带 queueDepth/queueLimit 供 429 body；分层是有意的——若改 extends NopIbException，任何 `catch (NopIbException)` 通用 500 路径会吞掉 429 契约，属行为回归风险。规则 1 豁免适用。
- 验证：不适用

### F-nop-ib-part4-10 ScopePlanner.taskOwnersCovering 多层嵌套扫描且每次新建 TaskRunner
- 判定：fixed
- 处置：`ScopePlanner.java`——TaskRunner 实例惰性创建并复用；walkBase 结果按 `(owner, glob)` 缓存（instance map，null 值用 containsKey 区分），触发一次仅解一次；changed 路径归一化提升到 owner 循环外；owner 命中后 break 三层循环。复杂度从 O(M·P·G·walkBase) 降为每 (owner,glob) 一次 walkBase + 纯内存 glob 前缀比较。ScopePlanner 为单线程 plan 计算期使用，实例缓存无并发风险。
- 验证：模块级 check 绿 + 既有 scope 测试集随 job-mxv73wn0-441 全模块 run（512 tests, 0 failed, 0 errors，含本批全部新增用例）验证
