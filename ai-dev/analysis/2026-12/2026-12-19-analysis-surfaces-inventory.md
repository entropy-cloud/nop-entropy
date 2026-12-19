# 分析表面盘点与裁定登记（WI0）

> Status: resolved
> Date: 2026-12-19
> Scope: DevDoc/DevTool/DevStat 门控；`_dump` 覆盖与触发；VFS 差量层 getter；nop-code 导出面；资源依赖索引生产入口
> Conclusion: 五类表面已逐条按源码核对：DevDoc/DevTool 由 `nop.debug` 门控、DevStat 默认开启；`_dump` 由多处独立写入点拼成，GraphQL schema dump 的门控与 owner 文档不一致；VFS 全局差量层清单无公开 getter；nop-code 导出已有 13 集合与 split manifest，但契约分散且与设计漂移；资源依赖索引全量构建无生产入口、增量重建已接入增量索引。裁定索引已回写 roadmap 的 WI0 行。

## Context

WI0 是分析能力表面 roadmap 的基线与裁定项：在 CLI 与 actuator 动工前，先回答“平台现在到底有什么内省/导出面、缺什么、每条证据在哪”。本记录只登记可复核事实；裁定以 `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` 的 WI0 行为索引，契约以两份 owner design 为准：`ai-dev/design/nop-code/nop-code-cli-design.md`、`ai-dev/design/nop-actuator-design.md`。

## 核对方法

- 只读源码核对，不修改任何源文件；分支 master，HEAD `80f22bde5c`（2026-12-19 10:06 +0800）。
- 被引用的源码文件在核对时均无未提交改动；工作树里他人的无关变更未被触碰或修改。
- 证据格式为 `path`:line：路径反引号内是被 `check-doc-links` 校验的真实文件，行号在反引号外。
- “缺失”类结论用全仓 main 源检索证明（检索词与命中面逐条写在 claim 内），不凭记忆。
- 行号只对当前 revision 有效；后续改动会让行号漂移。

## 1. DevDoc / DevTool / DevStat 门控（11 条）

- **S1-01 已存在**：DevDoc 只在 `nop.debug=true` 时装配。`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml`:137-141 的 `ioc:condition` 为 `if-property name="nop.debug"`；`if-property` 的 `enableIfMissing` 缺省 false，见 `nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/model/_gen/_BeanIfPropertyCondition.java`:31，所以“未配置”即关闭。
- **S1-02 已存在**：DevTool 与 DevDoc 同门控。`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml`:143-147。
- **S1-03 已存在**：DevStat 由 `nop.biz.stat.enabled` 门控且默认开启。`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml`:149-153 使用 `enableIfMissing="true"`。全仓 main 源检索该键只命中此 beans 条件（另有 `_dump` 产物与文档/审计记录）；没有对应的 `IConfigReference` 定义。
- **S1-04 已存在**：`nop.debug` 缺省 false。`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConfigs.java`:40-41；读取点 `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/config/AppConfig.java`:73-75。
- **S1-05 已存在**：DevDoc（`@BizModel("DevDoc")`，`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java`:55）有 7 个内省入口（6 个 `@BizQuery` + 1 个 `@BizLoader`）：`graphql` :61-67；`globalFunctions` :69-85；`globalVars` :99-120；`methods`（`@BizLoader`）:122-147；`beans` :213-219；`configVars` :221-241；`dependsSet` :243-251。
- **S1-06 已存在**：DevDoc 的全部内省入口都声明 admin 角色。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java`:62、:70、:100、:124、:215、:223、:245 的 `@Auth(roles = "admin")`。
- **S1-07 部分**：DevDoc 的配置脱敏只按名称后缀判断。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java`:233、:236 调用 `StringHelper.maskSecretVar`；规则见 `nop-kernel/nop-commons/src/main/java/io/nop/commons/util/StringHelper.java`:4528-4533（只匹配 `endsWith("secret")` / `endsWith("password")`）与 :4534-4539。没有值形态规则、没有结构化 JSON/XML 脱敏。
- **S1-08 缺失**：DevDoc/DevStat 输出没有分页、字节上限或字段选择。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java`:216-219 直接返回整份合并 bean XML，:224-241 返回全部配置引用；`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevStatBizModel.java`:35-39、:44-48、:53-57 返回完整统计列表。方法签名中没有 `limit`/`cursor` 参数。
- **S1-09 已存在**：DevTool 只有两个破坏性 mutation，不是只读内省面。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevToolBizModel.java`:32-40（`clearComponentCache`）、:42-47（`refreshVirtualFileSystem`）；两者均 admin（:33、:43）。
- **S1-10 已存在**：DevStat 有 3 个统计查询 + 1 个清空 mutation，全部 admin。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevStatBizModel.java`:25-30（`clearStats`）、:32-39（`jdbcSqlStats`）、:41-48（`rpcServerStats`）、:50-57（`rpcClientStats`）；授权行 :26、:33、:42、:51。
- **S1-11 已存在（姿态事实）**：平台 action 鉴权缺省关闭，且 checker 缺席时 `@Auth` 默认 fail-open。`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConfigs.java`:87-88（`nop.auth.enable-action-auth` 默认 false）、:95-96（`nop.auth.require-auth-checker` 默认 false）；`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLActionAuthChecker.java`:120-129（`checker == null` 且非严格模式时返回 true）。

## 2. `_dump` 覆盖与触发（12 条）

- **S2-01 已存在**：`dump:` 命名空间根目录 = 项目工作目录下 `_dump/{appName}`，或 `nop.core.resource.store.dump-root-dir` 指定的目录。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DumpNamespaceHandler.java`:34-48；配置项 `nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java`:150-152（默认空串）；命名空间常量 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceConstants.java`:42。
- **S2-02 已存在**：通用 XDSL 合并结果在 `nop.debug` 下写入 `dump:`。`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/DslNodeLoader.java`:108-114。
- **S2-03 已存在**：ORM 合并模型在 `nop.debug` 下写入。`nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/loader/OrmModelLoader.java`:69-75。
- **S2-04 已存在**：JSON 模型合并结果在 `nop.debug` 下写入。`nop-kernel/nop-core/src/main/java/io/nop/core/lang/json/impl/DefaultJsonTool.java`:157-166。
- **S2-05 已存在**：i18n 合并结果在 `nop.debug` 下写入。`nop-kernel/nop-core/src/main/java/io/nop/core/i18n/I18nMessagesLoader.java`:81-88。
- **S2-06 已存在**：IoC 合并 bean XML 在 `nop.debug` 下写入。`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/AppBeanContainerLoader.java`:152-162。
- **S2-07 已存在**：site-map 菜单树与 permission-roles 在 `nop.debug` 下写入。`nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/sitemap/SiteMapProviderImpl.java`:121-127；debug 启动时还会主动触发一次加载，:78-82。
- **S2-08 漂移**：GraphQL schema dump 不由 `nop.debug` 门控，而由 `nop.graphql.dump-schema-enabled` 门控。`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectManager.java`:149-156（`delayInit` 无条件调用 `dumpGraphQLSchema()`）、:158-166（先判配置）；配置定义 `nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/GraphQLConfigs.java`:59-61（默认 false）。owner 文档把它归因于 `nop.debug`：`docs-for-ai/04-reference/source-anchors.md`:86（DBG-005）、`docs-for-ai/02-core-guides/debugging-and-diagnostics.md`:29 与 :101-103。
- **S2-09 已存在**：还有其它独立 dump 写入点。注册模型 `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/initialize/RegisterModelDiscovery.java`:80-87；动态代码内存 store `nop-dyn/nop-dyn-service/src/main/java/io/nop/dyn/service/codegen/InMemoryCodeCache.java`:423-426；报表 xpt 模板 `nop-report/nop-report-core/src/main/java/io/nop/report/core/util/ExcelReportHelper.java`:102-114。写点本身不都带门控：后者内部无判断，调用方分别用 `nop.debug`（`nop-report/nop-report-core/src/main/java/io/nop/report/core/imp/ExcelTemplateToXptModelTransformer.java`:87-88）或 workbook 的 `isEnableDump()`（`nop-report/nop-report-core/src/main/java/io/nop/report/core/build/ExcelToXptModelTransformer.java`:95-101）。
- **S2-10 缺失**：没有 `_dump` 清单/索引生成器。全仓 main 源 `getDumpPath` 的写入点（S2-02 至 S2-09 所列）没有任何一处生成 manifest 或文件索引；`dump:` 命名空间只映射到 `FileResource` 树（S2-01）。因此无法从产物自身回答“`_dump` 里有什么、每个文件来自哪一层”。
- **S2-11 部分**：`_dump` 是磁盘快照，不是结构化查询面。DevDoc 的 7 个内省入口（S1-05）不含 dump 读取；读取只能走 `dump:` 命名空间路径；内容为 XML/文本（含 LOC 来源注释）而不是统一 JSON 契约。
- **S2-12 已存在**：`dump:` 目录本身不是只读隔离区。`ResourceStoreHelper.dumpStore` 直接向 `dump:` 资源写文件（`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/ResourceStoreHelper.java`:31-45），说明 `_dump` 只是普通可写命名空间，不是审计/不可变证据源。

## 3. VFS 差量层 getter 缺口（8 条）

- **S3-01 已存在**：`DeltaResourceStore` 内部持有层列表并提供公开 getter。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java`:53（`private List<String> deltaLayerIds`）、:70-72（`public List<String> getDeltaLayerIds()`，直接返回字段，不做不可变快照）、:74-76（setter）。
- **S3-02 缺失**：`IDeltaResourceStore` 没有 `getDeltaLayerIds`。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/IDeltaResourceStore.java`:18 只声明 `extends IResourceStore`；全仓该方法在 store 实现中只出现在 `DeltaResourceStore`（`VfsConfig` 另有同名的配置 getter，见 S3-05）。
- **S3-03 缺失**：`IVirtualFileSystem` 没有 `getDeltaLayerIds`。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java`:20-45（接口声明与 default 方法）。
- **S3-04 缺失**：`DefaultVirtualFileSystem` 把 delta store 保持为 private volatile 字段，类外不可见。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java`:41；装配 :82-91；读路径经它转发 :177。
- **S3-05 已存在**：层 id 的真实来源是 `VfsConfig.deltaLayerIds`。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/VfsConfig.java`:52-58；构建时注入 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStoreBuilder.java`:64-78；空配置且存在 `/_delta/default` 时自动启用 `default` 层，:72-76。
- **S3-06 已存在（逐路径能力）**：`ResourceHelper.getDeltaLayerId` 只对 `/_delta/` 路径有效。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java`:421-427；`isDeltaPath` :358。
- **S3-07 已存在**：存在第二个 `IVirtualFileSystem` 实现，加 default getter 时必须处理“不支持”的 null 语义。`nop-dev-tools/nop-idea-plugin/src/main/java/io/nop/idea/plugin/resource/ProjectVirtualFileSystem.java`:31。
- **S3-08 缺失**：当前没有任何全局层清单的公开消费方。全仓没有对 `DeltaResourceStore.getDeltaLayerIds()` 的调用；层列表只在 store 内部（S3-01）与 builder（S3-05）使用。actuator 的 `deltaOverrides` 是设计中的首个消费者，见 `ai-dev/design/nop-actuator-design.md` 的 §9.1 与第十章。

## 4. nop-code 导出表面（9 条）

- **S4-01 已存在**：导出接口定义 `FORMAT_VERSION = 1` 与 `exportIndex`。`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ICodeIndexExporter.java`:10-15（常量 :13，方法 :15）；接口 javadoc 仍写“12 个实体集合”，:7。
- **S4-02 已存在**：实现注册 13 个集合（含 `resourceDependencies`）。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:64-67；格式名 :62。
- **S4-03 已存在**：单 JSON 根只含 `format`/`formatVersion`/`indexId` + 集合。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:158-168；:163 注释明确 `exportedAt` 不入导出体。
- **S4-04 已存在**：split 模式写 manifest + 每集合 NDJSON。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:170-196（manifest 字段 :173-177、:195-196；NDJSON :179-187）；单 JSON 上限 :69-70、:131-135。
- **S4-05 漂移**：设计仍写 12 集合与根字段 `projectRoot`/`exportedAt`/`stats`。`ai-dev/design/nop-code/index-export-design.md`:13（“12 个集合”）、:44（stats）、:57-58（根字段）、:66（split manifest 含 stats）。实现见 S4-02 至 S4-04。
- **S4-06 已存在**：exporter 以 IoC bean 注册。`nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`:61-62（`ioc:default="true"`）。
- **S4-07 已存在**：生产调用链为 BizModel → 服务 → exporter。`nop-code/nop-code-service/src/main/java/io/nop/code/service/entity/NopCodeIndexBizModel.java`:344-350；`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java`:127；`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java`:2403-2407；exporter 实现 `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:95-142。
- **S4-08 已存在（另一导出面）**：图导出独立于整索引导出。`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java`:122；`nop-code/nop-code-service/src/main/java/io/nop/code/service/entity/NopCodeIndexBizModel.java`:336-341；`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeGraphService.java`:515-527；格式定义 `nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/GraphExporter.java`:28。
- **S4-09 缺失**：没有 headless/CLI 消费面。`nop-code/pom.xml`:22-36 登记 15 个子模块（nop-code-core、flow、各语言模块、codegen、dao、meta、service、web、app、api），没有 nop-code-cli；导出选项只由调用方通过 `nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportOptions.java`:8-18 提供。

## 5. 资源依赖索引的生产入口（8 条）

- **S5-01 已存在**：接口定义全量与增量两个方法。`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/IResourceDependencyIndexService.java`:10-28（全量 `indexResourceDependencies` :19；增量 `rebuildEdgesForChangedPaths` :27）。
- **S5-02 已存在**：实现 `ResourceDependencyIndexService`。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ResourceDependencyIndexService.java`:62（类）、:137（全量）、:146（增量）。
- **S5-03 缺失**：全量构建没有生产调用点。全仓 Java main 源只有接口声明与实现；全部调用在 `src/test`：`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestResourceDependencyIndex.java`:92、:170、:185、:205、:231；`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestModelAdapterSymbols.java`:59、:103；`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestOrmRefLineage.java`:66；`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestFluxViewEdges.java`:65；`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestResourceGraphQueries.java`:104；`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestXlibRefEdges.java`:56。没有 BizModel action、CLI 子命令或启动钩子调用它。
- **S5-04 已存在**：增量重建已接入增量索引。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java`:169（注入）；:1383-1398（增量分支；:1394 调用；:1387 null 守卫；:1396 缺失时告警）。
- **S5-05 已存在**：实体与 CRUD 查询面。`nop-code/nop-code-dao/src/main/java/io/nop/code/dao/entity/NopResourceDependency.java`:8；`nop-code/nop-code-service/src/main/java/io/nop/code/service/entity/NopResourceDependencyBizModel.java`:10-11（`@BizModel("NopResourceDependency")` + `CrudBizModel`）。
- **S5-06 已存在**：图查询面。`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NopCodeResourceGraphBizModel.java`:29-30（`@BizModel("NopCodeResourceGraph")`）；`getResourceDeps` :41-49；`getReverseResourceDeps` :52-60；`getDeltaOverrides` :63-74。
- **S5-07 已存在（输出面，不是构建入口）**：资源依赖边可经导出集合 `resourceDependencies` 离开系统。`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:241-243（集合清单 :64-67）。
- **S5-08 已存在（边界）**：分析内核 owner 是 `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`；本 roadmap 只承担生产入口接线（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` 的 WI11）。当前没有 CLI 入口（S4-09、S5-03）。

## 与 roadmap Current Baseline 对账

| roadmap 行 | 盘点结论 |
|---|---|
| L66 运行时内省 | 一致。补充：DevStat 缺省开启（S1-03），不是 opt-in。 |
| L67 nop-code CLI | 一致。nop-code 下无 CLI 模块（S4-09）。 |
| L68 nop-code 导出 | 一致。补充：接口 javadoc 也仍写 12 集合（S4-01），漂移不只在设计文档。 |
| L69 资源依赖索引 | 一致。全量无生产入口（S5-03），增量已接线（S5-04）。 |
| L70 差量层可见性 | 一致。store 有内部列表，接口无 getter（S3-01 至 S3-04）。 |
| L71 GraphQL schema dump | 一致。代码门控是 `nop.graphql.dump-schema-enabled`，DBG-005 归因 `nop.debug`（S2-08）。 |

## 裁定索引（已回写 roadmap WI0 行）

- CLI 进程契约 → `ai-dev/design/nop-code/nop-code-cli-design.md`。
- actuator 门控/授权/脱敏/边界 → `ai-dev/design/nop-actuator-design.md`。
- 差量层 getter 保留为 actuator 依赖 → `ai-dev/design/nop-actuator-design.md` 第十章（WI7 不因 WI0 取消）。
- actuator owner doc 落点 → docs-for-ai/03-modules/nop-actuator.md。
- `_dump` manifest owner design 落点 → WI8（ai-dev/design/nop-debug/dump-manifest-design.md）。

## Open Questions

- [ ] `nop.biz.stat.enabled` 目前只有 IoC 条件（S1-03），没有 `IConfigReference` 定义；是否登记为正式配置键由后续 owner 决定，不阻塞 WI0。
- [ ] GraphQL schema dump 的 canonical 门控（`nop.debug` vs `nop.graphql.dump-schema-enabled`）留给 WI9 裁定（S2-08）。

## References

- `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`
- `ai-dev/design/nop-code/nop-code-cli-design.md`
- `ai-dev/design/nop-actuator-design.md`
- `ai-dev/design/nop-code/index-export-design.md`
- `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`
- `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`
- `docs-for-ai/04-reference/source-anchors.md`
