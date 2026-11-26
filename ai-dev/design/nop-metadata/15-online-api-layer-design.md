# 在线 API 层设计（nop-metadata-open）

**范围**：新增 Maven 子模块 `nop-metadata-open`（模型 + 执行 + 发布 + 页面单模块起步）；依赖 `nop-metadata-service`（复用目录模型与 legacy SQL 沙箱）与 `nop-auth`（权限接线）；取数主路径经平台 ORM/EQL（外部数据源动态 querySpace 化，裁定依据见 `ai-dev/analysis/2026-11/2026-11-24-metadata-online-api-orm-route.md`）；不修改 `nop-metadata.orm.xml`（Protected Area）
**状态**：active
**灵感来源**：Palantir Ontology（Object + Link + Action + 发布切片），差异点 = 完全基于数据库模型（目录已登记的实体/字段/Join/指标），不引入独立计算层

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。实现编排见 `ai-dev/backlog/nop-metadata-online-api-roadmap.md`。

---

## 一、设计结论

1. **新建独立模块 `nop-metadata-open`，定位"在线 API 发布层"**：API 定义存数据库、发布即生效（免重启）、权限接 nop-auth；**取数主路径经平台 ORM/EQL**——外部 JDBC 数据源发布时注册为动态 querySpace，目录实体生成动态 xorm 模型，执行复用平台方言、事务与类型映射能力（`IOrmSessionFactory.getDialectForQuerySpace/getQueryExecutor`，`IOrmSessionFactory.java:56,72`；运行时注册原子件现成：`DefaultTransactionManager.addQuerySpace/removeQuerySpace`、`HikariDataSourceFactory`、`JdbcFactory`）。**适用范围**：仅 JDBC 外部源进动态 querySpace——nop-orm-drivers 的 es/mongo/redis 为空壳、tdengine 走 JDBC（2026-11-25 勘误），非 JDBC 外部源保留 withConnection 分支，SQL_VIEW 暂不进动态 querySpace（实体级 sqlText 运行期零消费）。raw SQL 沙箱路径保留为 legacy 直通，不再新增依赖。与 nop-dyn 的分工：nop-dyn 面向平台自身库的动态 ORM 模型，本层面向联邦目录登记的数据 + 无实体服务函数——模型级动态注册复用 nop-dyn 验证过的机制（`LazyLoadOrmModel`/provider 换代），连接级注册为本层新增但非从零造（见 `ai-dev/analysis/2026-11/2026-11-24-metadata-online-api-orm-route.md` P0-P3 落地序列）。
2. **API 对象 = 发布切片 + 权限边界**（Ontology 的 project/API）：新增 `NopMetaApiObject` / `NopMetaApiFunction` / `NopMetaApiFunctionArg` / `NopMetaApiExposure` 四表。实体函数（`NopMetaEntityMethod`）与实体本身不复制，经暴露清单软引用（SSOT）。
3. **输出类型声明与实现分离是平台现成契约，本设计直接消费**：xbiz `<return>` 支持 `graphql:type` 命名类型与内嵌 `<schema>` 结构化声明，二者优先于实现类型（`BizModelToGraphQLDefinition.getType`，`nop-biz/impl/BizModelToGraphQLDefinition.java:328-348`）。运行时行数据以 `List<Map>` 承载，GraphQL 字段级选择对消费者完全可用。**类型化不需要独立 DTO 层**——输出字段发布时从动态 ORM 模型与查询投影派生并固化为声明（见 §3.3），动态 xorm 模型（§一.1）同时承担执行与类型契约两个角色。
4. **无实体服务函数的 implKind 谱系 = eql / catalog-query / sql / composite**：受控原语，主路径 `eql` / `catalog-query` 经动态 querySpace 的 ORM 模型结构化执行（EQL AST 语法层不可表达注入式构造，安全优于黑名单）；`sql` 为 legacy 直通（既有 `MetaMethodSqlValidator` 黑名单沙箱三道水位，仅承接既有 SQL 资产，不再作为推荐路径）；`composite` 为步骤编排。拒绝 `xpl`/`java`（任意代码执行面，沿 14 号设计既有裁定）。**写路径**：单源写（`functionKind=mutation`）M2 按"ORM 能力 + 权限点"开放——写经 ORM 会话走平台惯例（乐观锁幂等、per-querySpace 事务，`IOrmTemplate.java:122-141`；insert 幂等需客户端供主键，见 §3.2），开放前提为该数据源实体具备主键；**跨源编排写永久拒绝**（无跨源事务机制，非权限可解）。
5. **发布 = 原子快照交换**：publish 生成不可变发布快照（自包含 JSON）+ 登记权限资源 + 动态 xorm/薄壳注册；其中准备步骤（权限资源登记、动态注册）均可补偿回滚，最终以单行事务提交快照收口——**任一步失败即触发已 registrations 的补偿注销，现网已发布版本原样保留**（契约详见 §3.4）；**运行时读快照，不读定义行**——草稿态编辑不泄漏到线上，契约是"发布那一刻的类型与行为"。
6. **权限不建平行系统**：定义面 = API 定义实体的 action-auth；运行面 = 发布时自动登记 `NopAuthResource` 功能点 + 函数行级 `roles` CSV 执行器复查（M3 同款双道）；管理界面复用 nop-auth-web 现有角色/授权页。
7. **动态注册机制复用 nop-dyn 验证过的链路**：生成薄壳 xbiz → 内存 VFS 层 → `bizObjectManager` 缓存清除。GraphQL schema 按请求从 BizObjectManager 实时解析（`BizObjectManager.getTypeDefinitions/getObjDef`，`BizObjectManager.java:55,355-389`），新注册的 API 对象立即出现在 schema 与 introspection，无需重建。

## 二、背景与动机

nop-dyn 解决"平台自身库的模型在线定义与发布"（动态 ORM 实体 + 标准 CRUD）；nop-metadata 是联邦式元数据目录，已登记外部数据源、实体、字段、Join、指标、实体方法（M1-M4），但对外暴露停留在**泛化入口**形态（`queryData` / `invokeMethod` / `findEntityPage` 以 `metaEntityId` 为参数）：

- 权限只有实体族粒度（全部实体共享 `NopMetaEntity:query|NopMetaEntity:queryData` 一个权限点），无法按 API/按函数授权；
- 无"发布"语义：`releaseModule` 只是模块状态翻转（`NopMetaModuleBizModel.java:502`，DRAFTING→RELEASED + 事件），不改变外部可访问面；
- 实体方法（M1）挂在实体上，**无实体的服务函数**（跨库聚合、参数化对账查询、多步编排）没有定义位置；
- 消费者看不到类型化 schema（`List<Map>` 返回被当作不透明 JSON）。

14 号设计（`14-entity-methods-design.md` §四）曾拒绝"动态生成 xbiz/bean 注册进平台 BizModelManager"，理由是"GraphQL schema 动态变化、权限面与缓存失效都需要平台级机制配合"。该平台级机制现已由 nop-dyn 验证存在（publish → generateForModule + reloadModel → `setDynamicBizModels` + VFS 内存层，`nop-dyn-service/.../codegen/DynCodeGen.java:440-453`；缓存清除在 `BizObjectManager.java:164-168`），本设计承接其预留的"当目录实体需要被平台 GraphQL 引擎当作一等 bizObj 查询时，再评估该路径"触发条件——但**复用机制、不复用存储路径**（nop-dyn 的动态 ORM 面向平台库；本层的连接级动态 querySpace 注册独立实现，legacy `sql` 直通才走 withConnection + 沙箱）。

### Ontology 概念映射

| Ontology | 本方案承载者 | 状态 |
|---|---|---|
| Object | `NopMetaEntity`（任意 entityKind） | 已有（目录） |
| Property（含派生） | `NopMetaEntityField`（storage/computed/alias） | 已有（M2） |
| Link | `NopMetaEntityJoin` / Relation | 已有 |
| 语义层 | Measure / Dimension / Filter | 已有 |
| Action（实体级） | `NopMetaEntityMethod` + `invokeMethod` | 已有（M1-M3） |
| **Action（服务级，无实体）** | `NopMetaApiFunction` | 本设计新增 |
| **Project / API（发布切片）** | `NopMetaApiObject` + `NopMetaApiExposure` | 本设计新增 |

### 平台机制锚点

| 平台机制 | 位置 | 本设计的消费方式 |
|---|---|---|
| per-querySpace 方言与执行器抽象 | `IOrmSessionFactory.java:56,72`（`getDialectForQuerySpace` / `getQueryExecutor`）；运行时注册 `DefaultTransactionManager.addQuerySpace/removeQuerySpace`（`DefaultTransactionManager.java:114-122`）；连接池 `HikariDataSourceFactory` + `JdbcFactory.newTransactionTemplate` | 外部 JDBC 源动态 querySpace 化的机制基础；方言解析经 `.selector.yaml`（9 个产品），**不命中抛 `ERR_DAO_NO_DIALECT_FOR_DATASOURCE`、无 generic 回退**——不支持的产品在 publish 校验显式失败（fail-loud） |
| ORM 写能力（save/乐观锁/批量） | `IOrmTemplate.java:122-141`；per-querySpace 事务 `TableReferenceExecutor.java:70-103` | M2 单源写经 ORM 会话走平台惯例（主键幂等、逻辑删除、批量上限） |
| 动态模型注册（模型级） | `DynCodeGen.java:121,440-453`（`reloadModel`：updateInMemoryLayer + `setDynamicBizModels`）；缓存清除 `BizObjectManager.java:164-168` | 目录 → xorm / 薄壳 xbiz 生成的机制模板；连接级动态注册为本层新增 |
| xbiz `<return graphql:type="...">` 命名类型 / `<schema>` 内嵌结构化声明，优先于实现类型 | `nop-kernel/nop-xdefs/.../biz/xbiz.xdef:64-67`；`nop-biz/impl/BizModelToGraphQLDefinition.java:328-348`（getType：graphql:type → schema → generic type 三级） | 发布时从实现派生输出字段，生成 `<schema>` 声明；运行时 Map 承载 |
| 命名类型注册表 | `nop-graphql-core/.../schema/TypeRegistry.java:81-89` | 跨函数复用实体行类型（可选优化，首版每函数内联 schema） |
| GraphQL schema 按请求实时解析 + introspection 实时拼装 | `BizObjectManager.java:55,355-389`（`getTypeDefinitions` / `getObjDef` 实时解析） | 发布/下线即时生效，无 schema 重建 |
| 动态 bizObj 注册 + 缓存清除（nop-dyn 验证链路） | `DynCodeGen.java:440-453`（VFS 内存层 + `setDynamicBizModels`）+ `BizObjectManager.java:164-168`（缓存清除）；`NopDynModule.xbiz:20-35`（publish mutation 先例） | 本层发布动作的实现模板 |
| 输出列类型推断（LIMIT 0 + ResultSetMetaData） | `SqlViewFieldTypeInferrer`（plan 2026-07-18-0900-1 先例） | sql 类函数发布时推断输出字段类型 |
| SQL 沙箱双侧同源 | `MetaMethodSqlValidator`（M3，save-time `method-impl-invalid` + query-time `method-sql-unsafe`） | `sql` 步骤直接复用；publish-time 第三道重验 |
| 受限表达式求值 | `ExprFeatures.SIMPLE`（M2 计算属性先例：禁 import/new/语句/lambda） | composite 的 expression 步骤 |
| 行级 roles 检查 | `NopMetaEntityMethodBizModel`（M3，`method-role-denied`） | 函数行级 roles 同款 |
| action-auth 默认权限串 + DB 资源合并 | `ReflectionBizModelBuilder.java:364`；`SiteMapProviderImpl.java:116-130`（静态 XML + DB 动态合并） | 发布时登记 `NopAuthResource`，合并链自动生效 |
| 联邦取数分派 | `TableReferenceExecutor.java:62-133`（entity 走平台事务连接 / external、sql 走 `withConnection`） | 仅 legacy `sql` 直通路径仍走此单点；`eql` / `catalog-query` 主路径经动态 querySpace 的 ORM query executor |
| soft-FK 弱引用先例 | `NopMetaQualityResult.checkpointId`（无 DB FK、删除不级联、运行时解析） | 暴露清单/函数对实体、数据源的引用形态 |

## 三、核心设计

### 3.1 数据模型（四表，独立 `nop-metadata-open.orm.xml`）

**`NopMetaApiObject`**（表 `nop_meta_api_object`）——发布单元：

| 列 | 语义 |
|---|---|
| `apiObjectId` | 主键（seq） |
| `apiObjectName` | 全局唯一（UK），小驼峰标识符；发布时校验与平台已注册 bizObj 名不冲突，且不得落在平台保留命名空间（`Nop*` 等前缀拒绝） |
| `displayName` / `description` | 展示与文档 |
| `status` | dict `meta/api-status`：`draft` / `released` / `offline`（下线） |
| `publishedVersion` | 发布版本号（每次 publish +1） |
| `publishedSnapshot` | 不可变发布快照（mediumtext，自包含 JSON：成员定义 + 派生输出类型 + 权限点清单）；**运行时唯一事实源** |
| `roles` | API 级行角色限制（CSV，空 = 不限制） |
| `sourceKind` + 审计五件套 + `extConfig` | 沿目录惯例（`extConfig` 预留限流/缓存等横切配置位） |

**`NopMetaApiFunction`**（表 `nop_meta_api_function`）——无实体服务函数：

| 列 | 语义 |
|---|---|
| `functionId` / `apiObjectId` | 主键；归属 API 对象（FK，cascadeDelete） |
| `functionName` | 对象内唯一（UK `(apiObjectId, functionName)`）；小驼峰；不得与平台标准 action 名冲突（复用 `RESERVED_METHOD_NAMES` 名单） |
| `functionKind` | dict `meta/api-function-kind`：`query` / `mutation`（首版执行器对 mutation 显式拒绝，仅保留语义位） |
| `implKind` | dict `meta/api-impl-kind`：`eql` / `catalog-query` / `sql` / `composite` |
| `implSource` | `sql`：带 `?` 占位符的单条 SELECT；`eql`：EQL 查询文本（经动态 querySpace 模型校验）；`composite`：步骤编排 JSON；`catalog-query` 不用此列（结构化列承载） |
| `dataSourceId` | `sql` 类必填，软引用 `NopMetaDataSource`（须 ACTIVE，发布时对应 querySpace）；`catalog-query`/`composite` 为空；`eql` 可绑定目标数据源（缺省走该实体的 querySpace） |
| `querySpec` | `catalog-query` 的结构化定义（TreeBean + joinId + measures/dimensions 选择，JSON） |
| `returnType` | 文档性契约（generic-type 字符串，沿 M1 惯例） |
| `outputFields` | 显式输出字段声明（JSON，可选）；发布时优先于自动推断 |
| `roles` / `disabled` / `sourceKind` / 审计五件套 / `extConfig` | 同上惯例 |

**`NopMetaApiFunctionArg`**（表 `nop_meta_api_function_arg`）：与 `NopMetaMethodArg` 同构（`argName` 方法内 UK、`argType`、`mandatory`、`defaultValue`、`displayName`）。

**参数定义形态：行式 SSOT + 多视图转换**。参数以行为唯一事实源（每参数独立定义、各带元数据）；平台原生同构先例为 xbiz `BizActionArgModel`（`xbiz.xdef:56-62`：name/mandatory/displayName/type/graphql:type/description + 每参数 `<schema>`）。不采用"整体 `{}` GraphQL 文本"作为存储形态——解析成本不构成障碍（Nop 自有 parser：`GraphQLDocumentParser` + ANTLR 语法 `nop-service-framework/nop-graphql/nop-graphql-core/model/antlr/GraphqlSDL.g4`，AST 含 `GraphQLInputDefinition`/`GraphQLDirective`，`GraphQLDocumentHelper.parseObjectDefinitions` 已可解析对象定义，需要新解析入口时扩展 parser）；行式 SSOT 的真实依据是：argName 唯一性由 DB UK 承载（M1 先例）、行级审计 diff 与管理页表格编辑天然适配、跨函数参数查询可 SQL 直达、与 `NopMetaMethodArg` 保持同构以复用校验/执行代码。

- **类型语法**：`argType` 直接采用 GraphQL 类型语法子集（平台内建标量 + `[]` 列表 + `!` 非空修饰）；文本形态中的 `!` 与行上 `mandatory` 列双向映射，行上 `mandatory` 是唯一事实源。执行器按 `argType` 对 JSON 入参做标量强转（泛化 `invokeApi` 入口的兜底校验）。
- **复杂输入**：单参数本身是复杂输入对象时，该参数行内声明其结构化 schema（对齐 xbiz arg `<schema>` + `graphql:inputType` 形态），不把嵌套结构拆成多层表。
- **视图与转换（有方向性）**：行 → GraphQL SDL 片段视图为无损生成（`!` ↔ mandatory、`= default` ↔ defaultValue、`"""doc"""` ↔ description）；SDL → 行经 `GraphQLDocumentParser` 回解析（解析入口不足时扩展框架 parser，本模块禁止手写 GraphQL 解析），转换有损：SDL 不可表达的元数据（displayName 等）保持行上现值不变、不静默清空；SDL 中未知 directive 首版显式拒绝（不静默丢弃），携带元数据的 directive 词汇表（如 `@meta(displayName:...)`）为可选增强。行视图是全量元数据编辑面，SDL 片段视图是专家快速建参/粘贴面。
- **对外暴露形态与存储解耦**：消费者看到的参数形态由发布薄壳决定——v1 平铺为 GraphQL field arguments（引擎默认形态）；参数多、需分组或跨函数复用时薄壳生成命名 input type（`SalesQueryInput!` 形态，预留语义位，复用声明经 `extConfig` 登记）。存储形态不随对外形态变化。

**`NopMetaApiExposure`**（表 `nop_meta_api_exposure`）——实体暴露清单：

| 列 | 语义 |
|---|---|
| `exposureId` / `apiObjectId` | 主键；归属 API 对象（cascadeDelete） |
| `metaEntityId` | 软引用目录实体；**实体本身不复制**（SSOT） |
| `exposeKind` | dict `meta/api-expose-kind`：`std-crud-ro`（合成只读查询入口）/ `data`（queryData/聚合）/ `methods`（该实体已注册方法经 API 面暴露） |
| `alias` | 该实体在 API 面的别名（可选，避免实体名冲突） |

**与 `releaseModule` 的关系**：`NopMetaModule.releaseModule` 保持既有状态语义不变（目录治理生命周期）；本层的 publish/unpublish 是 API 面的独立动作，挂在 `NopMetaApiObject` bizObj 上。二者不互相驱动。

### 3.2 无实体函数的 implKind 谱系

| implKind | 语义 | 校验与执行机制 |
|---|---|---|
| `eql`（主路径） | 目录实体上的 EQL 查询（过滤/投影/关联/分页），经动态 querySpace 的 ORM 模型执行 | 安全面 = 编译期三道：方言函数**白名单**（未注册函数 `ERR_EQL_UNKNOWN_FUNCTION` 直接拒绝，`EqlTransformVisitor.java:1682-1690`）+ 语句类型白名单（只放行 SELECT，`CompiledSql.getStatementKind`）+ 禁用列级 `sqlText` 裸片段出口（残余面：CTE 别名直出未 escape，`AstToSqlGenerator.java:1232-1234`）；单条 EQL 强制单 querySpace（跨库应用层合并，沿 01 基线 D5）；输出类型从编译产物 `CompiledSql.getDataSetMeta` 派生（编译期即得每列 StdDataType/StdSqlType） |
| `catalog-query` | 保存的结构化查询：目录实体上的过滤（TreeBean）+ 可选 joinId / measures / dimensions，参数按名绑定进 filter 占位 | 无 SQL 文本，结构化定义由既有 `queryJoinData` / `queryAggregation` 执行器校验执行；跨实体跨库能力继承目录 Join/聚合的既有裁定（同库下推、跨库内存合并、limit 契约 AR-09） |
| `sql`（legacy 直通） | 对绑定数据源的单条参数化 SELECT，承接既有 SQL 资产 | save-time + publish-time + query-time 三道 `MetaMethodSqlValidator` 同源沙箱（黑名单形态，仅维持、不新增依赖）；绑定数据源经 `withConnection` + 既有 SSRF 防御链；参数绑定顺序契约沿 M3 |
| `composite` | 有序步骤编排：每步 ∈ {eql, catalog-query, sql, expression}，步骤输出命名变量，末步返回 | 每步独立过各自校验（eql/catalog-query 结构化、sql 沙箱、expression `ExprFeatures.SIMPLE`）；发布时校验步骤 DAG 无环、变量引用存在、末步类型已知；内存边界沿跨库合并既有上限配置 |
| `xpl` / `java` | 任意代码 | **拒绝**（14 号设计既有裁定的延伸：任意代码执行面不进入数据驱动的 API 模型；表达力缺口优先扩受控原语） |
| 单源写（M2） | `functionKind=mutation`，对单 querySpace 内实体的 insert/update/delete | 经 ORM 会话执行，走平台写惯例（乐观锁 + 逻辑删除 + 批量上限）；权限粒度到函数级权限点；**开放前提**：目标数据源实体具备主键（publish 校验清单项）；幂等边界：update/delete 由乐观锁保证，insert 幂等要求客户端提供主键或显式豁免（自增主键重试会重复建行，WI9 落地时按此实现）；跨源编排写**永久拒绝**（无跨源事务机制，与权限无关） |

### 3.3 输出类型声明：声明与实现分离

类型化路径**以动态 ORM 模型为类型契约**，分两层：

1. **派生**：publish 时对每个函数/暴露入口派生输出字段——`eql` 从编译产物 `CompiledSql.getDataSetMeta/getFieldMetas` 派生（编译期即给出每列 StdDataType/StdSqlType，免费且精确）；`catalog-query` 从 measures/dimensions 选择结构化派生；`sql`（legacy）复用 `SqlViewFieldTypeInferrer` 思路（LIMIT 0 + ResultSetMetaData 实测推断）；`composite` 取末步类型。定义侧 `outputFields` 显式声明优先于推断。外部实体映射前提：目录 `externalColumns` 需补类型归一（`StdSqlType.fromJdbcType` 回填）与主键采集（现状 `syncExternalTables` 只存原生 TYPE_NAME、不采 PK）。
2. **固化**：派生结果写入发布快照，生成薄壳 xbiz 的 `<return><schema>` 声明（`graphql:type` 命名类型留作跨函数复用同一实体行类型的后续优化）。运行时执行器返回 `List<Map>`，GraphQL 引擎按声明类型做字段解析与字段级选择（`BizModelToGraphQLDefinition.getType` 的声明优先语义 + graphql-java PropertyDataFetcher 的 Map 取值）。

**类型契约的时效语义**：消费者看到的字段与类型 = 发布那一刻的快照，草稿态的 SQL/定义修改不影响线上类型；重新 publish 才换约。推断失败的函数显式发布失败（不静默降级为无类型），除非定义侧显式声明了 `outputFields`。

### 3.4 发布状态机

```
publish(apiObjectName):
  1. 校验：定义完整性（必填、引用存在且 ACTIVE）；eql/catalog-query 步骤经动态
     querySpace ORM 模型校验；sql/composite-sql 步骤沙箱重验；composite 步骤 DAG 无环
     + 变量引用闭合；mutation 函数目标实体主键存在（M2）；输出类型派生（3.3）；
     apiObjectName 与已注册 bizObj 无冲突
  2. 组装不可变快照 JSON（成员定义 + 派生类型 + 权限点清单 + 版本号）
  3. 登记权限资源（3.6）
  4. 生成动态 xorm 模型（目录 → xorm，注册到对应动态 querySpace）+ 薄壳 xbiz →
     内存 VFS → bizObjectManager 缓存清除（机制沿 DynCodeGen.java:440-453 + BizObjectManager.java:164-168）
  5. 单行事务：publishedSnapshot 覆盖 + publishedVersion+1 + status=released
     + NopMetaModelChangedEvent 事件（changeSource=api-publish）
  失败路径：步骤 1-2 无副作用；步骤 3/4 产生可见副作用（权限资源、动态注册）但
  **均可补偿**——任一步失败即执行补偿（停用已登记权限资源、注销已注册 xorm/薄壳
  + 缓存清除），快照事务（步骤 5）未提交，现网已发布版本原样保留；步骤 5 自身失败
  同样触发步骤 3/4 补偿。发布持 per-API 锁（沿 checkpoint 运行标记先例），
  并发发布第二次 fail-fast。

**动态 querySpace 生命周期**：querySpace 按 `dataSourceId` 共享（非 per-API）。
- **注册时机**：该数据源首次被发布引用时注册（惰性，publish 步骤 4）；目录实体
  自身的目录查询可经同一注册（与 API 面共享 refcount）。
- **引用计数**：refcount = 引用该 querySpace 的已发布 API 对象数 + 依赖它的目录
  活动特性（catalog 侧使用计规则在 WI0 spike 中定稿）；unpublish/下线仅递减。
- **注销条件**：refcount 归零时注销 DataSource 与 querySpace；注销在发布锁外异步
  执行，在飞查询由连接池 drain（超时上限沿数据源连接配置）。
- **失败一致性**：注销失败不阻塞 status=offline（幂等重试），残留 querySpace 由
  下一次同数据源 publish 复用；注销动作发 `NopMetaModelChangedEvent`
  （changeSource=queryspace-unregister）留审计。

unpublish(apiObjectName):
  移除动态 xorm / 薄壳注册 + 缓存清除 + 权限资源停用 + status=offline；快照保留（审计）；
  querySpace refcount 递减、归零时按生命周期规则注销（见上）
```

### 3.5 暴露形态与命名契约

- **薄壳委托**：生成的 xbiz 每个函数一个入口，函数体为单行受控委托 `MetaApiInvoker.invoke(apiObjectName, functionName, args)`——薄壳无用户逻辑；用户逻辑只在 DB 定义行，运行时经快照 + 执行器复查（args 校验、roles、沙箱三道水位中的 query-time 道防线在执行器内）。
- **泛化兜底入口**：`NopMetaApiObject__invokeApi(apiName, functionName, args)` 恒可用（调试面 + 未发布薄壳场景的降级面），执行同一执行器。
- **GraphQL 命名**：bizObj 名 = `apiObjectName` 本身（`salesApi__regionSales` 形态），发布时查重；暴露入口命名 `<alias>__findEntityPage` 等（避开平台标准 action 名，沿 M4 合成入口命名先例）。

### 3.6 权限

| 面 | 机制 |
|---|---|
| 定义面（谁能建/改/发布 API） | `NopMetaApiObject` 等定义实体的 action-auth（平台既有链路，部署开启 `nop.auth.enable-action-auth`） |
| 运行面（谁能调已发布 API） | publish 时按函数/暴露入口自动登记 `NopAuthResource` 功能点（权限串 = `apiObjectName:query\|apiObjectName__functionName` 形态）；unpublish 停用；nop-auth 静态 XML + DB 资源合并链自动生效 |
| 执行面（defense-in-depth） | 函数行级 `roles` CSV 执行器复查（`api-role-denied`，M3 同款：无登录态内部调用放行，GraphQL 入口由 action-auth 兜底） |
| 管理界面 | 复用 nop-auth-web 角色管理 / assign-auth / 资源管理页；本模块仅提供按 API 对象过滤的只读视图（后续按需） |

不为 metadata 单独建权限模型或权限表——那会制造第二事实源与平行校验链。

### 3.7 安全契约

- **主路径结构化安全**：`eql` / `catalog-query` 经 ORM 模型结构化执行，注入式构造在 AST 层不可表达，不依赖黑名单枚举。
- **沙箱水位不降低**：legacy `sql` / composite-sql 步骤的沙箱实现与 M3 同源单点（不复制黑名单）；publish-time 重验使"save 后校验器水位提升"能阻断旧定义发布。
- **写面受控**：单源写仅经 ORM 会话（主键 + 乐观锁幂等，平台写惯例），按函数权限点授权，目标实体必须有主键；跨源编排写永久拒绝。
- **错误面不泄漏**：执行失败错误 param 只带 apiObjectName/functionName/错误类别，不回显 SQL、表名、参数值（沿 M3 契约）；日志只记 sqlHash。
- **连接面封闭**：sql 步骤只能在函数绑定的 ACTIVE 数据源连接上执行，无 JDBC URL 注入面。
- **写边界**：首版（M1）只读；M2 起单源写经 ORM 会话按权限点开放（见 §3.2）；跨源编排写与任意代码执行面永久拒绝。
- **审计**：发布/下线/调用失败事件沿 `MetaModelChangedEventPublisher` 既有机制；调用成功审计（谁在何时调了什么）属网关横切能力，`extConfig` 预留位，首版不做。

### 3.8 模块结构与依赖

- 单 Maven 子模块 `nop-metadata-open`（模型 + dao + service + 页面一体，规模大了再拆），依赖 `nop-metadata-service`（目录模型、联邦执行器、legacy SQL 沙箱、解析器）、`nop-auth-api`（权限资源登记接口）与平台 ORM 层（`nop-orm` / `nop-dao`：动态 querySpace 注册、EQL 执行、方言）。
- 自带 `nop-metadata-open.orm.xml`；对 `nop_meta_entity` / `nop_meta_data_source` / `nop_meta_entity_method` 一律软引用（无 DB 外键、删除不级联、运行时 requireXxx 解析），**不触碰 `nop-metadata.orm.xml`**。
- 租户化（沿 nop-dyn tenant BizModel provider 形态）为 follow-up，首版不做。

## 四、拒绝了什么

| 被拒方案 | 理由 |
|---|---|
| raw SQL 沙箱作为取数主路径（原首版方案） | 丢失平台方言/类型映射/结构化安全能力，形成第二套查询引擎；黑名单校验安全水位劣于 EQL 结构化路径。已降级为 legacy 直通（裁定见 `ai-dev/analysis/2026-11/2026-11-24-metadata-online-api-orm-route.md`） |
| 扩展 nop-dyn 支持外部数据源（同模块硬改） | nop-dyn 面向平台自身库；本层复用其动态注册**机制**（reloadModel + setDynamicBizModels），但连接级动态 querySpace 注册独立实现，不搅动两个模块的安全模型 |
| 首版整层禁止 DML（原方案）→ 改为分阶段能力开放 | 单源写经 ORM 会话的能力（主键幂等、per-querySpace 事务、批量上限）平台现成，禁写理由大部分不成立（见 analysis 议题二拆解）；权限控制取代整层禁止 |
| 跨源编排写（composite 内跨 querySpace 写步骤） | 无跨源事务机制（平台事务 per-querySpace，无 2PC），属 Saga/补偿事务问题，非权限可解，不属 metadata API 层职责；**永久拒绝** |
| `NopMetaEntityMethod.entityId` 改可空以容纳无实体函数 | 污染实体聚合语义与 cascadeDelete；无实体函数是 API 对象的成员，不是实体的成员 |
| 单表多态函数表（ownerType + 两个可空 FK） | UK/级联/校验全要写 NULL 豁免逻辑；平行同构表 + 执行器代码复用更廉价（M1 单表判别列裁定的适用边界是"同一聚合内的两类方法"，跨聚合不适用） |
| `implKind=xpl/java`、webhook 出站调用 | 任意代码执行面 / SSRF 新面；受控原语组合已覆盖主需求 |
| API 定义多版本并存（v1/v2 同时在线） | 首版单活跃版本（快照 + 版本号）；多版本路由属网关能力，需求出现时再立项 |
| 平行权限系统 / 独立权限配置界面 | nop-auth 校验链 + 管理界面现成；平行系统 = 第二事实源 + 重复校验链 |

## 五、与已有设计的关系

- `14-entity-methods-design.md`：本设计承接其 §四 被拒方案"动态生成 xbiz/bean 注册"的再评估触发条件；实体方法与 API 函数保持两个聚合，执行器与沙箱代码复用、数据模型不合并。
- `01-architecture-baseline.md` §七 拒绝清单："所有查询走现有 ORM/连接层、不引入新 Driver 抽象"——本层取数主路径回到平台 ORM/EQL 单点（动态 querySpace 复用 `IOrmSessionFactory` 抽象，不新增 Driver 层）；仅 legacy `sql` 直通保留 `TableReferenceExecutor` 的 `withConnection` 路径。
- `10-event-model.md`：发布/下线复用 `NopMetaModelChangedEvent`（changeSource 扩展 `api-publish`/`api-offline`），不新增事件类型。
- `13-entity-unification.md`：暴露清单引用的是归一后的 `NopMetaEntity`（任意 entityKind）。
- 实现编排：`ai-dev/backlog/nop-metadata-online-api-roadmap.md`。
