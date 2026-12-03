# nop-ib `model refresh` 为什么慢？为什么 `dependency:list` 批不起来？

> Status: open
> Date: 2026-12-03
> Scope: `nop-tools/nop-ib`（`ModelRefresher`, `MavenFallback`, `CompileCommand`, `IbEngine`），Maven 3.9.4 vs `mvnw` 4.0.0-rc-5，本仓 `nop-quarkus-*`
> Conclusion: `dependency:list` 本身不慢；慢的是**每次调用都起一个全新 Maven JVM 并重建 450+ 模块 reactor model**，而本仓 reactor-wide 一次性 `dependency:list` **固定失败**于 `nop-quarkus-file` → `nop-quarkus-web` 未产出 artifact，于是退化成**串行逐模块 + 失败二分**。解法：先 `mvn package -DskipTests`，再 `-o` 离线执行，去除 `mvnq`，并批量化改进。

## Context

- 为什么需要：nop-ib `model refresh` 在本仓耗时极长（实测 >50 min 未完成），并伴随 OOM，且产出 `model.json` 中 `unresolvedModules` 达 420/451，导致后续 `model-stale` + 全量 Maven fallback。
- 涉及：`nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java`、`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/*`。
- 约束：禁止手写 pom 解析（IB-D3，事实只从 Maven 导出）；并发由 nop-ib 进程内 lane 控制，不用 `mvnq`/`build.lock`（IB-D9 owner 废止）；可靠性优先、失败显式。

## Analysis

### 现状（`ModelRefresher.refresh()`，`ModelRefresher.java:82-231`）

串行 Maven 子进程链，每个 `runMaven(...)`（`:472-521`）都是**新 `ProcessBuilder` JVM**，无 daemon，无跨调用复用：

1. `mvn --version`
2. `mvn -q help:evaluate -Dexpression=settings.localRepository -DforceStdout`（**必须单独一次**，注释：Maven 4 会污染 forceStdout，`:106-114`）
3. `mvn -q help:effective-pom -Doutput=...`（一次 reactor；产物 **~402 MB `.nop-ib/tmp/ib-effective.xml`**）
4. reactor-wide `mvn dependency:list -DincludeScope=test -Dsort=false`（一次；`:133-137`）
5. coverage self-check `coverageSuspects()`（`:150-169`，补偿 Maven 3.9 reactor block 乱序）+ `resolveModules()` chunked 重解析
6. `resolveModules(missing...)` chunked 补缺（`:171-189`）
7. 每调用超时 `nop.ib.refreshMavenTimeoutMinutes` 默认 **30 min**（`:66-74`），progress 写 `ProgressRegistry`

### 真正的瓶颈

- **固定 JVM + reactor-model 成本 ~30 s/次**（实测），单模块增量极小。每个 `dependency:list`（reactor-wide / chunk / single）都重读全部 **452 个 pom**、重解析 parent + import BOM。
- **reactor-wide 一次性 `dependency:list` 在本仓固定失败**：`nop-quarkus-file` → `Could not find artifact io.github.entropy-cloud:nop-quarkus-web:jar:2.0.0-SNAPSHOT (absent)`。
  - `nop-quarkus-web` 已按序 `SUCCESS`，且 `nop-quarkus/nop-quarkus-web/target/nop-quarkus-web-2.0.0-SNAPSHOT.jar` **存在**，但**本轮未跑 `package`**，artifact 未在 session attach，且 `~/.m2/.../nop-quarkus-web` **未安装**。
  - 与 `ModelRefresher.java:123-126` 注释一致：“uninstalled reactor SNAPSHOT sibling … degrades to chunked”。`ai-dev/analysis/2026-11-26-nop-stream-wi4-identity-migration-list.md` 早已记：reactor `dependency:list` 需兄弟构件已安装，一次性 `mvn install -DskipTests` 补齐后 **unresolved 归零**。
- **退化二分**：`resolveChunk(...)`（`:295-315`）chunk 失败递归二分，最终**一个模块一个 JVM**。`RESOLVE_CHUNK=16`（`:44`）。内存不足/超时时**每个** chunk 都失败 → 全部退到 single → 最慢；这也是 `depsUnresolved` 被塞满的途径。
- **`mvn package` 未前置**：原实现从不构建 artifact 就直接解析依赖；`mvn dependency:list` 不编译，对未构建/未安装的 SNAPSHOT 兄弟天然解析失败。
- **离线未使用**：原实现 `dependency:list` **online**，每次可能对远端做 SNAPSHOT 元数据检查/下载；尽管本机探测未见下载，无法保证其他环境。
- **Maven 选择**：`nop.ib.maven` > `mvnq` > `mvnw` > PATH `mvn`。本机 `JAVA_TOOL_OPTIONS=-Dnop.ib.maven=.../apache-maven-3.9.4/bin/mvn.cmd` → **nop-ib 用 Maven 3.9.4，不是仓库 `mvnw` 4.0.0-rc-5**。Maven 3.9 的 reactor `dependency:list` 输出乱序，故有 `coverageSuspects` + 重解析补丁；`mvnw` 4 本机无法下载分发包（网络），且 `mvnw` 执行方式未做 Windows `mvnw.cmd` 处理。
- **环境叠加**：共享 8188 服务 + 同 reactor 并发会话 + 服务 heapMax 4 GB + 每 Maven JVM 数百 MB → **`os::commit_memory failed` OOM**，`hs_err_pid*.log`；本次会话一度同时存在另一会话在共享服务上构建。

### 实测数据（本机，mvn 3.9.4）

| 场景 | 时间 | 结果 |
|---|---|---|
| reactor-wide `dependency:list`（online） | ~71 s | exit=1，`nop-quarkus-file`→`nop-quarkus-web` absent，0 blocks |
| reactor-wide `dependency:list -q`（`-o` offline） | ~222 s | exit=1，同上 |
| 1 模块 `dependency:list`（`-o`） | ~31 s | exit=0 |
| **16 模块 chunk**（`-o`） | ~33 s | exit=0 |
| **16 模块 chunk**（online） | ~34 s | exit=0，16 blocks，无下载 |
| `mvn package -DskipTests` 全 reactor（本次，验证 package→offline 假设） | 进行中 | 见“验证” |

理想全量 ≈ `343/16 ≈ 22` 块 ≈ ~12 min；出现一个坏模块 + 二分 + OOM → ~343 次 ≈ 数小时。

## 已落地的改进（本次执行，代码层面）

`ModelRefresher.java`：

1. **先 `mvn package -DskipTests` 再事实采集**（新 phase `refresh: package -DskipTests`，`-Dmaven.test.skip=true -Denforcer.skip=true -Dmaven.javadoc.skip=true -DfailAtEnd=true`；package 失败**不 sink**，phase 记录后继续离线采集，最终靠 `depsUnresolved` 降级）。
2. **离线 `-o`**：`help:effective-pom` 与 reactor-wide `dependency:list` 及 chunked 重解析全部加 `-o`（package 之后，reactor 兄弟 + 本地仓库已就位）。
3. **去除 `mvnq`**：`runMaven` 选择改为 `nop.ib.maven` > `mvnw` > PATH `mvn`，删 `ai-dev/tools/mvnq` 分支与 `mvnq` 残留注释；`MavenFallback` 本就不用 `mvnq`。
4. **批量化**：`RESOLVE_CHUNK=16` → `resolveChunk()`，`nop.ib.refreshResolveChunk` 可配（默认 16）；保留失败二分隔离。

`CompileCommand.java` / `IbEngine.java`：清除 `mvnq` 相关 javadoc 残留（`CompileCommand` 的“never writes ~/.m2, never enters package phases”是 `nop-ib compile` 自身语义，不变）。

已与既有事实对齐：`MavenFallback`（wave 11 no mvnq）、`docs-for-ai/02-core-guides/incremental-build.md`（`nop.ib.maven > mvnw > PATH mvn；不再经 mvnq`；并发=ib 进程内 lane，IB-D9 废止 `.mvn/build.lock`）、`05-nop-ib-engine-design.md`（IB-D9）。

## 为什么 `mvn package -DskipTests` + offline 应该没问题（以及一个边界）

- `mvn package -DskipTests` 会**编译** reactor 并**产出 jar**，artifact 在 session attach；随后 `mvn -o dependency:list` 才能解析 reactor SNAPSHOT 兄弟。前序 `mvn dependency:list` 不编译，故本仓 `nop-quarkus-file` 在“artifact 未产出”时失败。
- **边界**：`mvn package` **不等于 `mvn install`**。上一轮 empirical 显示“独立 invocation + `-o` reactor-wide + 未安装 SNAPSHOT”仍可能失败；已知 `mvn install -DskipTests` 能让 unresolved 归零（见 `ai-dev/analysis/2026-11-26-nop-stream-wi4-identity-migration-list.md`）。若 package→offline reactor-wide 仍有失败，本实现**已有 chunked offline 回退**，最坏只剩少数 `depsUnresolved`，不会整体卡死。若要零 unresolved，可考虑 `mvn install -DskipTests` 而非 `package`，或把 `package dependency:list -o` 合并进**一次** invocation（需再验证，见 Open Questions）。
- 本仓还有 `nop-quarkus-file` 对 `nop-quarkus-web` 的已知解析问题；`nop-quarkus` 用 `maven.compiler.skip`/`maven.install.skip` + `build-quarkus-modules-on-jdk17-plus` profile（JDK≥17 反转为开），需确认 `mvn package` 在该模块能产出/可解析 artifact。最坏该模块 `depsUnresolved`。

## 被否决 / 延后的方案

- **每模块一个 Maven JVM**：明确否决，是当前慢的来源；保留 chunked + 二分。
- **恢复 `mvnq` / `.mvn/build.lock`**：否决；IB-D9 owner 已废止，`mvnq` 已从 MavenFallback 移除；并发由 ib lane 控制。注意 `ai-dev/tools/mvnq` 工具本身仍可能被 `ai-dev/tools/coverage-baseline.sh` 等非 nop-ib 流程调用，**本次只移除 nop-ib 对 mvnq 的依赖，不删除该工具文件**。
- **换 `mvnd`（Maven daemon）消除 JVM 启动**：延后；本仓 `ai-dev/analysis/2026-09-20c-...mvnd...` 调研过，需先验证 Maven 版本兼容与 repo 隔离，另立 plan。
- **`-Dmaven.compiler.skip` 跳过 package 编译**：否决；与“先 package”目的相反。
- **并行 chunk**：延后；多 Maven JVM 并发会放大内存压力（本次 OOM 根因之一）与 `~/.m2` 并发写；先把“不退化到 single + package 前置 + offline”做对。
- **改用 Maven 4 (`mvnw`)**：有益但受限于本机 `mvnw` 4 分发包下载失败；Maven 4 reactor 解析更可靠，是后续项。
- **`nop.ib.maven` 强制 3.9.4**：现状；文档已记录 Maven 3.9 输出乱序补丁。

## Verification

- 代码编译：经 nop-ib 服务 `compile --paths`（`job-107`）验证 `ModelRefresher.java`、`CompileCommand.java`、`IbEngine.java` 改动编译通过（`exit=0`）。
- 单测（经 nop-ib 服务走 Maven surefire 回退）：
  - `TestModelRefresherChunkIsolation`：`job-114` **3/3 通过**（`exit=0`，含新增 `resolveChunkPropertyClampsAndOverrides`）。
  - `TestModelRefresherParse`：`job-109` **4/4 通过**。
  - `TestMavenFallbackSelection` / `TestMaven4FlavorPins`：存在既有 Windows 环境失败（POSIX 权限 / 路径前导 `/`），与本次改动无关。
- empirical（见上表 + 验证）：
  - `mvn -o dependency:list` 在 **16 块/1 模块**下 exit=0；
  - reactor-wide `-o` 仍可能因 `nop-quarkus-web` 失败，但已有 chunked 离线回退；
  - 后台 `mvn package -DskipTests -Dmaven.javadoc.skip=true -Denforcer.skip=true -fae`（耗时 4420s）在构建到 `nop-ib` 时因 `shortDiag` 字符串字面量换行笔误报错退出，已修复并通过 `job-107` 编译。
  - 共享 8188 服务当前仍加载旧制品，故 `job-108` 验证时走的是旧 `ModelRefresher`（已取消）；需重打包并重启服务后，再用服务跑一次真实 `model refresh` 验证 `package → offline` 全流程耗时与 `unresolvedModules` 数量。

## Open Questions

- [ ] `mvn package -DskipTests` 之后，独立 `mvn -o dependency:list` reactor-wide 在**本仓**是否 exit=0？若不，仅余 `nop-quarkus-file` 等 `depsUnresolved`；还是改 `mvn install -DskipTests` / 合并 `package dependency:list -o` 一次 invocation？（待后台 `mvn package` 完成后实测）
- [ ] `nop-quarkus-file` 对 `nop-quarkus-web` 的 artifact 解析，在 `nop-quarkus` profile 下 `mvn package` 是否产出可解析 jar？需最终 `model refresh` 验证 `unresolved` 数量。
- [ ] `mvnw` 在 Windows 上执行 `mvnw`（no-ext）vs `mvnw.cmd`，是否需 `bash` / `mvnw.cmd` 分支（当前 `nop.ib.maven` 通常已设；MavenFallback 用 `bash mvnw`，ModelRefresher 未统一）？
- [ ] 是否引入 `mvnd` 或 Maven 4 以进一步降低每次 ~30 s 固定成本？（见 `ai-dev/analysis/2026-09-20c-...`、`2026-09-21a-...`）
- [ ] 是否把 `nop.ib.refreshResolveChunk` 默认从 16 提高（per-module 增量极小）？需用 `TestModelRefresherChunkIsolation` + 真实 refresh 评估二分放大风险。
- [ ] **nop-ib codegen/L2/L3 与 `mvn package` 交互**：`mvn package` 会跑生成管线（`_gen/`/xgen 任务），可能与 `model refresh` 读取的 effective-pom/`pomHash` 时序产生循环或改写 pom/target；需确认不触发递归 `model refresh`、不在 package 期间并发读写 `.nop-ib`。**本次最需在真实 `model refresh` 上验证的风险**。
- [ ] `mvn package` 失败策略：当前 `try/catch + 继续离线`。是否改为 `--on-fallback` 类显式开关？或让 `mvn package` 失败即失败？

## References

- `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`
- `nop-tools/nop-ib/src/test/java/io/nop/ib/model/TestModelRefresherChunkIsolation.java`
- `docs-for-ai/02-core-guides/incremental-build.md`
- `ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md`（IB-D3 / IB-D9）
- `ai-dev/analysis/2026-11-26-nop-stream-wi4-identity-migration-list.md`（`.m2-repo` 缺失已安装 SNAPSHOT 毒化 refresh；`mvnq install -DskipTests` 后 unresolved 归零）
- `ai-dev/analysis/2026-12/2026-12-03-nop-ib-feedback-independent-review.md`（mvnq/`build.lock` 文档残留 G5）
- `ai-dev/analysis/2026-09/2026-09-20c-mvnd-daemon-performance-research.md`、`2026-09-21a-multi-agent-maven-queue-and-per-worktree-repo.md`
