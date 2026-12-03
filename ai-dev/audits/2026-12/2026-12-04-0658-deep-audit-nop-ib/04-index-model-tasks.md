# 分区报告 04：index / model / tasks / util 面

> 独立子代理审计，范围：`io.nop.ib.index.*`、`io.nop.ib.model.*`、`io.nop.ib.tasks.*`、`io.nop.ib.util.*` 及 nop-commons 的 `SegmentGlobPathMatcher`。整体设计合理（原子写、格式版本守卫、fail-loud 索引）。

## Major

- **IB-A-008** Glob `**` 丢段对齐：`SegmentGlobPathMatcher.java:61-65`（nop-kernel/nop-commons，nop-ib `GlobMatcher.java:24` 委托）把 `a/**/b` 译为 `a/.*b`，误匹配 `a/xb` → nop-ib.tasks 的 inputs/outputs 指纹集合多收/漏收。注意：这是 nop-commons 共享类，修改需评估其他调用方。
- **IB-A-009** xscript 路径逃逸检查是字符串前缀比较：`TaskRunner.java:165` `!resolvedScript.startsWith(repoNorm)`，repo=`/repo` 时 `/repo-evil/evil.xscript` 通过。修复：`Path.startsWith`（组件级）或 relativize 检查。
- **IB-A-010** IbModel FORMAT_VERSION 只写不校验：`IbModel.java:152` 写入、`fromMap:172` 不读、`ModelStore.load:39` 不查（对比 `UnitIndexStore.load:114` 有守卫）→ 旧/损坏模型静默接受。
- **IB-A-014** `ModelRefresher.runMaven:497-500` stdout/stderr 全量堆 StringBuilder（461 模块 dependency:list 可达数十 MB）→ 常驻服务 OOM 风险；已有 BoundedTailBuffer 未用。
- **IB-A-015** runMaven 超时只 destroyForcibly 直接子进程（:502-505），不杀 Maven 子 JVM（对比 `TaskRunner.java:126` 有 killProcessTree）→ 孤儿 JVM 占资源。
- **IB-A-022** `BoundedTailBuffer:51-57` 饱和后每 append O(maxChars) 搬移；建议 chunk deque 或低水位截断。
- **IB-A-020** `UnitIndex.testClasses:240-247` `ownsDispatchableNested` 每候选线性扫全量 class keySet；`coveredByOuterContainer:224` 每候选 new HashMap memo → 大测试模块 O(n²)。
- **IB-A-023** `hashInputs:233` 全量 readAllBytes 做哈希 → 大输入内存尖峰；改流式 digest 语义不变。

## Minor

- **IB-A-041** `FastHash.java:71` 4 字节尾块乘 `P2` 偏离 XXH64 规范（PRIME64_1）——自比较不破坏正确性，但与类文档不符，互操作/向量对照会踩坑。
- **IB-A-042** `TaskFingerprint.save:39` 非原子写（应 AtomicFiles）。
- **IB-A-043** `UnitIndexer.java:117-118` sourceFile 前缀硬编码 src/main|test/java；非标准布局映射错误且 `UnitIndex.testClasses:155` 依赖 src/test/ 前缀 → 整体漏派发；IbModule 已有 testSourceDir 应传入。
- **IB-A-044** `ModelStore.load:43-48` 不捕解析异常，丢失 "run model refresh" 修复指引（对比 `UnitIndexStore.loadOrNullOnFormatMismatch:143`）。
- **IB-A-024** `UnitIndexer.collectSignature:376-377` 每方法 new Pattern，字节码扫描热点；提为 static final。

## Watch

- `ModelRefresher.mvnOnPath:458` `getenv("PATH")` 可为 null → NPE。
- `TaskRunner.hashInputs:217-227` classpath 条目只取 size+mtime（有意成本取舍，建议 design 注明）。
- `ModelRefresher.coverageSuspects:291` substring 少于 2 冒号防御缺失。
- `AtomicFiles` 无 fsync（model.json 属权威状态，建议 write 后 force）。
- `UnitIndex.testClasses:189-202` 外部超类具体类一律派发（已知取舍），建议保留派发计数可观测性。

## 设计建议

- UnitIndexer.scan 按 (path,size,mtime) 跳过未变 class 文件——增量 refresh 从秒级到毫秒级。
- ClassInfo.refs persist 时裁剪 JDK-only 引用（逆向依赖图不关心 `java./javax./jdk./sun.`）。
