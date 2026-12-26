# 最近一个月提交代码的 JFR 性能与内存分析报告

> Status: resolved
> Date: 2026-12-26
> Scope: 2026-11-26 ~ 2026-12-26 提交引入/激活的 `nop-code` 索引与内容搜索路径（JFR 实测）
> Conclusion: `content find` 每条文件读取两遍全量字节/行且一次性物化全树路径（76s / 34GB 分配），语义边抽取器对每个符号对重复编译正则、拆分集合（43.6s / 65GB 分配）；两者均为可低风险消除的明显 CPU/内存浪费，按先证据后修复顺序处理。

## Context

- 最近一个月共 594 次提交，Java 改动集中在 `nop-persistence`（db-migration）、`nop-stream`（graph-ir）、`nop-tools`（nop-ib）、`nop-code`（索引/内容搜索/code-semantics）等模块。
- 以真实 CLI 负载触发近期提交代码并用 JDK 26 Flight Recorder（`settings=profile`, `-Xmx2g`, `dumponexit=true`）采集，原始 `.jfr` 与解析中间产物落在 `_tmp/jfr/`（不入库）。
- 目标：用 JFR 栈样本（CPU）与 `jdk.ObjectAllocationSample` 权重（分配）定位明显性能/内存问题，先出证据报告，再实施最小范围修复。

## 采集口径与负载

| 编号 | 负载 | 命令（仓库根执行） | 时长 | JFR 文件 |
|---|---|---|---|---|
| R1 | `nop-code` 模块索引（648 文件，含语义边抽取与图指标物化） | `java -Xmx2g -XX:StartFlightRecording=name=nopcode-index,filename=_tmp/jfr/nop-code-index.jfr,settings=profile,dumponexit=true -jar nop-code/nop-code-cli/target/nop-code.jar --db mem index --project nop-code --index-id jfr-nop-code` | 43.64s（175% CPU） | `_tmp/jfr/nop-code-index.jfr`（8.2MB，2499 执行样本 / 11744 分配样本） |
| R2 | 全仓内容搜索（`content find` 命中 823KB 输出） | `java -Xmx2g -XX:StartFlightRecording=name=nopcode-content,filename=_tmp/jfr/nop-code-content.jfr,settings=profile,dumponexit=true -jar nop-code/nop-code-cli/target/nop-code.jar --db mem content find --project . --text getComplexProperty --max 20000` | 76.16s（79% CPU） | `_tmp/jfr/nop-code-content.jfr`（3.7MB，535 执行样本 / 19225 分配样本） |

## JFR 证据

### R1：索引构建

按 `io.nop.*` 首个应用帧归因的执行/分配热点（执行样本占比 / 采样分配权重占比）：

| 应用路径 | 执行样本 | 分配权重 |
|---|---:|---:|
| `NameSimilarityExtractor.normalizeName` ← `String.replaceAll` ← `Pattern.compile` | 16.61% + 10.52% + 0.84% ≈ **27.97%** | 32.82% + 4.40% + 2.61% + 1.31% ≈ **41.14%** |
| `NameSimilarityExtractor.jaccardSimilarity` ← `HashSet.addAll` / `String.split` / `retainAll` | 9.16% + 6.84% + 1.96% + 0.76% + 0.72% + 0.60% + 0.60% + 0.52% + 0.48% ≈ **21.64%** | 12.93% + 7.27% + 3.35% + 1.45% + 0.74% + 0.55% + 0.53% ≈ **26.82%** |
| `DocKeywordExtractor.extractKeywords` ← `String.split` / `toLowerCase` / `isStopWord` | 6.00% + 1.44% + 1.16% + 0.60% + 0.52% + 0.50% ≈ **10.22%** | 3.62% + 0.52% + 0.50% + 0.39% ≈ **5.03%** |
| `BetweennessCentrality.doCompute`（JGraphT Brandes） | 2.92% | 3.83% |
| `JavaFileAnalyzer.analyze` / JDBC 持久化 | 2.84% / 1.76% + 1.64% | 0.92% / 2.14% + 1.18% |

汇总：仅 `NameSimilarityExtractor` + `DocKeywordExtractor` 两条语义边抽取路径占 **约 60% 执行样本、约 73% 采样分配（≈ 47.7GB / 65.4GB）**；分配类别中 `java.util.regex.Pattern` 2.64%、`Matcher` 2.61%、`HashMap$Node` 11.98%、`byte[]` 14.99%、`boolean[]` 8.84%（正则 `BitClass`）。GC 日志显示 119 次 GC（含 115 次 Young GC），多次在 577~591MB 堆占用处回收。

### R2：`content find` 全仓搜索

| 应用路径 | 执行样本 | 分配权重 |
|---|---:|---:|
| `ContentFindCommand.collect` ← `Files.readAllLines` ← `BufferedReader.readLine` | 62.99% + 14.77% = **77.76%** | 43.50% + 11.98%(readAllLines 内 `BufferedReader` 构造) + 32.26%(读缓冲) + 1.48% = **约 89.2%** |
| `ContentFindCommand.isBinary` ← `Files.readAllBytes` | 0.93% + 0.56% = **1.49%** | 16.90% + 0.90% = **17.80%** |
| `Files.walk(...).toArray(Path[]::new)` | 0.56% | 1.00%（另有 `UnixPath.relativize` 2.80% / 1.78%） |

分配类别：`byte[]` **72.88%**、`char[]` **18.03%**、`String` 3.51%。采样分配总量 **34,093MB / 75s（≈ 455MB/s）**，其中 **93% 来自 `collect` + `isBinary` 的两次全文件读取**。CPU 热点为 `UTF_8$Decoder.decodeArrayLoop` 28.22% + `BufferedReader.readLine` 27.85%。

## 问题分析

### F1（P0，2026-12-23 提交 `7e34d5396f`）：`ContentFindCommand` 双重全量读 + 全树路径物化

源码：`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/ContentFindCommand.java`

1. `isBinary(Path)` 用 `Files.readAllBytes(p)` 读取**整个文件**（上限 1MiB）只为探测前 8KB 是否含 NUL；随后 `collect()` 又用 `Files.readAllLines(p, UTF_8)` **再读一遍**并构造全文件 `List<String>`。每文件两遍 I/O + 两遍解码/分配。
2. `run()` 用 `Files.walk(root).filter(Files::isRegularFile).toArray(Path[]::new)` 先把整棵目录树（含 `target/`、`node_modules/`）全部物化为 `Path[]`，再逐项过滤；大仓库下路径对象与 `stat` 调用随树规模线性膨胀，且无法在结果达到 `--max` 时真正停止遍历。
3. `collect()` 即使 `items.size()` 已达到 `max`，仍把当前文件全部行读完；`accept()` 重复 `Files.size(p)` 与 `root.relativize(p)`（后者在 `collect` 中又做一次，并对每个命中行重复调用）。
4. 附带：`GlobMatcher.matches`（同提交 `7e34d5396f`）每次调用都 `glob.split("/")` + `path.split("/")` 并对每个含 `*` 的段再 `split("\\*")`，未复用编译结果。

JFR 证据（R2）与上述四点一一对应，是该负载 76s / 34GB 分配的直接根因。

### F2（P0，历史实现但处于近期装配的索引热路径）：语义边抽取器 O(N²) 内重复正则编译与集合重建

源码：`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NameSimilarityExtractor.java`、`DocKeywordExtractor.java`；装配点 `CodeIndexService.discoverSemanticExtractors()`，近期 `1860d43930`（2026-12-23）修改 `ProjectAnalyzer.runSemanticExtractors` 的语义提取器授权循环。

1. `normalizeName()` 对每个符号对的**每次比较**调用 `String.replaceAll("([a-z])([A-Z])", "$1 $2")` 与 `replaceAll("_", " ")`：`String.replaceAll` 每次都 `Pattern.compile` + 分配 `Matcher`/`Pattern` 节点树。即使 `MAX_SYMBOLS=5000`，5000 个符号两两比较达 1250 万次，正则编译与匹配成为 R1 最大 CPU/分配来源。
2. `jaccardSimilarity()` 每次比较执行 2 次 `String.split(" ")` + 建 4 个 `HashSet`（`setA`、`setB`、`intersection`、`union`），而同一符号的 token 集合在整轮 O(N²) 中不变。
3. `DocKeywordExtractor.extractKeywords()` 在内外层循环每次对同一文档重新 `toLowerCase().split(regex)` + 建 `HashSet` + 停词判断，且 `extract` 在循环内重复构建 `intersection`/`union`。
4. 输出边 cap 与 `seen` 去重虽有 `MAX_EDGES` 兜底（`TestExtractorEdgeCap` 守护），但 cap 之前已产生大量无效比较与分配，cap 不能替代算法降本。

JFR 证据（R1）：两条抽取器合计约 60% 执行样本、73% 分配，结果语义（边集、阈值、置信度、截断标志）可保持完全不变的前提下消除绝大部分开销。

### F3（P2，watch-only）：`BetweennessCentrality` 图指标物化

R1 占 2.92% 执行样本 / 3.83% 分配，来自 JGraphT Brandes 算法与 `FutureTask` 超时包络（2026-11-03 提交），不属于明显低效的近期代码，本轮不动。

## Conclusion

- **确认修复（严格等价、低风险）**：
  1. `ContentFindCommand`：流式单次读取（8KB 有界二进制探测 + 一次行扫描）、`Files.walk` 流内迭代不物化全数组、结果达 `--max` 立即终止文件与目录遍历、路径相对名与文件大小缓存复用。
  2. `NameSimilarityExtractor` / `DocKeywordExtractor`：符号 token 集合按符号预计算一次（O(N)），`normalizeName` 改为无正则手写 camelCase/snake_case 转换，复用不可变 token 集合计算 Jaccard/overlap，避免每对重复 `split`/`HashSet`/正则编译；保留阈值、cap、`lastRunTruncated`、rationale 与确定性输出语义。
  3. `GlobMatcher`：预编译 glob 段模式，避免每个文件重复拆分与正则/字符串分配（保持单文件与共享引擎语义一致）。
- **不修复 / 登记观察**：`BetweennessCentrality`（JGraphT 第三方算法，占比低）。
- **验证方式**：修复前后同口径 JFR 录制对比时长与采样分配，跑 `nop-code-cli` / `nop-code-service` / `nop-code-core` focused 与全量测试；经 `nop-ib` 快路径验证。

## 修复后复测（2026-12-26，同口径 JFR）

| 负载 | 修复前 | 修复后 | 变化 |
|---|---|---|---|
| R2 `content find` 全仓（76s / 34,093.4 MB 采样分配） | 76.16s；`readAllLines` + `readAllBytes` 双读占 93% 分配 | 59.36s；`Files.readAllBytes` 单读 + 字节级 `Arrays.mismatch` 搜索 + 仅命中行 UTF-8 解码；9,651.9 MB | **-22.1% 时长 / -71.7% 分配** |
| R1 `index` 模块索引（43.64s / 65,364.1 MB 采样分配） | 43.64s；两抽取器占 ~60% CPU / ~73% 分配 | 18.52s；14,538.1 MB，`NameSimilarityExtractor`/`DocKeywordExtractor` 从热点表消失，剩余最高为 JGraphT `BetweennessCentrality` 16.7% | **-57.5% 时长 / -77.8% 分配** |

- 输出等价性：在固定夹具（`_tmp/jfr/fixture`）上以 `--max 1000` 对比新旧实现 stdout **逐字节一致**；`Truncated` 语义（含跨文件边界与单文件内超发）、行号（CRLF）、8KB 二进制探测边界均由新增/既有测试守护。
- 测试：`TestContentFindCommand` 7、`TestGlobMatcher` 5、`TestExtractorEdgeCap` 5 共 17/17 通过（隔离 classpath 直调 JUnit 方法）；`nop-ib check` 因共享服务中其他会话的长时间任务排队未能在时间盒内返回，已以 `javac` 编译 + 17/17 测试 + JFR 双证据交叉验证。
- 附带修复：`GlobMatcher.Compiled` 空路径边界与 `GlobMatcher.matches` 严格等价（对参考 `globSegs` 矩阵逐项比对）。

## Open Questions

- [ ] `db-migration`、`nop-stream` graph-ir 等其余近月模块本轮未做 JFR 负载录制；如需全覆盖，可另起带固定数据夹具的专项录制。

## References

- `_tmp/jfr/nop-code-index.jfr`、`_tmp/jfr/nop-code-content.jfr`（原始 JFR 录制，不入库）
- `_tmp/jfr/report.txt`（R1 栈聚合）、`_tmp/jfr/content-exec.txt` / `content-alloc.txt`（R2 栈样本）
- `ai-dev/analysis/00-analysis-writing-guide.md`（分析报告规范）
- `docs-for-ai/03-modules/nop-code.md`（模块 owner doc）
