# 2026-12-26 Code Graph 跨类调用边整层缺失

## Problem

- nop-code 对 nop-app-erp 建索引后，`calls` 集合 23,960 条 Java 调用边中只有 96 条跨类；`ErpSalOrderBizModel.cancel → cancelProcessor.cancel` 这类 BizModel → Processor 的核心委托边完全缺失。
- 消费方（nop-app-kms 的架构约定判定、扩展点分析）因此拿不到"每个 mutation 调用了哪个 bean 的哪个方法"。
- `usages` 的 CALL 类目 108,032 条 100% 同类（`enclosing.declaringClass == callee.declaringClass`），证明不是个别遗漏而是整层丢失。

## Diagnostic Method

- 先排除消费侧问题：直接读 nop-code split 导出的 NDJSON 重算跨类比例（23864 same / 96 diff），确认边在索引期就没产生。
- 读 `JavaFileAnalyzer`：`MethodCallExpr.visit` 里 `expr.resolve()` 失败被 catch 后只降级记录参数文本，`calleeQualifiedName` 留空；`CallReferenceResolver.resolveCall` 只处理非空限定名——链路在"求解器看不到类型"处断裂。
- 排除"求解器配置开关"：`enableSymbolResolution` 默认 true，`SYMBOL_SOLVER` 边存在（46,502 条）但全部是同类隐式调用的兜底产物（`resolveImplicitSameClassCalls`，其 javadoc 自述"反射求解器看不到被索引模块自身的类型"）。
- 根因确认：`JavaFileAnalyzer` 构造器只给 `CombinedTypeSolver` 挂了 `ReflectionTypeSolver`（仅 JVM/进程内类），没有任何项目源码根。
- 修复后首轮生产重跑仍无跨类边（与修复前字节数相同）→ 在 3 文件合成项目上复现 → 开 INFO 日志抓到第二条根因：`configureLanguageSourceRoots` 收到的 `resolveVfsPath` 产物是 `file:/private/tmp/...` URI 形态，`Path.of` 把整串当单元素相对路径，目录判定失败后被"无源码根"分支静默吞掉。

## Root Cause

- 类型求解器没有项目源码根：`JavaParserTypeSolver` 从未注册，跨类调用的 `calleeQualifiedName` 解析必然失败（第一根因）。
- VFS 解析产物是 URI 字符串，接线层用 `Path.of` 直接构造目录路径且失败后静默降级，掩盖了第一根因的修复（第二根因）。

## Fix

- `JavaFileAnalyzer`：构造器把 `CombinedTypeSolver` 包进 `SerializedTypeSolver`（javaparser 3.28 求解器/内部缓存非线程安全，而共享 analyzer 并发调用与可选并行分析是既有契约），新增 `addSourceRoot(Path)` 注册 `JavaParserTypeSolver` 并传入有界 LRU 缓存（`BoundedCache`，替代默认无界 `HashMap`，防大项目 AST 常驻内存）。
- `JavaLanguageAdapter`：按根集合缓存共享 analyzer 实例（每文件新建求解器会 O(N²) 重复解析全项目），`setSourceRoots` 变更根集合时重建。
- `ILanguageAdapter`：新增 `default setSourceRoots(List<String>)`（其他语言适配器无操作）。
- `SourceRootLocator`（nop-code-core）：定位 `**/src/{main,test}/java`，深度受限、修剪 target/build/_dump 等目录、结果排序（确定性）。
- `CodeIndexService.indexDirectory / indexFileSet`：扫描前调用 `configureLanguageSourceRoots`，内部先做 `file:` URI → 本地路径归一化（`toLocalDir`），源码根为空按降级记日志不阻塞索引。
- 完整链路以 3 文件合成项目经 CLI `index + export` 端到端验证：`Svc.go → Calc.add` 调用边出现，`provenance=SYMBOL_SOLVER`。

## Tests

- `nop-code/nop-code-lang-java/src/test/java/io/nop/code/lang/java/TestJavaCrossClassCallResolution.java` — 源码根注册后跨类调用解析出全限定名；无根时保持旧行为（钉住回归面）；适配器同根集合共享实例、清空重建。
- `nop-code/nop-code-core/src/test/java/io/nop/code/core/util/TestSourceRootLocator.java` — 多模块根定位、确定性排序、target 子树不入遍历、深度上限、非法形态。
- 既有 `TestJavaFileAnalyzerConcurrent`（单实例并发 analyze 契约）、`TestCodeSemanticsProductionWiring` 继续通过。

## Affected Files

- `nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/analyzer/JavaFileAnalyzer.java`
- `nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/analyzer/BoundedCache.java`（新增）
- `nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/analyzer/SerializedTypeSolver.java`（新增）
- `nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/JavaLanguageAdapter.java`
- `nop-code/nop-code-core/src/main/java/io/nop/code/core/analyzer/ILanguageAdapter.java`
- `nop-code/nop-code-core/src/main/java/io/nop/code/core/util/SourceRootLocator.java`（新增）
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java`

## Notes For Future Refactors

- `SerializedTypeSolver` 的串行锁是共享 analyzer 并发安全的前提；若引入按线程 analyzer 池或移除包装，必须先给 `JavaParserTypeSolver` 换成线程安全实现（javaparser 3.28 的内部 `JavaParser` 与 `InMemoryCache`=plain HashMap 都不是）。
- `resolveVfsPath` 的返回形态是 URI 或本地路径二选一，任何新消费方都必须过 `toLocalDir` 同款归一化，不要直接 `Path.of`。
- `BoundedCache` 容量（2048/512/65536）是内存/重解析折中；若索引运行出现内存压力或解析耗时上升，先查这两个数，不要回退到默认无界缓存。
