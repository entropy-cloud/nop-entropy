# 批次 nop-ib-c 台账（nop-ib-part5.minors，6 条）

统计：waived 0 / test 2（含红→绿）/ fixed 2 / skip 0 / already-fixed 2 / concurrency-analysis 0

### F-nop-ib-part5-02 看门狗判定 stalled 后未中断 lane 线程
- 判定：already-fixed
- 处置：live HEAD `ServiceCore.java`（reapStalledJobs，killAll 后）已有 `Thread t = job.thread; if (t != null) t.interrupt();`，附注释 `F-part5-02: same reclamation as cancel()`。与 finding 建议一致。
- 验证：不适用（前批已落地）

### F-nop-ib-part5-03 `/v1/jobs?projectDir=` 过滤未归一化
- 判定：already-fixed
- 处置：live HEAD `ServiceCore.java:875-878` 已改为 `filterRoot = IbEngine.discoverRepoRoot(Path.of(projectDir)).toRealPath()` 归一后与 canonical repoRoot 相等比较，死逻辑 dirSuffix 已删除。
- 验证：不适用（前批已落地）

### F-nop-ib-part5-04 非 UTF-8 下 CharsetOffsetMap 逐码点 encode 性能退化
- 判定：fixed
- 处置：`RegexSearcher$CharsetOffsetMap` 构造器分支化：UTF-8 保持算术快路径；非 UTF-8 复用单个 `CharsetEncoder` + 可复用 `ByteBuffer`（overflow 防御性回退 `charset.encode`）。另按建议第二项，`findAllByLines` 改用整文件 wholeMap 做行内偏移平移（`wholeMap.byteOffsetOf(lineStart+idx)`），不再每行新建 `CharsetOffsetMap`。
- 验证：EncodingCharsetWiringTest（GBK 偏移正确性，job 见下）+ RegexPrefilterEquivalenceTest（UTF-8 映射 parity）

### F-nop-ib-part5-05 findAllByLines 跳过空行，`^$` 在空行不命中
- 判定：fixed（红→绿）
- 处置：`RegexSearcher.findAllByLines` 去掉 `lineEnd > lineStart` 长度判断，空行也执行 matcher；仅跳过尾部换行后的空串（不构成行，与 rg 一致）。新增回归测试 `RegexPrefilterEquivalenceTest.testEmptyLineMatchesUnderLineScan`（pattern `^\s*$`，data `a\n\nb\n`，缺陷态 0 命中红，修复态 1 命中于字节偏移 2）。
- 验证：testEmptyLineMatchesUnderLineScan（job 见下）

### F-nop-ib-part5-06 SLOW 预滤 requiredExtension 未把 `]` 当边界
- 判定：fixed（红→绿）
- 处置：`GlobMatcher.requiredExtension` 自右向左遇 `]` 时 `lastIndexOf('[', i)` 跳回配对 `[`（字符类整体不参与字面 run）；未配对 `]` 维持字面量处理。新增回归测试 `GlobMatcherTest.testCharClassDoesNotPoisonRequiredExtension`（`match("a.[b.c]", "a.b")`，缺陷态被 `.c]` 预滤假阴性 → 红）。
- 验证：testCharClassDoesNotPoisonRequiredExtension（job 见下）

### F-nop-ib-part5-07 JqFileSupport 裸 IllegalArgumentException
- 判定：fixed
- 处置：`JqFileSupport.java` 三处（fromText / requireSingleOutput×2）改为 `io.nop.jq.runtime.JqRuntimeException`，消息保持英文；更新 `TestJqFileSupport` 对应断言（3 处 assertThrows 类型）。注意：该异常会携带 errorValue，被 jq `catch` 捕获语义无害（这三个入口均在表达式求值之外）。
- 验证：io.nop.jq.file.TestJqFileSupport（job 见下）

## 验证与冲突说明
- 测试统一经 `~/nop-ib/bin/ib-run test --class <module>:<FQCN>`，全部通过（exit 0）：
  - TestJqFileSupport → job-mxv73wn0-521
  - RegexPrefilterEquivalenceTest（含新增 testEmptyLineMatchesUnderLineScan，红→绿）→ job-mxv73wn0-530
  - GlobMatcherTest（含新增 testCharClassDoesNotPoisonRequiredExtension，红→绿）→ job-mxv73wn0-535
  - EncodingCharsetWiringTest（GBK 偏移正确性）→ job-mxv73wn0-568
- 环境冲突（过程中出现、均已恢复，不遗留）：核查期间 nop-core（另一批次 CoreErrors/ResourceComponentManager）与 nop-git-core、nop-wf-core 先后处于编译失败的中间态，导致共享 reactor 多次编译失败、队列一度积压 20+ job；本批次未触碰这些模块，重试后在 reactor 干净窗口全部跑绿。
