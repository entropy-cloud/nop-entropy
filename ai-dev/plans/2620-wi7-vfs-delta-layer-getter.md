---
mission: nop-analysis-capabilities
work-item: M3-WI7
verify: [test, test-scoped, doc-links, hollow-scan, plan-checklist]
---

# 2620 WI7 差量层公开 getter（nop-core）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M3-WI7，L46）；`ai-dev/design/nop-actuator-design.md` §10（差量层可见性决策，契约权威）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: 无。下游消费者 WI6（actuator P0 端点）的计划尚未建立。

## Purpose

把 `DeltaResourceStore` 内部已有的差量层列表提升为 `IVirtualFileSystem` / `IDeltaResourceStore` 的加性只读公开契约：`getDeltaLayerIds()` 返回当前生效的差量层 id 不可变快照（查找优先级顺序），并区分「不支持报告」（`null`）与「支持但没有层」（`[]`）。本计划同时交付契约测试与 VFS owner doc 同步，使 WI6 的 `capabilities` / `deltaOverrides` 端点可以消费该 getter，而不需要反射 VFS 内部字段或重新解析配置。

本计划只做 getter 契约与测试，不改资源解析行为，不实现 actuator 端点。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -o -pl nop-kernel/nop-core test` | exit 0 |
| `test-scoped`（scoped 快路径，不替代 `test`） | `./mvnw -o -pl nop-kernel/nop-core -am -Dtest=TestDeltaLayerIds -Dsurefire.failIfNoSpecifiedTests=false test` | exit 0 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` | exit 0 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md --strict` | exit 0 |

- 2026-12-19 在本 worktree 实跑基线：`test` → BUILD SUCCESS，608 tests，0 failures，0 errors，2 skipped，10.3s；`test-scoped` 的命令形态用既有 `TestDeltaResourceStore` 验证 → BUILD SUCCESS（reactor nop-api-core/nop-commons/nop-dataset/nop-javac/nop-core 全部 SUCCESS，4.1s）；`doc-links` → 0 issues；`hollow-scan` → 0 findings；`plan-checklist` → exit 0（门禁是退出码：draft/active 的未勾选项可能让报告文本出现 `[FAIL]`，但退出码仍为 0；closure 时必须报告与退出码同时通过）。
- `-Dtest` 与 `-am` 同用时必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让 surefire 失败。
- Maven 是独立验证形态（design §12.3 同口径）；日常快路径仍是 nop-ib（AGENTS.md Commands）。nop-ib 结果不能替代上表的 `test` / `doc-links` 门。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本标签没有 active mission JSON（历史 mission JSON 归档于 `ai-dev/archived/missions-2026-11-22/`），本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。
- `check-doc-links` 会把报告写到 `_tmp/`（已 gitignore），报告不是交付物，不得提交。

## Current Baseline

2026-12-19 在本 worktree 逐项实证（路径相对仓库根）：

- 层列表已在具体类中存在：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java` L53 字段 `private List<String> deltaLayerIds`，L70–L72 已有 `public List<String> getDeltaLayerIds()` 原样返回字段（可 null、可能是外部可变列表），L74–L76 setter；L313 在 `deltaLayerIds == null` 时对 `/_delta/` 路径会解引用 null（既有 latent NPE，见 Deferred）。
- 接口没有 getter：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java` L20–L47（现有四个 default：`getVirtualFile` L24、`updateInMemoryLayer` L37、`getInMemoryLayer` L41、`refresh` L45；无 `getDeltaLayerIds()`）与 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/IDeltaResourceStore.java` L17–L28（无 `getDeltaLayerIds()`）。
- VFS 入口未暴露：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java` L41 `private volatile IDeltaResourceStore deltaResourceStore`，只在内部使用（L62–L68 内存层委托、L71–L78 refresh、L80–L85 构建、L87–L95 destroy、L106–L109 classpath 文件）；没有任何层信息委托。
- 层 id 的唯一来源是 `VfsConfig.deltaLayerIds`（`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/VfsConfig.java` L27/L52–L58）：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/VfsConfigLoader.java` L36–L53（`loadDefault` L36、`reset` L47、`registerDefault` L51）与 L74–L88 合并 VFS 配置文件与 `nop.core.vfs.delta-layer-ids` CSV（L84）；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStoreBuilder.java` L68 把列表写入 store，L72–L77 在列表为空且存在 `/_delta/default` 时自动设为 `["default"]`。
- 测试资源里确实存在触发自动探测的 `/_delta/default`：`nop-kernel/nop-core/src/test/resources/_vfs/_delta/default/dict/core/enabled-locale.dict.yaml`。
- 逐路径解析只能回答单条路径：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java` L348–L363（`buildDeltaPath`/`buildTenantPath`/`isDeltaPath`/`isTenantPath`）与 L421–L427（`getDeltaLayerId`）；没有枚举全局层集合的 API。
- 调用方盘点：全仓（排除 `_tmp/`、`target/`、`node_modules/`）没有任何 `DeltaResourceStore.getDeltaLayerIds()` 或 `IVirtualFileSystem.getDeltaLayerIds()` 调用；同名调用只落在 `VfsConfig.getDeltaLayerIds()`（DeltaResourceStoreBuilder L68/L73）。因此改变具体类 getter 的返回形态不破坏仓内调用方。
- 接口实现面：`IVirtualFileSystem` 在仓内只有 `DefaultVirtualFileSystem` 与 IDE 插件的 `nop-dev-tools/nop-idea-plugin/src/main/java/io/nop/idea/plugin/resource/ProjectVirtualFileSystem.java` 两个实现；`IDeltaResourceStore` 只有 `DeltaResourceStore` 一个实现（grep 证据）。default 方法保证两者无需改动即可编译。
- 既有测试：`nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDeltaResourceStore.java`（只覆盖 tenant raw path 非法路径）、`nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDefaultVirtualFileSystemRefresh.java`（refresh/zip 代际，无层断言；L152–L156 用反射注入 `deltaResourceStore` 有先例）、`nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestTenantResourceStore.java` L31–L39（tenant 开关的测试配置模式）。没有差量层列表契约测试。
- 测试并发事实（决定状态卫生要求）：根 `pom.xml` 的 surefire 配置为 `forkCount=4`（L214）、`reuseForks=true`（L221）、`parallel=classes`（L228）、`threadCount=1`（L236）——类在不同 JVM 间并行、同一 JVM 内串行；静态配置只在单 JVM 内共享。既有 `nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestOverrideResourceStore.java` L26/L28 会 `FileHelper.setCurrentDir(...)` 并 `VirtualFileSystem.registerInstance(...)` 且不清理，因此新测试必须在每个用例前后保存/恢复 cwd 与配置，且不得依赖全局 `VirtualFileSystem` 持有者。
- 设计现状：`ai-dev/design/nop-actuator-design.md` §10.2（L1549 起）已裁定两个接口都加 default getter、`DefaultVirtualFileSystem` 委托、`DeltaResourceStore` 规范化快照；§10.3（L1566 起）固定 null/[] 语义、排除 tenant/内存/base、不可变、refresh 后重新调用、线程安全；§10.7 明确不改变既有解析行为。§10.6 已拒绝反射字段、只读配置、解析 yaml、`getChildren("/_delta")` 推导等替代方案。
- 依赖门禁：roadmap WI0 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30），WI7 行本身仍为 `[ ]`（L46）。
- 工作树已有大量其他会话的未提交变更（2026-12-19 采样：`git status --porcelain` 145 项 = 63 modified + 34 deleted + 48 untracked；数量随并发会话变化）；`nop-kernel/nop-core`、本计划涉及的 docs 与 design 文件当前没有未提交修改。只改本计划 Targets 的文件。
- 计划编号：ai-dev/plans 根目录四位编号最大为 2619（2616/2617 各有两份不同文件），2620 未被占用。

## Goals

- `IVirtualFileSystem` 与 `IDeltaResourceStore` 各有一个加性 default `getDeltaLayerIds()`；未覆盖的实现返回 `null`（明确“不支持”）。
- `DefaultVirtualFileSystem` 逐次委托到当前代际的 `DeltaResourceStore`，VFS refresh 后无需重建设置即可看到新层列表。
- `DeltaResourceStore` 的 getter 永不返回 null：内部列表为 null 时返回 `[]`，否则返回按查找优先级排序的不可变快照。
- 契约被 `TestDeltaLayerIds` 钉死：顺序、空列表、null 语义、不可修改、读时快照、refresh 可见性、tenant/内存/base 排除、自动 `default` 层、解析行为零回归。
- VFS owner doc 同步公开契约摘要，后续 WI6 直接引用设计而不复制契约。

## Non-Goals

- 不实现 nop-actuator 任何端点（WI5/WI6 拥有），不新增公开 HTTP/GraphQL 路径。
- 不改变资源解析行为：`getResource`、`getSuperResource`、`getRawResource`、`getChildren`、`saveResource` 的语义与优先级不变。
- 不改变 `nop.core.vfs.delta-layer-ids` 配置格式、VFS 构建流程或自动 `default` 层探测规则。
- 不改变 `setDeltaLayerIds` 的输入别名语义（不做防御性复制；getter 读时生成不可变快照，见 Phase 2 裁定）。
- 不改 `ProjectVirtualFileSystem`（IDE 插件）：它继承 default `null`，即“不支持报告层信息”。
- 不新增第二份层清单状态、不暴露 `DeltaResourceStore` 实例、底层 `IResourceStore` 或写能力。
- 不做 tenant 层清单、内存层清单或 base 层命名——getter 只回答差量层。
- 不提交、不清理、不重排工作树里其他会话的未提交变更。

## Scope

### In Scope

- `nop-kernel/nop-core` 主源码：`IVirtualFileSystem`、`IDeltaResourceStore`、`DefaultVirtualFileSystem`、`DeltaResourceStore`。
- `nop-kernel/nop-core` 测试源码：新建 `TestDeltaLayerIds`（含最小测试替身）。
- `docs-for-ai/02-core-guides/vfs-and-resource-resolution.md` 的 getter 契约摘要与使用示例。
- `docs-for-ai/04-reference/source-anchors.md`：只在 VFS 锚点描述因 getter 变得不完整时更新。
- `ai-dev/logs/` 当日条目。

### Out Of Scope

- nop-dev-tools/nop-actuator 模块与 WI6 端点测试。
- `nop-dev-tools/nop-idea-plugin` 的行为变更。
- 任何 nop-core 之外的 Java 源码修改。
- roadmap `## Work Item Status` 的勾选（coordinator 在独立 closure audit 后串行写入）。

## Execution

- Executor: executor-wi7
- Draft author: draft-wi7-plan
- Draft review: accepted（独立 reviewer `review-wi7-plan`，经 4 轮审查达成共识，2026-12-19；发布记录见协调者审计记录）
- Closure audit: completed（独立 auditor audit-vfs-getter，冷启动，2026-12-19；证据见 `## Closure`；非 executor-wi7、非 draft-wi7-plan）

Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；executor-wi7 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把“后续 Phase 的测试”当作当前 Phase 的验证。行为断言集中在 Phase 3。

### Phase 1 - 接口契约与 owner-doc 契约摘要

Status: completed
Targets: `nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java`, `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/IDeltaResourceStore.java`, `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java`, `docs-for-ai/02-core-guides/vfs-and-resource-resolution.md`

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Decision`：开工门禁。核对 roadmap WI7 行（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L46）的依赖 WI0 为 `[x]`，并重读 `ai-dev/design/nop-actuator-design.md` §10（修订中的设计必须取最新版）。若 §10 已删除 getter 依赖，按 roadmap 的取消条款停止并回报，不写代码。（证据：roadmap L30 WI0 `[x]`、L46 WI7 `[ ]`；§10.2/§10.3 仍保留 getter 依赖，未触发取消条款。）
- [x] `Feature`：`IVirtualFileSystem` 增加 `default List<String> getDeltaLayerIds()`，默认 `return null`；javadoc 写明七条语义：null=不支持报告 / []=支持但当前无差量层 / 顺序=查找优先级（index 0 最高）/ 不含 tenant、内存覆盖、base / 返回不可变列表 / 每次调用是当前 VFS 代际快照（refresh 后必须重新调用）/ 允许并发调用。（证据：`IVirtualFileSystem.java:55`，方法体仅 `return null;`。）
- [x] `Feature`：`IDeltaResourceStore` 增加同名 default 方法（设计 §10.2 要求两个接口都有），语义与上一条一致。（证据：`IDeltaResourceStore.java:39`，方法体仅 `return null;`。）
- [x] `Feature`：`DefaultVirtualFileSystem` 覆盖 `getDeltaLayerIds()`，每次调用直接委托当前 `deltaResourceStore` 字段；不缓存、不复制层列表，从而天然获得 refresh 后可见性。（证据：`DefaultVirtualFileSystem.java:70-73`，无新增字段。）
- [x] `Proof`：在 `docs-for-ai/02-core-guides/vfs-and-resource-resolution.md` 的「VFS 路径解析顺序」H2 内、`### Base 层的内部组成` 之后（L87 之后）、`## 模块无关性` 之前新增 `### 差量层清单（公开 getter）` 小节：≤3 行用户面摘要（null/[] 区别、顺序、排除项、refresh 后重新读取），并写明开发者权威契约见 `ai-dev/design/nop-actuator-design.md` §10.3（纯文本引用，按 docs-for-ai 边界规则不直接链接，写法同 `docs-for-ai/03-modules/nop-plugin.md` L206）。不复制完整契约，不写 plan/WI/编号/状态 token。（证据：owner doc L89-93，摘要 2 行 + 纯文本权威引用。）
- [x] `Proof`：路由核对：owner doc 路径未变，`docs-for-ai/INDEX.md` 无需新增路由（记录该裁定）；`ProjectVirtualFileSystem` 不覆盖新方法，保留 null（不支持）语义，不改 IDE 插件。（证据：INDEX 路由条目基于既有 owner doc 路径；`ProjectVirtualFileSystem.java` 无 `getDeltaLayerIds`。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-kernel/nop-core -DskipTests compile` exit 0。（实跑：BUILD SUCCESS，11.2s。）
- [x] 代码检查：两个接口各恰好有一个 `default List<String> getDeltaLayerIds()`，方法体为 `return null;`（记录 grep 证据）。（grep -c = 1/1；方法体均只有 `return null;`。）
- [x] 代码检查：`DefaultVirtualFileSystem` 的覆盖方法体只有对 `deltaResourceStore.getDeltaLayerIds()` 的委托，没有新增缓存字段。（`DefaultVirtualFileSystem.java:71-73`，类字段集合未变。）
- [x] `git diff --name-only -- <本 Phase Targets>` 只出现本 Phase Targets 的 3 个 Java 文件与 owner doc；执行者须把 Targets 行的四个路径逐字代入该命令（保证可复现），解析方法的可执行行未被修改（对改动文件逐个审 hunk）。（实跑输出恰为 `IVirtualFileSystem.java`、`DefaultVirtualFileSystem.java`、`IDeltaResourceStore.java`、`vfs-and-resource-resolution.md`；hunk 只含新增 getter/javadoc 与文档小节，解析方法未动。）
- [x] 越界证明：开工前 `git status --porcelain=v1 | sort > _tmp/wi7-p1-before.txt`，结束时同法生成 after 并 `diff`；定义 `allowed(Phase 1) = Phase 1 Targets ∪ ai-dev/logs/{year}/{month}-{day}.md ∪ ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（日志追加与计划打勾是 Phase 内动作），断言 after 相对 before 的新增条目集合减去 `allowed(Phase 1)` 为空。其他会话的既有条目原样保留；并发会话在窗口内产生的条目须能归因于他人并记录，无法归因则停下回报，不得清理。（实跑：新增条目 = 4 个 Targets + `ai-dev/logs/2026/12-19.md`；另有并发会话窗口内产生的 ` M nop-sys/nop-sys-web/.../_nop-sys-web.i18n.yaml`，其 `git diff` 对 HEAD 为空（仅 stat/mtime 变化，13:37:27），非本执行者写入，原样保留未清理。）
- [x] Owner doc 小节存在且只含摘要 + design §10.3 权威引用；`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。（实跑：0 errors，报告落 `_tmp/`。）
- [x] Owner design 无需修改：实现与 §10.2/§10.3 一致；若偏离，先改设计再改代码。（逐条对照：两 default + 委托 + 具体类规范化在 §10.2；null/[]、不可变、快照、并发在 §10.3。无偏离。）
- [x] **无静默跳过**：default 的 null 是显式“不支持”并有 javadoc，不是空方法体或无说明的占位返回。
- [x] `ai-dev/logs/` 对应日期条目已更新。（`ai-dev/logs/2026/12-19.md` 顶部 Plan 2620 条目。）

### Phase 2 - 差量层快照规范化与排除语义

Status: completed
Targets: `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java`

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Decision`：快照归属。规范化只在 `DeltaResourceStore` 的公开 getter 内完成：每次调用返回 `deltaLayerIds == null ? [] : List.copyOf(...)` 的不可变快照（读时快照）。不改 `setDeltaLayerIds` 的输入别名语义，不改内部字段的 null 语义，从而不改变 `getResource`/`getSuperResource`/`getChildren`/`saveResource`/`getRawResource` 的既有分支行为。理由（design §10.2 只要求返回值规范化，不要求 setter 行为变化）写入当日 log。（已写入 `ai-dev/logs/2026/12-19.md`。）
- [x] `Decision`：层来源不改。`DeltaResourceStoreBuilder` L68/L72–L77 已是唯一写入点，规范化只在 getter 完成；不在 getter 内重新解析配置，不改 builder。（builder 无 diff。）
- [x] `Decision`：排除语义按结构成立。getter 只读 `deltaLayerIds` 字段，不合成 tenant、内存覆盖、base 条目；tenant/内存层由 `DeltaResourceStore` 的解析方法单独处理，不进入层清单。`updateInMemoryLayer`、tenant 开关与租户上下文都不改变 getter 结果。（由 Phase 3 矩阵 F 钉死。）
- [x] `Feature`：`DeltaResourceStore` 的既有 `getDeltaLayerIds()` 加 `@Override` 并实现上述读时快照（内部列表为 null → `[]`）。（`DeltaResourceStore.java:70-76`。）
- [x] `Proof`：代码检查 getter 方法体只引用 `deltaLayerIds` 与不可变复制，不引用 tenant/内存/base 状态。（方法体仅 `deltaLayerIds == null` / `List.of()` / `List.copyOf(deltaLayerIds)`。）
- [x] `Proof`：执行前后各跑一次调用方 grep（排除 `_tmp/`、`target/`、`node_modules/`）：确认没有 `DeltaResourceStore`/`IVirtualFileSystem` 的 getter 调用方被改变；唯一同名调用仍是 `VfsConfig.getDeltaLayerIds()`（DeltaResourceStoreBuilder L68/L73）。结果写入当日 log。（前后 grep 一致：外部同名调用仅 builder L68/L73；新增命中仅本计划 Phase 1 的内部委托。已写入 log。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-kernel/nop-core -DskipTests compile` exit 0。（实跑：BUILD SUCCESS，3.5s。）
- [x] 代码检查：`DeltaResourceStore.getDeltaLayerIds()` 带 `@Override`，方法体在内部列表为 null 时返回 `[]`，否则返回不可变副本；不存在直接返回可变字段的分支。（diff 只有该 hunk：`+ @Override`、`- return deltaLayerIds;` → `if (deltaLayerIds == null) return List.of(); return List.copyOf(deltaLayerIds);`。）
- [x] 代码检查：`setDeltaLayerIds` 的方法体与基线逐行一致（`git diff` 无该 hunk）。（`git diff -U0 | grep setDeltaLayerIds` → none。）
- [x] 代码检查：getter 方法体不出现 tenant、`getInMemoryLayer`、base store 等引用（排除项是结构性成立的，不靠过滤）。
- [x] `git diff --name-only -- nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java` 只出现该文件。（实跑输出只有该路径。）
- [x] 越界证明：`git status --porcelain` before/after 快照；定义 `allowed(Phase 2) = DeltaResourceStore.java ∪ ai-dev/logs/{year}/{month}-{day}.md ∪ ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`，断言新增条目集合减去 `allowed(Phase 2)` 为空。全量 `git diff --name-only` 允许包含本计划 Phase 1 的未提交改动与其他会话的既有改动，本 Phase 不以它们的缺席为条件。（`_tmp/wi7-p2-before.txt` → after diff 只有 ` M .../DeltaResourceStore.java`；log 与 plan 在 before 快照中已是 ` M`/`??`，无新增条目。）
- [x] No owner-doc update required：owner doc 已按 §10.3 写明契约；本变更只是让具体类符合该契约。
- [x] **无静默跳过**：null 与 `[]` 语义由实现显式区分，无空方法体、无吞异常、无 placeholder 返回值。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 3 - 契约测试、文档一致性与全量验证

Status: completed
Targets: 新建 nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDeltaLayerIds.java, `docs-for-ai/02-core-guides/vfs-and-resource-resolution.md`, `docs-for-ai/04-reference/source-anchors.md`（仅当锚点描述需要更新）, `ai-dev/logs/`

- Item Types: `Feature`、`Proof`、`Decision`

- [x] `Feature`：新建 `TestDeltaLayerIds`（JUnit 5，可复用 `BaseTestCase.setTestConfig` 配置辅助，不使用 AutoTest 快照；放在既有 `io.nop.core.resource.store` 测试包），不启动 IoC 容器、不依赖 `CoreInitialization`，层内容用 `InMemoryResourceStore` + `InMemoryTextResource` 程序化构造（不新增测试资源文件）；包含最小测试替身：一个不覆盖新方法的 `IDeltaResourceStore`、一个不覆盖新方法的 `IVirtualFileSystem` 委托实现、以及一个通过 `VfsConfig.setStoreBuilderClass` 注入“不支持层信息”store 的 public no-arg builder（`ClassHelper.safeNewInstance` 要求，同时实现 `IDeltaResourceStoreBuilder.getZipFiles()` 返回空列表）。（证据：`nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDeltaLayerIds.java`，11 tests；替身 `NotOverridingDeltaResourceStore` / `NotOverridingVirtualFileSystem` / `NotSupportingLayerInfoBuilder`，另有快路径 `LocalDeltaStoreBuilder` 避免无谓全 classpath 扫描。）
- [x] `Feature`：状态卫生夹具（`@BeforeEach`/`@AfterEach`，每用例 `finally` 兜底）：开工前 `VfsConfigLoader.reset()`；保存 `FileHelper.currentDir()` 并设为 `MavenDirHelper.projectDir(TestDeltaLayerIds.class)`；保存 `new HashMap<>(BaseTestCase.getTestConfigs())` 快照（`getTestConfigs()` 返回 live map，必须复制）；收尾时恢复 cwd、对快照外的新 key 调 `clearTestConfig`、对快照内 key 调 `setTestConfig` 恢复原值、再次 `VfsConfigLoader.reset()`；断言 `VirtualFileSystem.isInitialized()` 在用例前后不变（不反射 private `_instance`：测试体从不调用 `VirtualFileSystem.instance()`/`registerInstance()`，用 grep 检查钉死），销毁每个局部创建的 `DefaultVirtualFileSystem`；不写真实用户目录。（证据：`setUp`/`tearDown`；grep 仅 `isInitialized()` 两处；每例 `finally` 中恢复并断言。）
- [x] `Proof`：矩阵 A–H 全部由 `TestDeltaLayerIds` 覆盖，且每例显式写明构造层级：
  - A 顺序（`DeltaResourceStore`）：非字典序多层 `["platform","app","product"]` 原序返回，index 0 = 最高优先级；单层；重复 id `["app","app"]` 原样保留（不去重、不排序）。
  - B 空（`DeltaResourceStore` 层）：裸 store（`new DeltaResourceStore()` + `InMemoryResourceStore`，未 set）→ `[]`；`setDeltaLayerIds(Collections.emptyList())` → `[]`；均非 null。**不**断言“空配置的 DefaultVirtualFileSystem → []”：在 nop-core 测试 classpath 下那是 G1 的 `["default"]`。
  - B-VFS（`DefaultVirtualFileSystem` 层）：`destroy()` 后 → `[]`，非 null。
  - C null：对未覆盖的 `IDeltaResourceStore` 替身与 `IVirtualFileSystem` 委托替身用 `assertNull` 断言 default 为 null；对注入 null-returning store 的局部 `DefaultVirtualFileSystem` 也用 `assertNull`（忠实委托，不改成 `[]`）；对 `DeltaResourceStore` 用 `assertEquals(List.of(), ...)` 断言永不返回 null。
  - D 不可变/快照：返回列表 `add`/`remove`/`clear` 抛 `UnsupportedOperationException`；`setDeltaLayerIds` 之后，先前取到的快照内容不变；getter 内容等于调用时刻的层列表。
  - E refresh 可见性（局部 `DefaultVirtualFileSystem` 对象，非全局持有者）：`registerDefault` 配置 A → 构造 → getter=A；改为配置 B → `refresh(false)` → getter=B；refresh 前取到的旧快照仍为 A；`destroy()` → `[]`。
  - F 排除（`DeltaResourceStore`）：tenant 开启 + 租户上下文 + `updateInMemoryLayer` 安装内存层、层为 `["app","product"]` 时，getter 恰为 `["app","product"]`，且 `getInMemoryLayer()` 非 null、租户资源能被解析；列表不含 tenant/内存/base 条目。
  - G 层来源与自动层（`DefaultVirtualFileSystem` / builder）：空 `VfsConfig` + classpath `_delta/default` → `["default"]`；显式 `["app"]` → `["app"]`（不追加 default）；`nop.core.vfs.delta-layer-ids` CSV（`setTestConfig` + `VfsConfigLoader.reset()`）→ 对应顺序；`registerDefault` → 对应列表。
  - H 并发/回归：H1 并发（`DeltaResourceStore`，层 `["app","product"]`）8 线程 × 100 次调用结果一致且不可变、无异常；H2 解析回归（`DeltaResourceStore` + `InMemoryResourceStore`/`InMemoryTextResource` 显式构造 base `/nop/x.txt` 与 `/_delta/app/nop/x.txt`、`/_delta/product/nop/x.txt`）：`getResource` 按层序命中、`getSuperResource` 从 app 降到 product 再到 base、`getRawResource("/nop/x.txt")` 只读 base；无层时 base 解析不变。
  （证据：A `testA_OrderIsLookupPriorityNotLexicographic`；B `testB_EmptyIsEmptyListNotNull` + B-VFS `testB_VfsAfterDestroyIsEmptyListNotNull`；C `testC_UnsupportedDefaultsAreNullAndConcreteStoreIsNeverNull`；D `testD_ImmutableReadTimeSnapshot`；E `testE_RefreshVisibilityOnLocalVfs`；F `testF_TenantMemoryAndBaseAreExcluded`；G `testG_ConfigToBuilderToStoreToVfsGetterEndToEnd` + `testG_CsvConfigAndRegisterDefaultAreLayerSources`；H `testH1_ConcurrentCallsAreConsistentAndImmutable` + `testH2_ResolutionBehaviorUnchanged`。每条断言消息带矩阵前缀与构造层级。）
- [x] `Proof`：跑 `test-scoped` 命令 → exit 0。（实跑：11 tests，0 failures，0 errors，0 skipped。）
- [x] `Proof`：跑 `test` 模块套件 → exit 0，且相对基线（608 tests / 2 skipped）无新增失败。（实跑：619 tests，0 failures，0 errors，2 skipped；608+11，无新增失败。）
- [x] `Proof`：文档一致性：以测试钉死的语义逐条复核 owner doc 的契约摘要，并在 `docs-for-ai/02-core-guides/vfs-and-resource-resolution.md` 的「常见操作」补一个 getter 使用示例（读取层清单、区分 null 与 `[]`、refresh 后重新读取）；`docs-for-ai/04-reference/source-anchors.md` 的 VFS 锚点（L220–L225）若因 getter 变得不完整则更新，否则记录 no-change 理由；`docs-for-ai/INDEX.md` 无需改动；`docs-for-ai/02-core-guides/delta-customization.md` 只讲放置方式、不讲层顺序，核对后记录 no-change。（source-anchors no-change 理由：锚点是实现位置指针而非完整方法清单，getter 加性且不改变解析职责；INDEX 既有两条路由已指向 owner doc；delta-customization 无层清单表述。裁定已写入当日 log。）
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` → exit 0。（实跑：0 errors。）
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` → exit 0（基线 0 findings）。（实跑：Critical 0 / High 0 / Medium 0 / Low 0。）
- [x] `Decision`：按 plan guide 收口步骤做 record-note 评估（是否需要 `ai-dev/bugs/` bug note 或 `ai-dev/lessons/` lesson），结论（含否定）写入当日 log。（结论：都不需要，理由写入 log。）
- [x] `Proof`：把结果交给独立 closure audit；executor 不自行把 `Plan Status` 改为 `completed`，也不写 roadmap 状态。（独立审计者 audit-vfs-getter 已完成，证据见 `## Closure`；executor 未改 `Plan Status` 与 roadmap。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `TestDeltaLayerIds` 覆盖矩阵 A–H，且每个断言失败时能指出对应契约条目与构造层级。
- [x] `./mvnw -o -pl nop-kernel/nop-core -am -Dtest=TestDeltaLayerIds -Dsurefire.failIfNoSpecifiedTests=false test` exit 0（scoped）。（实跑：11 tests。）
- [x] `./mvnw -o -pl nop-kernel/nop-core test` exit 0（模块套件；基线 608 tests、2 skipped，无新增失败）。（实跑：619 tests、2 skipped。）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` exit 0（0 findings）。
- [x] Owner doc 的契约摘要与使用示例和 live 行为一致；source-anchors 有更新或 no-change 理由；INDEX 与 delta-customization 的 no-change 已记录。
- [x] **端到端验证（Anti-Hollow）**：从公开配置入口（`VfsConfigLoader.registerDefault` 或 CSV/配置文件）→ `DeltaResourceStoreBuilder` → `DeltaResourceStore` → 局部构造的 `DefaultVirtualFileSystem` → `vfs.getDeltaLayerIds()` 全链由同一个测试验证；入口是局部 VFS 对象，不是全局 `VirtualFileSystem.instance()`。（`testG_ConfigToBuilderToStoreToVfsGetterEndToEnd`：真实 `DeltaResourceStoreBuilder` + 局部 VFS。）
- [x] **接线验证**：测试经 `DefaultVirtualFileSystem` 的公开接口断言，而不是直接调用 `DeltaResourceStore` 的 getter 代表全部；null 委托路径也经 `DefaultVirtualFileSystem` 验证。（E/G/B-VFS 都经 `DefaultVirtualFileSystem`；C 的 null 委托路径经局部 `DefaultVirtualFileSystem`。）
- [x] **无静默跳过**：null（不支持）与 `[]`（支持无层）各有正向测试；不存在空方法体、吞异常或 placeholder 返回值作为正常实现。
- [x] `ai-dev/logs/` 对应日期条目已更新。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md --strict` exit 0。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI0 依赖为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30），且设计 §10 仍保留 getter 依赖（未被取消条款触发）。
- [x] 所有 in-scope confirmed live defect 已修复：当前无；执行中若发现，转为 `Fix` 在本计划内修复，不得降级。
- [x] 所有 in-scope confirmed contract drift 已收敛：实现与 `ai-dev/design/nop-actuator-design.md` §10.2/§10.3 一致（null/[]、顺序、排除项、不可变、快照、线程安全）。
- [x] 行为/契约结果已达成：两个接口有 default getter，`DefaultVirtualFileSystem` 委托，`DeltaResourceStore` 读时快照规范化，未覆盖实现保持 null。
- [x] 必要 focused verification 已完成：`TestDeltaLayerIds` 矩阵 A–H + 模块套件。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响 owner docs 已同步：`docs-for-ai/02-core-guides/vfs-and-resource-resolution.md`；source-anchors 已更新或有 no-change 理由；INDEX 无需变更。
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成，evidence 写入 `## Closure`（不得自审）。
- [x] **Anti-Hollow Check**：调用链 config → builder → store → DefaultVFS → getter 在运行时连通；default 的 null 不是空壳实现，`DeltaResourceStore` 返回真实层列表；无空方法体/静默跳过/no-op 作为正常实现。
- [x] `./mvnw -o -pl nop-kernel/nop-core test` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md --strict` exit 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

### WI6 的 actuator 端点消费

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI6 拥有 `capabilities.vfs.deltaLayerIdsSupported/deltaLayerCount` 与 `deltaOverrides.layers` 的端点契约与测试；本 WI 只交付 getter。getter 缺失时 WI6 才无法完成，本计划完成后其依赖即满足。
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` M2-WI6（计划尚未建立）

### `getRawResource` 在无层配置下对 `/_delta/` 路径的 latent NPE

- Classification: `watch-only residual`
- Why Not Blocking Closure: `DeltaResourceStore.java` L313 在 `deltaLayerIds == null` 时解引用 null；这是既有路径，与 getter 契约无关，且 design §10.7 明确本 WI 不改变解析行为。修复会改变解析错误语义，必须由独立缺陷计划连同回归测试裁定；本计划不扩大 scope。
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（由 coordinator 在下一次 roadmap 修订时裁定是否登记为独立缺陷 WI；重开事件：任何调用方需要在无层配置下读取 `/_delta/` 原始路径）

## Non-Blocking Follow-ups

- WI6 将在 nop-dev-tools/nop-actuator 中消费本 getter，并按 §9.1 验证 null 降级（`layerInfoSupported=false`、`layers=[]`、`chain` 仍可计算）。
- `ProjectVirtualFileSystem`（IDE 插件）保持 default null；若 IDE 日后需要层信息，另案覆盖，不在本计划。

## Closure

Status Note: 独立冷启动 closure audit（audit-vfs-getter，未参与 draft/review/execute）逐条复核全部 Exit Criteria 与 Closure Gates 并复跑绑定命令，全部 PASS：getter 契约语义与 design §10.2/§10.3 一致，Targets 之外没有本计划的改动，两条 deferred 项分类诚实且非阻塞。无 plan-owned 剩余工作，可以关闭。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: audit-vfs-getter（独立 closure auditor 子 agent；非 draft-wi7-plan、非 review-wi7-plan、非 executor-wi7）
- Audit Session: b0b713fd-d02b-417e-b6ae-144ae68daa30（cold start，2026-12-19，工作树 /Users/abc/app/nop-entropy）
- Evidence:
  - 复跑命令：`test-scoped` → BUILD SUCCESS，11 tests / 0F / 0E / 0S（连跑 3 次一致）；`test` → BUILD SUCCESS，619 tests / 0F / 0E / 2 skipped（基线 608 + 新增 11）；`doc-links --strict` → 0 errors、exit 0；`hollow-scan --module nop-kernel/nop-core --severity high` → 0 findings、exit 0；`plan-checklist --strict` → closure 前后均 exit 0；附加 `scan-doc-redundancy` → exit 0（未新增 SSOT 违规）。
  - Phase 1 Exit Criteria（逐条 PASS）：①compile exit 0（复跑 test 的 compile 阶段 BUILD SUCCESS）；②两接口各恰一个 `default List<String> getDeltaLayerIds()` 且方法体仅 `return null;`（live `IVirtualFileSystem.java:55-57`、`IDeltaResourceStore.java:39-41`，grep 各 1）；③`DefaultVirtualFileSystem.java:70-73` 只有委托，类字段集合未变（diff 无新字段）；④`git diff --name-only -- <4 Targets>` 复现恰为 3 个 Java 文件 + owner doc；⑤越界证明：复算 `_tmp/wi7-p1-before/after` diff，新增条目 = 4 个 Targets + log，另有并发会话 stat-only 的 `_nop-sys-web.i18n.yaml`（内容 diff 为空），可归因他人且未清理；⑥owner doc L89-93 存在且只含摘要 + 纯文本权威引用，doc-links exit 0；⑦owner design 零修改且实现与 §10.2/§10.3 逐条一致；⑧null 是显式“不支持”并有 javadoc，由测试 C 钉死，非空方法体/no-op；⑨当日 log 条目存在。
  - Phase 2 Exit Criteria（逐条 PASS）：①compile exit 0；②`DeltaResourceStore.java:70-75` 带 `@Override`，null→`List.of()`，否则 `List.copyOf(...)`，无直接返回可变字段的分支；③`git diff -U0 | grep setDeltaLayerIds` → none（setter 未改）；④方法体只出现 `deltaLayerIds`/`List.of`/`List.copyOf`，无 tenant/内存/base 引用；⑤该文件 diff name-only 只有自身；⑥复算 `_tmp/wi7-p2-before/after` diff，新增条目只有该文件（log/plan 已在 before 中）；⑦owner doc 已写契约，本 Phase 无需更新；⑧null 与 [] 显式区分，无空方法体/吞异常/placeholder；⑨当日 log 条目存在。
  - Phase 3 Exit Criteria（逐条 PASS）：①矩阵 A–H 逐项有对应测试与带矩阵前缀的断言消息（A/B/B-VFS/C/D/E/F/G/H1/H2，11 tests）；②`test-scoped` exit 0（复跑 11 tests）；③`test` exit 0（619/0/0/2，无新增失败）；④doc-links exit 0；⑤hollow-scan exit 0；⑥owner doc 摘要与示例和测试钉死的语义一致，source-anchors no-change 理由成立（VFS 锚点是实现位置指针），INDEX 既有两条路由已指向 owner doc，delta-customization 无层清单表述；⑦端到端 Anti-Hollow：`testG_ConfigToBuilderToStoreToVfsGetterEndToEnd` 用真实 `DeltaResourceStoreBuilder`（`registerDefault` → `VfsConfigLoader` → `DefaultVirtualFileSystem.buildResourceStore` → store → getter），审计者复跑通过；⑧接线：E/G/B-VFS 经 `DefaultVirtualFileSystem` 公开接口断言，C 的 null 委托路径也经局部 `DefaultVirtualFileSystem`；⑨null（不支持）与 []（无层）均有正向测试，无空壳；⑩当日 log 条目存在；⑪交接独立 closure audit：即本审计，已完成。
  - Closure Gates（逐条 PASS）：①WI0 `[x]`（roadmap L30）且 §10 仍保留 getter 依赖；②无 in-scope confirmed live defect（审计未发现；deferred 的 `/_delta/` latent NPE 属既有、非本计划 scope）；③无 contract drift（§10.2/§10.3 逐条对照：两 default、委托、读时快照、null/[]、排除项、不可变、快照、并发读）；④契约结果达成（接口 + 委托 + 具体类规范化 + 未覆盖实现 null）；⑤focused verification 完成（矩阵 A–H + 模块套件）；⑥无被静默降级的 in-scope 缺陷/漂移（deferred 两项均 out-of-scope/watch-only 且有理由与 successor）；⑦owner docs 已同步，source-anchors/INDEX 有 no-change 理由；⑧独立 closure audit 由本子 agent 完成并写入本节（与 executor/draft reviewer 不同）；⑨Anti-Hollow：运行时调用链由 test G 实跑连通，default null 是契约哨兵而非空壳，具体 store 返回真实层列表，hollow-scan 0；⑩`./mvnw -o -pl nop-kernel/nop-core test` exit 0（复跑 619/0/0/2）；⑪doc-links exit 0；⑫hollow-scan exit 0；⑬plan-checklist --strict exit 0（closure 写入后再次复跑）；⑭当日 log 的 Plan 2620 条目与计划证据一致（相同测试计数与门禁结果）；closure 收口条目由 coordinator 按共享面串行写规则追加，不属审计者可写文件。
  - Deferred 分类检查：WI6 消费 = out-of-scope improvement（successor roadmap M2-WI6）；`getRawResource` 无层 NPE = watch-only residual（既有路径，design §10.7 明确本 WI 不改解析行为，successor 为后续缺陷计划）。无 in-scope live defect 被降级。
  - Anti-Hollow 结论：config → builder → store → DefaultVFS → getter 由 test G 在运行时连通；无空方法体/静默跳过/no-op 作为正常实现；`return null` 仅为 design §10.3 明示的“不支持”哨兵。
  - 偏差评审：3 个既有 Java 文件补 EOF 换行（各 1 字节，无语义变化，已登记 log）→ 接受；Phase 1 证据中“hunk 只含 getter/javadoc/文档”未涵盖 EOF 换行 hunk，属措辞不精确，不影响结论；并发会话 stat-only 条目原样保留 → 接受。
  - 残余风险（non-blocking）：①`/_delta/` 无层配置下 `getRawResource` 的 latent NPE 仍在；getter 落地使该行由 L313 移到 L316（同一行），后续缺陷计划以 live 行为准。②`DeltaResourceStore.deltaLayerIds` 非 volatile：并发只读调用安全（H1 钉死），并发 set/get 的可见性仍依赖 `DefaultVirtualFileSystem` 的 volatile 发布（既有设计，本计划未改变）；`List.copyOf` 对含 null 元素的层列表会抛 NPE，属病态输入边界且仓内无调用方。③当日 log 的执行条目记录的是执行时点状态（当时 plan 文本仍为 draft/pending），与审计开始时的 plan 文本（active/accepted）不同；审计无法从仓库独立验证 draft review 过程记录，按委派说明与计划文本接受该事实。④`2620` 编号被三个并发会话的计划文件共用（`2620-wi11-graph-gaps.md`、`2620-wi2-observability-otel-adapter.md`、本文件），引用须用完整文件名。

Follow-up:

- WI6（nop-actuator P0 端点）按 design §10.4/§9.1 消费本 getter 并验证 null 降级（successor: roadmap M2-WI6）。
- `/_delta/` 无层配置下的 latent NPE 由后续缺陷计划裁定修复（watch-only residual，见 `## Deferred But Adjudicated`）。
- 计划编号 2620 的重号治理由 coordinator 裁定；本计划不再有其它 plan-owned work。

## Risks And Rollback

- **测试间全局状态**：根 surefire 为 `forkCount=4` / `parallel=classes` / `threadCount=1`（`pom.xml` L214/L221/L228/L236）——同一 JVM 内测试类串行，静态配置只在单 JVM 内共享；但既有 `TestOverrideResourceStore` 会泄漏 cwd 与全局 VFS。`TestDeltaLayerIds` 必须在每例前后保存/恢复 cwd、前后各 reset `VfsConfigLoader`、按 `getTestConfigs()` 全量快照恢复配置（不只 tenant 键）、销毁局部 VFS，且不调用全局 `VirtualFileSystem.instance()`/`registerInstance()`。
- **refresh 测试依赖 `/_delta/default` fixture**：自动层探测依赖 `nop-kernel/nop-core/src/test/resources/_vfs/_delta/default/...` 存在；若资源被移动，测试会失败并提示更新 fixture 或显式配置。
- **`-Dtest` + `-am`**：必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让构建失败。
- **共享工作树**：大量其他会话的未提交变更存在（采样见 Current Baseline，数量随并发变化）；只改 Targets 文件，禁止 `git add -A`。若模块测试被无关在途改动打断，记录具体模块/错误并按 plan guide 裁定，不得归因于本计划，也不得清理他人改动。
- **接口二义性**：若实现把 default 的 null 改成 `[]`，会把“不支持”伪装成“没有层”，直接违反 §10.3。测试必须同时覆盖两种返回值。
- **回滚**：删除 `TestDeltaLayerIds`，回退四个 Java 文件的 getter 变更与 owner doc 小节；default 方法意味着其它模块无需回滚，无级联。
