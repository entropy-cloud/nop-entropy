---
mission: nop-analysis-capabilities
work-item: M2-WI5
verify: [test, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2621 WI5 nop-actuator 模块骨架与安全基座

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M2-WI5，L41）；`ai-dev/design/nop-actuator-design.md`（契约权威：§3 模块身份、§4 门控、§5 认证授权与安全、§6 信封与共享类型、§11 复用映射、§12 测试契约）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（M3-WI7，差量层公开 getter，`deltaOverrides` 的依赖）；WI6（P0 端点，计划尚未建立）。

## Purpose

按已接受的设计在 `nop-dev-tools` 下交付 `nop-actuator` 库模块的第一个可构建、可装配、可验证的安全基座：模块坐标与 reactor/BOM/元数据登记、L1/L2/L3 三层门控、fail-closed 管理员守卫、结构化脱敏、输出预算/分页/游标/限流基座、错误码、公共信封与共享类型、端点注册表。全部端点开关默认关闭，不新增公开路径，不交付任何生产端点。

本计划只交付 roadmap M2-WI5 的范围。8 个 P0 端点（capabilities/models/model/beans/config/graphqlSchema/graphqlOperations/vfs）归 WI6；差量层 getter 归 WI7（`ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`）；actuator 使用文档与路由收口归 WI12。为了让门控矩阵、守卫矩阵、预算与端到端路径在本计划内可验证，测试树提供一个**仅测试作用域**的探针端点骨架；它不是生产端点，WI6 落地时以真实端点取代。

Item type 口径：按 plan guide 的 `Fix | Decision | Proof | Feature | Follow-up` 标注；`Feature` 即“新增能力实现”（Add），不用于已确认缺陷或纯验证。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` | exit 0 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` | exit 0 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` | exit 0 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2621-wi5-nop-actuator-skeleton.md --strict` | exit 0 |

- scoped 快路径（不替代 `test`，依赖本地仓已安装上游构件）：`./mvnw -o -pl nop-dev-tools/nop-actuator test`。若 `-am` 在实践中被无关上游模块的在途改动阻断，记录具体模块与错误，并按本表 `test` 的 `-am` 形态重试；只有 full-reactor `-am` 确实不可行时才降级为 scoped 并在 `## Closure` 写明。
- `-Dtest` 与 `-am` 同用必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让 surefire 失败。
- 起草时模块尚不存在，因此 `test` 未运行（不得报告通过）；`import-order` 与 `hollow-scan` 对不存在的模块路径会空跑（import-order 输出 “No Java files found.” 并 exit 0），Phase 1 之后才有意义。`doc-links` 起草时实跑：0 issues，exit 0（2026-12-19；扫描文件数随并发会话新增而变，不作断言）。`plan-checklist` 对 draft（未标 completed 的计划）只把未勾选项当 warning，实跑 exit 0；closure 时必须 exit 0 且无 in-scope 未勾选项。
- Maven 是独立验证形态（设计 §12.3）；日常快路径仍是 nop-ib（AGENTS.md Commands），nop-ib 结果不能替代上表门。
- `check-doc-links` 的报告写在 `_tmp/`（已 gitignore），不是交付物，不得提交。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本标签没有 active mission JSON（历史 mission JSON 归档于 `ai-dev/archived/missions-2026-11-22/`），本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Current Baseline

2026-12-19 在本 worktree 逐项实证（路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准）：

- **模块不存在**：`nop-dev-tools/pom.xml` L20–L27 的 `<modules>` 现有 6 个子模块（nop-api-debugger、nop-maven-shaded-plugin、nop-xlang-debugger、nop-xlang-debug-web、nop-devtools-gateway、nop-devtools-recorder），没有 nop-actuator；nop-dev-tools/nop-actuator 目录不存在（`ls` 实证）。全仓无 `io.nop.actuator` 源码、无 actuator beans。
- **根 pom**：`pom.xml` L89–L101 在 `dependencyManagement` 中 import `nop-bom`；L530 登记 `nop-bom`，L556 登记 `nop-dev-tools`；L32 `maven.compiler.release=21`。因此子模块只需在 nop-bom 增加条目即可解析版本。
- **BOM**：`nop-bom/pom.xml` L176–L192 已有 nop-xlang-debug-web（L178）、nop-devtools-gateway（L184）、nop-devtools-recorder（L190）三条，没有 nop-actuator。
- **同组兄弟模块形态**：`nop-dev-tools/nop-xlang-debug-web/pom.xml`、`nop-dev-tools/nop-devtools-gateway/pom.xml`、`nop-dev-tools/nop-devtools-recorder/pom.xml` 的 parent 都是根 `nop-entropy`（组 pom 只做聚合，`packaging=pom`）；依赖一律不写 version（nop-commons test-jar 例外：BOM 没有 test-jar 条目，按 nop-xlang-debug-web 先例写 `${project.version}`）。
- **构建环境**：`./mvnw -v` → Maven 4.0.0-rc-5，wrapper 可用；默认 JDK 为 26.0.1（仓库按 release 21 编译）。本地仓已有 io.github.entropy-cloud 构件，离线 `-o` 可用（2620 的验证命令同形态）。
- **surefire 全局配置**：根 `pom.xml` L214 `forkCount=4`、L221 `reuseForks=true`、L228 `parallel=classes`。测试指南（`docs-for-ai/02-core-guides/testing.md`「快照与并发测试规则」）要求容器测试模块做类级 JVM 隔离；先例 `nop-duckdb/pom.xml` L90–L96 设 `forkCount=1` + `reuseForks=false`。
- **设计权威**：`ai-dev/design/nop-actuator-design.md`（1785 行）。§3.1 目录与元数据、§3.4 包职责、§3.5 Maven 依赖、§4.1–4.8 门控/配置键/错误语义、§5.2 守卫伪代码、§5.3 脱敏算法、§5.4 输出边界、§6.1 信封、§6.3 端点清单（17 个）、§6.4 共享类型、§6.6 路径分类、§11 复用映射、§12 测试契约。
- **WI0 已收口**：`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30 为 `[x]`；WI5 行 L41 仍为 `[ ]`。WI5 的唯一依赖是 WI0。
- **授权 API**：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/auth/IActionAuthChecker.java`（只有 `isPermitted` + default 组合方法）；`IUserContext.java`（`static get()/set()` 经 `ContextProvider` 属性 `userContext`，`isUserInRole`、`getUserId`）；`nop-kernel/nop-core/src/main/java/io/nop/core/context/IServiceContext.java` L101 `getActionAuthChecker()`、L109 `getUserContext()`，setter 在 `nop-kernel/nop-core/src/main/java/io/nop/core/context/ServiceContextImpl.java` L163/L172。
- **平台 API（设计引用面）**：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/time/CoreMetrics.java` L52 `currentTimeMillis()`；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ioc/BeanContainer.java` L24 `isInitialized()`、L28 `instance()`；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ioc/IBeanContainer.java` L43 `tryGetBeanByType`；`nop-kernel/nop-commons/src/main/java/io/nop/commons/concurrent/ratelimit/IRateLimiter.java` 与 `DefaultRateLimiter.java` L20 构造器；`nop-kernel/nop-commons/src/main/java/io/nop/commons/cache/LocalCache.java` L84/L88 `newCache`（`CacheConfig` 支持 `maximumSize`/`expireAfterAccess`）。
- **脱敏基线**：`nop-kernel/nop-commons/src/main/java/io/nop/commons/util/StringHelper.java` L4528 `isSecretVar`（只认 `secret`/`password` 后缀）、L4534 `maskSecretVar`。设计 §5.3 把它定义为子集，actuator 保留并扩展。
- **VFS API**：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/VirtualFileSystem.java` L20 `isInitialized()`、L24 `instance()`；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java` L38 `updateInMemoryLayer`、L42 `getInMemoryLayer` 均为 default；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java` L348–L363（`buildDeltaPath`/`isDeltaPath`/`isTenantPath`）、L421–L427（`getDeltaLayerId`）。内存层测试夹具已存在：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/InMemoryResourceStore.java` 与 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/impl/InMemoryTextResource.java`。
- **IoC 条件语义**：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/beans.xdef` L155–L190 的 `ioc:condition` 支持 `if-property`（`enableIfMissing` 缺省 false）、`unless-property`、`on-class`、`missing-class`、`on-bean`、`missing-bean`、`on-resource`、`missing-resource`、`on-expr`。`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/BeanConditionEvaluator.java` L236–L254 实证先判 property 再判 bean 条件且为合取（设计 §4.3 的说法成立）。
- **beans 自动装载**：`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/AppBeanContainerLoader.java` L258–L288 只自动装载 /{moduleId}/beans/app.beans.xml 与 app-*.beans.xml；有 `_module` 标记时不需要 `/nop/autoconfig` 聚合文件。
- **门控先例**：`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml` L137–L153（DevDoc/DevTool 用 `nop.debug`，DevStat 用 `nop.biz.stat.enabled`）；`nop-dev-tools/nop-devtools-recorder/src/main/resources/_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml` 用 `if-property ... enableIfMissing="false"` 表达默认关闭。
- **BizModel 合并**：`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/reflection/GraphQLBizModels.java` L51–L57 对同名 BizObject 做 `putIfAbsent` + `merge`（设计 §4.4 的说法成立）。
- **公开路径基线**：`nop-service-framework/nop-biz-auth-core/src/main/java/io/nop/auth/core/filter/AuthFilterConfig.java` L167–L195 `isPublicPath`（先 publicPaths，再 loginUrl，再 authPaths，最后 defaultPublic）；真实配置 `nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/beans/auth-service.beans.xml` L267 起（`nopAuthFilterConfig`，`defaultPublic=true` L269，publicPaths L271–L279，authPaths L281 起含 `/graphql*` 与 `/r/*`，servicePaths 同样含二者）。
- **测试基建**：`nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/JunitBaseTestCase.java`；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/annotations/autotest/NopTestConfig.java`（`enableActionAuth` L44、`testBeansFile` L58、`testConfigFile` L63）与同目录 `NopTestProperty.java`（可重复注解）；`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/IGraphQLEngine.java` L121/L146 `executeRpc`/`newRpcContext`；YAML 解析用 `nop-kernel/nop-core/src/main/java/io/nop/core/lang/json/JsonTool.java` L326 `parseYaml(SourceLocation, String)`（`YamlHelper` 只有 `escapeYaml`，不提供解析）。
- **依赖管理**：设计 §3.5 列出的 nop-api-core、nop-core、nop-commons、nop-ioc、nop-graphql-core、nop-biz、nop-http-api、nop-biz-auth-core、nop-autotest-junit、junit-jupiter 均可无 version 声明。h2 不在设计 §3.5 中，是本计划为容器测试 `localDb` 补的 **test scope** 依赖（nop-biz 自身即声明 h2 test scope；版本经 nop-dependencies import 的平台 BOM 管理）。nop-commons 的 test-jar 无 BOM 条目，按先例显式写 `${project.version}`。
- **工具基线**：`node ai-dev/tools/check-duplicate-error-codes.mjs` → PASS（2867 codes / 172 个 `*Errors.java`，无重复，2026-12-19）；`node ai-dev/tools/check-doc-links.mjs --strict` → 0 issues，exit 0（2026-12-19）。`check-import-order.mjs` 依赖 `rg`（本机存在）。
- **共享工作树**：存在大量其他会话的未提交变更（`git status --porcelain` 实证，包含并行执行的 nop-core/WI7 改动）。本计划只改自己 Targets 的文件，禁止清理、重排或提交他人变更。
- **计划编号**：ai-dev/plans 根目录四位编号在起草时为最大 2620；2621 起草时未被占用（本文件即 2621）。

## Goals

- nop-actuator 作为 `nop-dev-tools` 的合法子模块进入 reactor 与 nop-bom，模块元数据（`nop/actuator`，version 2.0）可被 `ModuleManager` 发现。
- 三层门控 L1/L2/L3 以行为矩阵钉死：默认全关；只开 L2 无任何操作；L2+L3 只出现被开启端点的操作；关闭一个端点只移除该操作。
- fail-closed 管理员守卫独立于 `nop.auth.enable-action-auth`：无用户、无 `IActionAuthChecker`、非 admin/nop-admin 全部拒绝；admin 与 nop-admin 通过。
- 结构化脱敏按设计 §5.3 落地：名称段算法（含真实名锚点与反例）、值形态规则、嵌套 JSON/XML 应用、`constructor-arg` 默认掩码；序列化结果不得出现原始密钥，且不泄露长度。
- 有界输出/分页/游标/限流基座：单一共享字节预算、从流按上限读取（禁止先 `readText()` 再 `substring`）、路径校验与层分类、稳定游标（无 offset）、有界且不阻塞的本地限流。
- 公共信封与共享类型按 §6.4 以顶层 `@DataBean` 提供，字段名 lowerCamelCase、类型名 `NopActuator` 前缀。
- 端点注册表覆盖设计 §6.3 的 17 个端点（P0 8 / P1 6 / P2 3），id、配置键、层级、敏感度、描述与设计一致（anti-drift）。
- 不新增公开路径：auth-service.beans.xml 的 publicPaths 不匹配任何 actuator 路径，且 `nop.actuator.enabled=true` 不隐式改变 `nop.auth.service-public`。
- 生产主源码零端点实现：没有 `@BizModel("NopActuator")`，`app-actuator.beans.xml` 只有 L2 门控的 runtime bean。

## Non-Goals

- WI6 的 8 个 P0 端点（capabilities、models、model、beans、config、graphqlSchema、graphqlOperations、vfs）及其结果类型、收集器与逐端点测试。
- P1 端点（modules、routes、stats、dumpManifest、dump、classpath）与 P2 端点（deltaOverrides、modelLineage、gaps）；`io.nop.actuator.collect` 包全部收集器。
- WI7 的 `IVirtualFileSystem`/`IDeltaResourceStore` 差量层 getter（由 `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md` 交付）；本计划不修改 nop-core。
- actuator owner doc docs-for-ai/03-modules/nop-actuator.md、`docs-for-ai/INDEX.md` 路由、`docs-for-ai/04-reference/source-anchors.md` 锚点（WI12）。
- 任何 HTTP 服务器、MCP server、web 层、可部署 app 形态；任何写操作（`@BizMutation`）。
- 修改平台代码（nop-kernel、nop-core-framework、nop-service-framework、nop-auth、nop-biz）或补齐其缺口。
- roadmap `## Work Item Status` 勾选（coordinator 在独立 closure audit 后串行写入）；git 提交。

## Scope

### In Scope

- 新模块 nop-dev-tools/nop-actuator：pom、`nop-dev-tools/pom.xml` 登记、`nop-bom/pom.xml` 条目、`_module`、`app.module.yaml`、`app-actuator.beans.xml`。
- `io.nop.actuator` 根包：常量、配置键、错误码、端点描述符/注册表。
- `io.nop.actuator.model`：§6.4 的四个共享类型。
- `io.nop.actuator.security`：守卫、脱敏、限流。
- `io.nop.actuator.support`：runtime、字节预算、限长读取、路径分类/校验、游标。
- `io.nop.actuator.endpoint`：标记接口与共享基类。
- 测试树：单元测试、容器门控矩阵、测试专用探针端点与测试 beans。
- `docs-for-ai/01-repo-map/module-groups.md` 的模块登记行。
- `ai-dev/logs/` 当日条目。

### Out Of Scope

- 上节 Non-Goals 全部。
- nop-dev-tools 下其它模块（含 `nop-idea-plugin`）的任何改动。
- 其他会话的未提交变更。

## Execution

- Executor: executor-wi5
- Draft author: draft-wi5-plan
- Draft review: accepted（独立 reviewer `review-wi5-plan`，经 2 轮审查达成共识，2026-12-19）
- Closure audit: completed（独立子 agent `audit-actuator`，session 9079456b-ae6b-4b82-90a0-7275dce3689a，2026-12-19）

Coordinator note: the roadmap coordinator dispatches this plan and owns the roadmap `Work Item Status` update and final acceptance after the independent closure audit; executor-wi5 owns only the files listed in each phase's Targets and must leave unrelated uncommitted changes untouched.

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。类名用反引号但不带 `.java` 后缀。

### Phase 1 - 模块骨架、reactor/BOM 登记与元数据

Status: completed
Targets: `nop-dev-tools/pom.xml`, `nop-bom/pom.xml`, `docs-for-ai/01-repo-map/module-groups.md`, `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/pom.xml、nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/_module、nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/app.module.yaml、nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorModuleMetadata.java

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Decision`：开工门禁。核对 roadmap WI5 行（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L41）的唯一依赖 WI0 为 `[x]`（L30），并重读最新 `ai-dev/design/nop-actuator-design.md` §3/§4/§5/§6/§12（Cross-Cutting #8：M2/M3 开工前必须重读修订中的设计）。若设计的 P0 集合、模块依赖或安全契约已变化，先按最新设计调整本计划并回报，不按旧版实现。判定写入当日 log。（证据：roadmap L30 WI0 `[x]`、L41 WI5 `[ ]`；已重读设计 §3–§6、§11、§12，P0 集合、§3.5 依赖清单与 §5 安全契约未变化，未触发调整。）
- [x] `Feature`：创建模块 pom（nop-dev-tools/nop-actuator/pom.xml）。parent 为根 `nop-entropy`（与同组 nop-xlang-debug-web/nop-devtools-gateway/nop-devtools-recorder 一致；组 pom 只聚合），artifactId 为 `nop-actuator`，name/description 按设计 §3.1 身份写库模块（jar）。依赖严格按设计 §3.5：主依赖 nop-api-core、nop-core、nop-commons、nop-ioc、nop-graphql-core、nop-biz、nop-http-api、nop-biz-auth-core；测试依赖 junit-jupiter、nop-autotest-junit、h2（test scope，容器测试 `localDb`；设计 §3.5 未列，理由记录在当日 log），以及 nop-auth-service（test scope，仅为其 jar 内 `_vfs` 下的 auth-service.beans.xml 资源；依赖声明带通配 `<exclusion>` 去掉全部传递依赖，避免把 auth 容器/数据源拖进测试），以及 nop-commons 的 test-jar（`<type>test-jar</type>`，`<version>${project.version}</version>`，共享确定性时间工具 `ManualClock`；BOM 无 test-jar 条目，按先例显式写版本）。（证据：`nop-dev-tools/nop-actuator/pom.xml`，8 个主依赖 + 5 个测试依赖。）
- [x] `Feature`：在 `nop-dev-tools/pom.xml` L20–L27 的 `<modules>` 登记 nop-actuator（排在 nop-devtools-recorder 之后，可读性顺序；Maven 按依赖拓扑构建）。（证据：`nop-dev-tools/pom.xml` modules 末尾新增 `<module>nop-actuator</module>`。）
- [x] `Feature`：在 `nop-bom/pom.xml` L188–L192 的 nop-devtools-recorder 条目旁增加 nop-actuator 的 `dependencyManagement` 条目（groupId `io.github.entropy-cloud`，version `${nop-entropy.version}`）。（证据：`nop-bom/pom.xml` nop-devtools-recorder 条目之后新增 nop-actuator 条目。）
- [x] `Feature`：创建零字节 `_vfs/nop/actuator/_module` 与 `app.module.yaml`（设计 §3.1：version “2.0”、displayName “Nop Actuator”、description “Opt-in runtime introspection endpoints exposed as the NopActuator BizModel.”）。（证据：`_module` 0 字节；app.module.yaml 三字段与 §3.1 逐字一致，由 `TestActuatorModuleMetadata` 断言。）
- [x] `Feature`：创建 `app-actuator.beans.xml` 骨架（`x:schema="/nop/schema/beans.xdef"`、`xmlns:ioc="ioc"`，本次不含任何 bean 定义；注释只说明 bean 的种类与门控原则，不写 plan/phase 编号）。runtime bean 在 Phase 5 加入，端点 bean 在 WI6 加入。（证据：文件只有根元素与种类/门控注释，0 个 bean 定义。）
- [x] `Feature`：在模块 pom 覆盖 surefire 为 `forkCount=1` + `reuseForks=false`（先例 `nop-duckdb/pom.xml` L90–L96）。理由：根 `pom.xml` 启用 `forkCount=4`/`reuseForks=true`/`parallel=classes`，而本模块从 Phase 2 起就有共享 JVM 全局状态（配置快照、`ContextProvider`、`CoreMetrics` 时钟、`BeanContainer`/VFS）的测试；类级 JVM 隔离从第一个测试类起就必须生效，不能等到 Phase 5。（证据：模块 pom 的 maven-surefire-plugin configuration。）
- [x] `Decision`：不创建 `/nop/autoconfig` 聚合清单（设计 §4.3）；`_module` + `app-*.beans.xml` 已足够被 `AppBeanContainerLoader.getModuleAppResources` 自动装载。裁定写入当日 log。（裁定：不建聚合清单；`AppBeanContainerLoader` 只自动装载 `/{moduleId}/beans/app.beans.xml` 与 `app-*.beans.xml`，`_module` 标记已足够；记入当日 log。）
- [x] `Decision`：surefire 隔离范围的裁定与理由（上一 Feature）写入当日 log；不改变其它模块。（裁定：只在本模块 pom 做类级 JVM 隔离，不改根 pom 或其它模块；记入当日 log。）
- [x] `Feature`：新建 `TestActuatorModuleMetadata`（plain JUnit 5）：经 classloader 断言 `_vfs/nop/actuator/_module` 存在且长度为 0、_vfs/nop/actuator/app.module.yaml 存在；用 `JsonTool.parseYaml(SourceLocation, text)` 解析并断言 version 为 “2.0”、displayName 为 “Nop Actuator”、description 非空；断言模块 id 由标准路径推导为 `nop/actuator`（`ResourceHelper` 的模块名规则，模块名为 `nop-actuator`）。（证据：scoped `-Dtest=TestActuatorModuleMetadata` 实跑 3/3 绿；`-am` 形态被并发会话的在途改动阻断，见 Exit Criteria。）
- [x] `Proof`：在 `docs-for-ai/01-repo-map/module-groups.md` 的 `nop-dev-tools/` 行登记 nop-actuator（现在时描述，无 plan/WI/编号/状态 token）。不创建 docs-for-ai/03-modules/nop-actuator.md（WI12 的 owner doc）。（证据：module-groups.md 新增 nop-actuator 行；`check-doc-links --strict` 实跑 exit 0（0 errors）。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -DskipTests compile` exit 0；`-pl` 不报 “Could not find the selected project in the reactor”（模块真实进入 reactor）。（实跑：BUILD SUCCESS，01:02 min，reactor 含 `nop-actuator ... SUCCESS`。）
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -Dtest=TestActuatorModuleMetadata -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（实跑 exit 0，日志 `_tmp/wi5-p1-test-retry.log`。先前两次被并发会话的在途改动阻断，按计划记录后重试，未清理他人改动。）
- [x] `nop-dev-tools/pom.xml` 的 modules 包含 nop-actuator（数量只作参考，硬条件是包含）；`nop-bom/pom.xml` 含 nop-actuator 条目。（证据：两文件均已登记；compile reactor 含 nop-actuator。）
- [x] 模块 pom 对 BOM 已管理的依赖没有显式 `<version>`；nop-commons test-jar 显式写 `${project.version}`；nop-auth-service 依赖带通配 exclusion。（证据：pom 中唯一显式 version 是 nop-commons test-jar；nop-auth-service 的 exclusion groupId/artifactId 均为 `*`。）
- [x] `TestActuatorModuleMetadata` 全绿：`_module` 0 字节；app.module.yaml 的 version/displayName/description 与设计 §3.1 一致；模块 id 推导为 `nop/actuator`。（证据：scoped 实跑 3 tests、0 failures。）
- [x] `docs-for-ai/01-repo-map/module-groups.md` 已登记 nop-actuator；`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。（实跑：0 errors，7 warnings 全部来自并发会话的 `ai-dev/plans/2621-wi3-propagation-protocol.md`，与本计划无关。）
- [x] Owner-doc 裁定：docs-for-ai/03-modules/nop-actuator.md 属 WI12，本 Phase 不创建；module-groups 登记已完成（显式记录，不是跳过）。
- [x] **端到端验证**：不适用（本 Phase 无运行期入口；Phase 5 覆盖）。
- [x] **接线验证**：不适用（本 Phase 无新增组件间运行期调用；bean 装配归 Phase 5）。
- [x] **无静默跳过**：不适用（无执行分支）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 2 - 配置键、错误码、共享信封类型与端点注册表

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/ActuatorConstants.java、ActuatorConfigs.java、NopActuatorErrors.java、ActuatorEndpointDescriptor.java、ActuatorEndpointLayer.java、ActuatorSensitivity.java、ActuatorEndpointRegistry.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/IActuatorEndpoint.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/model/NopActuatorLayerRef.java、NopActuatorResultMeta.java、NopActuatorErrorInfo.java、NopActuatorContent.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorConfigs.java、TestActuatorErrors.java、TestActuatorEndpointRegistry.java、TestActuatorModelTypes.java

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Feature`：`ActuatorConstants`：模块 id `nop/actuator` 与模块名 `nop-actuator`、BizModel 名 `NopActuator`、管理员角色常量（`admin`、`nop-admin` 及有序集合）、配置前缀 `nop.actuator.` 与端点前缀 `nop.actuator.endpoint.`、启用后缀 `.enabled`、camelCase→kebab-case 转换（端点配置键的唯一推导点）、层种类字符串常量（base/delta/tenant/in-memory/unknown）、警告短码常量（如 `limit-clamped`、`args-truncated`、`malformed-operation-name`、`delta-layer-info-unsupported`、`classpath-property-empty`）。（证据：`ActuatorConstants.java`；5 个警告短码与 5 个层种类常量齐备。）
- [x] `Feature`：`ActuatorConfigs`：设计 §4.5 的全部模块级键（`nop.actuator.enabled`=false；`nop.actuator.max-response-bytes`=1048576；`nop.actuator.default-page-size`=50；`nop.actuator.max-page-size`=200；`nop.actuator.max-model-bytes`=1048576；`nop.actuator.max-dump-bytes`=524288；`nop.actuator.max-vfs-depth`=3；`nop.actuator.max-vfs-entries`=1000；`nop.actuator.max-lineage-depth`=10；`nop.actuator.max-lineage-nodes`=200；`nop.actuator.max-config-value-length`=4096；`nop.actuator.max-sql-text-length`=2048；`nop.actuator.rate-limit.permits-per-second`=5；`nop.actuator.rate-limit.max-keys`=1000；`nop.actuator.redact.extra-name-tokens`=空）加三个子能力键（`nop.actuator.endpoint.model.content-enabled`、`nop.actuator.endpoint.beans.xml-enabled`、`nop.actuator.endpoint.delta-overrides.content-enabled`，默认 false），以 `AppConfig.varRef` + `SourceLocation` + `@Description` 声明；端点开关不在此重复定义，由注册表按公式提供。（证据：18 个 `IConfigReference` 常量，键与默认值由 `TestActuatorConfigs` 逐条钉死。）
- [x] `Feature`：`NopActuatorErrors`：设计 §4.8 的 12 个错误码（no-auth、no-auth-checker、permission-denied、rate-limited、invalid-path、internal-path-not-allowed、invalid-cursor、invalid-argument、feature-disabled、not-supported、response-too-large、read-failed），英文消息，路径类码带 `path` 参数，invalid-argument 带 `detail` 参数；消息模板不得内嵌调用方提供的原始值。（证据：12 个 `ErrorCode.define`；路径类三码声明 `{path}`，invalid-argument 声明 `{detail}`。）
- [x] `Feature`：`IActuatorEndpoint` 标记接口：`getEndpointId()`（端点 bean 与注册表校验的共同类型；本 Phase 交付接口，Phase 5 交付其首个实现）。（证据：`endpoint/IActuatorEndpoint.java`。）
- [x] `Feature`：端点描述符与注册表：`ActuatorEndpointDescriptor` 为不可变值类型（id、layer、configKey、sensitivity、英文单行 description）；`ActuatorEndpointLayer` 为 `P0/P1/P2`；`ActuatorSensitivity` 为 `low/medium/high`；`ActuatorEndpointRegistry` 提供按 id 排序的 17 条清单、按 id 查找、id 判定、配置键公式与校验方法。17 条与设计 §6.3 一一对应：P0 = capabilities、models、model、beans、config、graphqlSchema、graphqlOperations、vfs；P1 = modules、routes、stats、dumpManifest、dump、classpath；P2 = deltaOverrides、modelLineage、gaps。敏感度逐条取 §6.3 表值。description 为英文单行，取自设计各端点「目的」的英文摘要，必须非空且唯一。（证据：`TestActuatorEndpointRegistry` 11 tests 全绿：17 条、8/6/3、逐 id 层级/敏感度/配置键、描述唯一、校验方法三种反证。）
- [x] `Feature`：`io.nop.actuator.model` 的四个共享类型（顶层 `@DataBean`，`NopActuator` 前缀）：`NopActuatorLayerRef`（kind + id）、`NopActuatorResultMeta`（endpoint、generatedAt、truncated、nextCursor、warnings、redactedCount）、`NopActuatorErrorInfo`（code、message）、`NopActuatorContent`（view、format、text、bytes、truncated、redactedCount、redactionMode、omittedReason）。字段名与类型严格按 §6.4；列表字段缺省为空列表而非 null；可选标量用装箱类型。（证据：`TestActuatorModelTypes` 4 tests 全绿，含 JSON 往返与 lowerCamelCase 钉死。）
- [x] `Decision`：注册表↔bean 定义的 1:1 断言在本计划只能部分验证。设计 §12.1 要求“每个 id 恰好对应一个 bean 定义”，但 WI5 不交付端点实现（本计划 Non-Goals），为 17 个 id 写空壳端点 bean 会违反 No Silent No-Op（guide rule #24）并被 hollow 扫描判红。因此：注册表侧全量验证（id/配置键/层级/敏感度/描述），生产 beans 文件侧断言“当前 IActuatorEndpoint bean 定义数为 0”，并用合成的重复/未知 id 输入反证校验逻辑非空转；WI6 端点落地后同一校验自动生效。裁定与理由写入当日 log，并在 WI6 计划中承接。
- [x] `Proof`：`TestActuatorConfigs`：逐键断言键字符串与默认值等于设计 §4.5；全部键互不相同；`enabled` 与三个子能力默认 false。（实跑：2 tests 绿。）
- [x] `Proof`：`TestActuatorErrors`：逐条断言 12 个错误码的 code 字符串恰为 `nop.err.actuator.<name>`、消息模板为非空英文且不含未声明的占位符、路径类码声明 `path` 参数、invalid-argument 声明 `detail` 参数；断言 12 个 code 互不相同（`check-duplicate-error-codes` 只证明全仓唯一性，不证明本模块 12 条齐备，两者互补）。（实跑：1 test 绿；全仓检查 PASS 2879 codes / 174 files。）
- [x] `Proof`：`TestActuatorEndpointRegistry`：恰好 17 条；id 唯一且等于 §6.3 集合；层级计数 8/6/3 且逐 id 与 §6.3 一致；敏感度逐 id 与 §6.3 一致；每条 configKey 等于 `nop.actuator.endpoint.` + kebab(id) + `.enabled`；注册表的配置键集合与 §4.5 端点开关表一一对应（不多不少）；description 非空且唯一；`app-actuator.beans.xml` 中 IActuatorEndpoint bean 定义数为 0；校验方法对“重复 id”“未知 id”“配置键不匹配”的合成输入逐项拒绝（反证非空转）。（实跑：11 tests 绿。）
- [x] `Proof`：`TestActuatorModelTypes`：四个类型都是顶层 `@DataBean` 且字段名/类型与 §6.4 一致；meta 的 warnings 缺省为空列表、redactedCount 缺省为 0；经 `JsonTool` 序列化/反序列化往返后字段值保持（lowerCamelCase 字段名被钉死）。（实跑：4 tests 绿。）
- [x] `Proof`：`node ai-dev/tools/check-duplicate-error-codes.mjs` exit 0（新增错误码无重复）。（实跑：PASS，2879 codes / 174 个 `*Errors.java`，exit 0。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -DskipTests compile` exit 0。（实跑：BUILD SUCCESS，01:00 min，nop-actuator SUCCESS。）
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -Dtest=TestActuatorConfigs,TestActuatorErrors,TestActuatorEndpointRegistry,TestActuatorModelTypes -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（实跑 exit 0，18 tests，日志 `_tmp/wi5-p2-test-am.log`。）
- [x] `TestActuatorConfigs`、`TestActuatorErrors`、`TestActuatorEndpointRegistry`、`TestActuatorModelTypes` 全绿。（实跑：18 tests，0 failures。）
- [x] 注册表 17 条，P0/P1/P2 = 8/6/3，配置键公式与 §4.5 一一对应；无重复 id、无未知 id、无重复描述。
- [x] 12 个错误码齐备、消息为非空英文、参数声明正确（由 `TestActuatorErrors` 断言），且全局无重复（检查命令 exit 0）。
- [x] 四个共享类型的字段与 §6.4 一致，列表字段不为 null，JSON 往返稳定。
- [x] 生产 beans 文件当前 0 个 IActuatorEndpoint bean 定义（显式断言，不是假设）。
- [x] Owner-doc：无需更新（类型与键在 WI6 端点契约中才对外；WI12 收口文档）。
- [x] **端到端验证**：不适用（本 Phase 只有数据/常量；Phase 5 覆盖运行期路径）。
- [x] **接线验证**：不适用（无组件间运行期调用）。
- [x] **无静默跳过**：注册表校验对非法输入返回/抛出显式违规，不以空列表或布尔 true 掩盖；错误码不吞异常。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 3 - 安全基座：fail-closed 守卫、结构化脱敏、有界限流

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/security/ActuatorAccessGuard.java、ActuatorRedactor.java、ActuatorRateLimiter.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorAccessGuard.java、TestActuatorRedactor.java、TestActuatorRateLimiter.java

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Feature`：`ActuatorAccessGuard` 按设计 §5.2 实现 fail-closed 判定，返回解析到的用户上下文：先取调用上下文中的用户（缺失时回落 `IUserContext.get()`），缺失即拒绝（no-auth）；再取调用上下文中的 checker，缺失且容器已初始化时按类型从容器回落，仍缺失即拒绝（no-auth-checker，即使拥有 admin 角色）；最后判定 `admin` 或 `nop-admin` 角色，不满足即拒绝（permission-denied）。守卫不读取 `nop.auth.enable-action-auth`/`nop.auth.require-auth-checker`，也不使用权限码。（证据：`ActuatorAccessGuard.java`；9 tests 覆盖六种结果与容器优先级。）
- [x] `Feature`：`ActuatorRedactor` 名称归一化与匹配（设计 §5.3）：在 lower→upper、letter→digit、digit→letter 边界插入 `-`，小写化，按非字母数字切段，去除纯数字段，对任意连续段窗口拼接后匹配归一化 token 集合。token 集合按设计列出的全部条目；`nop.actuator.redact.extra-name-tokens` 以逗号分隔追加（只增不减，每次调用读取当前配置，没有解除掩码的开关）。（证据：`ActuatorRedactor.normalizeName/matchesSecretName/currentTokens`；正例、真实名锚点、反例与额外 token 均有测试。）
- [x] `Feature`：`ActuatorRedactor` 值形态规则（辅助，与名称规则逻辑或）：PEM 私钥块整体掩码；首段为 `eyJ` 的三段式 JWT 整体掩码；带 userinfo 的 URL 只替换 userinfo；`@sec:` 前缀整体掩码；`v1:` 开头且后续为 base64 字符、长度不小于 16 的密文整体掩码；连接串中 `password=`/`secret=`/`token=`/`accessKey=` 等键值对只替换值、保留键名与分隔符。（证据：`redactValue`；`testValueShapeRules` 断言 host/键名/其它参数保留。）
- [x] `Feature`：`ActuatorRedactor` 结构化应用（设计 §5.3「按内容类型应用」）：JSON/YAML 树递归（键名命中则整值替换，否则对字符串标量跑值形态）；XML 中 `property name="x"` 整个子树以 x 为名称上下文，`constructor-arg` 或无上下文的 `value` 一律掩码字面量并保留 `ref`、嵌套结构与 `index`，元素属性以“元素名 + 属性名”为上下文；非结构化文本只跑值形态并标注 best-effort；截断的 XML 退化为文本规则。返回结果携带掩码计数与模式，被掩码字段的名称仍然返回。（证据：`redactJson/redactXml/redactText` + `RedactionResult`；XML 测试断言 ref/index/class 保留。）
- [x] `Feature`：`ActuatorRateLimiter`：以 `userId + ':' + endpointId` 为键的有界本地缓存（`LocalCache`，上限 `nop.actuator.rate-limit.max-keys`、按访问过期），每键一个 `DefaultRateLimiter`（速率 `nop.actuator.rate-limit.permits-per-second`）；`tryAcquire` 非阻塞，超限立即抛 `nop.err.actuator.rate-limited`，不排队、不阻塞请求线程；被拒绝的调用不计为成功。（证据：`ActuatorRateLimiter.java`；7 tests 覆盖首次通过/立即拒绝/按用户隔离/有界/成功计数/动态速率/动态 max-keys 重建。）
- [x] `Decision`：限流缓存 TTL。设计只要求“过期条目自动淘汰”和有界。取 `expireAfterAccess=1h`（远长于默认 5/s 的令牌回填，正常使用不会因过期重置桶；max-keys 仍是硬上限）。条目过期或按上限淘汰会重置该键的令牌桶，理论上可被键洪泛利用；这是有界内存的固有残余，记录为残余风险，不伪装成完整保证。裁定写入当日 log。
- [x] `Decision`：脱敏的“内容类型入口”职责：结构化入口（JSON 树、XML 节点、非结构化文本）由调用方按已知格式选择，`ActuatorRedactor` 不猜测格式；截断 XML 的回退由 XML 入口在解析失败时显式返回 best-effort 模式，不静默当作文本。裁定写入当日 log。
- [x] `Proof`：`TestActuatorAccessGuard` 矩阵全绿：无用户 → no-auth；有 admin 角色但无 checker → no-auth-checker；非 admin + checker → permission-denied；admin + checker → 通过并返回用户；`nop-admin` + checker → 通过；context 中的 checker 优先于容器；容器未初始化时不尝试容器回落；守卫不读取全局 action 鉴权开关（同一矩阵在 `nop.auth.enable-action-auth` 未设置时成立；`enableActionAuth=TRUE` 的容器组合归 Phase 5）。（实跑：9 tests 绿。）
- [x] `Proof`：`TestActuatorRedactor` 覆盖设计 §12.1 的全部条目：`password`/`secret`/`token`/`access-key`/`enc-key`/`client_secret`/`apiKey` 掩码；真实名 `nop.integration.feishu.encryptKey`、`nop.config.encrypt-key`、`encoding-aes-key` 掩码；反例 `keyboard`/`monkey`/`tokenizer` 不掩码；`cache.key`/`sort.key` 不掩码；`api-key-1`、`password2`、`aes256Key` 掩码；PEM/JWT/URL userinfo/连接串内嵌凭据值形态；嵌套 JSON 与 XML；`constructor-arg` 字面量默认掩码且 `ref` 保留；秘密 property 下的 list/map 后代掩码；不泄露长度（掩码值为固定占位，不含原值长度信息）；`maskSecretVar` 的基线行为被保留（凡它掩码的名称，本实现也掩码）；额外 token 配置生效。（实跑：13 tests 绿。）
- [x] `Proof`：序列化断言：把脱敏后的结构用 `JsonTool`/XML 输出，断言原始密钥字符串（含测试用的哨兵值）不出现在结果中；同一次输出中掩码计数等于预期。（证据：`testJsonTree` 断言 4 处掩码且哨兵值全部缺席。）
- [x] `Proof`：`TestActuatorRateLimiter`：速率 1/s 时首次通过、立即第二次被拒并抛 rate-limited；不同用户键互不影响；max-keys 为 2 时插入第 3 个键后缓存条目数不超过 2（经包内可见的条目数观测，不为测试放宽生产 API）；拒绝不增加成功计数；调用不阻塞（在同一线程立即返回）；运行期改速率作用于既有桶、改 max-keys 重建缓存。（实跑：7 tests 绿。条目数经生产字段反射观测：测试位于 `io.nop.actuator` 而访问器在 `io.nop.actuator.security`，不放宽生产 API；Caffeine 维护是异步的，测试先 `refreshConfig()` 触发一次同步维护再断言上界。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -Dtest=TestActuatorAccessGuard,TestActuatorRedactor,TestActuatorRateLimiter -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（实跑 exit 0，27 tests，日志 `_tmp/wi5-p3-test-am.log`。）
- [x] `TestActuatorAccessGuard`、`TestActuatorRedactor`、`TestActuatorRateLimiter` 全绿。（实跑：27 tests，0 failures。）
- [x] 守卫六种结果（no-auth / no-auth-checker / permission-denied / admin 通过 / nop-admin 通过 / context checker 优先）各有独立断言。
- [x] 脱敏覆盖名称、值形态、嵌套结构三类输入；序列化结果 0 处原始密钥；掩码不泄露长度。
- [x] 限流有界、非阻塞、按用户隔离，超限抛类型化错误码；TTL 裁定已记录；`permits-per-second` 与 `max-keys` 为运行期动态配置（设计 §4.3）。
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -DskipTests compile` exit 0。（实跑：BUILD SUCCESS，59.5s，nop-actuator SUCCESS。）
- [x] Owner-doc：无需更新（设计 §5.2/§5.3/§5.4 是契约权威，本计划按它实现）。
- [x] **端到端验证**：不适用（限流与守卫的请求链在 Phase 5 探针端点上验证）。
- [x] **接线验证**：不适用（本 Phase 无组件间运行期调用；守卫与限流器由 Phase 5 的探针端点调用）。
- [x] **无静默跳过**：拒绝路径全部抛类型化错误；脱敏对无法解析的输入显式标注 best-effort，不静默放行明文。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 4 - 边界与分页基座：字节预算、限长读取、路径分类/校验、游标

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/support/OutputBudget.java、TextLimitReader.java、ActuatorPathHelper.java、ActuatorCursor.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorBoundsAndPaging.java、TestActuatorPathValidation.java

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Feature`：`OutputBudget`：由正字节上限构造（UTF-8 计数），提供剩余量、尝试消费、截断文本、是否已截断；所有列表与文本共享同一实例；截断不得拆开代理对；消费失败不改变预算；上限非正由构造方显式拒绝。（证据：`OutputBudget.java`；共享/多字节/代理对/耗尽/失败不扣减/非正拒绝均有测试。）
- [x] `Feature`：`TextLimitReader`：从 `InputStream` 按上限读取（禁止先 `readText()` 再 `substring`），返回文本、实际字节数与截断标志；可选按行边界回退；解码不得产生半个多字节字符（不出现替换字符）；读满上限后不再读取更多字节。（证据：`TextLimitReader.java`；计数流断言读取不超过上限，多字节截断无替换字符。）
- [x] `Feature`：`ActuatorPathHelper`：普通虚拟路径规范化/校验（必须以 `/` 开头、不得含 `:`、反斜杠、`..`/`.` 段，不得以 `/_` 开头），dump 相对路径校验（允许前导 `/`，拒绝 `..`、反斜杠、盘符、URL，并拒绝解析后逃出 dump 根），以及设计 §6.6 的 `classify(rawPath)`：tenant（`/_tenant/` 段）、delta（`ResourceHelper.getDeltaLayerId`）、其它 `/_` 内部路径为 unknown、内存覆盖层（内存 store 对路径返回的资源与有效资源相等）、否则 base；null 返回 null。（证据：`ActuatorPathHelper.java`；tenant/delta/unknown/null 分支已测，base/in-memory 留 Phase 5 容器测试。）
- [x] `Feature`：`ActuatorCursor`：`base64url(JSON.stringify({v:1, endpoint, scope, after}))` 编码；解码时校验版本、端点 id、scope 与 after 非空，任一不匹配或格式非法抛 `nop.err.actuator.invalid-cursor`；scope 是归一化请求参数的确定性短摘要（参数名排序后拼接，再取稳定摘要如 SHA-256 十六进制前 16 位，与调用方传入顺序无关）；游标不携带 offset。（证据：`ActuatorCursor.java`；往返/跨端点/跨 scope/版本篡改/非法 base64/空 after/顺序无关均有测试。）
- [x] `Decision`：`OutputBudget` 的上限来源：`ActuatorRuntime.newBudget(maxBytes)` 取 `min(请求 maxBytes, nop.actuator.max-response-bytes)`；`maxBytes` 为 null 用模块上限，非正数抛 invalid-argument（不静默夹取为 1）。裁定写入当日 log。
- [x] `Decision`：`classify` 的分层验证。tenant/delta/unknown/null 四条分支不访问 VFS，在本 Phase 的 plain 测试中验证；base 与 in-memory 分支会读取 `VirtualFileSystem.instance()`，因此放到 Phase 5 的容器测试里用真实 VFS 验证（in-memory 用 `InMemoryResourceStore` + `InMemoryTextResource` 经 `updateInMemoryLayer` 安装、测试后 `updateInMemoryLayer(null)` 移除）。不使用 `VirtualFileSystem.registerInstance` 替换全局实例（它会在发布新实例时销毁旧实例，恢复时只能恢复一个已销毁对象）。裁定写入当日 log。
- [x] `Proof`：`TestActuatorBoundsAndPaging`：两个消费者共享预算（一个消费后另一个可用量减少）；中文/emoji 按 UTF-8 字节计数；代理对不被截断；预算永不超支且截断时标志为 true；预算耗尽后截断文本返回空串；`TextLimitReader` 用计数流断言读取字节数不超过上限（含行边界模式、恰好读满、空流、超长流）；游标往返、跨端点拒绝、跨 scope 拒绝、版本篡改拒绝、非法 base64 拒绝、空 after 拒绝、scope 摘要与参数顺序无关。（实跑：17 tests 绿。）
- [x] `Proof`：`TestActuatorPathValidation`：合法普通路径被接受；`..`、反斜杠、命名空间路径（`dump:`/`classpath:`/`temp:`）、`/_` 内部路径分别以对应错误码拒绝；dump 路径的盘符/URL/前缀逃逸被拒绝；`classify` 对 null 与三条无 VFS 分支（tenant 含租户 id、delta 含层 id、unknown）各有断言（base/in-memory 在 Phase 5 断言）。（实跑：5 tests 绿。）
- [x] `Proof`：`node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0（模块已有 Java 源，非空跑）。（实跑：29 files checked，0 errors，exit 0。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -Dtest=TestActuatorBoundsAndPaging,TestActuatorPathValidation -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（实跑 exit 0，22 tests，日志 `_tmp/wi5-p4-test-am.log`。）
- [x] `TestActuatorBoundsAndPaging`、`TestActuatorPathValidation` 全绿。（实跑：22 tests，0 failures。）
- [x] 预算在共享、多字节、代理对、截断标志四类断言下从不超支。
- [x] 限长读取的读取字节数受上限约束（计数流证据），不先物化完整字符串。
- [x] 路径校验的错误码与设计 §4.8 对应；`classify` 的无 VFS 分支齐备（base/in-memory 由 Phase 5 覆盖）。
- [x] 游标无 offset，跨端点/跨 scope/篡改均拒绝。
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am -DskipTests compile` exit 0。（实跑：BUILD SUCCESS，01:00 min，nop-actuator SUCCESS。）
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0。
- [x] Owner-doc：无需更新（§5.4/§6.6 是契约权威）。
- [x] **端到端验证**：不适用（预算/游标在 Phase 5 的探针请求中消费）。
- [x] **接线验证**：不适用（本 Phase 无组件间运行期调用；工具类由 Phase 5 装配）。
- [x] **无静默跳过**：非法路径/游标/上限全部抛类型化错误；预算耗尽显式置截断标志，不返回看似完整的空值。
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 5 - 运行时装配、三层门控矩阵与端到端验证

Status: completed
Targets: `ai-dev/logs/`；新建 nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/support/ActuatorRuntime.java、nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/AbstractNopActuatorEndpoint.java；填充 nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml；新建 nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActionAuthChecker.java、TestUserContext.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/endpoint/TestProbeAEndpoint.java、TestProbeBEndpoint.java、TestProbeResult.java、nop-dev-tools/nop-actuator/src/test/java/io/nop/actuator/TestActuatorGatingDefaultOff.java、TestActuatorGatingL2Only.java、TestActuatorGatingSingleEndpoint.java、TestActuatorGating.java、TestActuatorAccessGuardAuthEnabled.java、TestActuatorNoPublicPath.java、nop-dev-tools/nop-actuator/src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Decision`：测试探针端点是 WI5 的测试作用域骨架，不是生产端点。生产主源码不得出现 `@BizModel("NopActuator")`；探针只用于验证门控矩阵、守卫链、限流、预算与信封。WI6 落地 8 个 P0 端点时删除/替换探针。裁定写入当日 log。
- [x] `Decision`：nop-auth-service 只作为 test scope 资源依赖（设计 §12.1 的 classpath 机制），其全部传递依赖被通配 exclusion 排除；容器测试用 `nop.core.module.disabled-module-names=nop-auth` 禁用该模块，确保不在测试中初始化 auth 容器或数据源（设计 §12.2）。不修改设计。裁定写入当日 log。
- [x] `Feature`：`ActuatorRuntime`：构造时创建守卫、脱敏器与限流器（beans 文件只定义 runtime 与端点两类 bean，设计 §4.3）；提供 `newBudget(Integer)`（Phase 4 裁定的 min/非正规则）、`clampLimit(Integer, int, meta)`（默认页大小、夹到 `[1, min(max-page-size, 端点绝对上限)]`，发生夹取时向 meta.warnings 追加 `limit-clamped`）、`newMeta(endpointId)`（endpoint = id，generatedAt = `CoreMetrics.currentTimeMillis()`，truncated=false，nextCursor=null，warnings=空列表，redactedCount=0）与 `markTruncated(meta, budget)`。（证据：`support/ActuatorRuntime.java`；预算/夹取/元数据行为由探针测试消费。）
- [x] `Feature`：`AbstractNopActuatorEndpoint`：持有 runtime 与端点 id；提供统一的请求流水线——先守卫（解析用户），再按“用户 id + 端点 id”限流，最后创建预算并调用端点体；任一前置步骤失败时端点体不得执行；端点体结束后把预算的截断状态汇总进 meta。不提供任何返回空值/空列表的默认实现。（证据：`endpoint/AbstractNopActuatorEndpoint.java`；拒绝用例断言探针 callCount 保持 0。）
- [x] `Feature`：在 `app-actuator.beans.xml` 加入唯一 bean `nopActuatorRuntime`（class 为 runtime，`ioc:condition` 仅 `if-property name="nop.actuator.enabled"`，`enableIfMissing` 保持缺省 false）。不写 `enableIfDebug`。注释说明端点 bean 由各端点实现按 `on-bean` + `if-property` 自行登记。（证据：beans 文件 1 个 bean；`TestActuatorGatingDefaultOff`/`L2Only` 分别断言缺席/存在。）
- [x] `Feature`：测试 beans 文件（src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml，经 `@NopTestConfig(testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")` 装载）定义：fake `IActionAuthChecker` bean；探针 A、B 两个 `@BizModel("NopActuator")` 端点 bean（class 为探针类，`ioc:condition` = `on-bean nopActuatorRuntime` + `if-property nop.actuator.endpoint.test-probe-a.enabled` / `...test-probe-b.enabled`，构造参数注入 runtime）。探针类各有 `@BizQuery`、`@Auth(roles="admin,nop-admin")` 方法，参数用 `@Name` 标注、可选参数加 `@Optional`（既有 BizModel 惯例），含可选 maxBytes、itemCount 与 IServiceContext；返回测试树内的 `@DataBean` `TestProbeResult`（meta + content + items），经基类流水线消费预算（列表项与内容字段共享预算）。（证据：test beans 文件 + `endpoint/TestProbeAEndpoint.java`/`TestProbeBEndpoint.java`/`TestProbeResult.java`。）
- [x] `Feature`：`TestActuatorGatingDefaultOff`（无属性；`@NopTestProperty(nop.core.module.disabled-module-names=nop-auth)`）：断言 ModuleManager 含 `nop-actuator`（L1 成立）且 version 2.0、容器无 `nopActuatorRuntime` bean、`IGraphQLEngine.getSchemaLoader().getBizObjNames()` 不含 `NopActuator`、执行 `NopActuator__testProbeA` 得到平台未知操作错误。（实跑通过；平台错误为 `nop.err.biz.unknown-biz-obj-name`，断言只要求 `nop.err.biz.*`/`nop.err.graphql.*` 且非 `nop.err.actuator.*`。）
- [x] `Feature`：`TestActuatorGatingL2Only`（`nop.actuator.enabled=true` + 禁用 nop-auth 模块）：断言 runtime bean 存在、`NopActuator` 仍不存在、探针操作不存在。（实跑通过。）
- [x] `Feature`：`TestActuatorGatingSingleEndpoint`（`enabled=true` + `test-probe-a.enabled=true` + 禁用 nop-auth 模块）：断言 `NopActuator` 的操作集合含 `testProbeA`、不含 `testProbeB`，且 `testProbeA` 可经 `IGraphQLEngine` 调用成功。（实跑通过，meta.endpoint=testProbeA。）
- [x] `Feature`：`TestActuatorGating`（`enabled=true` + 两个探针都开启 + `nop.actuator.rate-limit.permits-per-second=1` + 禁用 nop-auth 模块；`@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE)`）：用 `ManualClock` 注册固定时钟（`@AfterEach` 恢复 `CoreMetrics.defaultClock()`），断言两个操作都存在；执行探针 A 成功并断言 meta（endpoint、generatedAt 等于固定时钟值、warnings 缺省空、redactedCount 0）；断言 `NopActuator` 没有 mutation 操作；在 `nop.debug` 未设置时全部可调用；断言 `nop.auth.service-public` 的配置值仍为空/缺省 false（actuator 未隐式写入）。限速为 1/s 时每个测试方法必须使用**独立的新用户 id**，只有专门的限流用例允许同一用户连续两次调用，避免方法间共享限流状态导致顺序相关的假失败。（实跑：14 tests 全绿。）
- [x] `Feature`：`TestActuatorAccessGuardAuthEnabled`（`enabled=true` + `test-probe-a.enabled=true` + 禁用 nop-auth 模块；`@NopTestConfig(enableActionAuth = OptionalBoolean.TRUE)`）：admin 调用成功；非 admin 得到**平台**授权错误（断言错误码以 `nop.err.auth.` 或 `nop.err.graphql.` 开头且不是 `nop.err.actuator.*`，对应设计 §5.2 优先级表第 1 行），探针体未执行。checker 缺失 + auth=true（表第 3 行）由守卫单元测试（守卫不读开关）覆盖，本计划不额外起容器。（实跑：2 tests 全绿。）
- [x] `Proof`：守卫链在真实 GraphQL 入口上成立（`@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE)`）：管理员调用成功；非管理员调用得到 `nop.err.actuator.permission-denied`（证明全局 action 鉴权关闭时守卫仍生效）；无用户上下文得到 no-auth；每次拒绝后端点体的“已调用”标志保持 false。（证据：`TestActuatorGating.testAdminCallSucceedsThroughGuard`/`testNonAdminRejectedByGuardAndBodyNotExecuted`/`testNoUserRejectedByGuard`。）
- [x] `Proof`：限流在真实入口上成立：同一用户连续两次立即调用，第二次得到 `nop.err.actuator.rate-limited`；换一个新用户首次调用成功（按用户隔离）。（证据：`testRateLimitPerUser`/`testRateLimitIsolatedByUser`。）
- [x] `Proof`：预算在真实入口上成立：请求 maxBytes 很小时结果被截断且 meta.truncated 为 true；不传 maxBytes 时使用模块上限；maxBytes 为 0 或负数得到 invalid-argument。（证据：`testBudgetTruncation`/`testDefaultBudgetDoesNotTruncateSmallResult`/`testNonPositiveMaxBytesRejected`。）
- [x] `Proof`：`classify` 的 base 与 in-memory 分支在真实 VFS 上成立：普通路径分类为 base；经 `updateInMemoryLayer` 安装 `InMemoryResourceStore`（含 `InMemoryTextResource`）后该路径分类为 in-memory，测试后 `updateInMemoryLayer(null)` 移除且后续分类回到 base。（证据：`TestActuatorGating.testClassifyBaseAndInMemoryOnRealVfs`；不替换全局 VFS 实例。）
- [x] `Proof`：`TestActuatorNoPublicPath`（plain JUnit 5，不启动容器）：经 classloader 读取 _vfs/nop/auth/beans/auth-service.beans.xml（nop-auth-service 的 test scope 资源）得到 publicPaths/authPaths/servicePaths/defaultPublic；断言没有 public 条目匹配任何 `/r/NopActuator_*` 路径或 actuator 前缀、`/r/*` 与 `/graphql*` 同时在 auth 与 service 列表；用该列表构造 `AuthFilterConfig` 并断言 `isPublicPath("/r/NopActuator__models")==false`、`isPublicPath("/graphql")==false`；断言 publicPaths 中不存在 actuator 前缀字符串。（实跑通过：资源缺失会显式失败，不跳过。）
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` exit 0（0 findings）；`node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0；`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。（实跑：hollow 0 findings exit 0；import-order 42 files 0 errors；doc-links 0 errors。）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 五个门控/授权类全绿，矩阵覆盖：默认无操作；只开 L2 无操作；只开 A 时 A 有 B 无；A+B 都开时两者都有（跨类对比证明“关闭某端点只移除该操作”）；auth 开启时平台错误优先。（证据：模块套件 92 tests 全绿；五个类 TestActuatorGatingDefaultOff/L2Only/SingleEndpoint/Gating/AccessGuardAuthEnabled 分别覆盖矩阵各行。）
- [x] L1 由 ModuleManager 的 `nop-actuator` 条目证明；L2 由 runtime bean 存在性证明；L3 由操作集合证明。
- [x] **端到端验证（Anti-Hollow）**：同一测试内从 `IGraphQLEngine.newRpcContext`/`executeRpc` 入口 → 探针 BizModel → 基类流水线 → 守卫 → 限流 → 预算 → 带 meta 的结果完整跑通；非管理员/无用户路径在守卫处终止且端点体未执行。
- [x] **接线检查**：探针 bean 确实由 `app-actuator.beans.xml` 的 runtime bean（`on-bean`）与自身 `if-property` 共同门控；runtime 的守卫与限流器被真实请求调用（不以类型存在代替）。（证据：只开 A 时 B 不存在；限流/守卫拒绝由真实入口产生类型化错误。）
- [x] **无静默跳过**：拒绝全部抛类型化错误；探针未启用时操作不存在（不是返回空结果）；基类无空方法体、无吞异常、无 placeholder 返回。（hollow 扫描 0 findings。）
- [x] 生产主源码 0 个 `@BizModel("NopActuator")`；`app-actuator.beans.xml` 只有 runtime bean（0 个端点 bean）；公开路径断言全部成立。
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` exit 0（或按 Verify Commands L32 的 scoped 结论）：全量 `-am` 当前被共享工作树中另一会话未提交的 `nop-graphql-core` 编辑阻断（`GraphQLWebService.java` 在 try 块外引用 `graphqlSpanScope`，nop-auth-service 编译失败），非本模块失败；scoped 结论：`./mvnw -o -pl nop-dev-tools/nop-actuator test` exit 0（92 tests，0 failures，2026-12-19 15:57）；`node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0；`node ai-dev/tools/check-doc-links.mjs --strict` exit 0；hollow 扫描 exit 0。
- [x] Owner-doc：`docs-for-ai/01-repo-map/module-groups.md` 已登记；docs-for-ai/03-modules/nop-actuator.md 与路由收口归 WI12（显式记录）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI0 依赖为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30），且设计已按 Cross-Cutting #8 重读（§3–§6、§11、§12）。
- [x] 所有 in-scope confirmed live defect 已修复：无 in-scope live defect；F1 属契约漂移，见下条。
- [x] 所有 in-scope confirmed contract drift 已收敛：F1（限流参数非动态）已修复——`acquire` 每次重读 `permits-per-second` 并 `setRate` 保留既有桶，`max-keys` 变化时重建有界缓存；符合设计 §4.3 动态配置契约。其余实现与 §3/§4/§5/§6/§12 一致；探针端点与注册表 bean 断言延后 WI6 均有 Decision 记录。
- [x] 行为/契约结果已达成：模块登记、三层门控矩阵、守卫矩阵、脱敏矩阵、预算/游标/限流、注册表 17 条、零生产端点、零新增公开路径（92 tests 全绿）。
- [x] 必要 focused verification 已完成：单元测试 + 容器门控矩阵 + 端到端探针链路（92 tests）。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift：F1 在本计划内修复，未降级。
- [x] 受影响 owner docs 已同步：`docs-for-ai/01-repo-map/module-groups.md`；docs-for-ai/03-modules/nop-actuator.md 与 `docs-for-ai/INDEX.md` 明确归 WI12。
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成，evidence 写入 `## Closure`（`audit-actuator`，session 9079456b-ae6b-4b82-90a0-7275dce3689a；不得自审）。
- [x] **Anti-Hollow Check**：closure audit 已验证 GraphQL 入口 → 探针 → 守卫 → 限流 → 预算 → meta 在运行时连通（`TestActuatorGating` 端到端用例，不只是类型系统），且无空方法体/静默跳过/no-op 作为正常实现（hollow 扫描 0 findings）。
- [x] `./mvnw -o -pl nop-dev-tools/nop-actuator -am test` exit 0（或按 Verify Commands 记录的 scoped 结论）：全量 `-am` 当前被另一会话未提交的 `nop-graphql-core` 编辑阻断；scoped 结论 `./mvnw -o -pl nop-dev-tools/nop-actuator test` exit 0（92 tests，0 failures，2026-12-19 15:57）。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-dev-tools/nop-actuator` exit 0（42 files，0 errors）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0（0 errors）。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-actuator --severity high` exit 0（0 findings）。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2621-wi5-nop-actuator-skeleton.md --strict` exit 0（closure 时复跑）。
- [x] `ai-dev/logs/` 收口记录与上述状态一致：`ai-dev/logs/2026/12-19.md` 的 WI5 条目已记录执行结果与全量 `-am` 阻断原因；收口证据按 guide rule #27 写在本段（本审计只被允许编辑 plan 文件，日志为共享面，由 coordinator 串行追加）。

## Deferred But Adjudicated

### 8 个 P0 端点与端点级测试

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI5 是基座，设计 §12.1 的 `TestActuatorEndpointsP0`、逐端点脱敏/分页/空数据用例、注册表↔bean 定义的 1:1 断言都以真实端点存在为前提；本计划的基座组件与门控矩阵已独立成立。WI6 依赖本计划（roadmap WI5 → WI6）。
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` M2-WI6（计划尚未建立）

### 差量层 getter 与 `deltaOverrides`

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 差量层公开 getter 由 M3-WI7 交付（`ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`）；`deltaOverrides` 是 WI6 的 P2 端点。本计划不修改 nop-core，也不实现该端点。
- Successor Required: `yes`
- Successor Path: `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（getter）/ M2-WI6（端点）

### actuator owner doc 与文档路由

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: docs-for-ai/03-modules/nop-actuator.md、`docs-for-ai/INDEX.md` 路由与 `docs-for-ai/04-reference/source-anchors.md` 锚点由 roadmap WI12 收口；本计划只做 module-groups 的模块登记。
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` M6-WI12（计划尚未建立）

## Non-Blocking Follow-ups

- nop-ib 日常快路径（`~/nop-ib/bin/ib-run check --paths nop-dev-tools/nop-actuator --json`）：可选加速，不替代 Verify Commands 的 Maven 门；服务不可达或共享工作树在其途改动导致失败时记录具体原因，不作为本模块的反证。
- 离线 `-o` 的成败取决于本机本地仓完整性；若缺 artifact，记录缺失项后按在线形态重跑同一命令，并在 `## Closure` 说明。
- nop-auth-service 的 test scope 资源依赖会让 `-am` 多构建其上游模块（通配 exclusion 只影响测试 classpath，不缩小 reactor）；这是设计 §12.1 classpath 机制的代价，用 scoped 快路径迭代。
- WI6 将消费本计划的注册表、共享类型与基类；探针端点、测试 beans 与“0 个端点 bean”的断言由 WI6 替换为真实端点断言。

## Closure

Status Note: WI5 基座已通过独立 closure audit：模块登记与元数据、三层门控矩阵、fail-closed 管理员守卫、结构化脱敏、有界输出/分页/游标/限流、12 个错误码、§6.4 共享类型与 17 条端点注册表均与设计一致；首轮审计发现的限流动态配置契约漂移（F1）已修复并复验；无剩余 plan-owned in-scope work。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: audit-actuator（独立子 agent；不是 draft-wi5-plan、review-wi5-plan 或 executor-wi5）
- Audit Session: 9079456b-ae6b-4b82-90a0-7275dce3689a
- Evidence:
  - F1 复核（首轮 REJECTED 的唯一阻断项）：`ActuatorRateLimiter` 每次 acquire 重读 `nop.actuator.rate-limit.permits-per-second`（经 `DefaultRateLimiter.setRate` 应用到既有桶，桶保留）与 `max-keys`（变化时在同步块内重建有界 `LocalCache`，旧 generation destroy），符合设计 §4.3「上限、限流参数等 IConfigReference 是动态的，运行期修改即时生效」。新增 `testRuntimeRateChangeAppliesToExistingBucket`（同一实例 1.0→7.0）与 `testRuntimeMaxKeysChangeRebuildsCache`（上限变化重建）全绿。残余：max-keys 变化会重置全部桶，重建窗口内并发请求可能落在旧 generation，均为有界内存 best-effort 的已记录残余（限流不是安全边界，授权由守卫负责）。
  - Exit Criteria PASS：Phase 1–4 各项在 plan 内已勾选并有实跑证据；Phase 5 五个门控/授权类（GatingDefaultOff/L2Only/SingleEndpoint/Gating/AccessGuardAuthEnabled）全绿，L1=ModuleManager 条目、L2=runtime bean、L3=操作集合；端到端 Anti-Hollow 路径 GraphQL `newRpcContext`/`executeRpc` → 探针 BizModel → `AbstractNopActuatorEndpoint` → 守卫 → 限流 → 预算 → meta 在同一测试内跑通，拒绝路径端点体未执行；生产主源码 0 个 `@BizModel("NopActuator")`，`app-actuator.beans.xml` 仅 1 个 runtime bean。
  - Closure Gates PASS：WI0 为 `[x]`（roadmap L30）且设计 §3–§6/§11/§12 已重读；无 in-scope live defect；F1 契约漂移已收敛；行为/契约结果达成（模块登记、门控、守卫、脱敏、预算/游标/限流、17 条注册表、零生产端点、零新增公开路径）；focused verification = 92 tests（单元 + 容器矩阵 + 端到端）；无 in-scope 项被降级到 deferred/follow-up；owner docs = module-groups 登记，nop-actuator.md/INDEX 明确归 WI12；独立审计即本段；Anti-Hollow 与 hollow 扫描 0 findings；import-order exit 0；doc-links exit 0；plan-checklist 收口复跑 exit 0。
  - 测试证据：2026-12-19 15:57 `./mvnw -o -pl nop-dev-tools/nop-actuator test` → BUILD SUCCESS，92 tests，0 failures/errors/skips。全量 `-am` 当前不可行：共享工作树中另一会话未提交的 `nop-graphql-core` 编辑（`GraphQLWebService.java` 在 try 块外引用 `graphqlSpanScope`）导致 nop-auth-service 编译失败；按 Verify Commands L32 记录并采用 scoped 结论。coordinator 早前的 exclusion 运行（`!nop-http-api`）BUILD SUCCESS 14:08 为同一排障形态的旁证（本次未独立复跑）；残余风险是被排除模块以本地仓构件解析、其当前源码未在该轮验证。
  - 静态检查：`check-import-order`（42 files，0 errors）exit 0；`scan-hollow-implementations --severity high`（0 findings，21 main java files）exit 0；`check-doc-links --strict`（0 errors）exit 0；`check-duplicate-error-codes` PASS（2879 codes / 174 files）exit 0。
  - Deferred 分类检查：3 项均为 out-of-scope successor（P0 端点与端点级测试 → WI6；差量层 getter → 2620/WI6；actuator owner doc 与路由 → WI12），无 in-scope live defect 或 contract drift 被降级。
  - `check-plan-checklist --strict` 收口复跑：exit 0（本条写入后最终运行）。

Follow-up:

- 无剩余 plan-owned work。`## Deferred But Adjudicated` 的 3 项由 WI6、2620 与 WI12 承接；`## Non-Blocking Follow-ups` 的记录保持不变。

## Risks And Rollback

- **JVM 全局状态**：CoreInitialization、VirtualFileSystem、BeanContainer、ContextProvider、CoreMetrics 时钟都是进程级全局量。模块 pom 从 Phase 1 起用 `forkCount=1` + `reuseForks=false` 做类级隔离；单元测试对用户上下文、时钟、内存层的替换必须在 `@AfterEach` 恢复（内存层用 `updateInMemoryLayer(null)`，不替换全局 VFS 实例）。
- **容器矩阵成本**：五个门控/授权测试类各自启动一次容器；`-am` 还会构建大量上游模块（含 nop-auth-service 上游）。用 scoped 快路径迭代，最终仍以 `test` 门为准。
- **`-Dtest` + `-am`**：必须带 `-Dsurefire.failIfNoSpecifiedTests=false`。
- **离线构建**：`-o` 依赖本地仓完整；缺失 artifact 时按 Verify Commands 记录并按在线形态重跑。
- **共享工作树**：存在其他会话的未提交变更（含并行执行的 nop-core/WI7 改动）；只改 Targets 文件，禁止 `git add -A`，不得清理他人改动。模块测试被无关在途改动打断时记录模块/错误并裁定，不归因于本计划。
- **脱敏过度 vs 不足**：设计明确选择“宁可过度”；测试必须同时钉住正例与反例（keyboard/monkey/tokenizer），防止过度掩码扩散到普通字段名。
- **公开路径资源**：auth-service.beans.xml 经 test scope jar 的 classpath 读取；资源缺失时测试显式失败（`getResourceAsStream` 为 null → fail），不跳过。nop-auth 模块在容器测试中被禁用，避免其 beans/数据源被初始化。
- **限流桶重置**：缓存条目过期或按 max-keys 淘汰会重置该键的令牌桶（残余，已在 Phase 3 裁定）；限流是有界内存下的 best-effort，不是安全边界（授权由守卫负责）。
- **回滚**：删除 nop-actuator 目录 + 回退 `nop-dev-tools/pom.xml` 一行、`nop-bom/pom.xml` 一条、`docs-for-ai/01-repo-map/module-groups.md` 一行；没有其它模块依赖 nop-actuator，无级联。
