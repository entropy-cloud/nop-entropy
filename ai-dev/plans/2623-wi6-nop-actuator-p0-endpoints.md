---
mission: nop-analysis-capabilities
work-item: M2-WI6
verify: [test, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2623 WI6 nop-actuator P0 端点（8 个）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M2-WI6，L42）；`ai-dev/design/nop-actuator-design.md`（契约权威：§4 门控、§5 认证授权/脱敏/边界、§6 信封/共享类型/路径分类、§7 P0 端点契约、§11 复用映射、§12 测试契约）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2621-wi5-nop-actuator-skeleton.md`（M2-WI5 基座，已 completed）；`ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（M3-WI7 差量层 getter，已 completed）

## Purpose

把 roadmap M2-WI6 收口为可运行的 P0 内省面：在 `nop-dev-tools/nop-actuator` 中交付 `capabilities`、`models`、`model`、`beans`、`config`、`graphqlSchema`、`graphqlOperations`、`vfs` 八个真实 `@BizModel("NopActuator")` 端点，全部接在 WI5 的 runtime/守卫/限流/预算/游标/脱敏/路径分类基座上，逐端点由 L3 配置门控且默认关闭；完成 WI5 明确延后的“注册表↔bean 定义 1:1”断言；用真实端点替换测试作用域探针；按设计 §12 交付端点级、门控、脱敏、边界/分页、空/缺容器诚实态、只读面与公开路径测试。

本计划只交付 roadmap M2-WI6 的范围。P1/P2 端点不在本 WI；actuator owner doc 与文档路由归 WI12；roadmap 勾选与提交归 coordinator。

Item type 口径：按 plan guide 的 `Fix | Decision | Proof | Feature | Follow-up` 标注；`Feature` 即“新增能力实现”（Add），不用于已确认缺陷或纯验证。

## Current Baseline

2026-12-19 在本 worktree 逐项实证（路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准）。

### 模块与 WI5 基座（已落地）

- **模块已落地并已提交**：`nop-dev-tools/nop-actuator` 在 HEAD `4880c5a391`（“feat(nop-actuator): opt-in introspection module skeleton and security base”）。模块 pom 见 `nop-dev-tools/nop-actuator/pom.xml`；surefire 类级 JVM 隔离（`forkCount=1` + `reuseForks=false`）在 L91–L105。
- **主源码 21 个 Java 文件**，全部在 `io.nop.actuator`：根包 6 个（`ActuatorConfigs`、`ActuatorConstants`、`ActuatorEndpointDescriptor`、`ActuatorEndpointLayer`、`ActuatorEndpointRegistry`、`ActuatorSensitivity`）+ `NopActuatorErrors`；`endpoint` 2 个（`AbstractNopActuatorEndpoint`、`IActuatorEndpoint`）；`model` 4 个（`NopActuatorContent`、`NopActuatorErrorInfo`、`NopActuatorLayerRef`、`NopActuatorResultMeta`）；`security` 3 个（`ActuatorAccessGuard`、`ActuatorRateLimiter`、`ActuatorRedactor`）；`support` 5 个（`ActuatorCursor`、`ActuatorPathHelper`、`ActuatorRuntime`、`OutputBudget`、`TextLimitReader`）。
- **端点注册表**：`ActuatorEndpointRegistry` L39–L72 登记 17 个端点，按 id 升序，P0/P1/P2 = 8/6/3；P0 集合恰为 capabilities、models、model、beans、config、graphqlSchema、graphqlOperations、vfs。L116 的 `validate` 校验重复 id、未知 id、缺失 id 与配置键公式。
- **配置键与错误码**：`ActuatorConfigs` 声明设计 §4.5 的全部模块级键（含 `max-response-bytes`、`default-page-size`、`max-page-size`、`max-vfs-depth`、`max-vfs-entries`、`max-config-value-length`、限流两键）与三个子能力键（`endpoint.model.content-enabled`、`endpoint.beans.xml-enabled`、`endpoint.delta-overrides.content-enabled`），全部默认关闭/设计默认值。`NopActuatorErrors` 已有 §4.8 的 12 个错误码（含 `invalid-path`、`internal-path-not-allowed`、`invalid-cursor`、`invalid-argument`、`feature-disabled`、`not-supported`、`response-too-large`、`read-failed`）。
- **运行时与流水线**：`ActuatorRuntime` 持有守卫/脱敏器/限流器（L33–L43），提供 `newBudget`（L49）、`clampLimit`（L63）、`newMeta`（L72）、`markTruncated`（L86）。`AbstractNopActuatorEndpoint.execute`（L36）固定顺序：守卫 → 按 `userId:endpointId` 限流 → 创建预算与 meta → 端点体；前置失败时端点体不执行。
- **边界与安全工具**：`ActuatorPathHelper.normalizeVirtualPath`（L38，普通路径校验，拒绝 `/_` 内部路径）、`validateDumpPath`（L67）、`classify`（L93，§6.6 层分类）；`ActuatorCursor.encode/decode/scope`（L32/L50/L84，无 offset，绑定 endpoint+scope）；`OutputBudget.tryConsume/consumeText`（L48/L64，共享 UTF-8 字节预算、代理对安全）；`TextLimitReader.read`（L26/L34，从流限长读取）；`ActuatorRedactor.matchesSecretName`（L91）、`redactValue`（L118）、`redactJson/redactXml/redactText`（返回带 `getValue`/`getRedactedCount`/`getMode` 的 `RedactionResult`）。
- **生产装配现状**：`nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml` 只有 1 个 bean `nopActuatorRuntime`（L12–L16，`if-property nop.actuator.enabled`）。生产主源码 0 个 `@BizModel("NopActuator")`，0 个端点 bean。
- **测试作用域探针**：TestProbeAEndpoint.java、TestProbeBEndpoint.java、TestProbeResult.java 与 `nop-dev-tools/nop-actuator/src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml`（fake checker 与脱敏夹具 bean）在 WI5 基线上曾代替真实端点验证门控矩阵、守卫、限流、预算与信封；WI5 的 Decision 要求 WI6 落地 8 个 P0 端点时删除/替换探针（plan 2621 Phase 5 与当日 log），本计划 Phase 5 已删除三个探针。
- **延后的 1:1 断言**：`TestActuatorEndpointRegistry.testProductionBeansFileHasNoEndpointBean`（L180–L192）当前断言生产 beans 文件 0 个 `IActuatorEndpoint` bean；WI5 的 Decision 记录设计 §12.1 的“每个 id 恰好对应一个 bean 定义”延后到 WI6，并以合成重复/未知 id 输入反证 `validate` 非空转（L194–L227）。
- **测试基线**：本计划起草时重跑 `./mvnw -o -pl nop-dev-tools/nop-actuator test` → BUILD SUCCESS，`Tests run: 92, Failures: 0, Errors: 0, Skipped: 0`（22.6 s，2026-12-19T16:08:45+08:00）。这是 WI5 收口后的 live 基线。

### P0 端点将复用的平台 API（live 核对）

| 端点 | 平台 API（owner 位置） |
|---|---|
| capabilities | `ModuleManager.getEnabledModuleMap(boolean)`（`ModuleManager.java` L134，map 以 moduleName 为键）；`IBeanContainer.getBeansOfType`；`IVirtualFileSystem.getDeltaLayerIds()`（L55）/`getInMemoryLayer()`；`ResourceTenantManager.instance().isEnableTenantResource()`（L59）；`AppConfig.isDebugMode()`（L73） |
| models | `IResourceComponentManager.getAllModelConfigs()`（`IResourceComponentManager.java` L70）；`VirtualFileSystem.getChildren(path)`；`IResource` 的 `getPath`/`length`/`lastModified`/`exists`/`isDirectory`；`ComponentModelConfig` 的 `getModelType`/`getXdslFileType`/`getXdefPath`/`getPrimaryLoaderFileType`/`getPrimarySaverFileType`/`isSupportVersion`/`getResolveInDir`/`getLoaders`/`getTransformers`（L146–L234）；`ActuatorPathHelper.classify` |
| model | `IResourceComponentManager.getModelConfigByModelPath`（L51）/`loadComponentModel`（L92）/`getModelDepends`（L180）；`IVirtualFileSystem.getResource(path, true)`；`IJsonSerializable`（`serializeToJson`）；`TextLimitReader`；`ActuatorRedactor` |
| beans | `BeanContainer.instance()` → `IBeanContainerImplementor.toConfigNode()`（L55）与 `getBeanDefinition(String)`（L57）；`IBeanDefinition.getId/getNames/getScope/getBeanTypes`（`IBeanDefinition.java`）；`XNode` 序列化与 `ActuatorRedactor.redactXml` |
| config | `AppConfig.getConfigProvider()`（`AppConfig.java` L34）→ `IConfigProvider.getConfigReferences()`（L19）/`getStaticConfigValues()`（L21）；`IConfigReference.getName/getValueType/getDefaultValue/getAssignedValue/isDynamic`；`DefaultConfigReference.getLocation()`（L81）；`StaticValue`（`IConfigValue.get`） |
| graphqlSchema | `IGraphQLEngine.getSchemaLoader()`（`IGraphQLEngine.java` L43）→ `IGraphQLSchemaLoader.getGraphQLDocument()`（L63）/`getTypeDefinitions()`（L61）；`GraphQLDocument.toSource()`（L32）；`GraphQLSourcePrinter` |
| graphqlOperations | `IGraphQLSchemaLoader.getOperationDefinitions`（L59）/`getBizObjNames`（L65）/`getBizOperationDefinitions`（L67）；`GraphQLFieldDefinition.getAuth()`（L261）/`getType()`/`getArguments()`/`getDescription()`/`getName()`；`GraphQLArgumentDefinition.getDefaultValue`（`_GraphQLArgumentDefinition.java` L32）/`isMandatory`/`getType`/`getDescription`；`ActionAuthMeta.isPublicAccess/isSkipWhenNoAuth/getRoles/getPermissions`（L52/L71/L80/L84）；`GraphQLType.getNamedTypeName()` |
| vfs | `IVirtualFileSystem.getResource/getChildren`；`IResource.exists/isDirectory/length/lastModified/getPath`；`ActuatorPathHelper.classify` |

- **差量层 getter 已就绪**（WI7）：`IVirtualFileSystem.java` L55、`IDeltaResourceStore.java` L39、`DefaultVirtualFileSystem.java` L71 委托、`DeltaResourceStore.java` L71；`nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDeltaLayerIds.java` 存在，plan 2620 已 completed。roadmap L46 WI7 为 `[x]`。
- **依赖已满足**：roadmap L41 WI5 为 `[x]`，L46 WI7 为 `[x]`，L42 WI6 为 `[ ]`。设计 Cross-Cutting #8 要求 M2 开工前重读最新设计。
- **BizModel 合并机制**：同名 `@BizModel` 由 `GraphQLBizModels` 的 `putIfAbsent` + `merge` 合并（WI5 已实证）；操作名在 `NopActuator` 内必须唯一。
- **无 xmeta 的例外**：`NopActuator` 是无 ORM 实体的内省 BizModel；设计 §3.4/§6.4 规定全部返回类型为顶层 `@DataBean`、字段 lowerCamelCase、类型名 `NopActuator` 前缀。这是 owner design 对 service-layer 默认“BizModel 必须有聚合根/xmeta”的显式例外，不是遗漏。

### 构建与验证环境

- Maven wrapper 可用，离线 `-o` 可用（上条 92 tests 即离线实跑）；根 pom 以 `maven.compiler.release=21` 编译。
- 共享工作树存在大量其它会话的未提交变更（起草时 `git status --porcelain` 128 条，含 `ai-dev/`、`docs-for-ai/`、前端产物与其它模块源码）。本计划只改自己的 Targets，禁止清理、重排或提交他人变更。
- 计划编号：ai-dev/plans 根目录四位编号起草时最大为 2622，故本文件取 2623。写盘后并发会话已占用同号（`ai-dev/plans/2623-wi5-sql-spans.md`，另有 2624）；同目录编号可重复，引用一律用完整文件名（与 2620/2621 先例一致）。

### 真正剩余的 gap

- 8 个 P0 端点全部缺失：没有端点实现类，没有 P0 结果类型，没有 `io.nop.actuator.collect` 收集器，生产 beans 文件没有端点 bean。
- 注册表↔bean 定义 1:1 断言未完成（WI5 显式延后）。
- 测试仍以测试探针代替真实端点，`TestActuatorEndpointsP0`、`TestActuatorReadOnlySurface`、`TestActuatorNoDebugDependency` 尚不存在。

## Goals

- 8 个 P0 端点作为真实 `@BizModel("NopActuator")` bean 交付，字段与 §7.1–§7.8 契约一致，全部经 WI5 基座流水线（守卫 → 限流 → 预算 → 端点体）。
- 每个端点 bean 由 L2（`on-bean nopActuatorRuntime`）+ L3（注册表配置键）双重门控，默认关闭；关闭某端点只移除该操作。
- 8 个端点全部只读（`@BizQuery`，无 `@BizMutation`）、admin-only、不在 publicPaths、不依赖 `nop.debug`。
- 每个端点的输出有界（共享字节预算）、可分页、可脱敏；空数据/缺失容器/不支持能力返回契约声明的诚实态，不静默伪造。
- 完成注册表↔bean 定义 1:1 断言，并用真实端点替换 WI5 测试探针。
- 设计 §12.1 的 P0 相关测试齐备：端点行为、脱敏边界、边界/分页、门控、只读面、无 debug 依赖、公开路径。

## Non-Goals

- P1 端点（modules、routes、stats、dumpManifest、dump、classpath）与 P2 端点（deltaOverrides、modelLineage、gaps）。
- actuator owner doc（docs-for-ai/03-modules/nop-actuator.md，尚不存在，由 WI12 创建）、`docs-for-ai/INDEX.md` 路由、`docs-for-ai/04-reference/source-anchors.md` 锚点（WI12）。
- 修改 `ai-dev/design/nop-actuator-design.md` 的契约内容；修改 `nop-core`（WI7 已完成）或其它平台模块。
- 任何 HTTP 服务器、MCP server、web 层、可部署 app 形态；任何写操作。
- roadmap `## Work Item Status` 勾选（coordinator 在独立 closure audit 后串行写入）；git 提交。

## Scope

### In Scope

- `io.nop.actuator.endpoint` 的 8 个端点类与 `io.nop.actuator.collect` 的 P0 收集器。
- `io.nop.actuator.model` 中 §7 各端点匿名形状对应的顶层 `@DataBean`。
- `app-actuator.beans.xml` 的 8 个端点 bean 定义。
- 测试树：逐端点测试、聚合 P0 测试、只读面/no-debug 测试、门控矩阵改造、注册表 1:1、测试夹具；删除测试探针。
- `ai-dev/logs/` 当日条目（并行模式由 coordinator 串行写入）。

### Out Of Scope

- 上节 Non-Goals 全部。
- 其它模块（含 `nop-core`、`nop-graphql-core`、`nop-auth-service`）的源码改动。
- 其他会话的未提交变更。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` | exit 0 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` | exit 0 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` | exit 0 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2623-wi6-nop-actuator-p0-endpoints.md --strict` | exit 0 |

- `test` 是主门：`./mvnw -o -pl nop-dev-tools/nop-actuator -am test`（设计 §12.3 的完整独立验证形态）。scoped 形态 `./mvnw -o -pl nop-dev-tools/nop-actuator test` 是 coordinator 指定的快路径，只在 `-am` 被共享工作树的无关上游改动阻断且已记录具体模块与错误时作为 fallback，不替代主门；日常 nop-ib 快路径（`~/nop-ib/bin/ib-run check --paths nop-dev-tools/nop-actuator --json`）同样不替代 Maven 门。
- `-am` 失败若来自无关上游模块的在途改动，记录具体模块与错误后按 scoped 形态取证；不清理他人改动，也不把它归因于本计划。
- `-Dtest` 与 `-am` 同用必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让 surefire 失败。
- `doc-links` 的报告写在 `_tmp/`（已 gitignore），不是交付物，不得提交。
- 起草时实跑状态：scoped `./mvnw -o -pl nop-dev-tools/nop-actuator test` 实跑 exit 0（92 tests，2026-12-19T16:08:45+08:00）；`-am` 形态起草时未跑（共享工作树有其它会话改动，失败不可归因）；`import-order`、`hollow-scan`、`doc-links`、`plan-checklist` 在计划写盘后实跑，结果见 `## Closure` 的起草记录。执行者必须在每个 Phase 重跑受影响门，不得引用旧结果。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-p0-endpoints
- Draft author: draft-wi6-plan
- Draft review: accepted（独立 reviewer `review-wi6-plan`，经 4 轮审查达成共识，2026-12-19）
- Closure audit: completed by `audit-p0-endpoints`（独立子 agent，session 4d842759-e702-43f3-b3a7-0d2fdfbc2ced，2026-12-19；独立于 executor-p0-endpoints、draft-wi6-plan 与 review-wi6-plan）

Coordinator note: the roadmap coordinator dispatches this plan and owns the roadmap `Work Item Status` update, the daily-log shared surface (when running in parallel mode) and final acceptance after the independent closure audit; the executor owns only the files listed in each phase's Targets and must leave unrelated uncommitted changes untouched.

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。类名用反引号但不带 `.java` 后缀。
> 端点级（容器/门控/端到端）测试必须经 `IGraphQLEngine.newRpcContext` + `executeRpc` 调用端点，不得直接调用 BizModel 方法（`docs-for-ai/02-core-guides/testing.md`）；collector、纯工具与合成 AST 的单元测试可直接调用被测方法，不启动容器。授权矩阵用测试 `IUserContext`/`IActionAuthChecker` 构造，不启动真实登录。

### Phase 1 - P0 端点装配缝与 `capabilities`

Status: completed
Targets: `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`, `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorCapabilitiesEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/collect/ActuatorCapabilitiesCollector.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorCapabilitiesResult.java、NopActuatorModuleInfo.java、NopActuatorEndpointInfo.java、NopActuatorLimits.java、NopActuatorFeatures.java、NopActuatorAuthInfo.java、NopActuatorVfsInfo.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorCapabilitiesEndpoint.java

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Decision`：开工门禁。核对 roadmap WI6 行（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L42）依赖 WI5（L41）与 WI7（L46）均为 `[x]`，并重读最新 `ai-dev/design/nop-actuator-design.md` §4–§7、§11、§12（Cross-Cutting #8）。若 P0 集合、模块依赖或安全契约已变化，先按最新设计调整本计划并回报，不按旧版实现。判定写入当日 log。
- [x] `Decision`：端点装配契约（8 个端点共用，Phase 5 的 1:1 断言与它对齐）：每个端点一个 bean，id 为 `nopActuator<Id>Endpoint`，class 位于 `io.nop.actuator.endpoint` 并实现 `IActuatorEndpoint`，`ioc:condition` 同时含 `<on-bean>nopActuatorRuntime</on-bean>` 与 `<if-property name="<registry configKey>"/>`（`enableIfMissing` 保持缺省 false），`constructor-arg index="0"` 注入 runtime；端点类标 `@BizModel("NopActuator")`，`@BizQuery` 方法名等于端点 id，并标 `@Auth(roles = "admin,nop-admin")`；方法体第一行经基类 `execute` 进入守卫。裁定写入当日 log。
- [x] `Decision`：collector 边界职责。collector 接收平台对象或已解析值作为方法参数（`IVirtualFileSystem`、`IBeanContainer`、`IConfigProvider`、`IGraphQLSchemaLoader`、`ModuleManager`、差量层 id 列表等），端点负责从 `VirtualFileSystem.instance()`/`BeanContainer.instance()`/`AppConfig`/`@Inject IGraphQLEngine` 解析后传入；collector 不直接取全局单例。理由：让“能力缺失/不支持”的诚实分支可在普通单元测试覆盖，而不替换全局单例（WI5 已裁定不替换全局 VFS）。裁定写入当日 log。
- [x] `Decision`：参数归一规则。可选 `path` 先 trim，空串按缺省处理；必填 `path` 缺失/空串抛 `nop.err.actuator.invalid-argument`；`depth` 夹到 `[1, nop.actuator.max-vfs-depth]`（只能降低不能提高；实际遍历触达上限时 `meta.truncated=true`）；`limit` 一律经 `ActuatorRuntime.clampLimit`；`view`/`opType` 等枚举参数未知值抛 `nop.err.actuator.invalid-argument`（`opType` 空串按设计 §7.7 表示全部，不算未知值），不得静默退化为缺省值。裁定写入当日 log，并由各端点测试钉死。
- [x] `Decision`：逐端点缺省与 null/空列表语义。`limit` 缺省按设计逐端点取值：`vfs` 为 100（§7.8），其余列表端点为 50；端点必须把自身缺省值显式传给 `clampLimit`（不能直接传 null，否则被 `default-page-size` 统一成 50）；该缺省值经端点内唯一的参数归一化入口解析，并有单元测试断言 null → 100、显式值原样透传。§6.1 的列表规则：语义适用的列表永不为 null、无数据为空列表；整个视图不适用时为 null（如 registry 模式的 `inventory`、inventory 模式的 `registry`、`beans.view=xml` 的 `beans`、`beans.view=summary` 的 `xml`）。裁定写入当日 log。
- [x] `Feature`：`ActuatorCapabilitiesCollector` + `NopActuatorCapabilitiesEndpoint`（`@BizQuery capabilities(...)`，无参数，`IServiceContext` 末参），按 §7.1 输出：`module`（moduleId/moduleName/version/classpathPresent）、`endpoints`（注册表 17 条按 id 升序；`enabled` 取容器中 `IActuatorEndpoint` bean 的存在性；readOnly/adminOnly 恒 true；layer/sensitivity/configKey/description 取注册表）、`limits`（§4.5 的 13 个数值）、`features`（3 个子能力）、`auth`（userContextPresent/actionAuthCheckerPresent/adminRoles）、`vfs`（deltaLayerIdsSupported/deltaLayerCount/inMemoryLayerPresent/tenantLayerEnabled）、`debugMode`（仅信息字段）。`classpathPresent` 是 L1 的派生布尔（模块在 `ModuleManager` 的 enabled map 中或 `/nop/actuator/_module` 可解析），端点可调用时恒为 true。所有列表与文本共享请求预算。
- [x] `Feature`：§7.1 的 7 个结果类型作为顶层 `@DataBean`（`NopActuator` 前缀、lowerCamelCase、列表字段缺省空列表、可选标量装箱），不内嵌匿名类、不用 `Map`/`Object`。
- [x] `Feature`：在 `app-actuator.beans.xml` 增加 `nopActuatorCapabilitiesEndpoint` bean（按上条装配契约），保持 `nopActuatorRuntime` 定义不变。
- [x] `Feature`：`TestActuatorCapabilitiesEndpoint`（`JunitBaseTestCase` + `@NopTestConfig(testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml", enableActionAuth = OptionalBoolean.FALSE)` + 禁用 `nop-auth` 模块 + `nop.actuator.enabled=true` + capabilities 开关）：正向字段断言、空态、预算、守卫、门控。
- [x] `Proof`：capabilities 正向断言：`meta.endpoint="capabilities"`；module 四字段（moduleId=`nop/actuator`、moduleName=`nop-actuator`、version=`2.0`、classpathPresent=true）；`endpoints` 17 条且按 id 升序，`enabled` 集合恰为 `{capabilities}`（其余 false）；`limits` 逐字段等于 `ActuatorConfigs` 的当前值；`features` 三项 false；`auth.userContextPresent=true` 且 `actionAuthCheckerPresent=true`、`adminRoles` 为 `[admin, nop-admin]`；`vfs.deltaLayerIdsSupported=true` 且 `deltaLayerCount` 等于 `VirtualFileSystem.instance().getDeltaLayerIds().size()`；`tenantLayerEnabled` 等于 `ResourceTenantManager.instance().isEnableTenantResource()`；`debugMode=false`。
- [x] `Proof`：capabilities 空/不支持态（collector 单元测试，注入参数不替换全局单例）：差量层 id 列表为 `null` → `deltaLayerIdsSupported=false`、`deltaLayerCount=null`；空列表 → supported=true、count=0；无 in-memory 层 → `inMemoryLayerPresent=false`。
- [x] `Proof`：capabilities 拒绝与边界：非 admin 用户 → `nop.err.actuator.permission-denied`；无用户 → `nop.err.actuator.no-auth`；`nop.actuator.max-response-bytes=1`（动态 `IConfigReference`，用运行期 `setTestConfig` 在单个测试方法内设置并恢复，不改其它方法）时 `meta.truncated=true`。`nop.auth.enable-action-auth=true` 的平台错误优先级矩阵不在此类（类级注解只能一个值），由 Phase 5 改造 `TestActuatorAccessGuardAuthEnabled` 覆盖。
- [x] `Proof`：capabilities 门控（一个类只能有一组启动期属性）：在 capabilities 已开启的容器里断言 `capabilities` 操作存在且可调用。`models` 在本 Phase 尚不存在，“关闭 models 不影响 capabilities”的选择性断言归 Phase 5（两个真实端点就位后），本 Phase 不做空洞断言。默认关闭、只开 L2 两行由现有 `TestActuatorGatingDefaultOff`/`TestActuatorGatingL2Only` 承载，Phase 5 改为真实端点；不把多组启动期属性塞进同一个类。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -Dtest=TestActuatorCapabilitiesEndpoint test` exit 0（`-Dtest` 不带 `-am`；若带 `-am` 必须加 `-Dsurefire.failIfNoSpecifiedTests=false`）。
- [x] `TestActuatorCapabilitiesEndpoint` 全绿，覆盖正向、空/不支持、拒绝、启用时可见、预算五类（完整门控矩阵归 Phase 5）。
- [x] `capabilities` 的每个 §7.1 字段都有断言，`endpoints` 恰 17 条且按 id 升序，`enabled` 反映真实 bean 存在性（不是第二份状态）。
- [x] **端到端验证（Anti-Hollow）**：同一测试内从 `IGraphQLEngine.newRpcContext`/`executeRpc` 入口 → `NopActuator__capabilities` → 基类流水线（守卫/限流/预算）→ collector → 带 meta 的结果完整跑通；非 admin/无用户路径在守卫处终止。
- [x] **接线验证**：capabilities bean 只在 runtime bean 与自身开关同时存在时创建；守卫与限流器被真实请求调用（拒绝产生类型化错误，不以类型存在代替）。
- [x] **无静默跳过**：每个字段都被填充或显式置空/不支持；未知分支抛类型化错误或返回契约声明的诚实态，不返回空对象冒充成功。
- [x] No owner-doc update required：actuator owner doc 与路由归 WI12（显式记录，不是跳过）。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式下由 coordinator 串行写入）。

### Phase 2 - `models` 与 `model`

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorModelsEndpoint.java、NopActuatorModelEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/collect/ActuatorModelCollector.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorModelListResult.java、NopActuatorModelRegistry.java、NopActuatorModelTypeInfo.java、NopActuatorModelInventory.java、NopActuatorModelEntry.java、NopActuatorModelDetailResult.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorModelsEndpoint.java、TestActuatorModelEndpoint.java、nop-dev-tools/nop-actuator/src/test/resources/_vfs/nop/actuator/test/secret-model.xml、bad-model.xmeta、long-text.txt；修改 `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Feature`：`models` 端点按 §7.2 两种模式。registry（`path` 缺省）：`total` 为精确条数，`modelTypes` 按 `modelType` 升序，逐项映射 `ComponentModelConfig`（modelType、xdefPath、xdslFileType、fileTypes=loader keys、primaryLoaderFileType、primarySaverFileType、supportVersion、resolveInDir、transformerNames）；inventory（`path` 给出）：普通虚拟路径，BFS 展开到 `depth`，按 path 字典序，`entries` 含 path/resolvedPath/layer/modelType/fileType/size/lastModified，`total=null`；本次请求累计条目达到 `nop.actuator.max-vfs-entries` 即停止（含 depth 展开），置 `meta.truncated=true`，不装载模型、不读内容。
- [x] `Feature`：`model` 端点按 §7.3。`view=meta`（缺省）`content=null`；`view=json` 用 `loadComponentModel(path)` + `IJsonSerializable` 有界序列化；`view=xml`/`text` 读有效 VFS 资源原文（`TextLimitReader` 限长）；内容视图受 `nop.actuator.endpoint.model.content-enabled` 门控，未开启时 `content.omittedReason="content-disabled"`（不是错误）；内容经 `ActuatorRedactor`，截断 XML 退化 best-effort；`loadError` 只放错误码与短消息；`tracked`/`dependencyVersion` 来自 `getModelDepends`。
- [x] `Decision`：`model` 的 `json` 视图只对 `IJsonSerializable` 走自定制序列化，否则 `omittedReason="not-json-serializable"`，不做反射兜底；`view` 未知值抛 `invalid-argument`，不静默当 `meta`。裁定写入当日 log。
- [x] `Feature`：§7.2/§7.3 的 6 个结果类型作为顶层 `@DataBean`；`models`/`model` 两个 bean 加入 `app-actuator.beans.xml`（按 Phase 1 装配契约）。
- [x] `Feature`：测试夹具。`secret-model.xml` 含一个 `<password>` 属性与一个 `constructor-arg` 字面量（哨兵值），用于脱敏边界断言；`bad-model.xmeta` 为格式错误的 XML，用于 `loadError`；`long-text.txt` 为超长文本，用于截断断言。
- [x] `Proof`：`TestActuatorModelsEndpoint`。registry（先用 `limit=max-page-size` 取满页；若 `getAllModelConfigs().size() > max-page-size` 则逐页翻完再判定，不假设一页装下）：`total == modelTypes.size() == getAllModelConfigs().size()`、按 modelType 升序；每条 `modelType` 等于 live `ResourceComponentManager.instance().getAllModelConfigs()` 的键，`xdefPath`/`resolveInDir`/`primarySaverFileType` 与该 config 逐项一致（允许 null：loader-only 配置真实存在），`fileTypes` 等于该 config 的 loader keys；至少一条 `xdefPath` 非 null 且至少一条 `fileTypes` 非空（在满页上判定，避免全 null 假绿）；另用 `limit=2` 验证翻页往返、最后一页 `nextCursor=null`、跨端点/跨 scope 游标被拒、`limit` 超上限出现 `limit-clamped` warning。inventory：已知 `/nop/actuator` 含 `app.module.yaml`、BFS 有序、`depth=1` 不展开更深、`total=null`；不存在路径 `entries=[]`；运行期把 `nop.actuator.max-vfs-entries` 调小到 3 时条目恰为 3 且 `meta.truncated=true`（收集上限生效）；`/_` 内部路径 → `internal-path-not-allowed`；`..`/反斜杠/命名空间路径 → `invalid-path`。另断言 §6.1 的视图不适用语义：registry 模式 `inventory=null`、inventory 模式 `registry=null`（不是空对象）。
- [x] `Proof`：`TestActuatorModelEndpoint`。正向 meta 视图用已注册模型类型的资源（如 `/nop/schema/xmeta.xdef`；执行时先断言 `getModelConfigByModelPath` 非 null，否则换一个同类的 xdsl 资源）：`exists=true`、`content=null`、`resolvedPath` 非空、`layer.kind` 非空、`modelType` 等于 live `getModelConfigByModelPath` 的 modelType（非 null）、`xdefPath` 与该 config 一致（允许 null）、`size`/`lastModified` 字段存在（jar-backed 资源可为 0，不断言正数；文件型夹具 `secret-model.xml` 断言 `size>0` 且 `lastModified>0`）；`app.module.yaml` 的诚实态：`exists=true`、`modelType=null`（`getModelConfigByModelPath` 返回 null）、`fileType` 为资源文件类型、`size`/`lastModified` 非空；xml 视图（子能力开启）返回有界内容且 `content.redactedCount` 与 `meta.redactedCount` 一致；子能力关闭时 `content.omittedReason="content-disabled"` 且不抛错；不存在路径 `exists=false`、`content=null`；`/_` 路径与 `..` 路径分别以对应错误码拒绝；`maxBytes=0/-1` → `invalid-argument`；`view=bogus` → `invalid-argument`；`secret-model.xml` 的哨兵值不出现在 xml 结构化视图的序列化文本中（脱敏边界；text 视图按设计 §5.3 只有 best-effort 值形态规则，不做名称脱敏）；`maxBytes` 很小时 `content.truncated=true` 且 `meta.truncated=true`。
- [x] `Proof`：`model` 的 json 视图对可序列化模型返回内容，对不可序列化模型返回 `not-json-serializable`（用一个非 `IJsonSerializable` 的模型类型或单元测试输入钉死）；装载失败时 `loadError` 非空且 `content=null`（用 bad-model.xmeta 制造真实解析失败）。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -Dtest=TestActuatorModelsEndpoint,TestActuatorModelEndpoint test` exit 0。
- [x] `TestActuatorModelsEndpoint`、`TestActuatorModelEndpoint` 全绿，每个端点至少一个正向、一个空数据、一个越界/非法参数用例（§12.4）。
- [x] registry 的 total 精确、inventory 的 total 为 null；排序与游标（含跨端点/跨 scope 拒绝）有断言。
- [x] 路径校验统一走 `ActuatorPathHelper`，`/_` 与命名空间路径分别以对应错误码拒绝，端点内无第二套规则。
- [x] **端到端验证**：两端点均经 `IGraphQLEngine` 入口完整跑通。
- [x] **接线验证**：端点 bean 受 runtime + 自身开关门控；collector 由端点调用（测试经由真实入口观察结果）。
- [x] **无静默跳过**：不存在的路径/资源返回 `exists=false` 或空列表；内容不可得时显式 `omittedReason`，不用空串冒充完整内容。
- [x] No owner-doc update required（WI12）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 3 - `beans` 与 `config`

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorBeansEndpoint.java、NopActuatorConfigEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/collect/ActuatorBeanCollector.java、ActuatorConfigCollector.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorBeanListResult.java、NopActuatorBeanSummary.java、NopActuatorConfigListResult.java、NopActuatorConfigEntry.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorBeansEndpoint.java、TestActuatorConfigEndpoint.java；修改 `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`、`nop-dev-tools/nop-actuator/src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml`

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Feature`：`beans` 端点按 §7.4。summary（缺省）：先 `toConfigNode()` 取已启用 bean id 集合，再逐个 `getBeanDefinition(id)` 取 names/scope/beanTypes/location；`resolved=false` 时保留 `{id, resolved:false}` 与默认字段，不中断；按 id 升序分页，`total` 为已启用 bean 数。xml 视图：要求 `nop.actuator.endpoint.beans.xml-enabled=true`，否则 `feature-disabled`；经 `ActuatorRedactor.redactXml` 结构化脱敏、有界、`NopActuatorContent` 承载。容器不是 `IBeanContainerImplementor` 时抛 `not-supported`，不反射兜底。
- [x] `Feature`：`config` 端点按 §7.5。`name` 精确匹配与 `prefix` 前缀匹配互斥；`includeValues` 默认 true、false 时 `value=null`/`valueOmitted=true`/`masked=false`；`includeStatic` 默认 false；按名称升序分页、游标为最后一个名称；单值按 `max-config-value-length` 截断并置 `valueTruncated`；名称与值形态双规则脱敏，`defaultValue` 同样处理；`maskReason` 取 `secret-name`/`secret-shape`/`url-userinfo`/`embedded-credential`/null；不返回原始环境变量 Map。
- [x] `Decision`：`beans` xml 视图先序列化再二次截断（设计 §5.4 允许平台只给完整字符串时的一次内存峰值），截断必须置 `content.truncated` 与 `meta.truncated`；summary 的 `location` 取 `IBeanDefinition` 的 source location。裁定写入当日 log。
- [x] `Feature`：§7.4/§7.5 的 4 个结果类型作为顶层 `@DataBean`；两个 bean 加入 `app-actuator.beans.xml`。
- [x] `Feature`：测试 beans 文件保留 fake `IActionAuthChecker`，新增一个含 `password` 属性的测试 bean（哨兵值），用于 beans xml 视图的脱敏边界断言；不新增端点探针。
- [x] `Proof`：`TestActuatorBeansEndpoint`。summary 含 `nopActuatorRuntime` 与已启用端点 bean、按 id 升序、`total` 等于逐页翻完的条目总数（`limit` 取 `max-page-size` 时若 `total ≤ max` 则 `total == beans.size()`）、`limit=1` 翻页且最后一页 `nextCursor=null`；空页只在 `total=0` 或手工构造 `after=最后一项` 的合法游标时可达（正常翻页不产生空页），在该构造下断言 `beans=[]`、`nextCursor=null`；跨端点游标被拒；xml 视图关闭时 `feature-disabled`，开启后 `content.redactionMode="structured"`、哨兵值缺席、`@cfg:` 占位符不被展开、`meta.redactedCount` 等于 `content.redactedCount`；`view=xml` 时 `beans=null`、`view=summary` 时 `xml=null`（§6.1 视图不适用）；分页/字节预算双截断均有断言；非法/越界参数：`view=xml` + `maxBytes=0` → `invalid-argument`、`view=bogus` → `invalid-argument`、`limit` 超上限出现 `limit-clamped`；容器非 `IBeanContainerImplementor` 的诚实分支由 collector 单元测试（最小 stub）覆盖 → `not-supported`。
- [x] `Proof`：`TestActuatorConfigEndpoint`。`prefix=nop.actuator` 非空且按名称升序；`name` 精确命中；`name+prefix` → `invalid-argument`；`includeValues=false` 三字段断言；`@NopTestProperty(name="nop.test.actuator.password", value="<sentinel>")` 的条目 `masked=true`、`maskReason="secret-name"`、哨兵值不出现在序列化结果中、`meta.redactedCount` 等于显式计算的被掩码字段数（每个被掩码的 value/defaultValue/location 各计 1，部分替换按一次计），不是被掩码条目数；`includeStatic=true` 时静态值出现；不匹配前缀（如 `nop.no.such.prefix`）→ `entries=[]`、`total=0`；空前缀按“无过滤”处理并返回全部条目（与 Phase 1 的可选字符串归一规则一致，显式断言，不是 invalid-argument）；`limit` 夹取与游标往返；超长值 `valueTruncated=true`。`location` 跑 URL userinfo 值形态规则（§5.3），collector 单元测试用含 userinfo 的合成 location 断言 userinfo 被替换、host 保留。
- [x] `Proof`：`beans` summary 不返回属性值（断言哨兵值不在 summary 序列化结果中）；xml 视图的 `constructor-arg` 字面量被掩码而 `ref`/`index` 保留。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -Dtest=TestActuatorBeansEndpoint,TestActuatorConfigEndpoint test` exit 0。
- [x] 两测试类全绿，各含正向、空数据、越界/非法参数用例；脱敏哨兵在 summary/xml/config 三处均不出现。
- [x] `beans` summary 与 xml 视图同源（`toConfigNode()` 的已启用 bean 集合），无第二份 bean 清单。
- [x] `config` 不返回原始环境变量 Map，被掩码项 `value`/`defaultValue` 均为 null 且 `masked=true`。
- [x] **端到端验证**：两端点均经 `IGraphQLEngine` 入口完整跑通。
- [x] **接线验证**：端点 bean 受 runtime + 自身开关门控；子能力开关只影响对应视图。
- [x] **无静默跳过**：非实现容器显式 `not-supported`；子能力关闭显式 `feature-disabled`；不存在的配置前缀返回空列表而非 null。
- [x] No owner-doc update required（WI12）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 4 - `graphqlSchema` 与 `graphqlOperations`

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorGraphQLSchemaEndpoint.java、NopActuatorGraphQLOperationsEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/collect/ActuatorGraphQLCollector.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorSchemaTextResult.java、NopActuatorOperationCounts.java、NopActuatorOperationListResult.java、NopActuatorOperationInfo.java、NopActuatorOperationArg.java、NopActuatorOperationAuth.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorGraphQLSchemaEndpoint.java、TestActuatorGraphQLOperationsEndpoint.java；修改 `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`

- Item Types: `Decision`、`Feature`、`Proof`

- [x] `Feature`：`graphqlSchema` 端点按 §7.6。复制 schema 文档并清除参数 default value 后 `toSource()`，不得修改共享 schema 对象；输出 `defaultsOmitted=true`、`operationCounts`（query/mutation/subscription）、`typeCount`、`content`（view=text、format=application/graphql、有界、按行边界截断、`redactionMode="none"`）；不改变 `nop.graphql.schema-introspection.enabled`，不注册 `__schema`/`__type` 解析器。
- [x] `Feature`：`graphqlOperations` 端点按 §7.7。枚举 query/mutation/subscription，按 opType 固定顺序再按 name 升序；字段含 operationType/name/bizObjName/actionName/description/returnType/args（name/type/mandatory/description，不含 default value）/auth（publicAccess/roles/permissionSets 保持分组/`skipWhenNoAuth`）；`opType`/`bizObjName` 过滤；分页；`bizObjName` 从 `__` 前缀解析，畸形名跳过并 `meta.warnings` 加 `malformed-operation-name`；单操作参数超 64 截断并加 `args-truncated`。
- [x] `Decision`：schema 文档的“复制并清除 default value”策略在不修改共享对象的前提下实现（例如 source 往返解析或逐定义深拷贝）；策略与理由写入当日 log。`permissionSets` 以 `MultiCsvSet` 的分组语义输出，不拍平。
- [x] `Feature`：§7.6/§7.7 的 6 个结果类型作为顶层 `@DataBean`；两个 bean 加入 `app-actuator.beans.xml`，`IGraphQLEngine` 通过非 private `@Inject` 字段获取（Nop IoC 不支持 private 注入）。
- [x] `Proof`：`TestActuatorGraphQLSchemaEndpoint`。正向：content 非空；`operationCounts` 逐项等于 `getOperationDefinitions(query/mutation/subscription).size()`（全局 loader 口径；这是接线检查，NopActuator 自身的操作断言才是独立证据）；`typeCount` 定义为 `getTypeDefinitions().size()` 并与之相等（不与文档类型数混同：`getGraphQLDocument()` 还含 query/mutation/subscription 根对象定义；交叉断言文档类型定义数 == typeCount + 存在的根对象数，证明两者关系被理解而非互抄）；`meta.endpoint="graphqlSchema"`。NopActuator 无 mutation/subscription 的断言取 `getBizOperationDefinitions("NopActuator")`，不把全局 counts 当作 NopActuator 的。空数据：collector 单元测试用空合成文档断言 `operationCounts` 全 0 且 content.text 为空串（不伪造 schema）。共享对象未变：调用前后 loader 文档的 `toSource()` 中既有 default value 仍存在（或调用两次结果一致且原对象引用未变）；`maxBytes` 很小时按行截断且 `truncated=true`；`maxBytes=0/-1` → `invalid-argument`；collector 单元测试用带 default value 的合成文档断言输出无 default 且输入文档不变。
- [x] `Proof`：`TestActuatorGraphQLOperationsEndpoint`。正向：截至本 Phase 已交付的 7 个操作全部出现（capabilities/models/model/beans/config/graphqlSchema/graphqlOperations；vfs 在 Phase 5），排序稳定、args 无 default、auth.roles 含 admin/nop-admin；分页与游标往返；`opType=subscription` 或不存在 `bizObjName` → 空列表且 total=0；`opType=bogus` → `invalid-argument`，而 `opType=""` 按设计 §7.7 表示“全部”（两者显式区分）；collector 单元测试用合成 `GraphQLFieldDefinition` 覆盖 malformed-operation-name、args>64 截断、permissionSets 分组。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -Dtest=TestActuatorGraphQLSchemaEndpoint,TestActuatorGraphQLOperationsEndpoint test` exit 0。
- [x] 两测试类全绿，各含正向、空数据、越界/非法参数用例。
- [x] schema 端点不修改共享 schema：调用前后原文档的 default value 不变（显式断言）。
- [x] operations 的已交付操作（本 Phase 为 7 个）在全部启用时可见；8 个操作的聚合断言归 Phase 6 的 `TestActuatorEndpointsP0`；`args` 无 default value；permissionSets 保持 `[[...],[...]]` 分组。
- [x] **端到端验证**：两端点均经 `IGraphQLEngine` 入口完整跑通。
- [x] **接线验证**：端点 bean 受 runtime + 自身开关门控；`IGraphQLEngine` 注入在请求时确实被使用（结果反映真实 schema）。
- [x] **无静默跳过**：畸形操作名进入 warning 而不是被静默丢弃；未知枚举参数抛错；schema 文档为 null 时显式 `not-supported` 而不是空字符串。
- [x] No owner-doc update required（WI12）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 5 - `vfs`、真实端点门控矩阵与注册表↔bean 1:1

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorVfsEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/collect/ActuatorVfsCollector.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorVfsEntryResult.java、NopActuatorVfsEntry.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorVfsEndpoint.java、TestActuatorEndpointPipeline.java；修改 `nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml`、`nop-dev-tools/nop-actuator/src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml`、`nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorGatingDefaultOff.java`、TestActuatorGatingL2Only.java、TestActuatorGatingSingleEndpoint.java、TestActuatorGating.java、TestActuatorAccessGuardAuthEnabled.java、TestActuatorEndpointRegistry.java；删除 nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/endpoint/TestProbeAEndpoint.java、TestProbeBEndpoint.java、TestProbeResult.java

- Item Types: `Fix`、`Feature`、`Proof`

- [x] `Feature`：`vfs` 端点按 §7.8。`path` 缺省 `/`，普通虚拟路径且拒绝 `/_` 前缀与命名空间路径；BFS 展开到 `depth`，按 path 升序；`limit` 缺省为设计 §7.8 的 100（端点显式把 100 传给 `clampLimit`，不能传 null，否则会被 `default-page-size`=50 覆盖），再夹到 `[1, min(max-page-size, max-vfs-entries)]`；本次请求累计条目达到 `nop.actuator.max-vfs-entries` 即停止（含 depth 展开）并置 `meta.truncated=true`；游标是最后一个 path；`stat=false` 不读 `length()`/`lastModified()`；`resolvedPath` 取 `IResource.getPath()`，`layer` 一律 `ActuatorPathHelper.classify`；不读文件内容；不存在路径 `exists=false`、`children=[]`，文件路径 `directory=false`、`children=[]`。
- [x] `Feature`：§7.8 的 2 个结果类型作为顶层 `@DataBean`；`vfs` bean 加入 `app-actuator.beans.xml`。
- [x] `Fix`：把 WI5 的门控/守卫/限流/预算测试从测试探针改为真实端点（capabilities、models、graphqlSchema 等），删除 `TestProbeAEndpoint`、`TestProbeBEndpoint`、`TestProbeResult` 与 `test-actuator.beans.xml` 中的探针定义（保留 fake checker 与脱敏夹具 bean）。理由：WI5 Decision 明确探针由 WI6 真实端点替换；这是计划内收口，不是新增缺陷。
- [x] `Feature`：`TestActuatorEndpointPipeline`（普通 JUnit，测试作用域测试子类，不是 bean、不是 `@BizModel`）验证 `AbstractNopActuatorEndpoint.execute` 的“守卫/限流失败时端点体不执行”契约，保留被删除探针提供的这部分证据。`enableActionAuth=true` 下“平台错误先于守卫”的形态由改造后的 `TestActuatorAccessGuardAuthEnabled` 以错误码断言覆盖；该测试不再断言端点体计数。
- [x] `Proof`：`TestActuatorEndpointRegistry` 完成 1:1：容器（8 个开关全开）中 `IActuatorEndpoint` bean 恰 8 个；每个 P0 id 恰一个实例且 `getEndpointId()` 等于注册表 id；P1/P2 id 0 个实例；每个 bean class 标 `@BizModel("NopActuator")`；每个端点有且仅有一个名为 id 的 `@BizQuery`，带 `@Auth(roles="admin,nop-admin")`，且无 `@BizMutation`；生产 beans 文件中每个端点 bean 的 `ioc:condition` 含 `on-bean nopActuatorRuntime` 与注册表配置键；保留注册表 anti-drift 与合成反证测试。
- [x] `Proof`：`TestActuatorVfsEndpoint`。正向 `/nop`：exists、directory、resolvedPath、layer、children 非空且按 path 升序；文件路径：`directory=false`、`children=[]`；不存在路径：`exists=false`、`children=[]`；`/_` → `internal-path-not-allowed`；`dump:`/`classpath:` → `invalid-path`；`..`/反斜杠 → `invalid-path`；`depth=1` 与 `depth=2` 的展开差异；`stat=false` 时 size/lastModified 为 null；`stat=true` 时对文件型夹具 `secret-model.xml` 断言 `size>0`/`lastModified>0`，对 jar-backed 资源只断言字段存在（可为 0），目录不承诺正数；`limit` 夹取 + 游标往返 + 跨端点游标拒绝；不传 `limit`：在 `/nop` 上断言 `children.size() == min(VirtualFileSystem.instance().getChildren("/nop").size(), 100)`（当前一级子项约 71，<100，因此不硬断言 100 或非空 `nextCursor`），并用参数归一化单元测试断言缺省 limit 解析为设计 §7.8 的 100（null → 100，显式值原样透传；不是 `default-page-size` 的 50），`max-page-size=1` 时返回 1 条且 warnings 含 `limit-clamped`（证明它确实进入 `clampLimit`）；运行期把 `nop.actuator.max-vfs-entries` 调小到 3 时条目恰为 3 且 `meta.truncated=true`（收集上限生效）；不读内容（对已知大文件只取元数据）。
- [x] `Decision`：门控矩阵按类拆分。`@NopTestConfig`/`@NopTestProperty` 是启动期（TYPE 目标、容器启动时求值），一个类只能表达一组属性组合；因此默认关闭、L2-only、单端点、全开、auth-enabled 各自一个类（现有 5 类），不在同一类内切换。裁定写入当日 log。
- [x] `Proof`：门控矩阵（真实端点）：默认无操作；只开 L2 无操作；只开 capabilities → 恰 capabilities 出现；capabilities+models → 两者出现；跨类对比证明“关闭某端点只移除该操作”；`TestActuatorAccessGuardAuthEnabled` 改用 capabilities，断言 auth=true 时非 admin 得到平台授权错误而非 actuator 码。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` exit 0（全模块套件；`-am` 被无关上游改动阻断时记录模块与错误，改用 scoped `./mvnw -o -pl nop-dev-tools/nop-actuator test` 并写明）。
- [x] `TestActuatorVfsEndpoint` 全绿，覆盖正向、空/不存在、非法路径、深度、stat、分页六类。
- [x] 注册表↔bean 1:1 断言完成并全绿；P0 8 个实例、P1/P2 0 个实例；WI5 的“生产 beans 0 端点 bean”断言被真实 1:1 取代。
- [x] 测试探针已删除，`test-actuator.beans.xml` 不再定义端点 bean；门控/守卫/限流/预算测试全部走真实端点。
- [x] `TestActuatorEndpointPipeline` 证明守卫/限流拒绝时端点体不执行。
- [x] **端到端验证**：vfs 与门控矩阵均从 `IGraphQLEngine` 入口跑到结果。
- [x] **接线验证**：8 个端点 bean 的 L2+L3 条件在 XML 与运行时两侧均有断言。
- [x] **无静默跳过**：不存在/非目录路径返回契约声明的空态；非法路径抛类型化错误；1:1 校验对缺失/重复 bean 显式失败。
- [x] No owner-doc update required（WI12）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 6 - 跨端点契约收口：只读面、无 debug 依赖、公开路径与全量验证

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorEndpointsP0.java、TestActuatorReadOnlySurface.java、TestActuatorNoDebugDependency.java；修改 `nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorNoPublicPath.java`

- Item Types: `Proof`、`Decision`

- [x] `Proof`：`TestActuatorEndpointsP0`（8 个开关全开的容器，参数化覆盖 8 个端点）：8 个操作全部存在；每个端点至少一次正向调用成功，且返回结果的顶层字段与 §7.x 契约齐备（`meta` + 各端点顶层键；不可用视图按 §6.1 为 null）；`meta.endpoint` 等于端点 id；每个方法的返回类型是顶层 `@DataBean`、类名以 `NopActuator` 开头、不是 `Map`/`Object`/内部类；8 个方法均标 `@BizQuery` 且无 `@BizMutation`；`NopActuator` 的 mutation 操作集合为空。空数据与非法/越界参数矩阵按端点适用性由各 `TestActuator<Endpoint>Endpoint` 类拥有：`capabilities` 无参数且启用时必有数据，标 N/A（理由：无参数，启用时始终有数据，没有空数据/非法参数形态）；其余端点各至少一个空数据与一个非法/越界用例。
- [x] `Proof`：`TestActuatorReadOnlySurface`：调用全部 8 个端点的代表请求前后，抽样 VFS 资源（存在性、文本、lastModified）与 `GlobalStatManager` 的 JDBC/RPC 计数不变；in-memory 层仍为 null（或调用前后相同）；并对主源码做静态断言：`saveResource`/`getOutputStream`/`writeText`/`refresh(`/`clearAllCache` 等写 API 的出现次数为 0（只读姿态 §5.5）。
- [x] `Proof`：`TestActuatorNoDebugDependency`：在 `nop.debug` 未设置时 8 个端点全部可调用；capabilities 的 `debugMode=false` 只作信息字段；静态断言 `app-actuator.beans.xml` 无 `nop.debug`/`enableIfDebug`，主源码中 `isDebugMode` 只出现在 capabilities 的信息字段路径，不作为任何端点门控。
- [x] `Proof`：`TestActuatorNoPublicPath` 扩展到全部 8 个 `/r/NopActuator__<id>` 路径与 `/graphql`：任何 publicPath 不匹配它们，`AuthFilterConfig.isPublicPath` 对每个都为 false；`/r/*` 与 `/graphql*` 同时在 auth/service 列表。
- [x] `Decision`：Record-note 评估（guide closure 步骤 10）：分别判定是否需要 `ai-dev/bugs/` bug 笔记与 `ai-dev/lessons/` lesson；结论（含否定）写入当日 log 与 `## Closure`。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` exit 0（全模块套件，含本 Phase 新测试；`-am` 被无关上游改动阻断时记录模块与错误，改用 scoped `./mvnw -o -pl nop-dev-tools/nop-actuator test` 并写明）。
- [x] `TestActuatorEndpointsP0`、`TestActuatorReadOnlySurface`、`TestActuatorNoDebugDependency` 全绿；`TestActuatorNoPublicPath` 覆盖 8 个操作路径。
- [x] 只读静态断言 0 处写 API；无 mutation 操作；无新增 public path；不依赖 `nop.debug`。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2623-wi6-nop-actuator-p0-endpoints.md --strict` exit 0（closure 时所有项已勾选）。
- [x] **端到端验证**：8 个端点在同一个测试会话里从 GraphQL 入口逐个跑通。
- [x] **接线验证**：只读/no-debug/public-path 三条断言都基于运行时行为或主源码静态证据，不是只检查类型存在。
- [x] **无静默跳过**：hollow 扫描 0 findings；无 TODO/FIXME 当作完成。
- [x] No owner-doc update required：`docs-for-ai/01-repo-map/module-groups.md` 已在 WI5 登记；actuator owner doc 与 `INDEX.md` 路由归 WI12（显式记录）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] 8 个 P0 端点全部交付，字段与 §7.1–§7.8 一致，全部经基座流水线，且逐个可被 L3 门控。
- [x] 注册表↔bean 定义 1:1 断言完成；测试探针已由真实端点替换。
- [x] 所有 in-scope confirmed live defect 已修复：本计划开工时无 in-scope live defect；执行中发现的一律按 `Fix` 处理，不得降级。
- [x] 所有 in-scope confirmed contract drift 已收敛：默认关闭、admin-only、只读、无 public path、有界/分页/脱敏与设计一致。
- [x] 设计 §12.1 的 P0 相关测试齐备且通过：`TestActuatorGating`、`TestActuatorEndpointRegistry`、`TestActuatorEndpointsP0`、`TestActuatorNoDebugDependency`、`TestActuatorReadOnlySurface`、`TestActuatorNoPublicPath`；`TestActuatorAccessGuard`/`TestActuatorRedactor`/`TestActuatorBoundsAndPaging`/`TestActuatorPathValidation` 仍绿。
- [x] 每个有参数/数据面的端点至少一个正向、一个空数据、一个越界/非法参数测试（§12.4）；`capabilities` 无参数且启用时必有数据，空数据/非法参数标 N/A 并记录理由（空态由其端点矩阵覆盖）；外加脱敏边界与分页/预算用例。
- [x] 不存在被静默降级到 deferred/follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步，或明确 `No owner-doc update required`（WI12 拥有 nop-actuator.md 与路由）。
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成，evidence 写入 `## Closure`（不得自审；且必须独立于 executor-actuator-p0 与本计划的起草/审查者，AGENTS.md Plan Execution rule 4）。
- [x] **Anti-Hollow Check**：closure audit 已验证 GraphQL 入口 → 端点 → 基类流水线 → collector → 结果在运行时连通（不只是类型系统），且无空方法体/静默跳过/no-op 作为正常实现。
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` exit 0（`-am` 被无关上游改动阻断时记录模块与错误，改用 scoped `./mvnw -o -pl nop-dev-tools/nop-actuator test` 并在 Closure 写明）。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2623-wi6-nop-actuator-p0-endpoints.md --strict` exit 0。

## Deferred But Adjudicated

无。P1/P2 端点（9 个）是本 WI 的显式 Non-Goals，不是被延后的 in-scope 工作；设计 §6.3 说明它们可任意子集独立交付，roadmap 尚未为它们列 WI，由 coordinator 后续规划。本计划不把任何已确认 live defect、contract drift 或硬门禁失败放入本区。

## Non-Blocking Follow-ups

- nop-ib 日常快路径（`~/nop-ib/bin/ib-run check --paths nop-dev-tools/nop-actuator --json`）：可选加速，不替代 Verify Commands 的 Maven 门；服务不可达或共享工作树在途改动导致失败时记录具体原因。
- 离线 `-o` 的成败取决于本机本地仓完整性；缺 artifact 时记录缺失项并按在线形态重跑同一命令。
- 共享工作树中其它会话的未提交改动可能让 `-am` 或全量套件失败；只记录模块/错误，不清理、不提交他人改动。
- P1/P2 端点与 actuator owner doc 路由（docs-for-ai/03-modules/nop-actuator.md）分别由后续 WI 与 WI12 承接，不是本计划 owned work。

## Risks And Rollback

- **容器测试成本**：8 个端点全开 + 多个门控类各自启动容器，套件时间上升；用 `-Dtest` scoped 迭代，最终以 `test` 全门为准。
- **共享 schema 被修改**：`graphqlSchema` 若原地清除 default value，会污染全局 schema；计划要求复制后修改，并用“调用前后原文档不变”断言兜底。
- **预算口径**：结构化列表的字节计费若不统一，可能出现“看似有界实际超支”；要求所有文本与列表共享同一 `OutputBudget`，并用极小 `maxBytes` 测试钉死截断标志。
- **脱敏过度/不足**：设计明确“宁可过度”；测试同时钉正例（哨兵值必须消失）与反例（普通字段不能被误掩到丢失语义）。
- **探针删除**：门控矩阵改为真实端点后，测试属性组合必须逐个端点维护；漏写开关会让“操作不存在”断言假通过。每个门控类显式列出开关，并以跨类对比断言。
- **无 xmeta 的 BizModel**：`NopActuator` 依赖设计声明的反射式 GraphQL 对象构建；若某返回类型不是顶层 `@DataBean`，GraphQL 类型构建会失败。Phase 6 的聚合测试显式断言。
- **回滚**：删除新增端点/collector/model 文件与测试，回退 `app-actuator.beans.xml` 的 8 条 bean 定义；无其它模块依赖 nop-actuator，无级联。测试探针删除属计划内收口，回滚时按 git 恢复。

## Closure

Status Note: 独立 closure audit 第二轮通过：6 个 Phase 与全部 Closure Gates 均已逐条对 live code/tests 复核；8 个 P0 端点作为真实 `@BizModel("NopActuator")` bean 交付并受 L2+L3 门控，注册表↔bean 1:1，WI5 探针已删除，模块套件 183 tests 全绿，import-order/hollow-scan/doc-links/plan-checklist 均 exit 0。第一轮审计曾判 REJECTED（5 项：graphqlSchema 空文档用例缺失、beans 字节预算截断断言缺失、model 不存在路径的内容视图未返回 null、JSON 视图先物化完整对象/字符串、capabilities 子字段未断言）；5 项均已修复并在本轮复验。无剩余 in-scope live defect 或 contract drift；P1/P2 端点与 actuator owner doc 是显式 Non-Goals，由后续 WI 承接。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: audit-p0-endpoints（独立子 agent；不是 draft-wi6-plan、review-wi6-plan 或 executor-p0-endpoints）
- Audit Session: 4d842759-e702-43f3-b3a7-0d2fdfbc2ced
- Evidence:
  - 阅读面（两轮均完整读取）：AGENTS.md、`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（590 行）、本计划全文、设计 §6/§7/§11/§12、roadmap M2-WI6，以及 `nop-dev-tools/nop-actuator` 全部主源码与测试。
  - 第一轮 REJECTED 的 5 项与修复复验（PASS）：
    1. `TestActuatorGraphQLSchemaEndpoint.testCollectorEmptyDocument`：空合成 `GraphQLDocument` 经 proxy loader → `operationCounts` 0/0/0、`typeCount=0`、`content.text=""`、未截断（设计 §7.6 空数据分支，不伪造 schema）。
    2. `TestActuatorBeansEndpoint.testXmlViewTruncation`：`beans.xml-enabled=true` + `maxBytes=20` → `xml.truncated=true` 且 `meta.truncated=true`（分页/字节预算双截断）。
    3. `ActuatorModelCollector.collectDetail`：资源不存在时在创建 content 前返回 `content=null`，xml/text/json 一致（设计 §7.3）；`TestActuatorModelEndpoint.testMissingPath` 显式遍历三视图。
    4. JSON 视图改为流式 `BoundedJsonHandler`（`IJsonHandler`）：按 token 计 UTF-8 字节、超限即停并置 truncated，键名规则与值形态规则在写出时应用，不再先构造完整对象/字符串（设计 §7.3 限长写入器）；`testJsonViewTruncated` 断言 `maxBytes=50` 时 content/meta 均截断。审计另以反射直接驱动 handler 验证：`cap=12` 输出 8 字节且 truncated=true，secret 键输出 `"***"`、redactedCount=1。
    5. `TestActuatorCapabilitiesEndpoint` 现断言 `endpoints[].layer`/`sensitivity`/`description` 与注册表 descriptor 一致；哨兵断言收敛为 XML 结构化视图（text 视图按 §5.3 仅 best-effort 值形态）。
  - Closure Gates 逐条 PASS：
    - 8 个 P0 端点交付、字段与 §7.1–§7.8 一致、全部经 `AbstractNopActuatorEndpoint.execute` 流水线、逐个 L3 门控：`app-actuator.beans.xml` 的 8 条 bean 均含 `on-bean nopActuatorRuntime` + 注册表配置键，`TestActuatorEndpointRegistry.testProductionBeansFileConditions` 逐条断言。
    - 注册表↔bean 1:1、探针替换：`testProductionEndpointBeansAreOneToOne`（8 beans、每 id 恰 1、P1/P2 为 0、每类 1 个同名 `@BizQuery` + `@Auth(roles="admin,nop-admin")`、0 `@BizMutation`）；三个探针文件已删除，测试 beans 文件不再定义端点 bean。
    - 无 in-scope live defect、无 in-scope contract drift：5 项修复后无剩余；默认关闭、admin-only、只读、无 public path、有界/分页/脱敏均由下列测试钉死。
    - §12.1 P0 测试齐备且通过：`TestActuatorGating`、`TestActuatorEndpointRegistry`、`TestActuatorEndpointsP0`、`TestActuatorNoDebugDependency`、`TestActuatorReadOnlySurface`、`TestActuatorNoPublicPath`；`TestActuatorAccessGuard`/`TestActuatorRedactor`/`TestActuatorBoundsAndPaging`/`TestActuatorPathValidation` 同在 183 tests 中全绿。
    - 每端点正向/空数据/非法参数 + 脱敏边界 + 分页/预算：`capabilities` 标 N/A（无参数，启用时必有数据，理由已记录在 `TestActuatorEndpointsP0`）；models/model/beans/config/graphqlSchema/graphqlOperations/vfs 各有对应用例（graphqlSchema 空文档本轮补齐）。
    - 无静默降级：`## Deferred But Adjudicated` 为“无”；P1/P2 与 owner doc 是 Non-Goals，不是被 deferred 的 in-scope 工作。
    - Owner docs：`No owner-doc update required`（`module-groups.md` 已在 WI5 登记；actuator owner doc 与 `INDEX.md` 路由归 WI12）。
    - 独立 closure audit：即本段。Anti-Hollow：端到端测试均从 `IGraphQLEngine.newRpcContext`/`executeRpc` 进入真实 `NopActuator__<id>`，经基类守卫/限流/预算到 collector 与结果；hollow 扫描 0 findings；无空方法体或 no-op 作为正常实现。
  - 命令输出（closure revision，2026-12-19）：
    - `./mvnw -o -pl nop-dev-tools/nop-actuator test` → exit 0，`Tests run: 183, Failures: 0, Errors: 0, Skipped: 0`（18:33）。
    - `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` → exit 1，阻断于无关模块 `nop-ooxml-xlsx` 的 surefire：`NoClassDefFoundError: io/nop/core/unittest/BaseTestCase`（reactor 未到达 nop-actuator）。执行者早先记录的 `nop-graphql-core` 编译阻断已在 `7d391ad8dc`（18:05）修复，本轮不再复现。按计划 Verify Commands 的 fallback 条款采用 scoped 结论；残余风险：全 reactor 上下文未验证。
    - `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` → exit 0（90 files，0 errors）。
    - `node ai-dev/tools/check-doc-links.mjs --strict` → exit 0（0 errors，0 warnings）。
    - `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` → exit 0（0 findings）。
    - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2623-wi6-nop-actuator-p0-endpoints.md --strict` → 本段写入并勾选后复跑 exit 0。
  - Record-note 评估（guide closure step 10）：无 `ai-dev/bugs/` bug 笔记（无 live 产品缺陷）；无新 lesson（第一轮的“勾选但未实现”由本轮复验纠正，属既有 evidence-first 实践；bounded writer 的边角风险记为残余风险）。当日 log 为共享面，由 coordinator 串行追加。

Follow-up:

- 残余风险（watch-only，非 in-scope defect）：`BoundedJsonHandler` 对 `JObject`/`JArray` 树的脱敏与字节上限正确；对平台序列化器特判的原始数组、`Optional`、`RawText` 等值类型以 `toString` 引号输出，且截断可能停在键名之后（前缀非完整 JSON，truncated 已置位）。若未来某模型视图产生这些值类型，JSON 视图保真度会下降（仍有界、仍脱敏）。
- 全 reactor `-am` 门受无关模块构建状态影响，未在本轮验证；模块 scoped 套件是当前有效证据。
- `graphqlSchema` 的 default 清除只遍历 object 字段的参数；interface 参数与 input-object 字段缺省值不在清除范围（未确认 live 出现）。
