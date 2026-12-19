# nop-ib-part5 审查结果

## 范围与覆盖
- 读取的 patch 文件（均用 read 分块完整读完）：
  - `_tmp/review-2026-12-20/parts/nop-tools_nop-ib.part5.patch`（1981 行，ServiceCore / tasks::GlobMatcher,TaskConfig,TaskConfigLoader,TaskFingerprint,TaskRunner / util::AtomicFiles,BoundedTailBuffer,FastHash）
  - `_tmp/review-2026-12-20/html/modules/nop-tools_nop-rg.patch`（1572 行，JsonOutput / NopRgMain / ByteText / LineCursor / LineMatch / MatchAggregator / RegexLiteralExtractor / RegexSearcher / SearchCommand / SearchCoordinator / Submatch / glob::CompiledGlob,GlobMatcher）
  - `_tmp/review-2026-12-20/html/modules/nop-tools_nop-jq.patch`（117 行，JqFileSupport）
- 未覆盖/跳过：无。背景中提到的「封装 ripgrep/jq 二进制进程」与实际 diff 不符——nop-rg 是纯 Java FFM 实现（无外部进程），nop-jq 是纯 Java 引擎；按实际内容审查。

## Findings

### [Major] F-nop-ib-part5-01 IB-FIX-6 看门狗的活性信号在实际写路径上永不刷新，健康任务运行超 30 分钟会被误判 stalled 并杀掉进程树
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:583-616`（LineTee）、`:202-233`（reapStalledJobs）
- 证据：
  ```
  583: public void write(int b) {
  586:     job.lastActivityNanos = System.nanoTime();   // 只有单字节路径刷新
  ...
  601: public void write(byte[] src, int off, int len) {   // 批量路径：无 lastActivityNanos 更新
  ...
  216: long last = job.lastActivityNanos != 0L ? job.lastActivityNanos : jobStartNanos(job);
  228: if (now - last < timeoutNanos) continue;
  230: ProcessTracker.killAll(job.repoRoot);
  ```
- 问题：`PrintStream(OutputStream, true, UTF_8)` 的 `print/println/write(byte[])` 全部经 StreamEncoder 以 `write(byte[],int,int)` 落到底层流，`write(int)` 实际从不被调用（全仓 grep `lastActivityNanos` 仅 ServiceCore 两处写入：`:412` 起点播种与 `:586`）。因此 `lastActivityNanos` 自任务开始后恒为起点值，任何持续输出、健康运行超过 `jobStallTimeoutMillis`（默认 30 min，且与 ib-run 客户端超时对齐——即客户端仍在等）的 `test`/`check`/`mvn` 任务都会被声明 FAILED、进程树被 kill。与注释「Deliberately conservative … A false positive would kill a genuinely slow build, which is worse」的意图正好相反；现有 pins 只测「静默」场景，未覆盖「持续输出超时」。
- 建议：在 `write(byte[],int,int)` 开头同样写 `job.lastActivityNanos = System.nanoTime()`（或将刷新下沉到 `flushLine()`）；补一个 pin：任务在超时窗口内持续经 `PrintStream.println` 输出，断言 `reapStalledJobs()` 返回 0。

### [Minor] F-nop-ib-part5-02 看门狗判定 stalled 后未中断 lane 线程，lane 槽位未必被释放
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:224-231`
- 证据：
  ```
  224: job.state = BuildJob.State.FAILED;
  230: ProcessTracker.killAll(job.repoRoot);
  // 无 job.thread.interrupt()
  ```
- 问题：`ProjectQueue` 的 lane 由 `lane.executor.execute(() -> execution.run())` 串行占用，只有 `execute()` 返回才释放。若 lane 线程卡在非进程等待（如 `budget`/网络/锁），仅改状态 + 杀进程不能令其返回，后续提交仍排在「尸体」之后——即该方法注释声称要解决的问题。对照 `cancel()`（`:768`）是有 interrupt 的。
- 建议：在 killAll 后对 `job.thread` 调用 `interrupt()`（状态已是 terminal，`execute` 的 finally 不会覆盖为 FAILED/DONE）。

### [Minor] F-nop-ib-part5-03 `/v1/jobs?projectDir=` 过滤只做字符串相等，未归一化（相对路径/symlink/子目录均查不到）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:862-873`
- 证据：
  ```
  862: String dirSuffix = projectDir == null ? null : (projectDir.endsWith("/") ? projectDir : projectDir + "/");
  871: if (!pds.equals(projectDir) && !pds.equals(dirSuffix))
  ```
- 问题：`j.get("projectDir")` 是 canonical repoRoot（`BuildJob.summary()` 写 `repoRoot.toString()`，经 `toRealPath()`），而入参是 `ServeHttp` 原样透传的用户串。`dirSuffix` 的 `equals` 分支永远与前一条件重合（死逻辑），说明原意是前缀匹配；结果：传相对路径、symlink 别名或子模块目录都返回空列表，多 agent 共享服务下误导调用方以为无任务。
- 建议：与 `submit()` 一致，用 `IbEngine.discoverRepoRoot(Path.of(projectDir)).toRealPath()` 归一后比较；若要支持子目录过滤改为 `startsWith`。

### [Minor] F-nop-ib-part5-04 非 UTF-8 `--encoding` 下 `CharsetOffsetMap` 逐码点调用 `Charset.encode`，整文件路径性能退化数个量级
- 位置：`nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/coordinator/RegexSearcher.java:237`（`findAllByLines` `:90-116` 每行再建一张 map）
- 证据：
  ```
  237: ByteBuffer buf = charset.encode(content.substring(charIndex, charIndex + chars));
  ```
- 问题：UTF-8 走算术快路径，但 gbk/shift_jis 下每个码点一次 `substring + encode`（各自新建 encoder/缓冲），10 MB 文件 ≈ 10^7 次；`findAllByLines` 还对每行重复建 `CharsetOffsetMap`。功能正确，但 `--encoding` 正是该特性的主要使用面。
- 建议：复用单个 `CharsetEncoder`，或用 `CodePoint→长度` 查表（BMP 内 char 长度可按 `charset.newEncoder().canEncode` 预算），至少每行复用 wholeMap 的行内切片。

### [Minor] F-nop-ib-part5-05 `findAllByLines` 跳过空行，`^$`/`^.{0}$` 在空行上不命中（与 rg 行模式分叉）
- 位置：`nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/coordinator/RegexSearcher.java:100`
- 证据：
  ```
  100: if (lineEnd > lineStart) {
  ```
- 问题：跨行不安全 pattern（含 `\s`、`\n`、`[^…]`）走逐行路径，空行不执行 matcher；rg 对 `^$` 会命中每个空行。该路径是 plan 2587 为对齐 rg 语义新增的，此处又引入新的分叉。
- 建议：去掉长度判断，直接对每行（含空串）执行 `matcher.find()`。

### [Minor] F-nop-ib-part5-06 SLOW 预滤 `requiredExtension` 未把 `]` 当作边界，字符类内的 `.` 会造成假阴性
- 位置：`nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/glob/GlobMatcher.java:158-178`
- 证据：
  ```
  if (c == '*' || c == '?' || c == '[' || c == '{' || c == '\\' || c == '/') break;
  // 向左扫描不因 ']' 停止
  ```
- 问题：模式 `a.[b.c]` 的尾部字面 run 被算成 `b.c]` → 必要条件 `.c]`，而真实匹配 `a.b` 不以 `.c]` 结尾 → 被预滤直接跳过（构造上并非「无假阴性」）。模式罕见，故 Minor。
- 建议：自右向左遇到 `]` 时跳到配对的 `[`（作为类整体不参与 run），或类内含 `.` 时返回 null。

### [Minor] F-nop-ib-part5-07 `JqFileSupport` 使用裸 `IllegalArgumentException`，未用模块级 `JqRuntimeException`
- 位置：`nop-tools/nop-jq/src/main/java/io/nop/jq/file/JqFileSupport.java:39,103,106`（HEAD；patch 行 45/110/113）
- 证据：
  ```
  throw new IllegalArgumentException("Unsupported data format: " + text);
  throw new IllegalArgumentException("jq produced no output; refusing to write an empty file");
  ```
- 问题：AGENTS.md 硬性约定「禁止裸 RuntimeException；模块内部用模块级异常类」，nop-jq 已有 `io.nop.jq.runtime.JqRuntimeException`（JqLexer 等在用），新文件未遵循；CLI 侧若按 `JqRuntimeException` 映射退出码会漏掉这几类用法错误。消息为英文，符合。
- 建议：改为 `JqRuntimeException`（或新增带 usage 语义的子类）。

### [Nit] F-nop-ib-part5-08 `BoundedTailBuffer.tailLines` 的 `Deque dq` 未使用；`n < -1` 时 `new ArrayDeque<>(负数)` 抛 IAE
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/util/BoundedTailBuffer.java:84`
- 证据：
  ```
  84: Deque<String> dq = new ArrayDeque<>(Math.min(n + 1, 256));   // 后续从未使用
  ```
- 建议：删除 `dq`，并对 `n` 做 `Math.max(0, n)`。

### [Nit] F-nop-ib-part5-09 `RegexSearcher.crossLineSafe` 字段声明在构造器之后、`main` 构造器使用前
- 位置：`nop-tools/nop-rg/nop-rg-core/src/main/java/io/nop/rg/core/coordinator/RegexSearcher.java:63`
- 证据：
  ```
  59: this.crossLineSafe = !RegexLiteralExtractor.mayMatchAcrossLines(regex);  // 构造器内
  63: private final boolean crossLineSafe;                                     // 字段在构造器下方
  ```
- 问题：语法合法（blank final），但字段夹在构造器与方法之间，破坏字段集中声明的惯例。
- 建议：移到 `pattern/charset/requiredLiteral` 旁。

## 已核对无问题项
- 子进程：`TaskRunner` 改为后台 pump 线程持续排空 stderr（上限 256KB），stdout DISCARD，`waitFor(timeout)`、超时/中断均 `killProcessTree` 并 `finally` 注销 `ProcessTracker`；`File.pathSeparator` 修复了 Windows classpath 分隔符。`ServiceCore.execute` 的 `LineTee/JobLog` 在 finally 关闭，budget 仅在已获取时释放，取消与终态转换均在 `synchronized(job)` 下，不会被 DONE/FAILED 覆盖。
- 并发：`submit` 的幂等/合并查找与入队在 per-root `submitLocks` 下原子；`engines`（access-order LRU）的读写与 `health()` 均 `synchronized`；`BuildJob` 可变字段均 volatile；`cli` 为 public volatile（有意供启动器赋值，仅服务进程内使用）。`Thread.interrupted()` 清理避免上一任务 cancel 污染复用的 lane 线程。
- 路径/注入：任务命令走 `ProcessBuilder` 参数数组（无 shell）；xscript 路径经 `toRealPath` 包含性校验；`walkBase` 对 `../` glob 做 repo 包含性校验（基于 normalize，未 realpath——symlink 目录逃逸待确认，风险低）。
- FFM：`ByteText`/`LineCursor` 的 `MemorySegment.asSlice` 长度均来自已映射文件的行边界，`(int)` 截断前长度 ≤ 文件行长度；`isValidUtf8` 正确拒绝 overlong/代理区/截断序列。
- 生成文件：三个 patch 均未触及 `_` 前缀文件或 `_gen/`。NopIoC：nop-ib/nop-rg/nop-jq 无 IoC 注入点。无 Spring 专有模式。
- 错误消息均为英文；nop-ib 统一用 `NopIbException/NopIbUsageException`（`QueueFullException` 为模块级子类）；nop-rg `NopRgMain` 非法 `--encoding` 走 stderr + exit 3，用法明确。
- 导入分组：新增文件（ByteText/AtomicFiles/BoundedTailBuffer/FastHash/JqFileSupport）符合 `io.nop.*` → 第三方 → `java.*`；`ServiceCore` 的 `java.io.IOException` 插在 `java.io.PrintStream` 之后、顺序正确。
- `TaskConfigLoader` 的 partial override：根文件严格校验、深层文件允许 partial、合并后 `finalizeAndValidate` 统一校验，错误消息指向声明文件。
- `AtomicFiles`：临时文件失败清理、Windows 重试、`ATOMIC_MOVE` 回退均正确。
- 测试：区间内 nop-ib/nop-rg/nop-jq 的 `src/test` 共 102 个文件、+12.5k 行（含 RegexPrefilterEquivalenceTest、SlowReferenceGlob 差分对拍），覆盖充分；缺口仅 F-01 描述的「持续输出」场景。

## 统计
- Blocker: 0, Major: 1, Minor: 6, Nit: 2
