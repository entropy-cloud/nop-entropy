---
mission: nop-analysis-capabilities
work-item: M6-WI12
verify: [doc-links, doc-redundancy, plan-checklist]
---

# 2654 WI12 文档与路由收口（nop-code CLI / nop-actuator / `_dump` manifest）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M6-WI12，L58-60）；`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`（WI0 裁定索引，L94-100）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2653-wi8-dump-manifest.md`（`_dump` 清单已交付，其 DBG-014 锚点与本计划不重复）；`ai-dev/plans/2641-wi11-resource-dependency-cli.md`（`resource-deps` 子命令）；`ai-dev/plans/2652-wi4-nop-code-cli-shaded-jar.md`（shaded jar 交付）；`ai-dev/plans/2621-wi5-nop-actuator-skeleton.md`（actuator 基座，owner doc 明确留给 WI12）

## Purpose

把 nop-analysis-capabilities roadmap 的文档与路由面收口到与 live 交付一致：nop-code CLI 有可发现的使用面，nop-actuator 有独立 owner doc 并被 INDEX / module-groups / source-anchors 路由，`_dump` manifest 不重复登记，分析内核边界说明只留在 roadmap。

前置各 WI 已增量更新过这些文档的一部分（模块行、DBG 锚点、nop-code.md 的契约段），因此本计划先逐项审计现状（present / partial / missing），再只补真实缺口。owner design 是契约的唯一事实源：本计划只写使用面摘要，并以纯文本引用 AI 开发记录区的 owner design（docs-for-ai 内只链接内部文档），不复制命令表、配置默认值表或端点字段表。

## Current Baseline

2026-12-20 修订时在本 worktree 重采样（`/Users/abc/app/nop-entropy` 是 `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master` 的 symlink；分支 master，HEAD `8a8fa8c3ec`）。路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准。

- **Roadmap 位置与依赖**：WI12 位于 `### M6 — 文档与路由收口`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:58），条目在 L60，checkbox 为 `[ ]`。deps 为 WI4 + WI6 + WI8 + WI9 + WI10 + WI11（传递覆盖 WI1–WI11）；这些 WI 的 checkbox 当前全部为 `[x]`（L30-56），依赖已完成，无延期裁定。交接说明写作 `M4-WI12`，与 roadmap 分组不符：真实 id 是 `M6-WI12`，frontmatter 采用后者。
- **工作树是共享的、且有大量未提交改动**：修订时 `git status --porcelain` 为 149 条并发会话改动（代码/测试/pom/文档均有，数量随会话变化）。本计划的目标文档在修订时均无未提交改动（`docs-for-ai/03-modules/nop-code.md` 的并发 hunk 已被提交，目标文档当前干净）；执行时状态可能再次变化，以开工快照为准。不得提交、重排、清理或回退这些改动。
- **计划编号**：本计划占用 2654（`2654-wi12-docs-routing-closure.md`），修订时 `ai-dev/plans/` 四位最大编号即 2654。编号跨 roadmap 共享，并发会话可能另建同号文件；文件名 slug 才是 WI 身份，引用必须用完整文件名。
- **已交付的 CLI 表面**：`nop-code/nop-code-cli` 已在 `nop-code/pom.xml` 登记；根命令注册 5 个子命令 `index`/`export`/`resource-deps`/`graph`/`symbol`（`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeRootCommand.java`:10-11 子命令注册、:13-34 类与全局选项），`symbol` 下再注册 7 个子命令（`.../SymbolCommand.java`:13-18），全局选项 4 个（`.../BootstrapOptions.java`:23-26），退出码常量 0/1/2（`.../NopCodeCliMain.java`:19-21）。打包为 shaded jar，`finalName=nop-code`、`Main-Class=io.nop.code.cli.NopCodeCliMain`（`nop-code/nop-code-cli/pom.xml`:113、:118）。
- **已交付的 actuator 表面**：`nop-dev-tools/nop-actuator` 已在 `nop-dev-tools/pom.xml`:27 与 `nop-bom/pom.xml`:203 登记。装配与门控见 `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`:12-82；恰好 8 个端点 bean：capabilities / models / model / beans / config / graphqlSchema / graphqlOperations / vfs。fail-closed 管理员守卫 `nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/security/ActuatorAccessGuard.java`:22、:26；配置引用 `.../ActuatorConfigs.java`:22 起；端点注册表 `.../ActuatorEndpointRegistry.java`:30。注册表 id 是 lowerCamelCase（如 `graphqlSchema`），配置键由 `ActuatorConstants.toKebabCase` 派生为 kebab（`graphql-schema`；`.../ActuatorConstants.java`:51-53、:80-81）。
- **已交付的 `_dump` 清单**：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DumpManifestGenerator.java`:46 与 `.../DumpManifestInitializer.java`；owner design 为 `ai-dev/design/nop-debug/dump-manifest-design.md`；使用面已在 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`:74-100；锚点 `DBG-014` 已在 `docs-for-ai/04-reference/source-anchors.md`:95。
- **actuator owner design**：`ai-dev/design/nop-actuator-design.md`（1785 行）定义门控、授权、脱敏、有界输出、端点契约与差量层 getter；其 §十五把 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`、`docs-for-ai/01-repo-map/module-groups.md` 列为相邻文档。WI0 裁定 owner doc 落点为 docs-for-ai/03-modules/nop-actuator.md（`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`:99），该文件当前不存在。维护规则要求新文档声明受众与阅读时机并登记进对应 purpose 入口，不得只挂全局导航（`docs-for-ai/90-maintenance/maintenance-rules.md`:63）；新文档默认只引用 `docs-for-ai/` 内部文档（:58）。

### 文档缺口审计（修订时核对；executor 开工第一步重采样）

| # | Roadmap 要求项 | 现状 | 证据 | 本计划处置 |
|---|---|---|---|---|
| 1 | `docs-for-ai/03-modules/nop-code.md` 的 CLI 使用面 | **PARTIAL** | `docs-for-ai/03-modules/nop-code.md`:18 只有子模块职责一行（“Headless process entry: …”）；全文无 CLI 命令、全局选项、退出码或调用示例（`index --project` / `resource-deps` / `--data-dir` 零命中） | Phase 2 增加独立使用面章节（摘要 + 纯文本 owner 引用），不复制设计 §3.3 命令表 |
| 2 | actuator owner doc（落点 03-modules） | **MISSING** | docs-for-ai/03-modules/nop-actuator.md 不存在（`ls` 无此文件；git 历史无记录）；owner design 存在；`docs-for-ai/01-repo-map/module-groups.md`:31 有模块行但无文档链接；`ai-dev/plans/2621-wi5-nop-actuator-skeleton.md`:83、:150 明确把 owner doc 留给 WI12 | Phase 1 新建 owner doc，并在 backend purpose 入口登记 |
| 3 | `docs-for-ai/INDEX.md` 路由 | **PARTIAL** | `docs-for-ai/INDEX.md`:234 只有“理解 nop-code 模块”一行；无 actuator 行，无 CLI 专属行 | Phase 1 新增 actuator 行；Phase 2 新增 CLI 行（既有 nop-code 模块行保持不动） |
| 4 | `docs-for-ai/04-reference/source-anchors.md` 锚点 | **PARTIAL** | `DBG-014`（`_dump` 清单）已在 :95；全文无 nop-code-cli 锚点、无 actuator 锚点（`nop-code-cli` / `nop-actuator` 零命中） | Phase 3 新增 `NOPCLI-001`、`ACTUATOR-001`；`DBG-014` 记 no-change |
| 5 | `docs-for-ai/01-repo-map/module-groups.md` 登记 | **PARTIAL** | `nop-code-cli` 已在 nop-code 行 :23；actuator 行 :31 存在但未链 owner doc；:32 的“无 03-modules owner doc”表述覆盖 `nop-dev-tools`，需与新文档划清 | Phase 1 最小修正（补链接、消除矛盾表述，不重排表格） |
| 6 | 边界说明（只在本 roadmap 维护） | **PRESENT** | `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:16（分析内核边界）、:132（deep-analysis owner，且规定不直接修改该 roadmap） | Phase 3 记 no-change；`ai-dev/backlog/deep-analysis-roadmap.md` 零修改 |
| 7 | `_dump` manifest 文档面 | **PRESENT** | `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`:74-100 使用面；source-anchors `DBG-014`:95 | 不重复登记；Phase 3 记 no-change |

## Goals

- docs-for-ai/03-modules/nop-actuator.md 作为 nop-actuator 的模块 owner doc 落盘：定位与边界、三层门控、fail-closed 授权、脱敏与有界输出、已交付端点清单、调用方式、与 `_dump`/DevDoc 的关系；完整契约以纯文本指向 AI 开发记录区的 nop-actuator 设计（docs-for-ai 边界规则不直链）。
- `docs-for-ai/03-modules/nop-code.md` 增加 nop-code CLI 使用面：命令族、全局选项摘要、stdout/stderr 与退出码、缺省数据库、最小示例；完整命令契约以纯文本指向 AI 开发记录区的 nop-code CLI 设计（不直链）。
- `docs-for-ai/INDEX.md` 为 actuator 与 CLI 增加可发现路由。
- `docs-for-ai/04-reference/source-anchors.md` 的既有锚点体系扩展两个锚点：`NOPCLI-001`（CLI 进程契约）与 `ACTUATOR-001`（actuator 门控/守卫/注册表）；`DBG-014` 保留。
- `docs-for-ai/01-repo-map/module-groups.md` 的 actuator 行接上 owner doc，且与同表其它表述不矛盾。
- 不复制第二份事实源：目标文档不含 WI/plan 编号、状态 token、完整命令表、完整配置默认值表或端点字段表。

## Non-Goals

- 不修改任何源代码、测试、pom、生成物或 `_vfs` 资源；不运行 Maven / nop-ib 构建测试（纯文档计划）。
- 不修改 owner design：`ai-dev/design/nop-code/nop-code-cli-design.md`、`ai-dev/design/nop-actuator-design.md`、`ai-dev/design/nop-debug/dump-manifest-design.md`、`ai-dev/design/nop-code/index-export-design.md`、`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` 只读。
- 不修改 `ai-dev/backlog/deep-analysis-roadmap.md`；分析内核边界说明只住本 roadmap。
- 不扩展 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`（WI0 已裁定 actuator owner doc 落 03-modules；该页的 `_dump` 使用面已完整）。
- 不重写 `docs-for-ai/03-modules/nop-code.md` 的既有 deep-analysis 契约段，不清理他人未提交改动，也不顺手治理存量冗余命中。
- 不新增平行文档或第二个模块表；不修改 roadmap 的 `Work Item Status`。

## Scope

### In Scope

- `docs-for-ai/03-modules/nop-code.md`（CLI 使用面）
- docs-for-ai/03-modules/nop-actuator.md（新建 owner doc）
- `docs-for-ai/INDEX.md`（路由）
- `docs-for-ai/04-reference/source-anchors.md`（`NOPCLI-001`、`ACTUATOR-001`）
- `docs-for-ai/01-repo-map/module-groups.md`（actuator owner-doc 链接与矛盾表述修正）
- `ai-dev/logs/`（执行与收口记录）
- 本计划文件的 checklist / status / Closure Evidence

### Out Of Scope

- 任何代码、测试、构建配置或生成物。
- P1/P2 actuator 端点的文档预写（未交付，设计持有目标契约）。
- 其他模块 owner doc、`where-things-live.md`、`vfs-and-resource-resolution.md` 等相邻页。
- 存量 doc 冗余清理（`scan-doc-redundancy` 的既有命中）、`CODEINDEX-RT-003` 重复锚点等他人治理项。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0、0 errors。2026-12-20 修订实测：0 errors / 0 warnings，5154 files。报告写 `_tmp/`，不是交付物。 |
| `doc-redundancy` | `node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --strict` | 本计划 Targets 不新增命中。2026-12-20 修订实测：exit 1，findings 2008 > baseline 1898（110 new），全部来自并发会话在途的规范性文档；当时 Targets 命中 22 条：nop-code.md 19、source-anchors.md 3（INDEX/module-groups 0；nop-actuator.md 尚不存在）。判定 = 开工快照 vs 收工快照，Targets 命中集合不得增加；若开工为绿则收工必须为绿。禁止用 `--update` 改写共享基线（会吞掉他人的在途命中）。 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2654-wi12-docs-routing-closure.md --strict` | 收口时 exit 0（全部勾选 + Closure Evidence 已写入）。draft 阶段允许未勾选项作为 warning。 |

- **开工第一步（任何文档改动之前）**：重跑三条命令，把完整输出摘要（doc-links 计数；redundancy 的 findings/baseline/new hits 与 Targets 命中清单；plan-checklist 对本计划的报告）写入当日 `ai-dev/logs/`。后续判定只相对这份快照，不沿用本计划或其他计划的旧数字。
- **Targets 命中过滤**：`node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --strict 2>&1 | grep -E 'docs-for-ai/(03-modules/nop-code\.md|03-modules/nop-actuator\.md|INDEX\.md|01-repo-map/module-groups\.md|04-reference/source-anchors\.md)'`。开工/收工各存一份到 `_tmp/`，diff 为空即通过。
- **docs-for-ai 内容边界**：写入 docs-for-ai/ 的文本不得把 ai-dev/ 设计路径写成 markdown link 或 backtick（`check-doc-links` 对 docs-for-ai 源引用 ai-dev 报 BOUNDARY error，见 `ai-dev/tools/check-doc-links.mjs`:319-324）。用纯文本，如“完整契约见 AI 开发记录区的 nop-actuator 设计（docs-for-ai 边界规则不直链）”。
- **无代码验证**：本计划零代码变更，因此不绑定 `check` / `test` / `import-order` / `hollow-scan`；plan guide 允许纯文档计划从 Closure Gates 删除 `./mvnw compile` / `test` / checkstyle 条目。若执行中出现代码改动，立即停止并把计划退回 draft，不得静默扩 scope。
- `mission` / `work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-docs-closure

Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；executor-docs-closure 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更。共享工作树上同一文件可能被并发编辑：开工与收工各做一次 `git status --porcelain` 与目标文件 `git diff` 快照，新增 hunk 必须能逐条归因到本计划，收工后对照。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定，不把后续 Phase 的产出当作当前 Phase 的验证。

### Phase 1 - actuator owner doc 与路由

Status: completed
Targets: docs-for-ai/03-modules/nop-actuator.md（新建）、`docs-for-ai/INDEX.md`、`docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/00-required-reading-backend.md`

- Item Types: `Fix`、`Decision`、`Proof`

- [x] `Decision`：开工重采样。重读 `ai-dev/design/nop-actuator-design.md` 的门控（§四）、授权与安全（§五）、端点总览（§六）与相邻文档关系（§十五），并核对 `nop-dev-tools/nop-actuator` 的 `app-actuator.beans.xml` 与 `ActuatorConfigs.java`，确认已交付端点集合（8 个）与 owner doc 落点（docs-for-ai/03-modules/nop-actuator.md，WI0 裁定）。端点 id 清单与设计行号写入当日 log 作为本节基线；若与修订时不同，先改本计划再写文档。 （evidence: 端点 bean 8 = {capabilities, models, model, beans, config, graphqlSchema, graphqlOperations, vfs}；注册表 17 条，registry∩bean-backed = 8，registry-only 9；落点 docs-for-ai/03-modules/nop-actuator.md 确认；对拍输出 _tmp/2654-endpoint-parity.txt）
- [x] `Fix`：新建 docs-for-ai/03-modules/nop-actuator.md（中文，与 owner design 一致），作为 nop-actuator 的模块 owner doc。必须包含以下章节与事实： （evidence: 已新建 docs-for-ai/03-modules/nop-actuator.md；定位/门控/授权与安全/端点/调用/与其它内省面关系/参考七章齐全，篇首声明受众与阅读时机，链接 3 个内部文档，ai-dev 设计为纯文本）
  - **篇首**：声明受众（需要读取运行时模型/bean/配置/VFS 的后端开发与运维 AI/开发者）与阅读时机（启用或调用 actuator 端点、排查门控/授权/脱敏边界时），满足维护原则 6。
  - **模块定位与边界**：`nop-dev-tools` 下的库模块（jar），唯一业务表面是 `@BizModel("NopActuator")`；REST `/r/NopActuator__*` 与 `/graphql` 由既有基础设施提供；只读、不新增公开路径、不替代 `_dump`/DevDoc。
  - **启用与门控**：三层中 L1 是 classpath 事实（不是开关），L2 `nop.actuator.enabled` 与 L3 `nop.actuator.endpoint.<id>.enabled` 默认关闭；端点开关是装配期条件，改开关需重启；完整键表以 AI 开发记录区的 nop-actuator 设计 §4.5 为准（纯文本引用，不直链、不抄表）。
  - **授权与安全**：`admin`/`nop-admin` 角色 + `ActuatorAccessGuard.requireAdmin` 的 fail-closed 守卫（无用户上下文、无 `IActionAuthChecker`、角色不满足都拒绝），独立于 `nop.auth.enable-action-auth`；结构化脱敏、有界输出/分页/游标/限流；不提供明文密钥视图。
  - **端点**：8 个已交付端点各一行，id 用注册表 lowerCamelCase 名（capabilities/models/model/beans/config/graphqlSchema/graphqlOperations/vfs），只写用途、只读与管理限定性，不复制字段表；说明调用方先调 `capabilities` 发现当前开放了哪些端点。
  - **调用方式**：GraphQL `NopActuator__<id>` 与 REST `POST /r/NopActuator__<id>`；错误以 `nop.err.actuator.*` 表达（示例 2-3 个，完整错误表见设计 §4.8）。
  - **与其它内省面的关系**：与 `_dump`、DevDoc/DevTool、GraphQL 标准内省的分工；`nop.debug` 只是信息字段，不作门控。
  - **参考**：链接 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`、`docs-for-ai/02-core-guides/ioc-and-config.md`、`docs-for-ai/04-reference/source-anchors.md`；AI 开发记录区的 nop-actuator 设计以纯文本引用（docs-for-ai 边界规则不直链）。
  - 不写：WI/plan 编号、状态 token、日期、P0/P1/P2 交付状态叙述、逐端点字段表、17 行端点开关表。
- [x] `Fix`：`docs-for-ai/INDEX.md` 的快速路由表增加一行 actuator 路由（任务文案覆盖“启用/调用/门控/脱敏”，目标 03-modules/nop-actuator.md）；只加路由，不复制文档内容。 （evidence: 快速路由表已加 actuator 行，目标 03-modules/nop-actuator.md）
- [x] `Fix`：`docs-for-ai/01-repo-map/module-groups.md` 的 actuator 行（:31）补“使用文档见 03-modules/nop-actuator.md”；并按最小改动修正同一表中与新 owner doc 矛盾的“无 03-modules owner doc”表述（只改覆盖 `nop-dev-tools` 的那一处，不重排表格、不改其它行）。 （evidence: :31 已补使用文档链接；:32 已限定为其余模块无 owner doc；行长 316/408 < 500）
- [x] `Fix`：在 `docs-for-ai/00-required-reading-backend.md` 的「速查」表登记 03-modules/nop-actuator.md（场景：运行时内省端点的启用/调用/脱敏边界），使新文档不仅挂在全局 INDEX 上（维护原则 6）。 （evidence: 速查表已登记 03-modules/nop-actuator.md）
- [x] `Proof`：不复制第二份事实源。docs-for-ai/03-modules/nop-actuator.md 中 `nop.actuator.` 出现次数 ≤ 6（只含模块开关、端点键模式与必要的子能力说明）；无端点字段表、无 17 行开关表；完整契约以纯文本指向 AI 开发记录区的 owner design（不直链）。 （evidence: nop.actuator. 计数 = 2；无端点字段表、无 17 行开关表；owner design 引用为纯文本）
- [x] `Proof`：端点清单与交付一致。owner doc 端点表的 id 集合（注册表 lowerCamelCase 名）= `ActuatorEndpointRegistry` 中拥有 bean 的端点 id 集合 = {capabilities, models, model, beans, config, graphqlSchema, graphqlOperations, vfs}；bean 配置键由 `ActuatorConstants.endpointConfigKey` 派生为 kebab（`graphqlSchema` → `graphql-schema`、`graphqlOperations` → `graphql-operations`），对拍前必须归一化，不得用 camelCase 直接比 kebab 键。两侧排序清单与空 diff 记入 log；不得列出未交付端点。 （evidence: 两侧清单与空 diff 见 _tmp/2654-endpoint-parity.txt 与当日 log；kebab 归一化后配置键 diff 为空）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] docs-for-ai/03-modules/nop-actuator.md 存在，章节齐全（定位/门控/授权与安全/端点/调用/与其它内省面关系/参考），篇首声明受众与阅读时机，且链接 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`、以纯文本引用 AI 开发记录区的 owner design（不直链）。 （evidence: 见 Phase 1 Fix/Proof 条目）
- [x] 端点集合相等的对拍证据（两侧清单 + 空 diff）与 `nop.actuator.` 计数（≤ 6）已记入 log。 （evidence: 计数 2 ≤ 6；对拍证据已写入当日 log）
- [x] `docs-for-ai/INDEX.md` 有 actuator 路由；`docs-for-ai/01-repo-map/module-groups.md` actuator 行链接 owner doc，且同表无“nop-dev-tools 无 owner doc”的矛盾表述。 （evidence: INDEX actuator 行；module-groups :31/:32 已修正）
- [x] `docs-for-ai/00-required-reading-backend.md` 已登记 owner doc（purpose 入口，不只挂 INDEX）。 （evidence: 00-required-reading-backend 速查表行）
- [x] 新增的 docs-for-ai 文本中 ai-dev 设计引用均为纯文本（无 markdown link、无 backtick）；`check-doc-links` 无 BOUNDARY error。 （evidence: 纯文本引用；doc-links 0 BOUNDARY error）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0、0 errors。 （evidence: 收工复跑 exit 0，5155 files / 60351 refs / 0 errors / 0 warnings）
- [x] `doc-redundancy` 相对开工快照：四个 Target 的命中集合无新增。 （evidence: Targets 命中 22，文件集合 diff 为空）
- [x] `ai-dev/logs/` 对应日期条目已更新（含基线、对拍命令与结果）。 （evidence: 当日 log 条目已写入）

### Phase 2 - nop-code CLI 使用面

Status: completed
Targets: `docs-for-ai/03-modules/nop-code.md`、`docs-for-ai/INDEX.md`

- Item Types: `Fix`、`Decision`、`Proof`

- [x] `Decision`：开工核对 CLI 命令树与打包事实：`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeRootCommand.java`:10-11（5 个子命令注册）、:13-34（类与 4 个全局选项）、`.../SymbolCommand.java`:13-18（7 个 symbol 子命令）、`.../BootstrapOptions.java`:23-26（4 个全局选项名）、`.../NopCodeCliMain.java`:19-21（退出码常量）、`nop-code/nop-code-cli/pom.xml`:113、:118（`finalName=nop-code`、`Main-Class`）。实际清单写入 log；与修订时不同则先改本计划。 （evidence: 顶层 5 = index/export/graph/symbol/resource-deps；symbol 7 = find/get/outline/source/refs/type-hierarchy/call-hierarchy；全局选项 4 = --db/--data-dir/--artifact-root/--stacktrace；退出码 0/1/2；pom :113 finalName、:118 Main-Class；与修订时一致）
- [x] `Fix`：在 `docs-for-ai/03-modules/nop-code.md` 增加独立章节（例如 `## nop-code CLI（headless 进程入口）`），作为使用面摘要： （evidence: 新增 33 行章节，六类信息齐全，无表；resource-deps 标为写触发）
  - **定位**：headless 一次性进程入口、薄适配器；命令族 `index` / `export` / `graph` / `symbol` / `resource-deps`；`resource-deps` 是写触发，不是 `index` 的第五种模式。
  - **取得与运行**：`./mvnw -pl nop-code/nop-code-cli -am package` 产出 `nop-code/nop-code-cli/target/nop-code.jar`；`java -jar nop-code/nop-code-cli/target/nop-code.jar [global options] <command>`。
  - **全局选项摘要**：`--db` / `--data-dir` / `--artifact-root` / `--stacktrace`；缺省 H2 文件库（`~/.nop-code/db`）；不给完整取值表（取值域以 AI 开发记录区的 nop-code CLI 设计 §3.2 为准，纯文本引用不直链）。
  - **输出与退出码**：成功命令的 stdout 恰好一个载荷文档 + 换行；`--help`/`--version` 例外，向 stdout 输出文本（CLI design §3.4）；stderr 只放诊断；`0` 成功 / `1` 执行失败 / `2` 用法或输入错误（`130` 是 SIGINT 的系统行为）。
  - **与索引/导出的关系**：`index` 四模式恰好一种；`export` 原样复用 `ICodeIndexExporter`；完整命令、选项与载荷表以 AI 开发记录区的 nop-code CLI 设计 §3.3/§3.4 为准（纯文本引用，不直链）。
  - **最小示例**：一个代码块，包含 index → export → symbol find（命令名必须来自真实注册）。
  - 不写：完整命令表、每个选项的取值域、逐命令载荷字段表、WI/plan 编号、状态 token。
- [x] `Fix`：`docs-for-ai/INDEX.md` 增加 CLI 路由行“运行 nop-code CLI（headless 索引/导出/图/符号/资源依赖）” → `03-modules/nop-code.md`；既有 nop-code 模块行保持不动，不新增第二份 CLI 文档。 （evidence: 已加 CLI 路由行；既有 nop-code 模块行未改写）
- [x] `Proof`：`docs-for-ai/01-repo-map/module-groups.md`:23 已列 `nop-code-cli`，本计划不重复登记；no-change 理由记入 log。 （evidence: module-groups.md:23 已列 nop-code-cli，未重复登记）
- [x] `Proof`：CLI 章节中的命令名与选项名全部可在源码检索到（`index`、`export`、`graph`、`symbol`、`resource-deps`、`--db`、`--data-dir`、`--artifact-root`、`--stacktrace`），无发明命令。 （evidence: 5 个命令、7 个 symbol 子命令、4 个全局选项均可在源码检索到；无发明命令）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] CLI 章节存在，包含定位/运行/全局选项/输出与退出码/与索引导出关系/owner 引用六类信息，且 ≤ 60 行、至多一个 ≤ 5 行的表（不复制设计 §3.3 的命令表）。 （evidence: 33 行 ≤ 60；表 0 个；六类信息齐全）
- [x] CLI 章节对 ai-dev 设计的引用为纯文本（无 markdown link、无 backtick）；`node ai-dev/tools/check-doc-links.mjs --strict` 无 BOUNDARY error。 （evidence: 纯文本引用；doc-links 0 BOUNDARY error）
- [x] 命令名核对：章节命令族集合 = {index, export, graph, symbol, resource-deps}，symbol 子命令集合 = {find, get, outline, source, refs, type-hierarchy, call-hierarchy}；与源码声明一致（两侧清单与空 diff 记入 log）。 （evidence: 两侧清单一致，diff 为空）
- [x] `resource-deps` 在章节中明确标注为写触发，且未被称为 `index` 的第五种模式。 （evidence: 章节明写“写触发，不是 index 的第五种模式”）
- [x] `docs-for-ai/INDEX.md` 的 CLI 路由行成立，且既有 nop-code 模块行未被改写。 （evidence: INDEX 新行成立；既有模块行未动）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0、0 errors。 （evidence: 收工复跑 exit 0，5155 files / 60351 refs / 0 errors / 0 warnings）
- [x] `doc-redundancy` 相对开工快照：两个 Target 的命中集合无新增。 （evidence: Targets 命中 22，diff 为空）
- [x] `ai-dev/logs/` 对应日期条目已更新。 （evidence: 当日 log 条目已写入）

### Phase 3 - 锚点、边界 no-change 与收口

Status: completed
Targets: `docs-for-ai/04-reference/source-anchors.md`、`ai-dev/logs/`、本计划文件

- Item Types: `Fix`、`Decision`、`Proof`

- [x] `Fix`：`docs-for-ai/04-reference/source-anchors.md` 新增 `NOPCLI-001` 行：锚 `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeCliMain.java`（:18 入口类、:34 main、:19-21 退出码）、`.../NopCodeRootCommand.java`（:10-11 子命令注册、:13-34 全局选项）、`.../NopCodeCliExceptionHandler.java`（:10 执行异常映射）、`.../BootstrapOptions.java`（:23-26 选项名）。说明写“进程契约锚点；完整契约见 CLI design”，不复制命令表。 （evidence: 已新增 NOPCLI-001；4 个路径存在；:18/:19-21/:34、:10-11/:13-34、:10、:23-26 已核对）
- [x] `Fix`：`docs-for-ai/04-reference/source-anchors.md` 新增 `ACTUATOR-001` 行：锚 `nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/security/ActuatorAccessGuard.java`（:22 类、:26 requireAdmin）、`.../ActuatorConfigs.java`（:22 起模块开关与上限）、`.../ActuatorEndpointRegistry.java`（:30 注册表）、`nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`（:12-82 装配与端点条件）。说明写“完整契约见 actuator design 与 docs-for-ai/03-modules/nop-actuator.md”。 （evidence: 已新增 ACTUATOR-001；4 个路径存在；:22/:26、:22、:30、:12-82 已核对）
- [x] `Proof`：`DBG-014`（`_dump` 清单生成器）已存在且有效（`docs-for-ai/04-reference/source-anchors.md`:95）；`docs-for-ai/02-core-guides/debugging-and-diagnostics.md`:74-100 使用面已完整；两者记 no-change，不新增重复锚点。 （evidence: source-anchors.md:95 原文保留；debugging-and-diagnostics.md:74-100 未改）
- [x] `Decision`：边界说明 no-change。`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:16 已声明分析内核边界、:132 已声明 deep-analysis owner 且规定不直接修改该 roadmap；`git diff -- ai-dev/backlog/deep-analysis-roadmap.md` 必须为空。裁定写入 log。 （evidence: roadmap:16/:132；git diff -- ai-dev/backlog/deep-analysis-roadmap.md 为空）
- [x] `Proof`：锚点完整性。新增 ID 唯一：现有 ID 多重集只增加两个单例；既有重复 `CODEINDEX-RT-003` 不属于本计划，不得顺手改名。新增行引用的每个路径逐条 `test -f` 存在。 （evidence: ID multiset distinct 398→400、occurrences 409→411，仅两个单例；既有重复未动；8 条路径 test -f 全部存在）
- [x] `Proof`：收工门（pre-audit）。`doc-links` exit 0；`doc-redundancy` 相对开工快照无新增 Target 命中。`plan-checklist --strict` 属 Closure Gates，由独立 auditor 在 Closure Evidence 写入后运行，本 Phase 不重复。 （evidence: doc-links exit 0；Targets 命中 22 无新增；plan-checklist 属 Closure Gate 未复跑）
- [x] `Proof`：零代码变更（相对快照）。开工/收工各存 `git status --porcelain`；收工快照相对开工快照不得新增代码/测试/pom/生成物条目（并发会话的既有条目保持原样、可归因，不要求工作树整体干净）；新增条目 ⊆ Targets。 （evidence: 开工 149 → 收工 153 条；本计划新增 Target 条目 = 6 个 docs 文件 + 当日 log（plan 本就 untracked）；并发新增 7 条（nop-ai / nop-kernel / nop-report）可归因于其它会话与 HEAD 8a8fa8c3ec→3237187a71（10 个基线条目被并发提交）；本计划零代码/测试/pom/生成物）
- [x] `Decision`：record-note 评估（是否需要 `ai-dev/bugs/` bug note 或 `ai-dev/lessons/` lesson），结论（含否定）写入当日 log。 （evidence: bug note 与 lesson 均不需要；结论已写入当日 log）
- [x] `Proof`：把计划与证据交独立 closure audit；executor 不修改 `Plan Status` 为 `completed`，不勾 roadmap。 （evidence: 独立 auditor audit-wi12-plan 已接单并完成审计；executor 未改 `Plan Status`、未勾 roadmap，WI12 checkbox 仍为 `[ ]`）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `NOPCLI-001`、`ACTUATOR-001` 两行存在，引用路径全部存在，ID 唯一；`DBG-014` 原文保留。 （evidence: 两行存在，8 条路径存在，ID 唯一；DBG-014 原文保留）
- [x] 边界 no-change 有 `git diff -- ai-dev/backlog/deep-analysis-roadmap.md` 为空的证据与 log 记录；deep-analysis-roadmap 未被修改。 （evidence: diff 为空；deep-analysis-roadmap 未修改）
- [x] 两条 pre-audit 命令（`doc-links`、`doc-redundancy`）结果符合 Verify Commands 表；报告落 `_tmp/` 且未提交。`plan-checklist` 不是本 Phase 的 exit criterion：它是 Closure Gate，由独立 auditor 在 Closure Evidence 写入后运行。 （evidence: doc-links exit 0；Targets 无新增；报告在 _tmp/ 未提交）
- [x] 零代码变更快照对照通过（相对开工快照无新增代码/测试/pom 条目；新增仅 Targets）。 （evidence: 本计划新增仅纯文档 Target 与 log；并发新增条目非本计划）
- [x] record-note 评估结论已记录。 （evidence: 结论见当日 log）
- [x] 独立 closure audit 已收到计划与证据；executor 未把 `Plan Status` 改为 `completed`。 （evidence: audit-wi12-plan 已完成独立审计，closure 证据见本文件 `## Closure`）

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。
>
> 纯文档计划：不涉及代码变更，构建验证条目（`./mvnw compile` / `test` / checkstyle）按 plan guide 删除，不需要执行。

- [x] Roadmap 的五项文档要求全部从 partial/missing 收口到 present：nop-code.md CLI 使用面、03-modules/nop-actuator.md、INDEX 路由、source-anchors CLI/actuator 锚点、module-groups 登记；且无第二份事实源。
- [x] `_dump` manifest 文档面与 `DBG-014` 已核对并记 no-change（原本 present）。
- [x] 边界说明只在 `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` 维护，`ai-dev/backlog/deep-analysis-roadmap.md` 零修改。
- [x] 所有新增内容不含 WI/plan 编号、状态 token、时间演化标记；冗余相对检查无新增 Target 命中。
- [x] `doc-links`：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `doc-redundancy`：相对开工快照无新增 Target 命中（若开工为绿则收工为绿）。
- [x] `plan-checklist`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2654-wi12-docs-routing-closure.md --strict` exit 0。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect、contract drift 或 owner-doc drift。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审）。
- [x] **Anti-Hollow Check**：本计划无代码，接线/端到端验证不适用；但文档不得是空壳章节——每个事实有 file:line 或 owner 引用来源，端点/命令清单与 live 模块一致。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

无。本计划不预留 deferred 项；执行中若出现，必须先按 guide 裁定分类（watch-only residual / optimization candidate / out-of-scope improvement）并写清 `Why Not Blocking Closure`，不得在 execution list 里留着不勾选。

## Non-Blocking Follow-ups

- `docs-for-ai/04-reference/source-anchors.md` 的既有 `CODEINDEX-RT-003` 重复 ID，以及 `docs-for-ai/03-modules/nop-code.md` 的存量 WI 引用（起草时贡献 19 条冗余新命中）属于其他 owner 的在途治理；本计划只保证不新增，不清理。
- actuator P1/P2 端点若后续交付，由对应 WI 更新 owner doc 与锚点；本计划不预写未交付端点。
- 若并发会话在 `docs-for-ai/INDEX.md` 或 `docs-for-ai/01-repo-map/module-groups.md` 同时编辑，按 coordinator note 的快照对照归因；无法归因时停下回报，不覆盖他人内容。

## Closure

Status Note: Closed after an independent cold-start audit re-verified every Exit Criterion and Closure Gate against the live repo. The six Target documents are present and agree with the delivered nop-code CLI and nop-actuator module; NOPCLI-001 / ACTUATOR-001 are valid singletons; the two no-change items are untouched; doc-links is exit 0, doc-redundancy shows no new Target hit versus the opening snapshot (the global red is pre-existing), and plan-checklist --strict is exit 0 with this evidence written. No in-scope live defect, contract drift or owner-doc drift is deferred.
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-wi12-plan (independent cold-start auditor; distinct from draft-wi12-plan, review-wi12-plan and executor-docs-closure)
- Audit Session: 7069c27e-d183-4a7f-bc3a-aaa8ec1fe2e2 (subagent of lead; started 2026-12-20T21:39+08:00; no context shared with the drafter, reviewer or executor)
- Evidence:
  - Verify doc-links: PASS - `node ai-dev/tools/check-doc-links.mjs --strict` exit 0 at audit time (5155 files, 60357 references, 0 errors, 0 warnings; no BOUNDARY error for ai-dev references under docs-for-ai).
  - Verify doc-redundancy: PASS on the plan-owned criterion - exit 1 with findings 2008 > baseline 1898 (110 new), identical to the opening snapshot; Target hits are 22 at opening and 22 now (nop-code.md 19, source-anchors.md 3, INDEX 0, module-groups 0, nop-actuator.md 0), the same entries with only line numbers shifted by the insertions. `ai-dev/tools/doc-redundancy-baseline.json` is unmodified, so `--update` was not run. The global red predates the plan.
  - Verify plan-checklist: PASS - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2654-wi12-docs-routing-closure.md --strict` exit 0 after this section was written (Plan Status completed, zero unchecked items, Closure fields present).
  - Phase 1 Exit Criteria 1-8: PASS - nop-actuator.md exists with the seven required sections, an audience/reading-timing header, links debugging-and-diagnostics and references the ai-dev owner design as plain text; `nop.actuator.` count is 2 (limit 6); `_tmp/2654-endpoint-parity.txt` records the 8 bean-backed endpoints of the 17-entry registry with an empty normalized kebab-key diff; INDEX has the actuator row; module-groups :31 links the owner doc and :32 no longer contradicts it; 00-required-reading-backend registers the doc; doc-links exit 0; the Target hit set is unchanged; the daily log entry exists.
  - Phase 2 Exit Criteria 1-8: PASS - the CLI section is 32 lines with no table and covers positioning, obtain/run, the 4 global options, stdout/stderr and exit codes 0/1/2, the index/export relation and a valid minimal example; commands were verified against NopCodeRootCommand (5 top-level), SymbolCommand (7 subcommands), BootstrapOptions (:23-26) and NopCodeCliMain (:19-21); resource-deps is labelled a write trigger, not an index mode; the INDEX CLI row was added while the existing nop-code row is unchanged; doc-links exit 0; the Target hit set is unchanged; the log is updated.
  - Phase 3 Exit Criteria 1-5: PASS - NOPCLI-001 and ACTUATOR-001 exist as singletons, all 8 referenced paths exist and the cited lines match (NopCodeCliMain :18/:19-21/:34, NopCodeRootCommand :10-11/:13-34, NopCodeCliExceptionHandler :10, BootstrapOptions :23-26; ActuatorAccessGuard :22/:26, ActuatorConfigs :22, ActuatorEndpointRegistry :30, app-actuator.beans.xml :12-82); DBG-014 is byte-preserved at source-anchors.md:95; `git diff -- ai-dev/backlog/deep-analysis-roadmap.md` is empty; doc-links exit 0 and Target hits are unchanged; the worktree diff between the opening and closing snapshots adds only the Target documents and the log (concurrent commits and entries are attributable to other sessions); the record-note decision (no bug note, no lesson) is in the log.
  - Closure Gate 1 (five roadmap doc items present): PASS - nop-code.md CLI section, 03-modules/nop-actuator.md, INDEX rows, NOPCLI-001/ACTUATOR-001 and module-groups registration all exist; no second fact source (no contract tables copied, owner designs referenced as plain text).
  - Closure Gate 2 (_dump manifest face and DBG-014 no-change): PASS - debugging-and-diagnostics.md:74-100 and source-anchors.md:95 are unmodified.
  - Closure Gate 3 (boundary statement only in this roadmap): PASS - nop-analysis-capabilities-roadmap.md:16/:132 are unchanged; deep-analysis-roadmap.md has no diff.
  - Closure Gate 4 (no WI/plan/status/time markers in new content; no new Target redundancy): PASS - a grep over the actuator doc and the CLI section finds none; the Target hit set is unchanged.
  - Closure Gate 5 (doc-links exit 0): PASS, see above.
  - Closure Gate 6 (doc-redundancy no new Target hit; green if opening was green): PASS - the opening was not globally green, and the Target set is unchanged.
  - Closure Gate 7 (plan-checklist exit 0): PASS, see above.
  - Closure Gate 8 (no silently deferred in-scope live defect, contract drift or owner-doc drift): PASS - the follow-ups are pre-existing other-owner items and not-yet-delivered actuator P1/P2 endpoints owned by their design; nothing in scope is deferred.
  - Closure Gate 9 (independent closure audit with evidence): PASS - this section, by audit-wi12-plan, which did not draft, review or execute the plan.
  - Closure Gate 10 (Anti-Hollow): PASS - there is no code; every section of both owner docs carries facts backed by file:line or by the owner design, and the endpoint/command lists match the live module (8 of 17 bean-backed; 5 top-level + 7 symbol + 4 global CLI entries).
  - Closure Gate 11 (daily log consistent): PASS at handoff - ai-dev/logs/2026/12-20.md records the baseline, phases, verification and the pending audit; the audit result itself lives here per plan guide rule #27. The log's 151-entry and 6-concurrent-entry counts were sampled before the last concurrent commit; the plan's 153-entry evidence matches the final snapshot. Neither is plan-owned work.
  - Ownership: PASS - `git status --porcelain` shows this plan's changes only on the Target paths (5 modified docs, the new nop-actuator.md, the daily log, this untracked plan); no concurrent-session entry was reverted or cleaned.
  - Recorded deviations: (a) the doc-redundancy global red is pre-existing and unchanged; (b) HEAD moved 8a8fa8c3ec to 3237187a71 during execution by a concurrent session, so the zero-code snapshot was compared content-wise and every new entry is attributed; (c) the audit-handoff boxes were correctly left unchecked by the executor and are completed by this audit.
  - Residual risks (non-blocking): the actuator relations bullets name the not-yet-delivered dumpManifest/dump endpoints without a "not delivered" qualifier (no contract is pre-written and the endpoint table lists only the 8 delivered ids); NOPCLI-001's "NopCodeRootCommand :13-34 global options" range is loose (the options are :17-31); the daily log's worktree counts are inherently racy. Concurrent sessions continue to modify the shared worktree.
