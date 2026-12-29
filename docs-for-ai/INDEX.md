# Nop Entropy AI 文档索引

> **派生视图，以各 owner doc 为准**：本页只承担路由职责；规则正文、模块清单、能力契约的 canonical owner 是 `02-core-guides/`、`03-runbooks/`、`03-modules/`、`00-start-here/` 下被链接的文档，以及 `docs-for-ai/00-start-here/truth-and-precedence.md`（SSOT 规则）。
>
> **受众与定位**
> 本目录描述 Nop 平台的 API 模式、约定和默认规则。主要面向**使用 Nop 平台构建业务应用**的开发者和 AI，也适用于需要理解平台使用模式的平台开发者。文中出现的源码路径为 nop-entropy 仓库内部锚点参考。
>
> 如果你是在**开发 nop-entropy 平台本身**，过程记录和开发计划在 `ai-dev/` 目录。

`docs-for-ai/` 是 nop-entropy 仓库中唯一有效的平台使用文档目录。

对于日常开发任务：

1. 只读 `docs-for-ai/`。
2. 不读 `docs/`。
3. 不读其他非 `docs-for-ai/` 文档目录。
4. 一般也不直接读源码；如果 `docs-for-ai/` 仍不足以回答问题，优先基于 `04-reference/` 提供的锚点做 LSP / definition lookup。

> **硬停止规则**
> 不允许手工修改任何生成物。
> 包括所有以下划线开头的文件（如 `_*.xml`、`_*.java`、`_*.xmeta`、`_app.orm.xml`、`_service.beans.xml`）以及 `_gen/` 目录下的所有文件。
> 如需改变这些文件的结果，只能修改源模型、Delta、非下划线保留层文件或 codegen 模板，然后重新生成。

## 推荐查找顺序

1. 先看本页
2. 在 `nop-entropy` 仓库内开发平台时看 `00-start-here/project-context.md`；在外部应用项目中工作时看 `00-start-here/application-project-defaults.md`
3. 再看 `03-runbooks/` 中最贴近当前任务的手册
4. 需要理解默认规则时，看 `02-core-guides/`
5. 需要理解当前仓库结构时，看 `01-repo-map/`
6. 需要确认实现锚点或符号定义时，看 `04-reference/`

## 默认规则（摘要，以各 owner 为准）

- 先模型，再 Delta，最后 Java；不手改生成物（`_gen/`、`_*.java`、`_*.xml`、`_*.xmeta` 等）。详见 `02-core-guides/model-first-development.md` 与 `02-core-guides/delta-customization.md`。
- 服务层默认（Entity/DTO 取舍、`CrudBizModel`、事务默认、`@Inject` 可见性）以 `02-core-guides/service-layer.md` 为准；事务入口矩阵见 `03-runbooks/transaction-boundaries.md`。
- 构建与再生成以 `02-core-guides/incremental-build.md` 为准。

## 按开发阶段入口

| 开发阶段 | 必读入口 | 核心规范 |
|----------|---------|---------|
| **模型设计** | **`00-required-reading-model-design.md`** | `02-core-guides/orm-model-design.md` |
| **后台开发** | **`00-required-reading-backend.md`** | `02-core-guides/service-layer.md` |
| **前台开发** | **`00-required-reading-frontend.md`** | `02-core-guides/frontend-rendering-pipeline.md`（通用）、`02-core-guides/flux-rendering.md`（Flux，默认）、`02-core-guides/xpl-escaping-reference.md`（表达式转义） |
| **权限开发** | **`02-core-guides/auth-and-permissions.md`** | 同左（操作权限、数据权限、菜单资源） |
| **单元/集成测试** | **`00-required-reading-testing.md`** | `02-core-guides/testing.md` |
| **E2E 测试** | **`00-required-reading-e2e-testing.md`** | `02-core-guides/e2e-testing.md` |

## 快速路由

| 任务 | 首选文档 |
|------|----------|
| **模型设计** | **`00-required-reading-model-design.md`**（模型设计必读总入口） |
| **后端服务开发** | **`00-required-reading-backend.md`**（后端必读总入口） |
| **前端页面开发** | **`00-required-reading-frontend.md`**（前端必读总入口） |
| **单元/集成测试** | **`00-required-reading-testing.md`**（测试必读总入口） |
| **调试诊断** | **`04-reference/debugging-checklist.md`**（按症状索引根因） |
| **E2E 测试** | **`00-required-reading-e2e-testing.md`**（E2E 测试必读总入口） |
| **E2E 测试排障** | **`02-core-guides/e2e-testing-troubleshooting.md`**（常见失败模式与根因） |
| 获取项目当前状态快照 | `00-start-here/project-context.md` |
| **获取平台全局心智模型（是什么/分层/请求流/Delta）** | **`00-start-here/platform-overview.md`** |
| 可观测默认（Micrometer Prometheus v1 / OTel 不回钉政策） | `02-core-guides/observability-defaults.md` |
| 在外部 Nop 应用项目中工作 | `00-start-here/application-project-defaults.md` |
| **后端开发教训速查（nop-app-erp 实战返工，ORM/权限/模块/服务测试前必读）** | **`00-start-here/application-project-pitfalls-backend.md`** |
| **前端页面教训速查（nop-app-erp 实战返工，页面/E2E 前必读）** | **`00-start-here/application-project-pitfalls-frontend.md`** |
| **从零创建外部应用项目（冷启动：nop-cli 获取/使用、项目骨架、最小配置、启动验证）** | **`03-runbooks/bootstrap-new-application.md`** |
| **在平台仓库里安装/使用 nop-cli，或配置 Java lint 门禁（注册全局命令、已知问题）** | **`03-runbooks/nop-cli-and-lint-gate.md`** |
| **已有应用工程内新增业务域模块（ORM→骨架→action-auth 菜单→页面→i18n→冒烟→聚合）** | **`03-runbooks/bootstrap-new-domain-module.md`** |
| 理解业务应用的完整开发闭环 | `02-core-guides/application-development-workflow.md` |
| 理解文档冲突优先级、内容归属（SSOT）、stale 处理 | `00-start-here/truth-and-precedence.md` |
| 理解整体仓库结构 | `01-repo-map/module-groups.md` |
| 判断一个业务模块怎么分层 | `01-repo-map/domain-module-pattern.md` |
| 找模型、页面、测试、模块入口 | `01-repo-map/where-things-live.md` |
| 从模型开始开发 | `02-core-guides/model-first-development.md` |
| **开发 Word 文档模型相关能力（OfficeDocModel 模型分层、能力矩阵、docx 解析/生成契约、模板语义内嵌规则、范围硬边界）** | `02-core-guides/word-document-model.md` |
| **判断业务代码能否直接写 SQL（raw SQL 豁免场景、`orm()` 即 EQL、EQL 算术括号/别名大小写坑）** | `02-core-guides/model-first-development.md`（"直接 SQL 的使用边界"章节） |
| 理解 ORM 模型设计规范（stdDataType/stdSqlType、主键策略、关系设计） | `02-core-guides/orm-model-design.md` |
| **分片扩容（N→M）/ 同构机房迁移的数据搬迁编排（五状态机、P0 位点钉定、写停止关、三级校验）** | `02-core-guides/data-migration.md` |
| **跨模块引用其他模块的实体（主数据/业务单据）、关联查询、条件过滤怎么做** | `02-core-guides/cross-module-entity-reference.md`（四种机制：本模块实体 / `notGenCode` 外部实体引用 / `ext:baseClass` Delta 扩展 / 纯外键 + `I*Biz`） |
| 理解 EQL 语法、`<eql>` 与 `<sql>` 区别、数据库兼容性（空字符串转 NULL、VARCHAR 自动提升 CLOB、Dialect 特性标志、AST 改写管线 `IEqlAstTransformer`、SQL-92 函数语法 POSITION/SUBSTRING/EXTRACT/TRIM 与 day/hour 等遮蔽放开、`IN` 列表长度门禁与方言能力门/死标志台账、NULL 三值语义谓词 `IS [NOT] DISTINCT FROM`/`IS [NOT] TRUE/FALSE/UNKNOWN` 与 Oracle 展开 transformer、分页 FETCH FIRST/OFFSET..FETCH NEXT 与 NULLS FIRST/LAST、rollup/cube/grouping 分析函数、日期时间函数族 lastDay/weekofyear/dayofweek/dateTrunc、`FOR UPDATE NOWAIT/SKIP LOCKED`、`FROM (VALUES …)` 表源、`AT TIME ZONE` 时区转换、upsert 批量原语 `IJdbcTemplate.upsertBatch`） | `02-core-guides/eql-and-database-compatibility.md` |
| **理解 DQL（Dimensional Query Language）结构化维度查询：QueryBean 编程、主子表维度对齐、`<query>` 标签** | **`02-core-guides/dql-query.md`** |
| 理解逻辑删除（`deleted` / `delVersion` / 恢复 / 唯一键冲突处理） | `02-core-guides/logical-deletion.md` |
| 理解多租户机制（自动过滤、自动填充、临时切换、跨租户保护） | `02-core-guides/tenant-model.md` |
| **配置读写分离（一写多读从库负载均衡/故障冷却）**、理解读写判定矩阵与一致性契约、sql-lib `readOnly` 标注 | `02-core-guides/datasource-and-readwrite-splitting.md` |
| **配置 ORM 分片（useShard 实体分片路由：内置算法/缺分片键 fail-fast/DDL N 表展开）**、理解绑定校验、fan-out 执行引擎（`missing-shard-policy: fanout` 全局开关/资格边界/归并语义分级/一致性契约） | `02-core-guides/orm-sharding.md` |
| 理解模块系统（`_module` 文件、moduleId/moduleName 规则、发现生命周期、app.module.yaml 格式、启禁用配置） | `02-core-guides/vfs-and-resource-resolution.md`（"模块发现与注册"章节） |
| 理解外部应用从 design 到模型、生成、BizModel、测试、联调的默认顺序 | `02-core-guides/application-development-workflow.md` |
| 判断应用项目本地 docs 与 docs-for-ai 的边界 | `02-core-guides/application-project-docs-and-domain-design.md` |
| 理解 ORM 模块级菜单图标 / `module-meta.json` / TOPM 传播 | `02-core-guides/model-first-development.md` |
| 编写 BizModel / 服务层逻辑 | `02-core-guides/service-layer.md` |
| 日常编译/测试反馈（AI 快路径 `nop-ib check`、回退与回滚开关） | `02-core-guides/incremental-build.md` |
| 理解 GraphQL / API 暴露方式 | `02-core-guides/api-and-graphql.md` |
| 理解 API 模型（*.api.xml）与代码生成（API 接口 vs SPI、生成物清单） | `02-core-guides/api-model-and-codegen.md` |
| 理解 RPC 机制、分布式代理（/px/）、IRpcService、token 转发 | `02-core-guides/rpc-and-distributed-rpc.md` |
| 判断领域逻辑和 DDD 落位 | `02-core-guides/domain-logic-and-ddd.md` |
| 理解跨切面架构原则（聚合根与表、模块依赖方向、DSL优先等） | `02-core-guides/architecture-principles.md` |
| 做业务实现时，判断应优先利用哪些 Nop 可扩展机制 | `06-extensibility/how-to-use-extensibility-in-business-implementation.md` |
| 理解平台级可扩展设计（XDef/XDSL/Delta/元编程/保留层） | `06-extensibility/platform-extensibility-mechanism.md` |
| 用 nop-wf 观察平台可扩展机制如何落地 | `06-extensibility/nop-wf-as-example.md` |
| 判断 DTO / JSON / message bean 写法 | `02-core-guides/dto-json-and-message-beans.md` |
| 判断报表和通知集成默认路线 | `02-core-guides/reporting-and-notification-integration.md` |
| 判断 IoC 注入和配置写法 | `02-core-guides/ioc-and-config.md` |
| 理解 `@cfg:` / `@i18n:` 等 `@`-prefix value resolver（YAML/JSON/XML DSL 加载阶段一次性求值） | `02-core-guides/value-resolvers.md` |
| 理解模型加载后的 `INeedInit` 初始化约定 | `02-core-guides/model-init-and-ineedinit.md` |
| 判断错误处理和错误码写法 | `02-core-guides/error-handling.md` |
| **理解工作流 XML 配置（step/transition/action/assignment）** | **`02-core-guides/workflow-configuration.md`** |
| **构建审批流（串签/并签/会签/驳回/抄送等）** | **`03-runbooks/build-approval-flow.md`** |
| **让业务实体具备审批能力（use-approval tag、IApprovableBiz、objMeta 流程配置、wf 回调）** | **`03-runbooks/enable-approval-on-entity.md`**（设计原理见平台设计文档中的可审批实体集成设计） |
| 判断并发控制与事务边界 | `02-core-guides/concurrency-and-transactions.md` |
| 查询当前仓库代码风格 | `02-core-guides/code-style.md` |
| 理解外部应用模块开发 | `02-core-guides/external-app-development.md` |
| 编写或维护应用项目业务 owner docs | `02-core-guides/application-project-docs-and-domain-design.md` |
| 理解页面生成管线（框架无关） | `02-core-guides/frontend-rendering-pipeline.md` |
| 定制 view / page 页面（快速参考） | `02-core-guides/view-and-page-customization.md` |
| **查 form layout DSL 完整语法（分组、折叠、Tab、跨列、查询运算符）** | **`02-core-guides/layout-syntax-reference.md`** |
| Flux 渲染细节（默认且唯一受支持的渲染框架） | `02-core-guides/flux-rendering.md` |
| **AMIS 遗留状态（deprecated）：amis 相关文件清单、legacy jar 引入方式、`render-mode=amis` 回退** | **`04-reference/amis-legacy-deprecation.md`** |
| Flux 渲染细节 | `02-core-guides/flux-rendering.md` |
| **flux.yaml 页面文件（Flux 模式下优先覆盖 page.yaml）** | **`02-core-guides/flux-rendering.md`**（「flux.yaml 页面文件」章节） |
| **Xpl 表达式转义规则（所有上下文速查）** | **`02-core-guides/xpl-escaping-reference.md`** |
| 查复杂页面 DSL 配置模式 | `02-core-guides/page-dsl-pattern-catalog.md` |
| 查外部应用页面 DSL 示例代码片段 | `02-core-guides/external-app-examples.md` |
| 理解认证与权限控制 | `02-core-guides/auth-and-permissions.md` |
| 调试与排障 | `02-core-guides/debugging-and-diagnostics.md` |
| **启用/调用运行时内省端点（actuator：门控、授权、脱敏、端点发现）** | **`03-modules/nop-actuator.md`** |
| 理解 VFS 路径解析与资源加载 | `02-core-guides/vfs-and-resource-resolution.md` |
| 做 Delta 定制 | `02-core-guides/delta-customization.md` |
| 编写 XDef / XDSL 文件 | `02-core-guides/xdef-and-xdsl.md` |
| 理解 XDef/XDSL 中 union schema 的 subtype 路由与校验规则 | `02-core-guides/xdef-and-xdsl.md` |
| **理解子节点 `x:extends` 的隐式 replace 语义（子节点写 `x:extends` 后父继承同名子节点为何不生效）** | **`02-core-guides/xdef-and-xdsl.md`**（「子节点 `x:extends` 的隐式 `replace` 语义」章节） |
| **为无 xdef 的 JSON/YAML（i18n.yaml、legacy amis 页面等）做差量合并；理解 `DeltaJsonLoader` 与 `XDslExtender` 两条链路的关系** | **`02-core-guides/xdef-and-xdsl.md`**（「无 xdef 的并行 JSON 合并链路」章节） |
| 理解 XLang / XPL / xrun / xgen 基本写法 + XScript 语法与 `xpl\`...\`` 标签模板 + **xbiz action source 内置变量**（`svcCtx`/`$context`/`thisObj`/全局变量） | `02-core-guides/xlang-and-xpl-basics.md` |
| **接入 java 生成类后端（构建任务 `XlangJavaGenTask` + 双清单产物 + `_gen/` 落盘 + 漏跑诊断 `require-manifest` + truffle 镜像排除/native 部署）** | **`02-core-guides/xlang-and-xpl-basics.md`**（「构建集成与新模块接入（java 生成类后端）」章节） |
| **理解/关闭编译期类型检查（`nop.xlang.type-inference.enabled` 缺省开启、WARN 形态 `nop_xlang_type_inference_error`、关闭方法与承诺边界）** | **`02-core-guides/xlang-and-xpl-basics.md`**（「编译期类型检查（Type Inference）」章节） |
| 使用 / 修改 `io.nop.xlang.xpath` XPath 选择器或 `io.nop.xlang.xt` XT Transform（xpath 语法与 `$xxx` operator、xt 规则指令、import/inherits、错误码清单） | `02-core-guides/xpath-and-xtransform.md` |
| 定制 index.html 扩展注入 | `02-core-guides/index-html-extensions.md` |
| **使用/扩展 `io.nop.commons.cache`（`ICache` 原子性契约、5 类实现矩阵、`EhcacheCache`/`HazelcastCache` 的 `getConfig()==null` 能力判定、`LocalCacheProvider` 热刷新、`IConfigRefreshable` 驱动链与守卫判定坑）** | **`03-modules/nop-commons-cache-contract.md`** |
| **开发/使用全栈语义级录制与确定性回放（record.* 控制面、三层采集、Recording Bundle 导出、H2 回放器）** | **`03-modules/nop-devtools-recorder.md`** |
| 编写测试 | `02-core-guides/testing.md` |
| **运行 nop-metadata 不变式门禁（silent-swallow / unique-key / sensitive-literal / limit / silent-wrong-result 五条硬门禁 + CI 接入 + baseline 对账棘轮）** | **`02-core-guides/invariant-guards.md`** |
| 编写 E2E 测试 | `02-core-guides/e2e-testing.md` |
| E2E 测试排障 | `02-core-guides/e2e-testing-troubleshooting.md` |
| 修改流处理引擎（nop-stream） | `03-modules/nop-stream.md`（owner doc：模块路由 + 运维契约）+ `01-repo-map/module-groups.md`（nop-stream 子模块） |
| `docs-for-ai/03-modules/nop-message.md` | nop-message 消息服务 |
| **使用 nop-stream 构建流作业（DataStream API / XDSL `.stream.xml` / 状态与计时器 / 分布式部署 / 触发语义对照 Spark-Flink）** | **`03-modules/nop-stream-user-guide.md`** |
| **选择 nop-stream 连接器（file/message/jdbc/debezium/batch 能力矩阵：交付语义/并行度/恢复语义；SPI 注册中心类型名与维护/探测入口）** | **`03-modules/nop-stream-connectors.md`** |
| **CDC 生产化操作（Debezium snapshot→增量、offset 恢复重放、schema 演进边界、故障排查）** | **`03-modules/nop-stream-cdc-cookbook.md`** |
| **使用 nop-stream-sql 声明式 SQL 接口（`<sql>` 元素/schema/纳入面与不支持清单/执行语义）** | **`03-modules/nop-stream-sql.md`** |
| **nop-stream 版本迁移（XDSL Delta 演进 / 状态格式变更 / reshard / 版本策略）** | **`03-modules/nop-stream-migration-guide.md`** |
| **nop-stream 快速起步（脚手架生成 + 3 入门拓扑：最小链路/窗口聚合+keyed state/CEP）** | `nop-stream/quickstart/README.md`（仓库侧脚手架：`generate.sh`/`verify.sh`） |
| CEP 模式匹配开发 | `01-repo-map/module-groups.md`（nop-stream-cep） |
| 检查点/状态管理机制 | `01-repo-map/module-groups.md`（nop-stream-runtime） |
| nop-stream 指标/Prometheus/REST 运维/健康/告警/重置/治理 | `03-modules/nop-stream.md`（指标名表、REST 契约、健康状态机、告警配置键、运维手册速查） |
| **提交前校验 nop-stream 作业（conf-validate 字段级校验 / dry-run 连通性探测 / 凭据引用 `credential:{id}#{field}` 与明文边界）** | `03-modules/nop-stream.md`（「提交前校验」「凭据引用与明文边界」节：命令、分层语义、exit code、逐族探测能力表） |
| 新建实体 | `03-runbooks/create-new-entity.md` |
| 新增字段或校验 | `03-runbooks/add-field-and-validation.md` |
| 新增字典或常量 | `03-runbooks/add-dict-and-constants.md` |
| 模型变更后重新生成 | `03-runbooks/change-model-and-regenerate.md` |
| 给既有字段全链改名（orm/view/Java/生成物/迁移脚本，nop-cli refactor + gen-migration 四步工作流） | `03-runbooks/rename-field-full-workflow.md` |
| 调试生成链路或生成文件 | `03-runbooks/debug-codegen-and-generated-files.md` |
| 排查 `module-meta.json`、页面菜单或 TOPM 图标生成结果 | `03-runbooks/debug-codegen-and-generated-files.md` |
| 查后台页面开发路线图 | `03-runbooks/admin-page-development-roadmap.md` |
| 写 BizModel 方法 | `03-runbooks/write-bizmodel-method.md` |
| 构造可跨类/跨环境复用的测试夹具包（观测式导出/manifest/校验/分层导入/验收——导出+导入+验收全链） | `03-runbooks/fixture-bundle.md` |
| **功能实现总流程（端到端 checklist）** | **`03-runbooks/feature-implementation-checklist.md`** |
| 创建 Request / Response DTO | `03-runbooks/create-request-response-dto.md` |
| 新增跨模块 Biz 接口 | `03-runbooks/add-cross-module-biz-interface.md` |
| 选择 Entity / BizModel / Processor | `03-runbooks/choose-entity-bizmodel-processor.md` |
| 实现复杂业务流程 | `03-runbooks/implement-complex-business-flow.md` |
| 理解 Record Mapping（字段映射、类型转换、条件校验、gateway `bodyMapping`） | `02-core-guides/record-mapping.md` |
| 自定义查询 | `03-runbooks/custom-query-with-querybean.md` |
| 扩展 CRUD 钩子 | `03-runbooks/extend-crud-with-hooks.md` |
| 新增 BizLoader 字段 | `03-runbooks/add-bizloader-field.md` |
| 通过 Delta 扩展 API 返回字段 | `03-runbooks/extend-api-with-delta-bizloader.md` |
| 构建树形 CRUD 页面 | `03-runbooks/build-tree-crud-page.md` |
| 构建关联子表 Drawer 页面 | `03-runbooks/build-related-drawer-page.md` |
| 构建 Tabs 工作台页面 | `03-runbooks/build-tabs-workspace-page.md` |
| 构建设计器或专用编辑器页面 | `03-runbooks/build-designer-or-special-page.md` |
| 让字段从模型落到页面 | `03-runbooks/make-field-reach-page.md` |
| 给页面增加子表编辑 | `03-runbooks/add-child-table-editor-to-page.md` |
| 给页面增加业务动作按钮 | `03-runbooks/add-page-business-action.md` |
| 用 Delta 覆盖平台页面 | `03-runbooks/override-platform-page-with-delta.md` |
| 给后台页增加导出或批量操作 | `03-runbooks/add-export-or-batch-operations.md` |
| 给字段换复杂自定义控件 | `03-runbooks/replace-field-with-complex-control.md` |
| 给页面增加运行态或关联页 | `03-runbooks/add-runtime-or-related-page.md` |
| 构建完整后台工作台页面 | `03-runbooks/build-admin-workspace-page.md` |
| 用 Delta 替代直接修改 | `03-runbooks/prefer-delta-over-direct-modification.md` |
| 处理事务边界 | `03-runbooks/transaction-boundaries.md` |
| 非 BizModel 场景访问 ORM（定时任务、监听器等） | `03-runbooks/non-bizmodel-orm-access.md` |
| 处理错误码和异常 | `03-runbooks/error-codes-and-nop-exception.md` |
| 写测试用例 | `03-runbooks/write-tests.md` |
| 写容器内集成测试 | `03-runbooks/write-integration-test-with-noptestconfig.md` |
| 在测试中补 mock bean | `03-runbooks/add-test-mock-bean.md` |
| 查询常用 Java helper | `04-reference/common-java-helpers.md` |
| 查询安全 API | `04-reference/safe-api-reference.md` |
| **BizModel 方法自检清单**（写 BizModel 前后逐项核对） | **`04-reference/bizmodel-method-selfcheck.md`** |
| 理解服务接口的异步调用（CompletionStage 变体） | `04-reference/async-service-guide.md` |
| **选择可复用业务模块** | **`03-modules/reusable-modules-overview.md`**（总览 + 场景→模块路由） |
| 理解 nop-treesitter（纯 Java tree-sitter 运行时：架构 / 恢复语义 / 性能） | `03-modules/nop-treesitter.md` |
| **分析一段 shell 命令（AI Agent 执行前：证明型拆分 / 字面量收割 / heredoc 提取 / 动态构造标记 / 路径抽取 / 结构化摘要）** | **`03-modules/nop-treesitter.md`**（"shell 分析语义层"一节，含可证明/不可证明边界与三条使用限制） |
| 理解 nop-refactor（纯 Java tree-sitter 运行时：架构 / 恢复语义 / 性能） | `03-modules/nop-refactor.md` |
| **使用 tree-sitter 解析（直接 API / NopIoC provider / GraphQL @BizQuery / 自定义语法注册）** | **`03-modules/nop-treesitter.md`**（快速开始）+ `nop-tools/nop-treesitter/README.md`（用户指南） |
| **在无系统 Git 环境让 AI 编程工具工作（PATH 覆盖部署 / CLI 子命令与退出码契约）** | `03-modules/nop-git.md`（§二 CLI 部署） |
| **平台内 Java 集成 Git（IGitRepositoryService / worktree / deny 语义）** | `03-modules/nop-git.md`（§三 API + §四 策略） |
| **配置 nop-git 策略（policy.yaml 五维规则 / observe-enforce / 审计）** | `03-modules/nop-git.md`（§四；设计裁定见 AI 开发记录区 design 目录） |
| **HTTP Git 服务端（GitServlet / 服务端分支保护）** | `03-modules/nop-git.md`（§五） |
| **平台 IoC 注入 IGitRepositoryService（gitIocFactory）** | `03-modules/nop-git.md`（§六） |
| 理解 nop-bytecode（字节码分析通道：架构 / 内核 / 性能基线） | `03-modules/nop-bytecode.md` |
| **使用字节码发现流 CLI（report-only 诊断 / JSON 输出 / 退出码语义）** | **`03-modules/nop-bytecode.md`**（快速开始）+ `nop-tools/nop-bytecode/README.md`（模块指南） |
| **jar 条目级 patch（create/apply/merge、签名与信任、dry-run、流式限额）** | `03-modules/nop-artifact-patch.md`（+ `nop-tools/nop-artifact-patch/README.md` 模块指南） |
| 理解 nop-duckdb（数据文件与本地库的进程内分析执行层：配置 / 执行层 API / task step / 单写者与内存约束 / 分析侧接入） | `03-modules/nop-duckdb.md` |
| **用 DuckDB 做 CSV/Parquet 分析或 nop-task SQL 步骤编排（执行层 API / task step 输入输出 / 第二数据源路由 / 单写者与写边界硬约束）** | **`03-modules/nop-duckdb.md`** |
| 理解 nop-auth（认证/权限/多租户） | `03-modules/nop-auth.md`（多租户核心机制见 `02-core-guides/tenant-model.md`，MFA 两阶段登录见同文件"多因子验证（MFA）"章节 + 操作级 MFA（敏感操作二次验证）见同文件"操作级 MFA"章节 + 角色级强制策略与受限会话见同文件"角色级强制策略与受限会话（W13）"章节 + 邮件验证码因子与可信设备豁免见同文件"邮件验证码因子（W15）"/"可信设备（记住此设备，W15）"章节 + `02-core-guides/auth-and-permissions.md`"两阶段登录（MFA）"章节） |
| 理解 nop-sys（字典/序列号/编码规则/锁/事件） | `03-modules/nop-sys.md` |
| **生成业务编码 / 单据编号（CodeRule）** | **`03-runbooks/generate-business-code.md`**（模式 `{@year}{@seq:5}` + `tagSet="code"` autoExpr 自动集成 + Sequence 并发模型） |
| **记录字段级变更日志 / 字段级审计** | **`03-runbooks/audit-field-changes.md`**（实体加 `tagSet="audit"` 自动记 old→new 到 `NopSysChangeLog`，默认启用） |
| **用 ORM 拦截器实现应用层 trigger / 拦截所有写路径** | **`03-runbooks/orm-interceptor-trigger.md`**（`IOrmInterceptor` + `orm-interceptor.xml` 配置式回调，trigger 概念与选型） |
| **生成报表 / 单据打印（含套打）** | **`03-runbooks/generate-report.md`**（XPT 单元格展开语法 + 数据集 + 三种输出 xlsx/pdf/html + 套打 `ExcelImage.print=false` + 调用范例） |
| **理解 Record Mapping DSL（`when`/`mandatory`/`schema`/`itemMapping`/gateway `bodyMapping`）** | **`02-core-guides/record-mapping.md`** |
| 理解 nop-report（报表引擎） | `03-modules/nop-report.md` |
| **在报表中渲染图表（ECharts 静态渲染）/ 直接渲染 ChartModel 或 option JSON 为 PNG/SVG** | **`02-core-guides/chart-static-render.md`**（模块边界、字体配置、双入口、opt-in 接入、xlsx 原生路径边界） |
| 理解 nop-rule（规则引擎：决策树/矩阵、二重 DSL、Excel 编辑） | `03-modules/nop-rule.md` |
| 理解 nop-constraint（对象树约束模型：ConstraintModel 编译/求值/proof/xdef authoring） | `03-modules/nop-constraint.md` |
| 理解 nop-task（任务/逻辑流） | `03-modules/nop-task.md`（含 xbiz 绑定、事务模型、VFS 动态更新、step 写法、与 nop-wf/BizModel/状态机/nop-rule 的分工） |
| 用 task flow 编排复杂业务流程 | `03-modules/nop-task.md`（xbiz action 绑定 task flow，或 Java 调 ITaskFlowManager） |
| 理解 nop-wf（工作流/BPM） | `03-modules/nop-wf.md` + `06-extensibility/nop-wf-as-example.md`（作为平台可扩展机制案例） + `02-core-guides/workflow-configuration.md`（配置参考） + `03-runbooks/build-approval-flow.md`（审批流构建） + `03-runbooks/enable-approval-on-entity.md`（实体审批能力集成；架构背景见平台设计文档中的可审批实体集成设计） |
| 理解 nop-batch（批处理） | `03-modules/nop-batch.md` + `02-core-guides/batch-dsl.md`（DSL 配置参考）+ `04-reference/xdefs/batch.xdef`（DSL 权威定义） |
| 理解 nop-job（定时任务：本地模式 + 分布式模式） | `03-modules/nop-job.md` |
| 理解 nop-ai（AI 集成/LLM/Agent/RAG） | `03-modules/nop-ai.md` |
| **AI 网关 + 透明账号切换（failover：两种形态配置/模型类路由/规则策略/指标/成本维度——分时段计价 + 预算感知选路）** | **`03-modules/nop-ai-gateway.md`** |
| agent 经网关接入（opencode/dsh/zcode baseURL+token 配置样例） | `03-modules/nop-ai-gateway-agent-onboarding.md` |
| 理解 nop-credential（加密凭证库/行级敏感数据加密/ICredentialProvider） | `03-modules/nop-credential.md`（与 `@sec:` 配置加密的边界见 `02-core-guides/ioc-and-config.md`） |
| 理解 nop-dyn（动态表单/实体） | `03-modules/nop-dyn.md` |
| 理解 nop-file（文件上传下载与存储机制） | `03-modules/nop-file.md` |
| 理解 nop-retry（分布式重试：幂等三元组 / 死信重放 / 回调开关） | `03-modules/nop-retry.md` |
| 理解 nop-tcc（TCC 分布式事务） | `03-modules/nop-tcc.md` |
| **使用/配置数据库 schema 迁移引擎（CLI 9 子命令 / 账本与回滚 / migration.xdef 编写 / `nop.orm.schema-owner` 配置 / 从旧文档迁移）** | **`03-modules/nop-db-migration.md`**（owner doc） |
| 理解 nop-metadata（联邦式元数据 / BI 语义层 / 血缘 / 质量 / 对账） | `03-modules/nop-metadata.md`（含 I*Biz 接口契约 + 5 大功能场景 + 失败路径显式化原则） |
| 理解 nop-code 模块（代码索引与分析） | `03-modules/nop-code.md` |
| **运行 nop-code CLI（headless 索引/导出/图/符号/资源依赖）** | **`03-modules/nop-code.md`** |
| **理解 nop-plugin（plugin 框架：单层六态生命周期/插件级依赖/coeffect/兼容双轨/getService 代理/定义级命令路由/HMR/SHA256 校验）** | **`03-modules/nop-plugin.md`** |
| **使用 nop-network（IHttpClient 文件上传双模式/断点续传下载/摘要校验；MQTT 下行推送/订阅路由/IMessageService 桥接）** | **`03-modules/nop-network.md`** |
| 查实现锚点 / 符号定义 | `04-reference/source-anchors.md` |
| **查术语定义（BizModel/XBiz/Delta/x:extends/路径前缀等单句释义）** | **`04-reference/glossary.md`** |
| 查看代码示例（ORM 源模型/Entity/BizModel/IBiz/beans 注册/应用配置/Delta） | **`05-examples/README.md`** |
| 维护 AI 文档 | `90-maintenance/maintenance-rules.md` |

## 目录角色

| 目录 | 作用 |
|------|------|
| `00-start-here/` | AI 默认规则、全局反模式与平台总览 |
| `01-repo-map/` | 当前仓库结构、模块分组、文件位置 |
| `02-core-guides/` | 规范主干，回答“默认应该怎么做” |
| `03-modules/` | 可复用业务模块文档，回答"这个模块能做什么、怎么用" |
| `03-runbooks/` | 任务型手册，回答“这件事具体怎么做” |
| `04-reference/` | 速查、实现锚点与术语表，回答“需要看哪个类/方法定义、某术语什么意思” |
| `06-extensibility/` | 平台级可扩展设计，回答“为什么很多能力可以外置到 DSL / Delta / 元编程” |
| `90-maintenance/` | 文档治理规则，不是日常开发入口 |
| `05-examples/` | 精简代码示例，回答"各类文件实际长什么样" |

## 当前项目的关键认知

- 这是一个根 `pom.xml` 驱动的大型 Maven 多模块仓库。
- 业务模块普遍遵循 `model -> codegen -> dao -> meta -> service -> web -> app -> api` 的骨架。
- `nop-auth`、`nop-job`、`nop-task`、`nop-wf`、`nop-ai` 是最适合用来理解这套骨架的代表模块。
- `nop-kernel`、`nop-core-framework`、`nop-persistence`、`nop-service-framework` 是框架主干。
- `nop-runner/` 是 CLI / runner 入口（`nop-cli` uber-jar 构建产物在 `nop-runner/nop-cli/` 模块的 target/ 目录，提供 `gen`/`validate`/`convert`/`rg`/`lint`/`refactor`/`jq`/`diff`/`db-migration` 等 25 个子命令；全局安装用 `bash tools/install-cli.sh`，用法与 Java lint 门禁见 `03-runbooks/nop-cli-and-lint-gate.md`，外部项目里的用法见 `03-runbooks/bootstrap-new-application.md`）；`nop-demo/` 和 `demo/` 是示例入口。
- `docs/theory/` 下的论文与技术报告属于研究/论证材料，不是开发 AI 的默认规范入口；出现解释歧义时，不要把其中术语直接当作 `docs-for-ai/` 级别的开发规则。
- `nop-stream/` 是流处理引擎子模块组（13 个子模块，与 `nop-stream/pom.xml` `<modules>` 一一对应），权威口径见 `01-repo-map/module-groups.md` nop-stream 条目。

## 外部应用项目规则

- 在 `nop-app-*` 这类外部应用项目中，业务事实、产品语义、计划、日志、验证命令和项目级约束留在应用项目本地 `docs/`。
- Nop 应用开发通用规则、owner-doc 边界、领域设计方法和实现落位规则集中维护在本目录。
- 默认先读应用项目本地 requirement/design/architecture 确认业务事实，再回到本目录选择 Nop 实现路径。
- 入口：`00-start-here/application-project-defaults.md` 与 `02-core-guides/application-project-docs-and-domain-design.md`。

## 当 `docs-for-ai` 仍有歧义时

1. 先继续在 `docs-for-ai/` 内查找对应 guide、runbook 和 reference。
2. 再看 `04-reference/source-anchors.md` 里的实现锚点。
3. 如果还不够，优先通过 LSP / definition lookup 查看锚点对应的类、接口、方法签名。
4. 只有在文档维护或阻塞性例外场景下，才直接读取少量源码，并应回补 `docs-for-ai/`。

## 下一步

- 只想开始干活：先看 `00-start-here/ai-defaults.md`。
- 需要定位该改哪里：看 `01-repo-map/where-things-live.md`。
- 已经知道任务类型：先看 `03-runbooks/README.md`，前端页面任务优先看 `03-runbooks/admin-page-development-roadmap.md`。
- 需要继续维护这套文档：看 `90-maintenance/maintenance-rules.md`。
