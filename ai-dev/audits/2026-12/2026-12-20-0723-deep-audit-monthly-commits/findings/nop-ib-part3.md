# nop-ib-part3 审查结果

## 范围与覆盖
- 读取的 patch 文件：`parts/nop-tools_nop-ib.part3.patch`（4689 行，分 4 块完整读完）
- 涉及文件（均非 `_` 前缀生成文件）：`compile/IncrementalCompileExecutor.java`、`compile/MavenFallback.java`、`compile/ResourceSync.java`(新)、`engine/GitChanges.java`、`engine/IbEngine.java`、`engine/SourceSnapshot.java`(新)、`ibrun/Main.java`(新)、`index/ClassInfo.java`、`index/UnitIndex.java`、`index/UnitIndexStore.java`、`index/UnitIndexer.java`、`javac/JavaCompilerFacade.java`、`json/JsonIn.java`、`json/JsonOut.java`、`junit/IbJUnitRunner.java`
- 未覆盖/跳过：无。本批不含 docs-for-ai 内容（H 节不适用）。

## Findings

### [Major] F-nop-ib-part3-01 `JsonIn.silentParseSequence` 迁移到平台 JsonParser 后多文档序列恒返回 null
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/json/JsonIn.java:65-79`；消费方 `cli/ServeHttp.java:711-733`（`jobSnapshot` → `parseCliOutput`）
- 证据：
  ```
  TextScanner sc = TextScanner.fromString(SourceLocation.UNKNOWN, text);
  JsonParser parser = new JsonParser().checkEndAfterParse(false);
  while (!sc.isEnd()) {
      values.add(parser.parseJsonDoc(sc));      // 第 2 个文档起抛错 -> catch -> return null
  }
  ...
  } catch (Exception e) { return null; }
  ```
  实测（`java -cp ~/nop-ib/nop-ib.jar`，jar 构建于 12-19，含 JsonParser 版 JsonIn）：
  ```
  silentParseSequence("{\"a\":1}\n")              -> {a=1}
  silentParseSequence("{\"a\":1} {\"b\":2}")       -> null
  silentParseSequence("{\"a\":1}\n{\"b\":2}\n")    -> null
  ```
- 问题：`parseJsonDoc` 解析完第一个文档后 scanner 停在其后的空白/下一文档起始字符处，`isEnd()` 为 false；再次调用 `parseJsonDoc` 时 `skipBlankAndComment` 后 `sc.cur` 已是 `{`——但 `handler.beginDoc/endDoc` 等状态在同一 parser/handler 上复用，实测第 2 个文档解析抛异常，被 `catch (Exception)` 吞成 `null`。结果是 Javadoc 与 `ServeHttp.jobSnapshot` 契约（"multiple lines -> array of objects"）失效：任何输出 ≥2 个 JSON 文档的 CLI 命令，其 `/v1/job/{id}` 的 `payload` 字段都退化为原始字符串而非数组。旧手写实现（按 `pos` 逐值读取）没有此问题，属于迁移引入的回归；错误被静默吞掉，无任何日志。
- 建议：逐文档用独立 scanner 切片或为每个文档新建 `JsonParser`/`BuildObjectJsonHandler`；在 `catch` 中至少 `System.err` 记录一次；补 `TestJsonIn`（当前 `src/test` 下无任何 JsonIn 测试，见 F-09）。

### [Minor] F-nop-ib-part3-02 `generatedJavaFilesCache` 的 key 与失效 key 不一致，按模块失效永远不命中
- 位置：`IncrementalCompileExecutor.java:949`（key=`genRoots.toString()`）vs `:1217`（`remove(m.getArtifactId())`）
- 证据：
  ```
  return generatedJavaFilesCache.computeIfAbsent(genRoots.toString(), ignored -> {...});
  ...
  private void invalidateFreshnessCaches(IbModule m) {
      generatedJavaFilesCache.remove(m.getArtifactId());   // key 类型不匹配
  ```
- 问题：同一次 run 内模块被重建（`buildWholeModule` / `refreshMavenReactorOutputs`）后，其 generated .java 列表缓存不会被失效（除非恰好走了 codegen 分支的整体 `clear()`）。目前因 Maven codegen 才会改变 gen 文件集、而该分支整体 clear，实际影响小，但失效逻辑是死代码且注释声称已失效。
- 建议：缓存 key 改为 artifactId（在 `generatedSourceRoots(module)` 内按模块缓存），或删除该 `remove`。

### [Minor] F-nop-ib-part3-03 `refreshMavenReactorOutputs` 在非关键 sweep 路径抛异常，可使"与本次请求无关的模块"中止整个编译
- 位置：`IncrementalCompileExecutor.java:1315-1325`（调用链 `buildMissingProducts(critical=false)` → `buildWholeModule` → Maven 成功 → 本方法）
- 证据：
  ```
  if (source != null && Files.isDirectory(source))
      throw new NopIbException("Maven rebuilt module without output directory: " + module.getArtifactId());
  ```
- 问题：`buildWholeModule` 的契约是"critical=false 时失败只记录不中止"，但 Maven 成功后对 `-am` 闭包内每个模块的校验以抛异常方式跳出，绕过 `rebuildFailed/clearFailure` 的非致命约定。若闭包内存在有 `src/main/java` 目录但 Maven 不产出 classes 的模块（如 packaging=pom 却带源码目录、或 skip 标志），一次 scoped compile 会被无关模块炸掉。待确认：模型是否会把这类模块的 `sourceDir` 置为已存在目录（确认方法：在 reactor 中 grep packaging=pom 且含 `src/main/java` 的模块，跑 `compile --paths` 复现）。
- 建议：在 `critical=false` 路径把该条件降级为 `LOG.warn` + `mavenRefreshedThisRun` 跳过；仅在 critical 路径抛出。

### [Minor] F-nop-ib-part3-04 `#sweep-failed` 伪 key 在 pass 1 路径泄漏到模块键 diagnostics
- 位置：`IncrementalCompileExecutor.java:254`（对比 `:1080` 已用 `remove`，IB-A-033 修复只覆盖了一处）
- 证据：
  ```
  diagnostics.put(moduleId, diagnostics.getOrDefault(moduleId + " #sweep-failed",
          List.of("required module bootstrap failed")));
  ```
- 问题：该路径下 `"xxx #sweep-failed"` 仍留在 `diagnostics` map 中，经 `getDiagnostics()` → `putBoundedDiagnostics` 原样输出到 `--json` 的 `diagnostics` 对象，违反"模块键 contract"（IB-A-033 自己声明的约束）。
- 建议：与 1080 行一致，先 `remove` 再 `put`。

### [Minor] F-nop-ib-part3-05 `ResourceSync.reconcileModule` 吞掉每个文件的 IOException，只计数不记名
- 位置：`ResourceSync.java:107-121`；调用方 `IncrementalCompileExecutor.java:220-235`
- 证据：
  ```
  } catch (IOException e) {
      failed++;
      // The caller determines whether this failure is in scope.
  }
  ```
  调用方诊断：`"resource reconciliation failed for module " + ... + ": " + rc[1] + " resource(s)"`
- 问题：失败时既不记录文件路径也不记录异常消息，用户只拿到"N resource(s)"，无法定位是权限、同名目录还是磁盘问题；与同方法 Javadoc "aborts with a NopIbException naming the file — never silently out of sync"（`sync`）的约定不一致。
- 建议：返回前 N 个失败 `path: message`（或至少 `System.err`/LOG 记录），并入 diagnostics。

### [Minor] F-nop-ib-part3-06 每次 compile 都对全部 reactor 模块做资源树 walk + stat（性能）
- 位置：`IncrementalCompileExecutor.java:215-228`（`for (IbModule m : model.getModules()) reconciler.reconcileModule(m)`）；`ResourceSync.java:97`
- 问题：注释说明"Reconcile every module so an out-of-scope copy failure stays visible"，但代价是每个 `compile`/`check`（包括 `--paths` 单文件）都 `Files.walk` 343+ 模块的全部 main/test 资源目录并逐文件 `getLastModifiedTime`×2；与同文件 IB-A-017/IB-A-018 为减少每次编译磁盘扫描所做的工作相悖。out-of-scope 的失败计数可以只对 `requiredResourceModules` 及其上游闭包做 walk 获得。
- 建议：把全量 reconcile 限定在 bare（`bootstrapScope == null`）请求；scoped 请求只 reconcile `requiredResourceModules`。

### [Minor] F-nop-ib-part3-07 `MavenFallback.delegate` 进程启动后的非 Interrupted 异常路径不销毁子进程
- 位置：`MavenFallback.java:171-213`
- 证据：
  ```
  process = io.nop.ib.runtime.ChildProc.startWithEofStdin(pb);
  io.nop.ib.runtime.ProcessTracker.register(repoRoot, proc);
  Thread pump = new Thread(...); pump.start();
  ...
  } catch (IOException e) { throw new NopIbException("failed to launch maven delegation: ...", e); }
  ```
- 问题：`startWithEofStdin` 之后若 `ProcessTracker.register`、`new Thread`/`start()` 或 `waitFor` 以外的 RuntimeException/IOException 抛出（例如 OOM: unable to create native thread、register 内部异常），mvn 子进程既不被 `killProcessTree` 也不在 `ProcessTracker` 注销（`finally` 只覆盖内层 try），成为孤儿并继续写同一 worktree；gate permit 会释放，于是下一个 Maven 委派与孤儿并发写 target/。
- 建议：外层 `catch (IOException | RuntimeException e)` 中若 `process != null && process.isAlive()` 则 `killProcessTree` + `unregister`，再重新抛出。

### [Minor] F-nop-ib-part3-08 `IbJUnitRunner` 用 `Class.forName` 的任意 `Throwable` 判定"类缺失"
- 位置：`IbJUnitRunner.java:130-137`、`:481-491`（`catch (Throwable ignored)` → `missing = true`）
- 证据：
  ```
  try { Class.forName(cls, false, IbJUnitRunner.class.getClassLoader()); }
  catch (Throwable ignored) { missing = true; }
  ```
- 问题：`NoClassDefFoundError`/`ExceptionInInitializerError`（传递依赖缺失、链接期失败）与 `ClassNotFoundException` 一律视为 "genuinely absent"，进入 exit-2 "missing → 重编译重试" 契约；而这类错误重编译无法修复，且真实原因（哪个符号链接失败）被丢弃。`Throwable` 还会吞 `OutOfMemoryError`/`StackOverflowError`。同文件 `:418-431` 的 `catch (Throwable discoveryFailure)` 分支只对 `ClassNotFoundException` 特判，其余 `Throwable`（含 Error）被 `throw discoveryFailure` 原样抛出——两条路径对同一情况分类不一致。
- 建议：只把 `ClassNotFoundException` 视为 missing；`LinkageError` 等记为 failure 并带 `t.getMessage()`；不要 catch `Error`。

### [Minor] F-nop-ib-part3-09 测试缺口
- `json/JsonIn`：`src/test` 下无任何测试（`git ls-files | grep JsonIn` 为空），而本区间把它从手写解析整体替换为平台 JsonTool（直接导致 F-01 未被发现）。
- `engine/GitChanges`（NUL 分隔 + 过滤 `.nop-ib/`、`_tmp/`）、`junit/IbJUnitRunner`（excluded/missing 分类、容器失败计数、`parseWorkerRequest`）无对应测试文件。
- 建议：至少为 `silentParseSequence`（单文档/多文档/带尾随换行/夹杂非 JSON 行）与 `parseWorkerRequest` 补单测。

### [Nit] F-nop-ib-part3-10 导入分组与内联全限定名
- 位置：`IncrementalCompileExecutor.java:12-13`（`org.slf4j.*` 插在 `io.nop.*` 之间）、`:20`（`java.util.concurrent.TimeUnit` 插在 `java.nio.file.*` 之间）、`:25`（`LinkedHashMap` 在 `HashSet` 之后）、`:22`（`Path` 在 `Paths` 之后）；全文大量内联 `io.nop.ib.scope.ModuleGraph`、`io.nop.ib.util.BoundedTailBuffer`、`java.util.Objects`、`java.util.Collections`；`SourceSnapshot.java:10-16` 导入间多余空行。
- 建议：按 `io.nop.*` → 第三方 → `java.*` 重排，内联全限定名提为 import。

### [Nit] F-nop-ib-part3-11 重复/错位 Javadoc
- 位置：`IncrementalCompileExecutor.java:464-469`（两段连续 `/** */`，第一段"主/测试源根分区"悬空）、`:1680-1681`（原 `deleteClassProducts` 的 "Top-level name + prefix sweep" 注释被新 Javadoc 挤开，实际挂到 `deleteOrphanClassProducts` 上）。
- 建议：合并/移回各自方法。

### [Nit] F-nop-ib-part3-12 已引入 slf4j Logger 仍混用 `System.err.println`
- 位置：`IncrementalCompileExecutor.java:1014`、`:1634`；`UnitIndexStore.java` 的 `loadOrNullOnFormatMismatch` 警告。
- 建议：统一走 `LOG.warn`。

### [Nit] F-nop-ib-part3-13 `ibrun/Main` 细节
- `Main.java:188` 失败时打印 `"error (0): "` 标签误导（code 恒为 0）。
- `Main.java:265/283/382` `runMs`/`queueWaitMs` 经 `intOf` 转 `Integer`，>24.8 天溢出（现实影响极小）。
- 服务端非 2xx（如 500/503）也返回 `EXIT_USAGE`(3)，与"3 = 用法错误"契约不完全一致。
- `parseWorkerRequest`（`IbJUnitRunner.java:350`）每行重新 `Pattern.compile`。

### [Nit] F-nop-ib-part3-14 小的 O(n²)
- `IncrementalCompileExecutor.java:1451` `mainSources` 用 `out.contains(rel)` 对 List 去重（改为 `LinkedHashSet`/`HashSet` 判定）；`hasRecompiledDependency` 每条边线性扫描 `model.getModules()`，而同类 BFS 已有 `modulesByGa()` 索引。

## 已核对无问题项
- 子进程：`MavenFallback` stdout 由守护线程持续排空 + `waitFor(timeout)` 为准 + 超时 `killProcessTree` + `pump.join(5s)` 有界；`redirectErrorStream(true)` 无 stderr 管道死锁；`GitChanges` stderr `INHERIT`、stdout `readAllBytes` 后 `waitFor`；`Main.gitRootOrCwd` 合并流读尽。退出码：超时返回 75、透传 `exitValue()`，与 AGENTS.md 契约一致。
- 命令注入：Maven/git 均经 `ProcessBuilder(List)` 无 shell；`-pl` 选择器强制 `:` 前缀；`--add-modules` 值作为独立 argv 传给进程内 javac。
- 并发：`IncrementalCompileExecutor`/`ResourceSync`/`SourceSnapshot` 均为每命令新建实例（非共享单例）；`MAVEN_GATE` 静态 `Semaphore` 获取有界、可中断、finally 释放；`IbEngine.model` volatile + LRU 由 `synchronized engineFor` 守护；`UnitIndex` 懒缓存双检锁 + `put` 失效，`classesDigest` 竞态最坏返回 null（fail-safe）；监听器计数 `synchronized(counts)`。
- 共享状态文件：`pending-compile-impact.json` 原子写（`AtomicFiles`）+ TTL + 损坏时保守全量；`SourceSnapshot` 仅在成功路径 `save()`，失败不推进磁盘快照。
- 错误处理约定：全部抛 `NopIbException`/`NopIbUsageException`/`NopIbJsonException`（模块级），英文消息，带 cause；未见裸 `new RuntimeException`、无 Spring 注解、无 IoC 注入（nop-ib 非 NopIoC 宿主）。
- 生成文件：本批 diff 未触及任何 `_` 前缀文件或 `_gen/`。
- 索引格式：`FORMAT_VERSION` 2→3 与 `contentHash` 算法变更配套，旧版本被 `loadOrNullOnFormatMismatch` 拒绝并告警；`sanitize` 处理孤立代理项；`UnitIndexStore.save` 原子写 + 一次重试，cause 消息内联。
- 安全：HTTP 端点鉴权/SSRF 面不在本批文件（`ServeHttp`/`ServiceCore` 仅作为上下文查看）；日志未见 token/环境变量泄漏。
- 主/测试源分区、`src/<set>/resources` 排除、相对 classpath 绝对化、deletion-only 批次跳过 javac：逻辑核对正确。

## 统计
- Blocker: 0, Major: 1, Minor: 8, Nit: 5
