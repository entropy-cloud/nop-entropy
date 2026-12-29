# Design Docs Index

## Purpose

`ai-dev/design/` is the curated home for Nop Entropy's architecture decisions, usage contracts, and requirement specs that serve as the **attractor layer** for AI-driven development.

This subtree carries:

- **governing principles** that define the stable direction of the architecture
- **subsystem design docs** that record architecture decisions, rejected alternatives, usage contracts (meter names, API naming, module boundaries), and requirement specs
- **cross-cutting constraints** that apply across subsystems

This subtree does not carry execution history, migration diaries, rejected alternatives presented as historical narrative, or code-level details. Put those in `ai-dev/analysis/`, `ai-dev/plans/`, `ai-dev/logs/`, or `ai-dev/discussions/`.

Design docs must explain why the current design exists, what constraints it preserves, and what nearby misreadings it rejects. The rule is not "conclusion only". The rule is "current-design rationale only".

**Normative vs time-sensitive**: every document in this subtree is normative — it describes the current design only, with no creation/update dates, changelog, Stage/plan/WI/audit-round history, or evolution narrative. Time-sensitive records (experiments, audits, plans, logs, old adjudications) live in `ai-dev/analysis/`, `plans/`, `logs/`, `audits/`, `bugs/`, `testing/`, `backlog/`. Git and those records carry the change history.

## Hierarchy

### 1. Writing Guide

- `00-design-writing-guide.md`

Role: defines what belongs in design docs, what does not, and the pseudocode judgment standard.

### 2. Cross-Cutting Constraints

- `code-quality/checkstyle-configuration.md` — static analysis rules
- `self-contained-design.md` — **自完备设计（平台级）**：核心能力自建，不引入外部大型库/系统作为能力源或架构支柱（禁 jdt.ls 类语言服务器/外部引擎包装；允许适配层内收敛的单一职责工具库与窄桥接数据点）；含架构支柱测试与既有合规证据（nop-treesitter/nop-lint/nop-code/XLang）

### 3. Subsystem Design

Each subsystem directory contains architecture decisions and usage contracts for a bounded area. Subsystems with a `README.md` define their own internal layering and reading order.

| Directory | Subsystem | README | Status |
|-----------|-----------|--------|--------|
| `concurrency/` | 平台并发设施（周期任务异常绝缘层） | [README](concurrency/README.md) | active — 周期任务异常绝缘层设计（重臂裁定 / 三相容 / 失败治理四件套 / 拒绝路径 / API source-compat / MA-06 看门狗前置裁定 / 30 点表载体覆盖矩阵）+ 池设施加固 + bindCancel/context 统一 + 缓存失效单点修复 + R01 F4 无界账本族级保留策略（统一参数集七项 / 触发形态四态菜单 / 六成员逐单传导表 / C7-101 第七面裁定④ / W-01 与 G2 差异条款 / sys_change_log 留存语义 / 家族 SSOT——R01 族参数修订唯一事实源） |
| `nop-ai-gateway/` | AI 网关（dialect 转换 + 账号 failover） | [README](nop-ai-gateway/README.md) | 草案 — 01-architecture（dialect 双向转换委托）+ 02-account-failover-requirement（透明账号切换需求规格） |
| `nop-ai-agent/` | AI Agent DSL + Engine | [README](nop-ai-agent/README.md) | active — 8-layer structure (Vision / Architecture Baseline / Execution Model / DSL / Engine / Semantics / Strategy / Vision) |
| `nop-ai/` | nop-ai 模块组跨模块契约（文件操作抽象 + code-analyzer 边界） | [README](nop-ai/README.md) | active — IFileOperator vs IToolFileSystem 双抽象边界契约（P2-MA1-012 裁定：保持 + forRemoval=true + 迁移前置条件）；nop-ai-code-analyzer 模块职责边界（P3-MA1-014 裁定：不拆模块 + maven 包内部子域 + git 包公共面） |
| `nop-job/` | Job Scheduling | [README](nop-job/README.md) | active — AGE owner-doc (Vision / Architecture Baseline / Execution Strategy / Observability / Cluster) |
| `nop-code/` | Code Indexing & Semantic Analysis | [README](nop-code/README.md) | active — AGE owner-doc (Vision / Architecture Baseline / Query / Analysis / Integration) |
| `nop-constraint/` | 通用对象树约束模型（ConstraintModel） | [README](nop-constraint/README.md) | active — WI1-WI3 已落地（v1）；求解器 SPI 接线 / Transition emission / ORM·xbiz 自动挂接为后续工作项 — AGE owner-doc（Vision / Architecture Baseline / Model Semantics / DSL & XDef / Runtime & Integration / Proof & Traceability） |
| `nop-find/` | 模糊文件查找工具（fuzzy file finder） | [README](nop-find/README.md) | 定稿 — 独立 CLI（对标 zcode `@` 面板 / fzf file mode）；三级打分（前缀 < 子串 < 子序列）+ top-K 二分插入；复用 nop-rg `ParallelFileWalker`；`nop-cli find` 透传 |
| `nop-jq/` | JSON 查询与转换引擎（jq 语法 + JsonPath + JPath SPI） | [README](nop-jq/README.md) | active — jq 1.7.1 官方套件 430/430；AST 直接执行；YAML 输入扩展与结构化文件更新设计见 `04-yaml-read-and-file-update-design.md` |
| `nop-git/` | 纯 Java Git 工具（JGit API 门面 + git 兼容 CLI + AI 权限策略引擎 + worktree 增删） | [README](nop-git/README.md) | 目标架构（未落地）— AGE owner-doc（Vision / Architecture Baseline / CLI 兼容契约 / 策略引擎 / API 集成 / worktree）；JGit 收敛在适配层（自完备裁定允许项，运行基线 JDK 21），CLI 与 API 共用 allow/deny/review 五维策略引擎；worktree add/remove 为一等能力（JGit 只读，元数据格式自建 + 与真实 git 双向兼容契约）；roadmap 见 `ai-dev/backlog/nop-git-roadmap.md` |
| `eql-online-editor/` | EQL 在线编辑与测试工具（前端 Dialect Profile + `nop-eql-console` 后端 + 工作台页面/三仓交付） | [README](eql-online-editor/README.md) | 目标架构（未落地）— AGE owner-doc（Vision / Architecture Baseline / 前端契约 / 后端 API 与安全 / 页面与交付）；EQL 作为可配置 SQL-like 方言，后端执行/校验走 `nop-eql-console` |
| `nop-refactor/` | 代码修改工具链（AI-First refactor / codemod） | [README](nop-refactor/README.md) | Vision active + Baseline 草案 — AI 一等用户原则 / GraphQL-first 非 LSP / self-verification 反馈载荷 / 读(nop-code)查(nop-lint)改(refactor) 三件套闭环 / 自完备能力源自建 / 复杂度预算不超 nop-lint 量级 + 性价比门（P0 codemod 面、P1 rename、结构变换类 out）；实现未启动，逐操作立项前为模块拓扑与契约权威 |
| `nop-stream/` | Stream Processing | [README](nop-stream/README.md) | active — AGE 8-layer structure (Vision / Architecture Baseline / Core Model / Graph & Execution / Checkpoint / State & Time / Integration / Reference) |
| `nop-wf/` | Workflow Engine | [README](nop-wf/README.md) | active — 审批流核心模式 + 扩展机制（AI 审批 / 调度器 / 离职转办 / 票签策略 / 动态审批） |
| `maker-checker/` | 通用 Maker-Checker（四眼原则）机制 | [README](maker-checker/README.md) | active — AGE owner-doc（Vision / Architecture Baseline / 快照与嵌套数据 / 待审互斥与并发 / 审核页对比契约）；补全平台既有 maker 侧骨架的 checker 侧**目标架构（未落地）**——`03-pending-lock-and-concurrency.md` 为 draft 态，机制节带〔目标架构·未落地〕标注），ORM 变更待 plan-first 落地 |
| `nop-core/` | Core Reflection & Type System | [README](nop-core/README.md) | active — record 类型支持设计 |
| `nop-treesitter/` | Tree-sitter 运行时 + bash 语法与 shell 分析语义层 | [README](nop-treesitter/README.md) | active — bash grammar 装配契约（29 外部 token 的枚举/门控/有序控制流保真、heredoc 栈序列化、双加载路径均可解析 heredoc）+ shell 分析语义层六项能力与「可证明/不可证明」类型级隔离契约（能力 1/2 类型不可互换、白名单封闭正向集合、heredoc 走节点遍历不扩 query 引擎、动态构造点封闭枚举） |
| `nop-ai-shell/` | AI Shell Command Execution | [README](nop-ai-shell/README.md) | active — AGE owner-doc (Vision / Architecture Baseline / IO & Pipeline / Executor & Async / Bash Syntax). Supports optional fallback to OS shell via `nop-shell` |
| `nop-nosql/` | NoSQL Data Access | [README](nop-nosql/README.md) | active — business-semantic NoSQL abstraction, Redis driver comparison |
| `nop-sys/` | System Infrastructure (`sys-event`, compact ext field) | [README](nop-sys/README.md) | active — AGE owner-doc for `nop-sys` subsystem design; current baseline covers `sys-event` storage split, reliable broadcast, partitioned simple-event consumption, and compact ext field modeling |
| `nop-message/` | Message Abstraction (SPI + Kafka/Pulsar backends) | [README](nop-message/README.md) | active — Architecture Baseline：message-contract-design（D1 能力声明门禁 / D2 信封契约 / D4 中立订阅型 / D8 选项字段加性演进）+ backend-semantics-design（D3 seek 起点 / D5 返回协议信号 / D6 三层 DLQ / D7 身份模型 / D9 错误码前缀 / D10 模块处置 / D11 事务语义）；Vision 层延至 roadmap 对应条目的 owner doc |
| `nop-metadata/` | Metadata Catalog & BI Semantic Layer | [README](nop-metadata/README.md) | draft — 联邦式元数据管理层（模块版本管理 / ORM 拆解 / BI 语义层 / 血缘 / 质量）。ORM 模型已落地（`nop-metadata/model/nop-metadata.orm.xml`，21 实体，8 子模块 BUILD SUCCESS） |
| `xlang-scope-access-design.md` | XLang Scope 变量显式访问 | — | active — `$scope.x` / `$scope.x = expr` 语法决策与局部实现锚点 |
| `xlang-console-design.md` | XLang `console` 全局对象 | — | 草案 — 裸名 `console.log/info/warn/error/debug/trace` 经 `JS_GLOBAL_VARS` 映射到 `JsConsole` 静态方法；输出路由到 SLF4J（非 `$out`）；格式化/遮蔽契约 |
| `xlang-async-await-design.md` | XLang `async`/`await`（AST 变换为 CompletionStage） | — | 草案（经七轮独立审查达成共识）— async 函数经 AST→AST 变换为返回 `JsPromise` 的普通函数，`await` 编译为 signal-aware promise 续延链；统一 CompletionStage 处理；JS 精确 finally/循环语义；尾递归 trampoline；`Promise.all/allSettled/race/any`；三后端零新增节点 |
| `xdef-declarative-validation-design.md` | XDef 描述式校验（声明式约束规则） | — | 草案 — 盘点已声明未实现的 `xdef:check-*` / `xdef:def-type` 约束族；两阶段校验架构（XDslValidator 局部校验 + XDefConstraintValidator 文档级约束）；check-ref target 语义修订；P0/P1/P2 落地收敛路径 |
| `nop-gateway/` | Gateway Dynamic Configuration & Hot-Reload | [README](nop-gateway/00-dynamic-configuration-design.md) | active — Hybrid XDSL+Admin API config model, AtomicReference-based hot swap, two-phase update protocol, per-route filter chain reload, provider credential rotation, DB-backed versioning |
| `crud/crud-api-codegen-design.md` | CRUD API 代码生成 | — | 草案 — ICrudApi 泛型接口 + codegen 模板 + Input/Output 决策 |
| `word-editor/` | Online Word Editor Model | *(not yet created)* | active |
| `render-mode-switch-design.md` | 前端渲染模式全局切换（AMIS↔Flux） | — | 草案 — 通过 `web.xlib` 入口代理 + `x:post-extends` 实现 `nop.web.render-mode` 全局开关 |
| `nop-ai-channel-integration-design.md` | 外部信道业务集成抽象（飞书/钉钉等） | — | active — 三层信道模型（传输 `IChannelConnector` / 业务消息 `IChannelMessageService`）；`IMessageService` 复用决策；扫码绑定 `IChannelBindProvider`+`IChannelBindService` / 扫码登录经 `ILoginSpi`；模块归属 |
| `nop-credential/` | 加密凭证库（Credential Vault） | [README](nop-credential/README.md) | active — 独立可复用模块（api/dao/meta/service/web）；复用 `nop-commons` `AESTextCipher`（AES-256-GCM + PBKDF2 + 版本化密文 `v1:`）包装为 `cv1:{keyId}:{v1密文}` 多密钥格式；类型注册表（`*.credential-type.xml`）+ 实例加密存储；`ICredentialProvider` 服务端唯一解密点 SPI（明文边界结构性强制）；配置加密复用既有 `@sec:`（拒绝 `@credential:` resolver，见 baseline §4）。二期设计已定稿并落地（`02-phase2-design.md`：出站 OAuth 客户端引擎 / KMS 材料交付模式 / 归属统一 scope=system\|user（不做租户隔离）/ 凭证级 RBAC 授权）。迁移二期设计已定稿（`03-integration-metadata-migration-design.md`：nop-integration 配置声明 credentialId + 发送期惰性解析 / nop-metadata JSON 内 credentialId 键 + 单点解析 / 横切 fail-closed 契约与迁移工具语义），待 W16-impl 实施 |
| `nop-report/` | 报表引擎（nop-report-core/pdf/docx/ext） | [README](nop-report/README.md) | active（PDF 侧）+ 草案（平台化契约）— PDF：字体策略（base-14 → VFS `/fonts/` → 字体目录自动发现含 TTC；字形逐字符回退 CJK；`nop.err.report.pdf.font-*` 快败带配置指引；无系统字体的 CI 需装 CJK 字体包；`PDType0Font` 严禁跨文档缓存）/ 分页 / metadata / 抽取 / toc。平台化契约草案：参数模型（内嵌 XPT + `${param.*}` + 查询表单）、权限接线（渲染入口 + 取数标签双重检查、deny-by-default）、HTML 分页打印（浏览器打印语境对齐 PDF 语义）、HTML 验收基线（截图 golden + DOM 断言） |
| `nop-auth/` | MFA 多因子验证（短信登录 + TOTP） | [README](nop-auth/README.md) | active — 不新增模块，改造 nop-auth 登录流程；一期已落地（两阶段 challenge / loginType=5 短信登录 / TOTP + 恢复码 / store 三实现默认 db）；二期设计已定稿（`02-mfa-phase2-design.md`：操作级 MFA（@MfaRequired + executor 拦截 + 一次性票）/ 角色级强制策略（minMfaLevel + 受限会话）/ 因子扩展（MfaType 保持常量类 + WebAuthn 多 credential + EmailCodeStore）/ 可信设备（请求头指纹 + 固定窗口豁免）），待 W12-W15-impl 实施 |
| `nop-plugin/` | Plugin System Enhancement（吸收 Cordis 思想） | [README](nop-plugin/README.md) | 草案 — 加载/激活两态分离 + revertible effects 系统化（IPluginScope）+ reactive coeffect 条件激活 + HMR；不改 nop-ioc，复用子容器模式 |
| `xlang-execution/` | XLang 执行子系统统一架构（三后端：解释器 / java / truffle） | [README](xlang-execution/README.md) | active — AGE owner-doc (Vision / Architecture Baseline)：三后端分工原则、选择机制与降级链、后端注册 SPI、三后端对拍框架、模块边界与依赖方向 |
| `xlang-java/` | nop-xlang-java 转译器后端（构建期 Executable→Java） | [README](xlang-java/README.md) | active — Architecture Baseline（转译器结构 / 137 节点映射 / SourceLocation 保真 / 生成类优先加载 / `_gen/` 构建任务 / EvalMethod 约定）；Vision 归 xlang-execution |
| `xlang-truffle/` | XLang Truffle 执行后端（JVM 部署形态提速，多线程） | [README](xlang-truffle/README.md) | active — AGE owner-doc (Vision / Architecture Baseline / 知识参考层)：XLangLanguage/Context、帧/slot 映射、Context 池 + SHARED 多线程、两级内联缓存、依赖钉版；01 为外部框架知识速查（不承载决策） |
| `nop-network/` | 网络外围模块（HTTP 客户端 / MQTT） | [README](nop-network/README.md) | active — IHttpClient 跨实现行为等价契约；文件传输（上传双模式 / Range 断点续传 / sha 校验优先级）；MQTT 下行推送 + 订阅路由 + IMessageService 双向桥 |
| `nop-bytecode/` | 字节码分析通道（源码通道外的第二条编码期防线） | active（00-overview + gap-ledger + substrate-adjudication ADR 落档） |
| `nop-incremental-build/` | AI 增量编译与测试服务（`nop-ib`） | [README](nop-incremental-build/README.md) | 草案（**未开工**）— **实测 ROI 高**：瓶颈是构建骨架而非编译（骨架 2.2s 与模块大小无关；四路并发 4.7s、八路 7.8s）；带签名谓词后适用面 63.4%。`00`–`03` 为 Vision/Baseline/测试契约/ROI；`04` 为 Gradle 机制参考层；`05` 为 `nop-ib` 落地细化（一次性 CLI + `serve`、构建事实由 Maven 导出、两级依赖分析[reactor 图粗筛 + 字节码类图细选]、`nop-javac`/`nop-bytecode` 复用、命令面与 JSON 契约、IB-G1..G6 待裁）。实施分期见 [nop-ib-roadmap](../backlog/nop-ib-roadmap.md)；G1 是否立项与编译能力来源仍为前置阻塞项 |
| `nop-javac/` | nop-javac 编译能力（文件式编译 / 结构化诊断 / 编译开关矩阵） | [README](nop-javac/README.md) | active — 编译能力归属裁定（落位本模块，反转 `nop-incremental-build` §12.1 的"自建薄驱动"）+ 成功判据契约（`call()` 单独不足以判定成功，解码级失败绕开 javac 两个结构化通道，须 `getTask` 前置自校验）+ 开关行为矩阵（实测 JDK 26.0.1） |
| `nop-deepwiki/` | DeepWiki 生成 skill（`.opencode/skills/nop-deepwiki/`） | [README](nop-deepwiki/README.md) | active — 00-overview（Vision + Architecture Baseline 双职：五阶段管线/质量门禁/增量模型）+ 01-toolchain-absorption-design（外部工具链机制盘点 → P0 采纳 / P1 立项 / P2 登记 / 拒绝清单） |
| `eql-cross-db-compat/` | EQL 跨数据库兼容性治理（roadmap 前置决策门裁决） | [README](eql-cross-db-compat/README.md) | active — 四门前置书面裁决（`2026-10-03-wi0-gate-adjudications.md`）：G-1 最低支持版本（采纳承诺基线 + unverified 纪律）/ G-2 维持 open（不阻塞任何条目）/ G-3 接受类型别名进对应兼容条目（全仓 orm.xml 实证零既有命中）/ G-4 批准按表逐项纠错；roadmap Gate 表已同步回写 |
| `xlang-web-debugger/` | XLang 在线开发调试编辑器（WS 网关 + 会话化引擎 + flux 调试前端） | [README](xlang-web-debugger/README.md) | active — 00-overview（Vision + Architecture Baseline 双职）：JSON-RPC over WS 传输容器裁定（拒绝 GraphQL subscription）、网关落 nop-dev-tools 新子模块、每会话独立 debugger 实例 + 租约续期、IDEA 默认会话共存、范围裁定（集群转发/协同/热发布 out of scope）、里程碑验收标准 M1-M6；D1-D6 子域详设待立项 |
| `fullstack-recording-replay-design.md` | 全栈语义级录制与分层回放测试包（Flux `nop-debugger` + `nop-devtools-gateway` + `nop-devtools-recorder` + `FixtureBundle`/`AutoTest`） | — | 草案 — 三层解耦测试包（前端 `DevSession` + 后端 `FixtureBundle`/`AutoTest` + 因果 DAG）、保持 `nop-devtools-gateway` 零 ORM/DB 边界、四级因果键 + 双逻辑序、上下文隔离与事务提交感知 ORM 录制、离线血缘变量化与回放私有 `IEvalScope` 提取、`preserve-pk`/`remap-pk` 双通道夹具装载与四模回放契约 |
| `nop-data-bundle-design.md` | 业务数据包（选择 / 闭包 / 重映射 / 校验） | — | 草案（目标架构，未落地）— 三平面边界；有界闭包与域注册表；三身份模式与持久映射；行级账本与补偿回滚；nop-task 编排 + nop-batch 数据面；sealed bundle / import workspace 分离与包安全治理。roadmap 见 `ai-dev/backlog/nop-data-bundle-roadmap.md` |
| `nop-actuator-design.md` | 运行时内省模块（`NopActuator` GraphQL BizModel） | — | 草案（目标架构）— 三层门控（依赖存在 → `nop.actuator.enabled` → 端点开关）/ P0-P2 端点分层契约 / fail-closed 管理员守卫 / VFS 差量层只读 getter / 结构化脱敏与有界输出 |
| `nop-debug/` | 调试期诊断产物（`_dump` 清单与读取契约） | [README](nop-debug/README.md) | active — `_dump` manifest owner design：产物契约（字段/排序/自排除/确定性）、源路径逆映射（名字空间感知探测）、D1 层归属（运行时有效路径 + `getDeltaLayerIds` 快照，拒绝逻辑路径前缀推断）、启动末端 initializer 触发、无 dump 零副作用、原子替换与失败模式 |
| `nop-artifact-patch/` | 产物级 artifact 容器树（jar / Spring Boot fat jar / war / zip-in-zip / 解包目录）差异打包、安全应用与 patch 合并 | [README](nop-artifact-patch/README.md) | active — 已落地：三层身份（权威逻辑摘要 + 可选字节精确/重放 target.raw）、`.nap` canonical JSON（schema v1/v2）+ 内容寻址 blob、递归容器与 Spring Boot 布局规范化、多 artifact 可恢复事务（Finished 终态）、Ed25519 信任、多 patch 合并（需实际 base、重 diff）、全量校验的 dry-run、流式有界内存、独立 CLI（`nop-cli` 透传待接线）；roadmap 见 `ai-dev/backlog/nop-artifact-patch-roadmap.md` |

## Precedence Model

1. **Nop platform principles** (reversible computation, model-first, delta customization) take top-level precedence. These are codified in `docs-for-ai/00-start-here/ai-defaults.md` and the platform's theoretical foundations.
2. **Subsystem design docs** keep local precedence inside their own subject area. For example, `nop-job/invoker-design.md` owns the routing contract for job invokers.
3. When two subsystem designs make conflicting claims about a shared boundary, the conflict must be resolved by updating the docs — the older or less precise doc yields.
4. `docs-for-ai/` owns platform usage knowledge (API, conventions, development patterns). `ai-dev/design/` owns architecture decisions for platform development. When both cover the same topic, `docs-for-ai/` is the usage-facing source of truth; `ai-dev/design/` is the decision-facing source of truth.

## `ai-dev/archived/` 目录结构

历史计划归档在 `ai-dev/archived/` 下按月分片（如 `2026-06`），按 `Completed` 日期确定月份目录，文件名（`NN-描述.md`）保持不变。详见 `ai-dev/plans/00-plan-authoring-and-execution-guide.md` 规则 #28。

## Relationship to `docs-for-ai/`

| `docs-for-ai/` | `ai-dev/design/` |
|----------------|-------------------|
| Platform **usage** knowledge: how to use Nop to build apps | Platform **development** decisions: how and why Nop is built this way |
| API, conventions, development patterns, runbooks | Architecture decisions, usage contracts, requirement specs |
| Source of truth for app developers | Source of truth for platform developers |
| Normative — describes what works today | Normative — describes why it works this way and what it must preserve |

## Relationship to `docs/`

`docs/` is human-written historical documentation (tutorials, theory, API docs). It is read-only for AI development purposes. `ai-dev/design/` does not replace or duplicate `docs/`; it records architecture decisions that `docs/` was never designed to capture.
