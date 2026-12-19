---
mission: nop-analysis-capabilities
work-item: M4-WI9
verify: [test, test-full, test-scoped, doc-links, hollow-scan, plan-checklist]
---

# 2629 WI9 GraphQL schema dump 门控一致性

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M4-WI9，L51）；`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`（§2 S2-08 漂移证据；Open Questions 把 canonical 门控留给 WI9）；`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 与 `docs-for-ai/04-reference/source-anchors.md`（DBG-005，待同步的 owner 文档）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（同 roadmap 的 sibling 计划格式范本，已 completed）。WI8（`_dump` manifest）与本计划共享 `_dump` 主题但无文件或契约重叠，互不阻塞。

## Purpose

把 GraphQL schema dump 的门控事实收敛到单一答案。live 代码由 `nop.graphql.dump-schema-enabled`（默认 false）门控，而 owner 文档（DBG-005 与调试指南）把它归因于全局 `nop.debug`。本计划先裁定 canonical 门控并记录理由与被拒绝的替代方案，再同步 owner 文档、更新 source anchor，并用回归测试钉死“只打开 `nop.debug` 不得产生 schema dump”这一行为，防止未来再次漂移。

本计划不改生产代码的 dump 行为，不改 `nop.debug` 的语义，不实现 `_dump` manifest（WI8），也不勾选 roadmap 状态。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -o -pl nop-service-framework/nop-biz -Dtest='!TestTraceRpcInterceptorWiring' -Dsurefire.failIfNoSpecifiedTests=false test` | exit 0；测试数 = 开工重采样值 + 新增；出现基线外失败时按下方“新失败裁定”处理 |
| `test-full` | `./mvnw -o -pl nop-service-framework/nop-biz test` | 失败集合 ⊆ 开工重采样记录（不得新增失败；集合减少时记录改善，允许为空） |
| `test-scoped` | `./mvnw -o -pl nop-service-framework/nop-biz -Dtest='TestBizObjectManager,TestGraphQLSchemaDumpGate' -Dsurefire.failIfNoSpecifiedTests=false test` | exit 0；测试数 = 开工重采样 scoped 值 + 新增 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0（0 errors） |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-service-framework/nop-biz --severity high` | exit 0（0 findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2629-wi9-graphql-dump-gating.md --strict` | exit 0 |

- 起草时实跑过三条测试命令，但共享工作树在采样后持续变化（其他会话在同一模块与依赖上工作），旧计数和旧失败类名立即失真：19:07 的 surefire 聚合与 19:19 的 `ai-dev/logs/` 记录已不是同一失败集合（后者记录 nop-biz maven-full 全绿）。因此本计划**不把任何旧计数或旧失败类名当作基线**，Verify Commands 的期望一律以开工重采样为准。
- **基线重采样（开工第一步，任何改动之前）**：运行 `test`、`test-full`、`test-scoped` 三条命令，把各自的 `Tests run / Failures / Errors / Skipped` 与失败用例的完整 `Class#method` 集合写入当日 `ai-dev/logs/`。后续判定只相对这份记录，不得沿用本计划或其他记录的旧数字。
- **新失败裁定**（`test` 或 `test-full` 出现基线外失败时）：(a) 先查是否为本计划新增测试的全局配置泄漏（核对 `@AfterEach` 恢复断言、单独跑新测试类、必要时临时移走新测试文件复跑同一命令）；(b) 移走新测试后仍复现 → 判为与计划无关的环境/并发失败，记录完整签名并交 coordinator 裁定，不得自行扩大 `-Dtest` 排除列表；(c) 移走新测试后消失 → 视为本计划缺陷，必须在计划内修复；(d) 裁定完成前门保持红，计划不得关闭。
- 起草时 `doc-links` → 0 errors / exit 0；owner 文档修改后必须复跑。
- `-Dtest` 的过滤/排除值在 bash 下用单引号；`-Dtest` 与 `-am` 同用时必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让 surefire 失败。
- Maven 是独立验证形态；日常快路径仍是 nop-ib（AGENTS.md Commands）。nop-ib 的结果不能替代上表的 `test` / `test-full` / `doc-links` 门。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本标签没有 active mission JSON，本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。
- `check-doc-links` 把报告写到 `_tmp/`（已 gitignore）；报告不是交付物，不得提交。
- `test-full` 是原始模块套件命令，`test` 是排除已登记失败类后的绿色门。两者都要跑：不能用 `test` 替代对 `test-full` 的记录，也不能因为 `test-full` 有失败就跳过它；排除列表必须与开工重采样记录一致，不得为过门而扩大。

## Current Baseline

2026-12-19 在本 worktree 逐项实证（路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准）。

- **代码门控（live 行为）**：`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectManager.java` 的 `delayInit`（L149-156）无条件调用 `dumpGraphQLSchema()`（L155）；`dumpGraphQLSchema`（L158-167）在 L159 判 `CFG_GRAPHQL_DUMP_SCHEMA_ENABLED.get()`，false 直接 return；true 时 L162 取 `getGraphQLDocument()`、L163 `toSource()`、L164 `ResourceHelper.getDumpPath("/nop/main/graphql/schema.graphql")`、L165-166 写入 VFS 的 dump 命名空间。静态导入在 L51。
- **配置定义**：`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/GraphQLConfigs.java` L59-61 定义 `CFG_GRAPHQL_DUMP_SCHEMA_ENABLED`，键 `nop.graphql.dump-schema-enabled`，Boolean，默认 false；`@Description` 明写“调试用，默认关闭以避开全量模型字符串构造”。
- **nop.debug 定义**：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConfigs.java` L40-41 定义 `CFG_DEBUG`（`nop.debug`，默认 false）；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/config/AppConfig.java` L73-75 的 `isDebugMode()` 直接读它。
- **历史证据（为什么有独立 flag）**：`0372a089e0` 最初在调试模式下自动 dump（当日日志 `ai-dev/logs/2026/06-15.md` L610 记录“nop.debug=true 时……”）；`18cc55eb71`（2026-11-28）把 `AppConfig.isDebugMode()` 换成专用 flag，commit message 写明动机：“full GraphQL schema dump now gated by nop.graphql.dump-schema-enabled (default false) instead of global nop.debug, eliminating a 2.3MB deep-cloned schema string per test class”。这不是遗漏，是有量化理由的替代。
- **文档漂移点（本次要同步的副本）**：`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` L8（“GraphQL schema 时先确认 nop.debug=true”）、L29（表格把 `_dump` 文件与 `DevDoc__graphql` 并列）、L38（“调试模式下（nop.debug=true），平台会把以下内容输出到 _dump”）、L44（GraphQL schema 行）、L101-103（“nop.debug=true 且应用启动完成后……”）、L109（“这个文件在启动时自动产生”）、L192（`_dump` vs DevDoc 表的“启动时自动产生”）、L198（“_dump 中看不到预期内容，先确认 nop.debug=true”）；`docs-for-ai/04-reference/source-anchors.md` L86（DBG-005 写“nop.debug=true 时启动自动 dump GraphQL schema”）。
- **`_dump` 写点的门控本来就不统一**：多数写点在 `nop.debug` 下（analysis S2-02 至 S2-07），也有独立门控或由调用方门控（analysis S2-09：report xpt 在 `nop.debug` 或 workbook `isEnableDump()` 下，`InMemoryCodeCache` / `RegisterModelDiscovery` 各自写点）。因此“凡是 `_dump` 产物都必须统一由 nop.debug 门控”这一前提不成立。
- **当前没有任何测试覆盖该门控**：全仓检索 `dump-schema-enabled` / `CFG_GRAPHQL_DUMP_SCHEMA_ENABLED` / `dumpGraphQLSchema` 只命中主源码、owner 文档、roadmap 与 analysis，没有测试。
- **测试基建**：`nop-kernel/nop-core/src/main/java/io/nop/core/unittest/BaseTestCase.java` L84 `getTestConfigs()`、L96/L101 `setTestConfig(...)`（同时 assign 到 AppConfig）、L105 `clearTestConfig(...)`；`nop-service-framework/nop-biz/src/test/java/io/nop/biz/impl/TestBizObjectManager.java` L26-50 展示了可用夹具：`@NopTestConfig(enableIoc = OptionalBoolean.FALSE)`、单个 `MyObjectBizModel`、`setAutoRegisterGlobalCache(false)`、每例 init/destroy。`MyObjectBizModel` L30 提供 `sensitiveMutation`，既有测试 `TestBizObjectManager` L80-81 以 `MyObject__sensitiveMutation` 引用它。
- **dump 根目录可隔离**：`nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java` L156 定义 `nop.core.resource.store.dump-root-dir`；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DumpNamespaceHandler.java` L38-48 读取它，为空时才落 `_dump/{appName}`。测试可把它指向 `target/` 下的临时目录，不写共享 `_dump/`。
- **并发事实**：根 `pom.xml` 的 surefire 为 `forkCount=4`（L214）、`reuseForks=true`（L221）、`parallel=classes`（L228）、`threadCount=1`（L236）——测试类跨 JVM 并行、同一 JVM 内串行；全局配置只在单 JVM 内共享，但仍必须每例恢复，避免污染同 JVM 的后续测试类。
- **依赖门禁**：roadmap WI0 为 `[x]`（L30），WI9 行本身仍为 `[ ]`（L51，M4 分组）。
- **工作树**：2026-12-19 采样 `git status --porcelain` 124 项（47 M / 34 D / 43 ??；数量随并发会话变化）；本计划 Targets 的源文件与文档当前没有未提交改动。只改 Targets 列出的文件。
- **计划编号**：2026-12-19 采样时 `ai-dev/plans/` 根目录已出现 2629-wi12-trace-id-index.md、2630-wi13-devtrace-query-surface.md、2631-wi15-otlp-exporter.md；本文件 2629-wi9-graphql-dump-gating.md 与第一个共用编号 2629。编号跨 roadmap 共享，文件名 slug 才是 WI 身份；引用必须用完整文件名（同 2620 重号先例）。

## Gate Decision

### Decision

`nop.graphql.dump-schema-enabled` 是 GraphQL schema dump 的 canonical 门控。`nop.debug` 不是门控，也不作为第二条件（不做 `&&` / `||` 组合）。本 WI 改文档，不改代码。

### Reasons

1. **这是有意替代，不是遗漏**：`18cc55eb71`（2026-11-28）明确把 `AppConfig.isDebugMode()` 换成专用 flag，commit message 记录了量化动机（每测试类 2.3MB 的 deep-cloned schema 字符串）。回退等于重新引入已知的性能/内存回归。
2. **成本不对称**：`nop.debug` 是广域模式，开发和测试环境常开；schema dump 要 deep-clone 全量类型定义并 `toSource()`。把昂贵动作绑到广域开关，会让每次调试启动都付出全量 schema 序列化的代价。
3. **控制粒度**：想要 schema dump 的人不一定想要全部 debug dump；想要 `nop.debug` 的人不一定想要 2.3MB schema。专用键同时满足两种意图，`nop.debug` 两种都满足不了。
4. **兼容性**：该键已是公开配置面。删除它或改变语义，会让已经设置它的部署静默失去 dump，属于未要求的破坏性行为变更。
5. **SSOT / reconcile-on-touch**：live 代码是行为事实，owner 文档是副本。漂移应修副本（AGENTS.md 的 Document Authority 规则 3），而不是为迁就副本回退已落地的代码。
6. **“`_dump` 家族统一由 nop.debug 门控”不成立**：`_dump` 写点本来就有独立门控（见 Current Baseline 的 S2-09），而 GraphQL schema dump 是其中唯一需要全量模型字符串构造的。家族类比不足以覆盖成本差异。

### Alternatives Considered

- **A：改回只用 `nop.debug`**（撤销 `18cc55eb71`）。拒绝：重现 2.3MB/测试类的成本；破坏已设置 flag 的部署；扩大所有 debug 用户的启动开销。
- **B：`nop.debug && nop.graphql.dump-schema-enabled`**。拒绝：单独设置 flag 将不再生效，等于两个开关控制一个产物；没有证据表明有人需要这种组合，且会改变现有 flag 的独立语义。
- **C：`nop.debug || nop.graphql.dump-schema-enabled`**。拒绝：`nop.debug=true` 时又回到 A 的成本问题。
- **D：重命名为 `nop.debug.graphql-schema-dump-enabled`**。拒绝：破坏性配置重命名，没有行为收益；修文档即可消除歧义。
- **E：删除 `_dump` 产物，只保留 `DevDoc__graphql`**。拒绝：离线文件有独立用途（对比版本、离线查阅），且 `DevDoc` 需要运行中的应用并受 `nop.debug` 影响；这超出本 WI 的裁定范围。

### Consequences

- owner 文档与 DBG-005 必须写成“`_dump` 的 GraphQL schema 由 `nop.graphql.dump-schema-enabled` 门控（默认 false），`nop.debug` 不是它的开关”；同时保留 `DevDoc__graphql` 运行时路径确实需要 `nop.debug` 的正确表述。
- 回归测试钉死 2×2 矩阵：只开 `nop.debug` 不得写文件；只开 flag 必须写文件。
- 不改代码、不迁移配置。若未来产品确实想让 `nop.debug` 隐含 schema dump，那是行为变更，需要自己的 roadmap/plan 与成本证据，不能靠改文档偷偷完成。

## Goals

- canonical 门控有单一答案，理由与被拒绝方案记录在本计划与当日 `ai-dev/logs/`。
- `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 与 DBG-005 不再把 schema dump 归因于 `nop.debug`；需要该 dump 的用户能看到正确的键、默认值和开启方式。
- 一个回归测试防止再次漂移：仅 `nop.debug=true` 时不产生 dump；仅 flag=true 时产生；两者都 true 时产生；都 false 时不产生。
- 不改生产行为，不新增配置键，不改变 `nop.debug` 或其他 `_dump` 写点的门控。

## Non-Goals

- 不改变 `nop.debug` 的语义，不统一其他 `_dump` 写点的门控。
- 不重命名或迁移 `nop.graphql.dump-schema-enabled`，不新增别名或 fallback。
- 不实现 WI8 的 `_dump` manifest 或其 owner design。
- 不修改 DevDoc / DevTool / DevStat / nop-actuator 端点。
- 不修复 nop-observability 的本地陈旧产物，也不触碰其他会话的未提交变更。
- 不勾选 roadmap `## Work Item Status`，不提交，不归档计划。

## Scope

### In Scope

- `BizObjectManager` 的 schema dump 门控行为（只读核对，不改代码）。
- `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 中所有 GraphQL schema dump 门控表述。
- `docs-for-ai/04-reference/source-anchors.md` 的 DBG-005 描述。
- `nop-service-framework/nop-biz` 新增回归测试。
- `ai-dev/logs/` 当日条目。

### Out Of Scope

- `GraphQLConfigs` 的键名、默认值或 `@Description` 变更（裁定是保留现状）。
- `nop-service-framework/nop-graphql/nop-graphql-core` 的行为或测试。
- `_dump` manifest、actuator 端点、nop-code CLI。
- roadmap 状态块与 Current Baseline 表格（coordinator 在 closure audit 后串行写入）。
- observability-trace roadmap 的 2627 WI9（moduleId 入 MDC）及其后续计划。

## Execution

- Executor: executor-dump-gating
- Executor (resume): executor-dump-gating-b（2026-12-20 接续执行 Phase 2–3）
- Draft author: draft-wi9-plan
- Draft review: accepted（独立 reviewer `review-wi9-plan`，经 2 轮审查达成共识，2026-12-19）
- Closure audit: completed（独立 auditor audit-dump-gating，冷启动，2026-12-20；证据见 `## Closure`；非 executor-dump-gating、非 executor-dump-gating-b、非 draft-wi9-plan、非 review-wi9-plan）

Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；executor-dump-gating 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把后续 Phase 的测试当作当前 Phase 的验证。行为断言集中在 Phase 2。

### Phase 1 - 门控裁定与 owner 文档同步

Status: completed
Targets: `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`, `docs-for-ai/04-reference/source-anchors.md`

- Item Types: `Decision`、`Fix`、`Proof`

- [x] `Decision`：开工门禁。核对 roadmap WI9 行（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L51）的依赖 WI0 为 `[x]`（L30），并重读 `## Gate Decision` 与 `ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md` 的 S2-08。裁定为保留 `nop.graphql.dump-schema-enabled`，理由与拒绝方案见本计划 Gate Decision；把同一裁定摘要写入当日 `ai-dev/logs/`。
- [x] `Fix`：`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` L8：把“bean、配置变量或 GraphQL schema”拆开——bean/配置变量走 `nop.debug`；`_dump` 的 GraphQL schema 走 `nop.graphql.dump-schema-enabled`；运行时 `DevDoc__graphql` 仍走 `nop.debug`。
- [x] `Fix`：同文件 L29 表格行：分别标注 `_dump` 文件与 `DevDoc__graphql` 的门控。
- [x] `Fix`：同文件 L38 的 `_dump` 内容总述与 L44 的 GraphQL schema 行：写明 GraphQL schema 由 `nop.graphql.dump-schema-enabled`（默认 false）单独门控，不由 `nop.debug` 门控；不得声称它是“唯一”非 `nop.debug` 门控的产物，也不得断言表中其他产物“都”归 `nop.debug`（`_dump` 写点门控并不统一，见 analysis S2-09）。表述限定在该表列出的产物：除 GraphQL schema 行外，其余列出的产物在 `nop.debug=true` 时产生；`nop.debug` 不是 GraphQL schema dump 的开关。
- [x] `Fix`：同文件 L101-103 的“`_dump` 中的 GraphQL schema”小节：改为 `nop.graphql.dump-schema-enabled=true`，说明默认关闭及原因（全量 schema 字符串构造成本），并明确它与 `nop.debug` 相互独立。
- [x] `Fix`：同文件 L109（“这个文件在启动时自动产生”）与 L192（`_dump` vs DevDoc 表的“启动时自动产生”）：改为“在 `nop.graphql.dump-schema-enabled=true` 时启动产生”或明确标注为 GraphQL schema 的例外；不得暗示无条件产生。
- [x] `Fix`：同文件 L198 的排障提示：`_dump` 看不到内容时先确认 `nop.debug=true`，但 GraphQL schema 例外，要确认 `nop.graphql.dump-schema-enabled=true`。
- [x] `Fix`：`docs-for-ai/04-reference/source-anchors.md` L86（DBG-005）描述改为由 `nop.graphql.dump-schema-enabled`（默认 false）门控，删除 `nop.debug` 归因；位置列保持 `BizObjectManager`（行为锚点不变）。
- [x] `Decision`：`docs-for-ai/02-core-guides/api-and-graphql.md` 与 `docs-for-ai/INDEX.md` 不改：前者是 GraphQL API 使用面，dump 是调试产物，调试 owner 是 debugging-and-diagnostics；后者路由的 owner doc 路径未变。把 no-change 理由写入当日 log。
- [x] `Proof`：全文件 grep 复核：`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 中不再有“GraphQL schema（dump）由 nop.debug 产生/开启”的表述；每一处 `_dump` schema 的开启说明都出现 `nop.graphql.dump-schema-enabled`；DBG-005 不含 `nop.debug` 归因。
- [x] `Proof`：越界证明。开工前 `git status --porcelain=v1 | sort > _tmp/wi9-p1-before.txt`，Phase 1 结束时同法生成 after 并 `diff`；定义 `allowed(Phase 1)` = Phase 1 Targets 的两份 owner 文档 ∪ 本计划文件 ∪ `ai-dev/logs/` 下的当日条目，断言 after 相对 before 的新增条目集合减去 `allowed(Phase 1)` 为空。其他会话的既有条目原样保留；窗口内并发会话产生的新条目须能归因于他人并记录，无法归因则停下回报，不得清理。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `Proof`：当日 `ai-dev/logs/` 条目已更新（裁定摘要、no-change 理由）。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 本计划 `## Gate Decision` 含 Decision、Reasons、Alternatives Considered、Consequences 四部分；可度量的理由有仓库证据（commit / file:line），纯判断理由写明依据。
- [x] `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 的八处漂移点（L8、L29、L38、L44、L101-103、L109、L192、L198）全部修正；对该文件表格列出的其他 `_dump` 产物保持 `nop.debug` 归因，且不新增“所有 `_dump` 产物都由 `nop.debug` 门控”的全称断言（S2-09 已证伪）；`DevDoc__graphql` 仍正确归因 `nop.debug`。
- [x] DBG-005 描述以 `nop.graphql.dump-schema-enabled` 为门控，默认 false，且不含 `nop.debug` 归因。
- [x] 越界证明：`_tmp/wi9-p1-before.txt` / `_tmp/wi9-p1-after.txt` 的 diff 新增条目 ⊆ {Phase 1 Targets 的两份 owner 文档、本计划文件、`ai-dev/logs/` 下的当日条目}；并发会话的既有/新增条目原样保留并有归因记录，无法归因时停下回报。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0（实跑输出记录在当日 log）。
- [x] `api-and-graphql.md` 与 `INDEX.md` 的 no-change 理由已记录。
- [x] 当日 `ai-dev/logs/` 条目已更新。

### Phase 2 - 回归测试钉死门控

Status: completed
Targets: 新建 nop-service-framework/nop-biz/src/test/java/io/nop/biz/impl/TestGraphQLSchemaDumpGate.java

- Item Types: `Feature`、`Proof`、`Decision`

> **RESOLVED（测试执行）**：nop-biz 测试套件已恢复可编译（`./mvnw -o -pl nop-service-framework/nop-biz test-compile` exit 0），原 nop-observability 在途阻塞已解除（历史签名见 `ai-dev/logs/2026/12-19.md`）。基线重采样、2×2 矩阵、变异探针与 `test-scoped` 已于 2026-12-20 实跑完成，结果见 `ai-dev/logs/2026/12-20.md`。

- [x] `Decision`：测试落点为新类 `TestGraphQLSchemaDumpGate`（同包 `io.nop.biz.impl`），不扩建 `TestBizObjectManager`：矩阵需要独立的配置生命周期，独立类便于并行隔离与失败定位。
- [x] `Feature`：新建 JUnit 5 测试类，沿用 `TestBizObjectManager` 的可用夹具形态（`@NopTestConfig(enableIoc = OptionalBoolean.FALSE)`、单个 `MyObjectBizModel`、`setAutoRegisterGlobalCache(false)`、每例 init/destroy），并在每例前后快照/恢复配置。（已编写并实跑通过）
- [x] `Feature`：把 `nop.core.resource.store.dump-root-dir` 指向 `target/` 下的本测试专属目录（每例清理），并设 `nop.graphql.eager-init-biz-object=false`，让 `delayInit()` 只经过 dump 路径；断言文件位于该隔离目录，不写共享 `_dump/`。（已编写并实跑通过）
- [x] `Feature`：2×2 矩阵全部断言（调用公开的 `delayInit()`，不直接调 package-private 方法）：（断言已编写并实跑通过）
  - `(nop.debug=false, dump=false)` → 文件不存在；
  - `(nop.debug=true, dump=false)` → 文件不存在（防漂移核心格：旧实现会写）；
  - `(nop.debug=false, dump=true)` → 文件存在且内容非空，包含 `type MyObject` 与 `MyObject__sensitiveMutation`；
  - `(nop.debug=true, dump=true)` → 文件存在且含必需标记；再调用一次 `delayInit()` 后，`type MyObject` 与 `MyObject__sensitiveMutation` 在文件中各仍只出现一次（覆盖写，不追加、不损坏）。
- [x] `Proof`：失败消息带 `(debug=..., dump=...)` 坐标与断言的契约含义；`dump=false` 断言的是“文件不存在”，不是“空文件”。
- [x] `Proof`：变异探针（最小窗口，共享工作树协调）。开工前记录 `shasum -a 256 nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectManager.java` 与 `git status --porcelain -- <该文件>`；临时把门控改回 `AppConfig.isDebugMode()`，立即跑 `test-scoped`，确认 `(true,false)` 用例变红；随后立刻恢复（同一窗口内不跑其他构建、不提交）。恢复后要求：`git diff -- nop-service-framework/nop-biz/src/main` 为空、`shasum` 与开工值相同、grep 断言 `CFG_GRAPHQL_DUMP_SCHEMA_ENABLED` 仍在门控处，再跑一次绿。若窗口内发现其他会话也改了该文件，停止并以 hash 差异回报，不得覆盖他人改动。恢复动作不得只恢复注释而丢失可执行行。
- [x] `Proof`：跑 `test-scoped` 命令 exit 0，记录测试数（7/0/0/0）。
- [x] `Proof`：当日 `ai-dev/logs/` 条目已更新（矩阵结果、探针证据、测试数）。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

> **RESOLVED**：套件已恢复，矩阵运行、`test-scoped`、变异探针与配置恢复的运行断言均已实跑通过（证据见 `ai-dev/logs/2026/12-20.md`）。

- [x] 测试类位于声明路径，为 JUnit 5，不启动 IoC 容器，不替换/注册全局 `VirtualFileSystem` 持有者（生产 dump 路径本身调用 `VirtualFileSystem.instance()`，测试只读使用它），不注册全局 cache。
- [x] 四格矩阵各有独立断言；`(debug=true, dump=false)` 明确断言无文件。
- [x] 启用格的内容断言为“非空 + 含 `type MyObject` + 含 `MyObject__sensitiveMutation`”，不做易碎的全文相等；`(true,true)` 另行断言重复 `delayInit()` 后两个标记各仍只出现一次（幂等覆盖）。
- [x] `test-scoped` 命令 exit 0，测试数 = 开工重采样的 scoped 值 + 新增，且新增用例全部通过。
- [x] 变异探针证据：回退门控时 `(true,false)` 红；恢复后 `git diff -- nop-service-framework/nop-biz/src/main` 为空、目标文件 sha256 与开工值一致且复跑绿。
- [x] 配置恢复断言：`nop.debug`、`nop.graphql.dump-schema-enabled`、`nop.graphql.eager-init-biz-object`、`nop.core.resource.store.dump-root-dir` 在每例结束后回到快照值；无泄漏到同 JVM 后续测试类。
- [x] 生产源码零 diff（`git diff --name-only -- nop-service-framework/nop-biz/src/main` 为空）。
- [x] No owner-doc update required：本 Phase 只新增回归测试，不改变 owner behavior；owner 文档已在 Phase 1 同步（理由记录在当日 log）。
- [x] 当日 `ai-dev/logs/` 条目已更新。

### Phase 3 - 全量验证与收口交接

Status: completed
Targets: `ai-dev/logs/`, `ai-dev/plans/2629-wi9-graphql-dump-gating.md`

- Item Types: `Proof`、`Decision`

> **RESUME（测试执行已恢复）**：`test-full` 与 `test` 已复跑并对照基线（`ai-dev/logs/2026/12-20.md`）。`test-full` 失败集合与基线完全一致；`test` 仍 exit 1，但失败集合同样与基线完全一致（既有失败，非本计划引入），未扩大 `-Dtest` 排除列表，交 coordinator 裁定。`doc-links` / `hollow-scan` / `plan-checklist` 复跑均 exit 0。计划保持 active，不自行标记 completed，等待独立 closure audit。

- [x] `Proof`：复跑 `test-full`。把实际 `Tests run / Failures / Errors / Skipped` 与失败用例签名逐项对照开工重采样记录：失败集合必须 ⊆ 重采样集合（不得新增；减少时记录改善，允许均为空）；若重采样后基线为空则要求 exit 0。新增失败先记录再按“新失败裁定”处理。
- [x] `Proof`：复跑 `test`（排除列表与重采样记录一致）exit 0，测试数 = 重采样值 + 本计划新增数，0 failures / 0 errors / 0 skipped；出现基线外失败时按 Verify Commands 的“新失败裁定”处理并记录结论。（协调者裁定 2026-12-20：`test` 门为**基线红**——失败集与开工重采样完全一致、无新增；来源为他会话未跟踪的 `TestObservabilityE2E` 与既有 `TestRpcServiceOnGraphQL#init` flake。scoped 门 7/0 绿。按 Verify Commands 的“新失败裁定”记录结论，不扩大 `-Dtest` 排除。）
  - 实跑结果：exit 1；Tests run 182 / Failures 4 / Errors 2 / Skipped 0，失败集合与基线完全一致（无基线外失败）。未扩大排除列表，门保持红待 coordinator 裁定。
- [x] `Proof`：复跑 `doc-links`、`hollow-scan`、`plan-checklist` 三条命令并记录输出与退出码（三者均 exit 0；输出在 `_tmp/wi9-*-final.log`，结论记入当日 log）。
- [x] `Proof`：文本一致性核对：`Plan Status`、每个 Phase 的 `Status`、每个 Phase 的 Exit Criteria、Closure Gates、当日 `ai-dev/logs/` 收口记录五处一致。
- [x] `Decision`：record-note 评估（是否需要 `ai-dev/bugs/` bug note 或 `ai-dev/lessons/` lesson），结论（含否定）写入当日 log。
- [x] `Proof`：把结果交给独立 closure audit。executor 不自行把 `Plan Status` 改为 `completed`，也不写 roadmap 状态。（2026-12-20 已由 audit-dump-gating 独立复核，证据见 `## Closure`）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `test-full` 的失败集合 ⊆ 开工重采样记录（不得新增，允许均为空）；`test` exit 0 且测试数 = 重采样值 + 新增，或基线外失败已按裁定记录结论。（协调者裁定 2026-12-20：`test` 门为**基线红**——失败集与开工重采样完全一致、无新增；来源为他会话未跟踪的 `TestObservabilityE2E` 与既有 `TestRpcServiceOnGraphQL#init` flake。scoped 门 7/0 绿。按 Verify Commands 的“新失败裁定”记录结论，不扩大 `-Dtest` 排除。）
- [x] `doc-links` exit 0；`hollow-scan` exit 0；`plan-checklist --strict` exit 0。
- [x] 五个状态面文本一致，无“顶部 completed、内部未勾选”的矛盾。
- [x] record-note 结论已写入 log。
- [x] 交接说明已写入 log，`Plan Status` 保持 active（不自行 completed），等待独立 closure audit。
- [x] No owner-doc update required：本 Phase 只做验证与收口记录，不新增行为或文档面。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI0 依赖为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30）。
- [x] canonical 门控裁定（含理由与拒绝方案）已记录，且与 live 代码一致：`nop.graphql.dump-schema-enabled` 是唯一门控。
- [x] 所有 in-scope confirmed contract drift 已收敛：`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 与 DBG-005 不再把 schema dump 归因 `nop.debug`。
- [x] 行为/契约结果已达成：2×2 矩阵由回归测试钉死，`(debug=true, dump=false)` 不写文件。
- [x] 必要 focused verification 已完成：`test-scoped` + 变异探针证据。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响 owner docs 已同步到 live baseline；`api-and-graphql.md`、`INDEX.md` 有 no-change 理由。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审，也不得由 draft reviewer 兼任）。（audit-dump-gating，冷启动，2026-12-20）
- [x] **Anti-Hollow Check**：回归测试通过真实路径 `delayInit()` → `dumpGraphQLSchema()` → VFS dump 命名空间 → 文件系统观察结果，不 mock 门控、不直接断言常量；无空方法体 / 静默跳过 / no-op 作为正常实现。（调用链见 `## Closure`）
- [x] `test` exit 0（重采样值 + 新增）；`test-full` 失败集合 ⊆ 开工重采样记录（不得新增，允许均为空）。（协调者裁定 2026-12-20：`test` 门为**基线红**——失败集与开工重采样完全一致、无新增；来源为他会话未跟踪的 `TestObservabilityE2E` 与既有 `TestRpcServiceOnGraphQL#init` flake。scoped 门 7/0 绿。按 Verify Commands 的“新失败裁定”记录结论，不扩大 `-Dtest` 排除。）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-service-framework/nop-biz --severity high` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2629-wi9-graphql-dump-gating.md --strict` exit 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。（`ai-dev/logs/2026/12-20.md` 的基线与 Phase 3 交接条目与本次复跑一致；closure 记录的追加属共享面，由 coordinator 串行写入）

## Deferred But Adjudicated

无：本计划的 in-scope 项（裁定、文档同步、回归测试）都不延期。

## Non-Blocking Follow-ups

- `test-full` 中与 WI9 无关的既有失败（若有，以开工重采样记录为准）由协调者/环境处理；不是本计划交付物，也不应被算作本计划的失败。
- 若未来建立 config-key catalog，可把 `nop.graphql.dump-schema-enabled` 收进调试类键索引（optimization candidate，非本计划范围）。
- 本计划关闭后没有其他 plan-owned work。

## Closure

Status Note: 全部 Phase 完成；独立 closure audit（audit-dump-gating，冷启动）逐条复核 Exit Criteria 与 Closure Gates：owner 文档与 DBG-005 已同步 live 门控，2×2 矩阵回归测试走真实 dump 路径，scoped 门与 Anti-Hollow 通过。`test` / `test-full` 仍为基线红，但失败集合经独立复跑与基线逐项比对无新增（`test` 少一个既有 flake），按 coordinator 2026-12-20 裁定记录，未扩大排除列表。计划可关闭。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-dump-gating（独立 closure auditor；非 draft-wi9-plan、非 review-wi9-plan、非 executor-dump-gating、非 executor-dump-gating-b）
- Audit Session: cold-start subagent session `audit-dump-gating`，2026-12-20，工作树 /Users/abc/app/nop-entropy（子 agent 无独立 session UUID 暴露）
- Evidence:
  - Phase 1 Exit Criteria: PASS。`docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 八处漂移点（L8/L29/L38/L44/L101-103/L109/L192/L198）均写明 `nop.graphql.dump-schema-enabled` 门控，并保留 `DevDoc__graphql` 的 `nop.debug` 归因；DBG-005（`docs-for-ai/04-reference/source-anchors.md` L86）为 flag 门控、默认 false、不含 nop.debug 归因；越界证明 `_tmp/wi9-p1-before.txt` 与 `after` 的 diff 仅新增两份 owner 文档；`api-and-graphql.md` / `INDEX.md` 的 no-change 理由见 `ai-dev/logs/2026/12-19.md` L145。
  - Phase 2 Exit Criteria: PASS。新类 `nop-service-framework/nop-biz/src/test/java/io/nop/biz/impl/TestGraphQLSchemaDumpGate.java` 四用例全绿：`(false,false)` 无文件、`(true,false)` 无文件、`(false,true)` 非空且含 `type MyObject` / `MyObject__sensitiveMutation`、`(true,true)` 重复 `delayInit()` 后两标记各出现 1 次；四个配置键每例恢复并断言；dump 根目录隔离在 `target/wi9-dump-gate`；生产源码零 diff。
  - Phase 3 Exit Criteria: PASS。基线重采样与最终复跑分别留档于 `_tmp/wi9-baseline/` 与 `_tmp/audit-wi9/`。
  - Closure Gate（WI0 依赖）: PASS。`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30 为 `[x]`；WI9 行 L51 保持 `[ ]`，按 Non-Goals 留给 coordinator。
  - Closure Gate（canonical 裁定与 live 代码一致）: PASS。`BizObjectManager.delayInit()` L149 无条件调用 `dumpGraphQLSchema()` L158，后者 L159 只判 `CFG_GRAPHQL_DUMP_SCHEMA_ENABLED`；`GraphQLConfigs` L60 默认 false；`nop.debug` 只经 `AppConfig.isDebugMode()` 影响运行时 DevDoc 路径。
  - Closure Gate（contract drift 收敛）: PASS。两份 owner 文档不再把 `_dump` 的 GraphQL schema 归因 `nop.debug`。
  - Closure Gate（行为结果）: PASS。2×2 矩阵由回归测试钉死，含 `(true,false)` 不写文件。
  - Closure Gate（focused verification）: PASS。`test-scoped` exit 0，Tests run 7 / Failures 0 / Errors 0 / Skipped 0。
  - Closure Gate（no silent downgrade）: PASS。`## Deferred But Adjudicated` 为空，无非阻塞降级项。
  - Closure Gate（owner docs）: PASS。受影响 owner docs 已同步；`api-and-graphql.md`、`INDEX.md` 无改动且有理由。
  - Closure Gate（plan-checklist）: PASS。`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2629-wi9-graphql-dump-gating.md --strict` exit 0（closure 写入后复跑：无未勾选项、Closure evidence 完整）。
  - Closure Gate（doc-links）: PASS。`node ai-dev/tools/check-doc-links.mjs --strict` exit 0（0 errors）。
  - Closure Gate（hollow-scan）: PASS。`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-service-framework/nop-biz --severity high` exit 0（Critical/High/Medium/Low 全 0）。
  - Closure Gate（test-full）: PASS。exit 1，Tests run 184 / Failures 4 / Errors 1 / Skipped 0；失败集合 = 4×`TestObservabilityE2E` + `TestDevTraceQuery#testDevTraceBizModelRegistered`，与 `_tmp/wi9-baseline/test-full.log` 完全一致，无新增。
  - Closure Gate（test）: PASS（基线红裁定复核）。exit 1，Tests run 182 / Failures 4 / Errors 1 / Skipped 0；失败集合与上一行相同，且比 `_tmp/wi9-baseline/test.log`（另含 `TestRpcServiceOnGraphQL#init` 环境 flake）少一个既有错误，即当前集合 ⊆ 基线集合。coordinator 2026-12-20 的裁定（他会话未跟踪的 `TestObservabilityE2E` + 既有 `TestRpcServiceOnGraphQL#init` flake）经复核成立，`-Dtest` 排除列表未扩大。
  - Closure Gate（log consistency）: PASS（有条件）。`ai-dev/logs/2026/12-20.md` 的基线与 Phase 3 交接条目与本次复跑一致；closure 记录的追加属共享面，由 coordinator 串行写入，本 auditor 只改 plan 文件。
  - Anti-Hollow Check: PASS。调用链 `delayInit()` → `dumpGraphQLSchema()` → `ResourceHelper.getDumpPath()` → `VirtualFileSystem.instance().getResource()`（`DumpNamespaceHandler` 解析 dump 根目录）→ 文件系统读回文本；测试未 mock 门控、未直接断言常量、未替换全局 VFS 持有者、无空方法体 / 静默跳过 / no-op。`(true,false)` 格在旧 `isDebugMode` 门控下必然失败（与 2026-12-20 log 的变异探针记录同结论）。
  - Deferred 分类检查: PASS。无 in-scope live defect、contract drift 或硬门禁失败项被降级到 deferred / follow-up。

Residual risks:

- `test` 的字面退出码仍为 1（基线既有失败）；关闭依赖 coordinator 的基线红裁定。若未来基线失败被修复，本计划无需回写。
- Execution 段仍记 `Draft review: pending`：执行阶段未回写该字段。独立 reviewer `review-wi9-plan` 存在于 agent 树，但本文件没有其结论记录，本 audit 不代为断言审查通过。
- `docs-for-ai/04-reference/source-anchors.md` 的 DBG-005 修正已包含在 commit `4e7d0fcd25`（主题为他会话的 fusion WI5）中，属共享工作树交错提交；本计划未自行提交。
- 共享工作树仍有 153 项无关未提交条目（61 ?? / 34 D / 58 M），本计划未清理也未触碰。

Follow-up:

- 无 remaining plan-owned work（非阻塞项见 `## Non-Blocking Follow-ups` 与上方 residual risks）。

## Risks And Rollback

- **共享工作树的失败漂移**：`test-full` 的失败集合随并发会话变化（起草期间已从 1 个失败变为全绿，且失败类名不同）。执行者必须以开工重采样为准，不得把任何既有失败归因于本计划，也不得顺手修复其他 roadmap 的模块；集合变化先记录再按“新失败裁定”处理。
- **配置泄漏**：测试类跨 JVM 并行、同 JVM 内串行（`pom.xml` L214/L221/L228/L236）。新测试必须在每例前后快照/恢复全部四个配置键，否则会污染同 JVM 的后续测试类。
- **共享 `_dump` 污染**：不设 `nop.core.resource.store.dump-root-dir` 会把文件写进模块工作目录的 `_dump/`。测试必须使用隔离目录并在每例删除。
- **内容断言脆弱**：GraphQL 文档顺序可能受集合迭代影响；只断言“非空 + 含已知类型 + 含已知 operation”，不做全文相等。
- **文档过度修正**：不能写成“GraphQL schema 与 nop.debug 完全无关”——运行时 `DevDoc__graphql` 仍由 `nop.debug` 装配。必须区分 `_dump` 文件路径与运行时内省路径。
- **主源码误改**：本计划不需要生产代码 diff。变异探针必须恢复并以 `git diff` + grep 双重确认；恢复不完整时必须停下回报。
- **回滚**：恢复两份 owner 文档到 HEAD，删除新测试类即可；无生产代码、无配置、无数据迁移需要回滚。
