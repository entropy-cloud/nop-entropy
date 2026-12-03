# 分区报告 01：junit / cli / 测试缓存面

> 独立子代理审计，未参考既有 nop-ib 审计记录。范围：`io.nop.ib.junit.*`、`io.nop.ib.cli.*`（TestCommand、SurefireReportParser、RerunFailedStore、TestReporter、CleanCommand、ClasspathCommand、BenchCommand 等）、NopIbMain、NopIbException。共 13 文件约 5000 行。

## Blocker

**IB-A-001 容器级失败不计入 → setup 失败的类假绿**
- 证据：`junit/IbJUnitRunner.java:157` 与 `:397` 两处监听器均为 `if (!id.isTest()) return;`。
- 影响：`@BeforeAll`/扩展/`@Nested` 容器抛异常时 FAILED 的是容器 identifier，叶子以 skipped 收场——类计 tests=0/failures=0，fork exit 0；worker 池路径还会记入 missingClasses 且整体 exit 0，模块判绿并可被 GREEN 缓存记录。surefire 会把容器失败报为 Error，此处方向是假绿。

## Major

- **IB-A-002** worker 池路径缺失 exit-2 缺类重试：`cli/TestCommand.java:1343` 仅单 fork 路径 `exitCode()==2` 触发 Maven test-compile 重试；`JUnitWorkerPool.java:341` 池路径 exit 只会是 0/1，`missingClasses` 既不重试也不告警 → 缺失类 0 测试照常 EXIT_OK。
- **IB-A-003** worker 模式把 tag-excluded 类误报为 missing：单 fork 主路径有 `Class.forName` 兜底（`IbJUnitRunner.java:128-137`），worker `executeClass`（:385-426）无此检查，tag 过滤后 tests=0 → 记入 missing，污染 IB-A-002 判定。
- **IB-A-004** exit-2 字节码指纹对拍快照不解析 repoRoot（`TestCommand.java:1463` `Path.of(dir)`、`:1476`；同文件 `:651,:1083` 均用 `engine.getRepoRoot().resolve`）——service 进程 cwd ≠ 项目根：轻则快照取不到退化全量重试（性能），重则对拍错误哈希集合 → gate 误放行拼假绿。
- **IB-A-006** 测试缓存指纹遗漏 surefire `additionalClasspathElements`：`TestCacheStore.java:308-318` 只含 argLine/skipTests/groups/includes/excludes/sysprops/env；fork 实际附加 ACLE（`TestCommand.java:1171-1181`）。
- **IB-A-007** 指纹遗漏 `nop-ib.config.json` 的 test.* 配置（resetters/workerMaxClasses/useSingleFork）；RUNTIME_DIMS（`TestCacheStore.java:65-66`）只有 ib 版本 + JDK feature。
- **IB-A-025** `bench` 失败路径遗留探针编辑：`BenchCommand.java:72` 写入编辑后，`:76/:85` 两次 run 与 `:82` restore 同在 try 内，`:87` catch 直接返回不恢复 → 源文件保持污染状态。

## Minor

- **m1** `JUnitForkExecutor` resultFile 在超时（:293-307）与异常（:324-329）路径泄漏，finally（:330-346）只清 argFile/outFile。
- **m2** fork-logs 无保留策略（`JUnitForkExecutor.java:399` 注释自认），dumpForkLog 可 >100MB/次。
- **m3** `RerunFailedStore.java:78` 字符串替换推导 surefire-reports 目录，非标准 testOutputDir 时静默漏跑。
- **m4** argLine 解析 `split("\\s+")` + 全串剥引号（`JUnitForkExecutor.java:112,569`），含空格路径的 agent 参数碎片化。
- **m5** `SurefireClassFilter.java:59-76` 丢弃 include 模式包锚定，`net.foo.Test*` 扩大为全包匹配。
- **m6** `NopIbMain.java:192-194` 未知 flag 静默吞为 positional。
- **m7** 指纹 JDK 维度仅 `feature()`（`TestCacheStore.java:66`）。
- **m8** differential rerun 覆盖结果丢 `resetFailed` 键（`JUnitWorkerPool.java:183,190-192`）。
- **m9** `indexRecovered` 用子串 `"recovered"` 探测（`TestCommand.java:1015`），脆弱 seam。

## Watch

- `--fail-fast` 不作用于 `--rerun-failed` 与 `--class` 循环（:341-351,491-513）。
- `RerunFailedStore` WRITE_LOCK 仅进程内，service/CLI 并发写可丢更新。
- worker 池 `idle.poll(5s)` 落空即 `spawn()`（:149-154），瞬时可能超预算近一倍。
- worker `System.getProperties().clear()+putAll`（`IbJUnitRunner.java:338-339`）窗口内并发线程见空属性表。

## 设计建议

worker 结果文档统一 discovered/excluded/missing 三分类消除双路判定分叉（覆盖 IB-A-002/003）；config 哈希并入 RUNTIME_DIMS（覆盖指纹遗漏项）；all-path temp 资源统一 Closer 收口。
