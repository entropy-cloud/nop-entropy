# 仓库模块分组

当前仓库是一个根 `pom.xml` 驱动的 Maven 多模块工程。

AI 不需要一开始记住所有模块名，但必须知道应该先去哪个层级找答案。

## 根模块的主要分组

| 分组 | 主要路径 | 作用 |
|------|---------|------|
| 基础内核 | `nop-kernel/` | 代码生成、XLang、核心 API、基础工具。JSON 查询支持面由 `nop-kernel/nop-jpath` 承担（fastjson 兼容 JSONPath + JPath 门面的 SPI 求值桥接）。无 03-modules owner doc |
| 核心框架 | `nop-core-framework/` | IoC、Config、Boot、Plugin、Security、Log。Plugin 子模块组：`nop-plugin-api`（插件实现者契约）、`nop-plugin-manager`（插件加载与生命周期编排、HMR）、`nop-plugin-support`（jar 轨兼容基类）。使用文档见 `03-modules/nop-plugin.md` |
| 持久化 | `nop-persistence/` | DAO、ORM、DB Migration、DBTool、数据搬迁编排（`nop-orm-migration`：分片扩容与同构机房迁移的状态机编排器；使用文档 `02-core-guides/data-migration.md`） |
| 服务框架 | `nop-service-framework/` | BizModel、GraphQL、Gateway |
| 典型业务模块 | `nop-auth/`、`nop-job/`、`nop-task/`、`nop-wf/` | 最标准的业务骨架样板 |
| 宿主集成（双宿主） | `nop-spring/`（web-starter/core-starter/proxy/file/delta 等）、`nop-quarkus/`（web/core-starter/file 等） | Spring Boot 与 Quarkus 双宿主适配。nop-host 无 03-modules owner doc；并发契约以 `04-reference/source-anchors.md` 的 `HOST-CC-001` 锚点为准 |
| 可复用业务模块 | `nop-sys/`、`nop-report/`、`nop-rule/`、`nop-batch/`、`nop-dyn/`、`nop-file/`、`nop-credential/`、`nop-retry/`、`nop-tcc/`、`nop-metadata/` | 系统管理、报表、规则、批处理、动态表单、文件、凭证、重试、分布式事务、联邦式元数据。详见 `03-modules/` |
| AI 子系统 | `nop-ai/` | AI 相关的 model/codegen/dao/meta/service/web/app 以及 agent、skills、toolkit、tools。分层职责速查见下方「nop-ai 分层速查」表；使用文档见 `03-modules/nop-ai.md` |
| Runner / CLI | `nop-runner/`、`scripts/` | CLI、runner、命令入口 |
| 集成与运行时外围 | `nop-spring/`、`nop-quarkus/`、`nop-network/`、`nop-integration/` | 宿主集成与运行环境支持 |
| 集群基础设施 | `nop-cluster/` | 选主（`nop-cluster-core` elector）、服务发现与注册（nacos/hazelcast）、Sentinel 限流、集群 RPC。无 03-modules owner doc；并发契约以 `04-reference/source-anchors.md` 的 `CLUSTER-CC-001` 锚点为准 |
| 测试与示例 | `nop-autotest/`、`nop-demo/`、`demo/` | 测试基建、demo、模板 |
| WIP 实验模块 | `nop-code/` | 多语言代码索引与智能分析服务。子模块：`nop-code-core`（通用模型与图数据结构）、`nop-code-flow`（执行流追踪、变更分析、死代码检测）、`nop-code-lang-java/python/typescript/go/rust/csharp`（语言适配器）、`nop-code-codegen`、`nop-code-service`（BizModel 与索引服务）、`nop-code-cli`（headless 进程入口）、`nop-code-api`、`nop-code-dao/meta/web/app`（标准 Nop 分层）。已加入根 pom.xml modules。使用文档见 `03-modules/nop-code.md` |
| 通用图算法库 | `nop-graph/` | 通用图接口与算法库。子模块：`nop-graph-api`（图接口与结果类型，零外部依赖）、`nop-graph-core`（BFS/PageRank/TarjanSCC 等算法实现，依赖 JGraphT）。供 `nop-code`、未来可供 `nop-wf`/`nop-task`/`nop-stream` 复用。无 03-modules owner doc；并发与资源契约以 `04-reference/source-anchors.md` 的 `GRAPH-CC-001`/`LEIDEN-CC-001` 锚点为准 |
| 流处理引擎 | `nop-stream/` | 分布式流处理引擎。13 个子模块，与 `nop-stream/pom.xml` `<modules>` 一一对应（core/runtime/cep/flow/sql/rocksdb/format-avro/connector 及 connector-batch/jdbc/debezium/kafka/fraud-example）；逐子模块职责见 owner doc `03-modules/nop-stream.md`「模块路由」节，能力边界与限制（CEP 生产使用限 Memory 后端）见其「能力边界与限制」节，逐连接器能力见 `03-modules/nop-stream-connectors.md`。仓库内不存在 `nop-stream-flink` / `nop-stream-checkpoint` 子模块。JMH 性能基准位于 `nop-benchmark/nop-benchmark-stream`，运行方式见 nop-benchmark README。 |
| 开发者工具链 | `nop-tools/` | 开发者/AI 编程工具链聚合分组：`nop-rg`（ripgrep 等价内容搜索，JDK 22+ 门控）、`nop-find`（模糊文件查找，JDK 22+ 门控）、`nop-jq`（jq 查询引擎）、`nop-treesitter`（纯 Java Tree-sitter 运行时）、`nop-lint`（YAML 驱动 AST lint）、`nop-refactor`（AI-first 代码修改工具链）、`nop-bytecode`（字节码缺陷发现通道）、`nop-ib`（javac 增量编译/测试选择引擎，AI 开发期快路径）、`nop-git`（git 兼容 CLI 与 Java Git 门面库）。各组明细见下方「nop-tools 分组明细」；使用文档见 `03-modules/` 对应模块页 |
| 进程内分析执行层 | `nop-duckdb/` | 数据文件（CSV/Parquet）与本地库场景的 DuckDB 分析执行层（顶层独立单模块组）。业务库写回一律走 nop-dao/ORM（本模块仅分析计算与文件读写）；持久层用开放文件格式，禁用 `.duckdb` 作长期归档。使用文档：`03-modules/nop-duckdb.md` |
| 报表格式引擎内核 | `nop-format/` | nop-report 的格式内核（tablesaw/office-model/office-doc-model/record-netty 等）。无 03-modules owner doc，执行契约见 `03-modules/nop-report.md` |
| 开发调试工具 | `nop-dev-tools/` | XLang 在线调试器相关模块组。子模块：`nop-api-debugger`（调试协议接口）、`nop-xlang-debugger`（调试引擎与会话管理）、`nop-xlang-debug-web`（WS 网关与 REPL 服务）、`nop-maven-shaded-plugin`；同目录 `nop-idea-plugin` 为 Gradle 工程，不参与 Maven 构建。使用文档见 `02-core-guides/debugging-and-diagnostics.md`「XLang 在线调试」节；锚点 `04-reference/source-anchors.md` DBG-006 起 |
| 全栈语义级录制与回放 | `nop-dev-tools/nop-devtools-recorder` | 全栈语义级录制与回放桥接模块：WS `record.*` 控制面 SPI、三层 API 采集（HTTP filter / GraphQL 操作帧 / 多播 IGraphQLLogger 载荷）、事务感知 ORM 前后镜像收集、SQL 轨迹与旁路对账、离线血缘变量化、三层 Recording Bundle 导出与 Mode 2 确定性 H2 回放。使用文档见 `03-modules/nop-devtools-recorder.md`；控制面协议 owner 见 ai-dev 设计区 nop-devtools-gateway design（docs-for-ai 边界规则不直链） |
| 运行时内省（actuator） | `nop-dev-tools/nop-actuator` | opt-in 运行时内省端点库模块：三层门控（模块开关 / 端点开关）、admin fail-closed 守卫、结构化脱敏与有界输出基座；全部端点默认关闭，不新增公开路径。使用文档见 `03-modules/nop-actuator.md` |
| 外围与 IDE/演示/E2E 工具 | `nop-dev-tools/`、`nop-frontend-support/`、`nop-demo/`、`demo/`、`nop-entropy-e2e/` | 外围工具与示例面（`nop-dev-tools` 含 idea-plugin，Gradle 构建隔离；`nop-frontend-support`/`nop-demo`/`demo`/`nop-entropy-e2e` 无并发契约落账）。`nop-dev-tools` 的运行时工具文档见 `03-modules/nop-actuator.md`；其余模块无 03-modules owner doc |

### nop-tools 分组明细（9 个子组）

| 子组 | 路径 | 职责 |
|------|------|------|
| 高性能文件搜索（JDK 22+ 门控） | `nop-tools/nop-rg/` | 纯 JVM 的 ripgrep 等价文件搜索工具（grep 内容搜索 + glob 文件名匹配），默认尊重 .gitignore（注意：rg 仅在 git 仓库内应用 .gitignore，nop-rg 无条件应用）。子模块：`nop-rg-bom`、`nop-rg-core`（FFM 搜索内核）、`nop-rg-cli`（picocli 命令行入口）、`nop-rg-benchmark`（JMH 基准）、`nop-rg-vector`（Vector API SIMD，可选，缺失自动降级标量）。无 03-modules owner doc；并发与资源契约见 AI 开发记录区 concurrency 设计集 tools-parallel-batch.md |
| 模糊文件查找（JDK 22+ 门控） | `nop-tools/nop-find/` | 纯 JVM 模糊文件查找 CLI：按三级打分（前缀 < 子串 < 子序列）返回 top-K 排序路径，不读文件内容（内容搜索归 `nop-rg`）。子模块：`nop-find-bom`、`nop-find-core`（打分与遍历编排，复用 nop-rg-core 遍历面）、`nop-find-cli`。入口：独立 `nop-find` CLI，或 `nop-cli find` 透传子命令。用法与差异表见 `nop-tools/nop-find/nop-find-cli/README.md`。无 03-modules owner doc |
| jq 查询引擎 | `nop-tools/nop-jq/` | 纯 jq 1.7.1 查询引擎（`JqEngine.compile(expr).apply(root)`）。JSONPath 求值不在本模块——见 `nop-kernel/nop-jpath`。无 03-modules owner doc；消费方契约见 `03-modules/nop-refactor.md` |
| 纯 Java Tree-sitter 运行时 | `nop-tools/nop-treesitter/` | Tree-sitter 的纯 Java 再实现（无 JNI/FFM/native 库加载），200+ 上游语法以二进制 blob 加载。消费方：`nop-lint`（AST 匹配内核底座）、`nop-code-lang-*`（多语言代码索引适配）。使用文档：`03-modules/nop-treesitter.md` |
| AST 规则引擎（在建） | `nop-tools/nop-lint/` | YAML 驱动的 AST lint 系统，构建于 nop-treesitter 纯 Java 运行时之上：ast-grep 风格源码 pattern 匹配 + XLang xscript 动态检查 + Nop 平台规则库。子模块：`nop-lint-core`、`nop-lint-java`、`nop-lint-nop`、`nop-lint-js`、`nop-lint-maven-plugin`、`nop-lint-graphql`；cli 尚未建。无独立 owner doc 页：lint 面契约承载于 `04-reference/source-anchors.md` 锚点 `LINT-CC-001`/`TSCBRIDGE-CC-001`；设计权威与 work items 状态由平台自身的 AI 开发记录区维护（此处不直接链接） |
| 代码修改工具链（在建） | `nop-tools/nop-refactor/` | AI-first 代码修改工具链（读 nop-code / 查 nop-lint / 改 nop-refactor 三件套的"改"面）：批量 pattern 改写 + 阶梯式语义 rename。子模块：`nop-refactor-core`（operation 操作框架：check/plan/apply/verify 四段契约）、`nop-refactor-java`（Java 符号解析适配）、`nop-refactor-graphql`（Refactor__ 契约面）。设计权威与 work items 状态由平台自身的 AI 开发记录区维护（此处不直接链接） |
| 字节码分析通道 | `nop-tools/nop-bytecode/` | 编译产物（reactor 输出目录与 jar）之上的字节码层缺陷发现通道，与源码通道 nop-lint 零依赖并行、并行不替代。发现流 CLI 为 report-only（有无 findings 均以退出码 0 完成，失败为退出码 2）。使用文档：`03-modules/nop-bytecode.md` |
| 增量编译/测试引擎 | `nop-tools/nop-ib/` | AI 开发期快路径增量引擎（替代日常 `mvn build`/`mvn test` 反馈回路，不替代构建系统：CI/发布/生成/全量冷构建仍走 Maven）。编译走 nop-javac 文件式编译 + 字节码依赖闭包；测试走模块图粗筛 + 类图细选。依赖方向单向：nop-ib → nop-javac + nop-bytecode，不入发布型模块运行时 classpath。无 03-modules owner doc；设计权威见 AI 开发记录区 design/nop-incremental-build/05-nop-ib-engine-design.md（此处按边界规则不直接链接） |
| Git 工具链 | `nop-tools/nop-git/` | git 兼容命令行工具 + Java Git 门面库（含危险操作拦截/审计策略引擎与可选 HTTP Git 服务），供 AI 编码工具当作系统 git 使用。使用文档：`03-modules/nop-git.md` |

## 最值得先理解的模块

### 1. 框架主干

- `nop-kernel/`
- `nop-core-framework/`
- `nop-persistence/`
- `nop-service-framework/`

当你要回答“框架默认怎么做”时，通常应该先从这四层找依据。

### 2. 业务骨架样板

- `nop-auth/`
- `nop-job/`
- `nop-task/`
- `nop-wf/`

当你要回答“一个标准业务模块通常如何建模、生成、分层和扩展”时，优先看这几个目录。

### 2.5 可复用业务模块

应用项目中优先使用这些模块，不要重复造轮子。详细文档在 `03-modules/`：

| 模块 | 用途 |
|------|------|
| `nop-sys/` | 序列号、数据字典、国际化、Maker-Checker 审批、分布式锁、事件队列 |
| `nop-report/` | 报表引擎（Excel/PDF/DOCX；图表渲染经 `nop-chart-report` opt-in，见 `02-core-guides/chart-static-render.md`；Word 文档展开/图片绑定/统一出口见 `02-core-guides/word-document-model.md`） |
| `nop-format/nop-canvas2d` | 纯 Java2D Canvas2D 语义实现（图表静态渲染的绘图底座） |
| `nop-format/nop-chart-echarts` | ECharts 静态渲染引擎（GraalJS 执行官方 dist + Java2D shim） |
| `nop-format/nop-chart-export` | 图表导出壳契约 + ChartModel→ECharts option 适配器 |
| `nop-format/nop-office-model` | Office 共享叶子模型（字体/样式/边框/颜色/对齐枚举；Excel 与 Word 共用） |
| `nop-format/nop-office-doc-model` | Word 文档结构模型（owner doc 见 `02-core-guides/word-document-model.md`） |
| `nop-format/nop-ooxml/nop-ooxml-docx` | docx 包读写（解析/生成/round-trip；模板标注解析） |
| `nop-report/nop-chart-report` | 可选报表图表接线（IChartImageProvider 实现，opt-in；缺席静默跳过） |
| `nop-rule/` | 规则引擎（决策树/决策矩阵） |
| `nop-batch/` | 批处理引擎（chunk 处理、断点续传） |
| `nop-dyn/` | 动态表单/实体（运行时定义） |
| `nop-file/` | 文件管理（上传/下载/去重）。`nop-file-app` 为休眠态装配壳（不是可部署 HTTP 服务）。并发契约见 `04-reference/source-anchors.md` 的 `FILE-CC-001` 锚点 |
| `nop-datav/` | 数据可视化（dashboard/screen/alert/ChatBI/导出交付）。并发契约详见 `03-modules/nop-datav.md` + `04-reference/source-anchors.md` 的 `DATAV-CC-001` 锚点 |
| `nop-credential/` | 凭证管理（存储/取用授权/OAuth 凭证流程）。`nop-credential-app` 为休眠态装配壳（不是可部署 HTTP 服务） |
| `nop-retry/` | 分布式重试引擎 |
| `nop-tcc/` | TCC 分布式事务 |
| `nop-metadata/` | 联邦式元数据 / BI 语义层 / 血缘 / 质量 / 对账。详见下方「nop-metadata 快速概览」 |

### 2.6 nop-metadata 快速概览

`nop-metadata/` 是 Nop 平台的元数据中心，承担五类职责：元数据目录（跨 JDBC 数据源 / SQL 视图 / ORM 实体的统一实体抽象与外部表同步）、BI 语义层（逻辑表之上的 Measure/Dimension 建模与 EQL/GraphQL 聚合查询）、血缘追踪（从 SQL AST 自动抽取表级/列级/指标级血缘）、数据质量（质量规则 + 检查点 cron 调度 + 自动评分）、数据对账（配置驱动的双向数据比对）。

详细使用文档：`03-modules/nop-metadata.md`。

### 3. AI 专属子系统

- `nop-ai/`

当任务直接涉及 AI agent、tool、skill、RAG、shell、MCP、AI service 时，再深入 `nop-ai/`。

`nop-ai` 分层速查（子模块清单与 `nop-ai/pom.xml` `<modules>` 一一对应）：

| 模块 | 职责 |
|------|------|
| `nop-ai-api` | 公开 API 契约：`IChatService`、`ChatOptions`、`ChatMessage`（Agent Engine 直接消费的类型），纯能力契约 jar |
| `nop-ai-core` | LLM 调用实现（`ChatServiceImpl` + `ILlmDialect` Provider 适配）、错误码；`core/file` = 文件操作契约域，`core/response` = LLM 输出结构化解析平台能力 |
| `nop-ai-agent` | Agent DSL + 执行引擎。经 `IChatService` 调 LLM；可靠性机制复用 core 的 `io.nop.ai.core.reliability` 包与公共模型类型 |
| `nop-ai-toolkit` | 工具执行层：具体 `*Executor`（ReadFile/Bash/Http/GraphqlQuery/ApplyDelta/Patch/Skill 等）+ `LocalToolFileSystem`；抽象面为 `IToolExecutor`/`IToolManager` 与工具 DSL（tool.xdef） |
| `nop-ai-tools` | 具体工具实现 + DSL 文档工具契约（`IDslTool`）+ MCP 工具适配 |
| `nop-ai-gateway` | AI 网关：LLM failover + channel 消息网关 + 扫码登录编排。详见 `03-modules/nop-ai-gateway.md` |
| `nop-ai-rag` | RAG 检索增强 |
| `nop-ai-shell` | Shell 沙箱执行环境 |
| `nop-ai-coder` | AI 编程助手 |
| `nop-ai-code-analyzer` | 代码分析工具 |
| `nop-ai-dsl-orm` | ORM 与 DSL 模型集成 |
| `nop-ai-codegen` | AI 代码生成 |
| `nop-ai-dao`/`nop-ai-meta`/`nop-ai-service`/`nop-ai-web`/`nop-ai-app` | 标准 Nop 分层（ORM 实体/元数据/BizModel/页面/启动应用） |
| `nop-spring-mcp-server` | SpringBoot MCP server 启动器（spring-ai adapter），单一模块独立发布周期 |

## 常见任务应该先看哪里

| 任务 | 优先路径 |
|------|---------|
| 理解代码生成链路 | `nop-kernel/`、业务模块下的 `*-codegen/` |
| 理解 ORM / DAO / 迁移 | `nop-persistence/` |
| 理解 BizModel / GraphQL | `nop-service-framework/` |
| 找标准业务实现参考 | `nop-auth/`、`nop-job/`、`nop-task/`、`nop-wf/` |
| 找 CLI 或生成入口 | `nop-runner/`、`tools/install-cli.sh`、`scripts/nop-cli.cmd` |
| 找测试基类与快照机制 | `nop-autotest/` |
| 找可运行示例 | `nop-demo/`、`demo/` |
| 流处理引擎开发/修改 | `nop-stream/` |
| CEP 模式匹配开发 | `nop-stream/nop-stream-cep/` |
| 检查点/状态管理 | `nop-stream/nop-stream-runtime/`、`nop-stream/nop-stream-core/` |
| 选择可复用模块（报表/规则/批处理/文件/锁等） | `03-modules/reusable-modules-overview.md` |

## 与文档配套的阅读顺序

1. 先看本页建立模块分组。
2. 再看 `domain-module-pattern.md` 理解业务模块骨架。
3. 最后看 `where-things-live.md` 快速定位具体文件。

## 相关文档

- `./domain-module-pattern.md`
- `./where-things-live.md`
- `../02-core-guides/model-first-development.md`
