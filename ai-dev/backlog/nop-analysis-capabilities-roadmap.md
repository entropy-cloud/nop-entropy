# Nop 分析能力表面 Roadmap（运行时内省、nop-code CLI 与导出契约）

> 位置：按仓库 roadmap 惯例存放于 ai-dev/backlog/。
> 最后更新：2026-12-19
> 状态：草案（尚无执行计划）
> 设计依据：`ai-dev/design/nop-code/nop-code-cli-design.md`、`ai-dev/design/nop-actuator-design.md`（修订中；范围稳定：opt-in 内省模块）。
> 书写约定：未来交付物路径用普通文本书写、不加反引号；已存在的文档路径用反引号，持续受 check-doc-links 保护。

## Purpose

让 nop 平台的结构与运行期状态对 AI 分析系统标准可达，并交付 headless nop-code CLI：以同一批机器可读字段名覆盖代码索引、运行时模型/bean/配置/VFS 与差量层；索引统计仅指 nop-code-cli 的 `index --stats`（actuator 的 stats 端点为 P1，不在本 roadmap）。内省面可选、默认关闭、按端点开放、仅管理员、只读、有界、可脱敏。

**范围硬边界**（改动须先改本节）：

- **表面范围**：本 roadmap 覆盖分析能力的表面与运行时可达性——nop-code CLI 进程入口、nop-actuator 内省面、`_dump` 快照的清单与门控一致性、VFS 差量层公开 getter、导出契约与文档路由。
- **分析内核边界**：代码图分析本体（资源依赖索引的内容抽取、边类型、图模型、跨层查询语义、图工作台）归 `ai-dev/backlog/deep-analysis-roadmap.md`，owner design 为 `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`；本 roadmap 只承担其生产入口的接线（WI11）与边界说明，不重复其工作项、不改索引实现。
- **各契约的 owner design 是权威**：CLI 命令面与入口契约 → nop-code-cli-design；运行时内省 → nop-actuator-design；导出格式 → index-export-design；资源依赖图与查询语义 → deep-nop-analysis-design；`_dump` 清单 → WI8 的 owner design。本文件只编排交付顺序与状态，不复制设计内容。
- **actuator 姿态**：只读、opt-in、admin-only、fail-closed；不替代 `_dump`/DevDoc，不新增公开路径，不提供明文密钥视图。
- **CLI 姿态**：nop-code-cli 是 `nop-code-service` 的薄适配器，不解析源码、不建图、不改写导出结果；不扩展 nop-cli-core 与 nop-ib。
- **不动无关工作树**：每个 WI 只改自己声明的文件；不提交、不重排、不清理他人未提交变更。

不含实现细节。每个 WI 由其执行计划承载（`ai-dev/plans/00-plan-authoring-and-execution-guide.md`）。

## Work Item Status

> 唯一动态状态块。勾选 = 独立 closure audit 通过（完成判定见 Cross-Cutting）；`todo` = 无计划，`planned` = 已有通过 draft review 的执行计划。WI 编号全文件递增不重排；deps 是唯一并行屏障。每个 WI 以独立 plan 承载。里程碑只是分组。

### M0 — 基线与裁定

- [x] WI0 分析表面盘点与裁定登记：逐项核对已存在/缺失的内省与导出面（DevDoc/DevTool/DevStat 门控、`_dump` 覆盖与触发、VFS 差量层 getter 缺口、nop-code 导出与资源依赖索引的生产入口），每条带 file:line 证据；把本 roadmap 的设计裁定固定为对设计文档的引用索引（CLI 进程契约 → nop-code-cli-design；actuator 门控/授权/脱敏/边界 → nop-actuator-design；差量层 getter 是否保留为 actuator 依赖；actuator owner doc 落点；`_dump` manifest owner design 落点），不复制设计内容（Deliverable: 盘点记录（落 ai-dev/analysis/）+ 裁定索引（回写本 WI）；deps: 无；Item Type: Decision + Proof）。盘点记录：`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`。裁定索引（只引用不复制）：CLI 进程契约 → `ai-dev/design/nop-code/nop-code-cli-design.md`；actuator 门控/授权/脱敏/边界 → `ai-dev/design/nop-actuator-design.md`；差量层 getter 保留为 actuator 依赖（`ai-dev/design/nop-actuator-design.md` 第十章）；actuator owner doc 落点 → docs-for-ai/03-modules/nop-actuator.md；`_dump` manifest owner design 落点 → WI8（ai-dev/design/nop-debug/dump-manifest-design.md）

### M1 — nop-code-cli（headless 进程入口）

- [x] WI1 nop-code-cli 模块骨架与进程契约：按已接受设计新建 nop-code-cli 子模块（nop-code 父 pom 的 modules 登记、`NopApplication` bootstrap、全局选项与数据源解析、stdout/stderr 路由、退出码映射、H2 文件库缺省、VFS 隔离），不扩展 nop-cli-core/nop-ib（Deliverable: 模块 + 单元测试；deps: WI0；Item Type: Feature）
- [x] WI2 index/export 命令面与 JSON 载荷契约：index 四模式（project/list/stats/delete）与 export（stdout/split/out、集合选择、force）按设计输出单一载荷文档；导出原样复用 `ICodeIndexExporter`，不重写集合清单或序列化；split 的 manifest/NDJSON 由既有 exporter 产出（Deliverable: 命令实现 + E2E 导出测试；deps: WI1；Item Type: Feature）
- [ ] WI3 graph/symbol 命令面：graph（json/graphml/mermaid、community-view、out/force）与 symbol 子命令（find/get/outline/source/refs/type-hierarchy/call-hierarchy）复用 `GraphExporter` 与 `ICodeIndexService` 查询方法，不启动 GraphQL 引擎（Deliverable: 命令实现 + 测试；deps: WI1；Item Type: Feature）
- [ ] WI4 shaded jar 交付与进程级测试：maven-shade 单 jar（入口类、`_vfs/**` 保留、`META-INF/services` 合并、重复 `_vfs` 打包检查）+ 单元测试 + 进程级冒烟（shaded jar 的 version/help 与一次 index+export 往返）；导出格式契约的断言归 WI10（Deliverable: 可运行 jar + 测试；deps: WI2 + WI3；Item Type: Feature + Proof）

### M2 — nop-actuator P0（opt-in 内省面）

- [x] WI5 nop-actuator 模块骨架与安全基座：按设计新建 nop-actuator 库模块（`nop-dev-tools/pom.xml` 的 modules 登记、`nop-bom/pom.xml` 依赖管理条目、模块元数据、bean 装配、L1/L2/L3 三层门控、admin fail-closed 守卫、结构化脱敏、输出预算/分页/游标/限流、错误码、公共信封与共享类型），全部端点开关默认关闭，不新增公开路径（Deliverable: 模块 + 基座测试；deps: WI0；Item Type: Feature）
- [x] WI6 P0 端点（8 个）：capabilities/models/model/beans/config/graphqlSchema/graphqlOperations/vfs 按设计契约交付，含空数据、越界/非法参数、脱敏、预算与分页用例；capabilities 的 vfs.deltaLayerIdsSupported/deltaLayerCount 由 WI7 的 getter 提供；断言只读面无 mutation 且不在 publicPaths。M2 标题在 M3 之前只是主题分组，本 WI 实际等待 WI7（Deliverable: 8 个端点 + 测试；deps: WI5 + WI7；Item Type: Feature）

### M3 — 差量层公开 getter

- [x] WI7 差量层公开 getter（nop-core）：`IVirtualFileSystem`/`IDeltaResourceStore` 增加加性只读 default `getDeltaLayerIds()`，`DefaultVirtualFileSystem` 委托、`DeltaResourceStore` 规范化快照；契约测试覆盖顺序、空列表、null 语义、不可变与 refresh 后可见性；若 actuator 设计修订删除该依赖，本 WI 随 WI0 裁定取消，并同步把 WI6 的 capabilities 差量层字段按设计降级（Deliverable: getter 契约 + 测试；deps: WI0；Item Type: Feature）

### M4 — `_dump` 完整性与一致性

- [ ] WI8 `_dump` 清单（manifest）与 owner design：本 WI 先落 owner design（落 ai-dev/design/nop-debug/dump-manifest-design.md，新子系统目录，落地时在 `ai-dev/design/README.md` 注册；不复用 actuator 设计——其 dumpManifest 只是 `dump:` 的只读消费者，不拥有生成契约），定义清单字段、写入时机与 debug 门控的关系；再实现清单生成 + 测试。清单 = 已 dump 文件列表 + 对应源 VFS 路径 + 层归属；层归属不得由逻辑路径直接推断（`getDeltaLayerId` 只对 /_delta/ 路径有效），具体解析机制由该 owner design 定义。不改变 dump 触发条件与 debug 门控（Deliverable: owner design + manifest 生成 + 测试；deps: WI0；Item Type: Feature + Proof）
- [ ] WI9 GraphQL schema dump 门控一致性：现状代码以 `nop.graphql.dump-schema-enabled` 门控（`BizObjectManager.dumpGraphQLSchema`），owner 文档把该 dump 归因于 `nop.debug`；先裁定 canonical 门控，再同步代码或文档（含 `docs-for-ai/04-reference/source-anchors.md` DBG-005 与 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`），加回归测试防再次漂移（Deliverable: 裁定 + 修复 + 文档同步；deps: WI0；Item Type: Fix）

### M5 — nop-code 导出契约硬化

- [x] WI10 导出契约钉死（owner doc + 版本兼容测试）：以 `ai-dev/design/nop-code/index-export-design.md` 为 owner doc，钉死单 JSON 根、split manifest 与每集合 NDJSON 行格式的 `FORMAT_VERSION` 兼容责任；对账当前实现与设计的漂移（实现为 13 个集合含 resourceDependencies，设计仍写 12 个；设计列出的 exportedAt/projectRoot/stats 根字段实现未输出）；升级规则（加字段兼容、删改语义升版本）由契约测试覆盖。CLI 侧只验证“原样输出”，进程/打包级测试归 WI4（Deliverable: owner doc 更新 + 契约测试；deps: WI0；Item Type: Proof）
- [x] WI11 资源依赖索引的生产入口（CLI 子命令）：先修订 `ai-dev/design/nop-code/nop-code-cli-design.md` 的全部受影响章节（§一.2 能力来源、§3.3 命令契约表新增独立子命令、§3.4 输出/退出码、§3.5 复用边界、§3.7 测试契约、§3.8 非目标），明确新子命令调用 `IResourceDependencyIndexService`（不是 index 的第五种模式，不违反“四模式恰好一种”规则），设计修订经独立审查落地后才实现；命令是写触发（构建并持久化 `NopResourceDependency` 边），非只读查询；底层索引内容、边类型与图/查询语义不变（owner `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`，与其 roadmap 协调）（Deliverable: CLI 设计修订（全部受影响章节）+ 子命令实现 + 测试；deps: WI0 + WI2；Item Type: Feature）

### M6 — 文档与路由收口

- [ ] WI12 文档与路由收口：更新 `docs-for-ai/03-modules/nop-code.md`（CLI 使用面）、新增或扩展 actuator owner doc（落 03-modules 或 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`，由 WI0 裁定）、`docs-for-ai/INDEX.md` 路由、`docs-for-ai/04-reference/source-anchors.md` 锚点、`docs-for-ai/01-repo-map/module-groups.md` 的 nop-code-cli/nop-actuator 登记；边界说明只在本文件维护，不修改 deep-analysis-roadmap（其 owner 另行协调）（Deliverable: 文档 + 路由更新；deps: WI4 + WI6 + WI8 + WI9 + WI10 + WI11（传递覆盖 WI1–WI11；完成或显式延期裁定）；Item Type: Proof）

## Current Baseline（2026-12-19 起草时核对；WI0 以正式盘点记录收口）

| 区域 | 已有 | 主要缺口 |
|---|---|---|
| 运行时内省 | DevDoc/DevTool（`nop.debug` 门控）、DevStat（`nop.biz.stat.enabled`）、`_dump` 调试快照 | 无统一机器可读契约；无端点级最小暴露；无差量层清单；无边界/脱敏契约 |
| nop-code CLI | 无 | 无 headless 进程入口、无 JSON 契约/退出码、无 shaded jar |
| nop-code 导出 | `ICodeIndexExporter` + `CodeIndexExporter`（13 个集合、FORMAT_VERSION=1、split manifest/NDJSON） | 契约分散（版本常量在接口、集合清单在实现、manifest 结构只在实现）；设计与实现漂移（12 vs 13 集合；根字段 exportedAt/projectRoot/stats 未输出）；无 CLI 消费面 |
| 资源依赖索引 | `IResourceDependencyIndexService` + `NopResourceDependency` 实体与查询面；增量重建已接入增量索引 | 全量构建无生产入口（仅测试调用） |
| 差量层可见性 | `DeltaResourceStore` 内部已有层列表 | `IVirtualFileSystem`/`IDeltaResourceStore` 无公开 getter |
| GraphQL schema dump | 代码按 `nop.graphql.dump-schema-enabled` 门控 | owner 文档（DBG-005）归因 `nop.debug`，契约漂移 |

## Framework / Platform Reuse

| 能力 | 提供方 | 约束 |
| --- | --- | --- |
| 代码索引/导出/符号查询 | nop-code-service（`ICodeIndexService`、`ICodeIndexExporter`、`GraphExporter`） | CLI 只编排，不重写集合清单/序列化 |
| 运行时模型/bean/配置/VFS/统计 | `ResourceComponentManager`、`IBeanContainerImplementor`、`IConfigProvider`、`IVirtualFileSystem`、`GlobalStatManager` | actuator 只做选择、限界、脱敏、结构化；不重建平台 API |
| GraphQL 表面 | nop-graphql-core + nop-biz | 端点走既有 BizModel/GraphQL 机制，不自建 HTTP 栈 |
| 差量合并与层解析 | `DeltaResourceStore` + `ResourceHelper` | getter 只暴露既有层列表，不反射内部字段 |
| 命令行 | picocli | 不新建参数框架 |
| 进程启动 | nop-boot `NopApplication` + nop-ioc | 不引入 Quarkus/服务器模式 |
| 测试 | nop-autotest + `docs-for-ai/02-core-guides/testing.md` | BizModel 测试必须经 GraphQL 引擎 |
| 图算法/分析 | nop-graph + deep-analysis-roadmap | 本 roadmap 不新增分析算法 |

## Dependency Graph

```mermaid
flowchart TD
    WI0[WI0 盘点与裁定] --> WI1[WI1 CLI 骨架]
    WI1 --> WI2[WI2 index/export]
    WI1 --> WI3[WI3 graph/symbol]
    WI2 --> WI4[WI4 shaded jar + 测试]
    WI3 --> WI4
    WI0 --> WI5[WI5 actuator 基座]
    WI5 --> WI6[WI6 P0 端点]
    WI7[WI7 差量层 getter] --> WI6
    WI0 --> WI7
    WI0 --> WI8[WI8 dump manifest]
    WI0 --> WI9[WI9 schema dump 门控]
    WI0 --> WI10[WI10 导出契约]
    WI2 --> WI11[WI11 资源依赖入口]
    WI0 --> WI11
    WI4 --> WI12
    WI6 --> WI12
    WI8 --> WI12
    WI9 --> WI12
    WI10 --> WI12
    WI11 --> WI12
```

## Cross-Cutting（每个 WI 的完成判定）

1. **验证门**：每个 WI 的实际构建/测试命令从其设计文档或 `docs-for-ai/00-start-here/project-context.md` 取得并真实运行；未运行不得报告通过。
2. **契约门**：命令树/JSON 契约/退出码/端点契约只在设计文档维护；本文件不复制第二份契约表。
3. **安全门**：actuator 全部端点 admin-only、fail-closed、只读、默认关闭、不在公开路径；脱敏覆盖名称与值形态，序列化结果不得出现原始密钥。
4. **边界门**：不新增代码分析语言、边类型、图算法或查询语义；需要分析能力时回到 deep-analysis-roadmap。
5. **确定性门**：同一 indexId 两次导出字节级一致；导出体与 manifest 不含时间戳。
6. **文档门**：touch `docs-for-ai/` 或 `ai-dev/` 的 WI 必须同步 owner 文档并跑 `node ai-dev/tools/check-doc-links.mjs --strict`；本文件相关引用必须 0 error。
7. **closure 判定**：独立 closure audit（不同 task_id，不得自审）通过后才勾选 Work Item Status，并同步承载 plan 与当日 `ai-dev/logs/`。
8. **设计修订门**：actuator 设计修订期间，M2/M3 的 WI 开工前必须重读最新设计；修订结论若改变 P0 集合或 getter 依赖，先改本文件再动工。
9. **工作树纪律**：只改 WI 声明文件；不提交、不清理无关未提交变更。
10. **单一状态面**：状态只住 `## Work Item Status` 的 checkbox；里程碑只是分组。

## Rules

- 状态只在 Work Item Status 的 checkbox 通道维护，不设第二状态面；WI 编号全文件递增不重排。
- deps 是唯一并行屏障；无相互依赖的 WI 按 deps 并行，不人为串行。里程碑顺序不是依赖顺序（如 WI6 依赖 WI7）。
- 本文件是状态索引与粗粒度分解，不是执行计划：不写实现步骤，deliverable 只述范围。
- 每个 WI 由独立 plan 承载（`ai-dev/plans/00-plan-authoring-and-execution-guide.md`）；roadmap 就绪不等于 plan 就绪。WI 粒度以单 plan 可承载为准：计划阶段若超过 phase 上限，按设计接缝拆分并回写本文件，不把一个 WI 拆成多个 plan。
- 各契约的 owner design 是唯一事实源（列表见 Purpose）；AGENTS.md 的 SSOT 规则适用：引用不复制，状态不进规范性章节。
- deep-analysis-roadmap 是代码图分析能力的 owner；本 roadmap 出现分析能力需求时先改 Purpose 边界再动工，且不直接修改该 roadmap。
- 新模块登记一律经 `docs-for-ai/01-repo-map/module-groups.md`，不在本文件或代码里另立模块表。
- WI11 的入口形态已固定为 CLI 子命令；改形态须先改本文件与对应 owner design。
- actuator 设计修订完成前，M2/M3 的 WI 开工前必须重读最新设计；修订结论若改变 P0 集合或 getter 依赖，先改本文件。
