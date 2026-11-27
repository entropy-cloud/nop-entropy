# Nop AI Agent 设计文档

核心定位：**面向大规模无人值守自动化执行**。

本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织，采用**四层接口架构**——扩展通过添加接口实现，不通过阶段切换。

- **`glossary.md`** — 核心术语表，确保跨文档命名一致

分层架构（详见 `nop-ai-agent-roadmap.md`）：

```
Layer 4: Platform Extensions (平台扩展层)
Layer 3: Reliability Extensions (可靠性扩展层)
Layer 2: Execution Extensions (执行扩展层)
Layer 1: Core Interfaces (核心接口层)
```

文档按设计维度组织：

## 设计原则层

- `00-vision.md`
  - 高层设计原则：产品定位、成功标准、不可违反的约束、显式 non-goals、设计收敛路径、必须由人决策的决策点、核心隐喻（三层分离 + Actor 模型）

## 架构基线层

- `01-architecture-baseline.md`
  - 架构分层、核心对象职责契约、模块边界、关键设计决策
  - 部署模型（单进程/多实例）、通信模型（IMessageService）、存储模型（VFS + 持久化接口）
  - Session 模型、Agent 身份模型、多租户与资源隔离、Plan 与 Todo 系统
  - 与传统 Actor 框架的对应关系
- `03-extension-matrix.md`
  - **扩展点全景矩阵**：全部 66 个接口的闭合度索引（NoOp / 功能 / DB 实现 + 消费者 + 闭合状态）
  - vision §4「渐进式增强」约束的反向审计工具
  - 跨包断点识别（半闭合 / 未闭合 / 命名异味 / 接线缺口）
  - 与 `glossary.md`（术语）和 `nop-ai-agent-roadmap.md`（Layer 阶段）互补
- `nop-ai-agent-context-model.md`
  - Agent 上下文模型：组成维度、Tool 可见性、Agent-as-Subprocess 隐喻、上下文继承与 fork、内部 Agent 化
  - §8 外部调研驱动的增量设计：引用式压缩双轨（shortRef/read-ref）、压缩前 snapshot 归档与压缩比度量
- `nop-ai-agent-context-compaction-economics.md`
  - 上下文压缩与计价增强（2026-08-13，来源 DeepSeek Harness 调研）：KV 前缀保持的摘要调用、阴影 token 计价（shadowedTokenCount）、Spill 溢出存储
  - 与 `nop-ai-agent-context-model.md` §8 互补：§8 管压缩侧（引用式/归档/度量），本文管成本侧（缓存连续/遮蔽计价/入口 spill）
- `nop-ai-agent-multi-agent.md`
  - 多 Agent 并行协同：冲突分类、文件写意图、资源声明、通信模型

## 执行模型层

- `02-execution-model.md`
  - 双循环模型（followUp + ReAct）、Steering 机制、Hook 生命周期、执行控制（循环控制 + 资源控制）、错误处理分类
- `nop-ai-agent-llm-layer.md`
  - LLM 层接口设计：Layer 1 ChatMessage (nop-ai-api) + Layer 2 ILlmDialect (nop-ai-core 内部)/ITalent (动态准入)/IModelRouter (Smart Router) + Layer 3 IRetryPolicy (Provider 重试)、前缀缓存设计（原则层序列化确定性 + 运行时机制：reasoning 回放策略、缓存状态丢失恢复 409、缓存流量双侧记账）
- `nop-ai-llm-error-normalization-design.md`
  - LLM 错误规范化与配额感知恢复：配置驱动的错误映射（复刻 `dialect.xdef` `<errorCodes>` 模式）、底层 `ChatServiceImpl` 覆盖流式/非流式路径规范化、固定分类驱动"等待 vs 切换备用账号"恢复、账号回退链与模型 tier 回退通道区分。补齐 `nop-ai-agent-llm-layer.md` §6.5/§7/§7.6 的显式 Non-Goal
- `nop-ai-agent-usage-and-billing.md`
  - 用量追踪与按模型计费：`IUsageRecorder` 扩展点、`NopAiChatResponse` 写入、`NopAiModel` 定价列、多模型 session 的 per-model 聚合、`model-switched` 消息产生
- `04-tool-invocation.md`
  - 工具发现、执行流程、并行执行、JSON Schema 兼容

## DSL 层

- `nop-ai-agent-dsl.md`
  - 对应 `agent.xdef`
- `nop-ai-agent-plan-dsl.md`
  - 对应 `agent-plan.xdef`
- `nop-ai-tool-dsl.md`
  - 对应 `tool.xdef`、`tool-call.xdef`、`call-tools.xdef`、`call-tools-response.xdef`
- `nop-ai-call-agent-dsl.md`
  - 对应真实 `call-agent.tool.xml`

## Java 引擎层

- `nop-ai-agent-react-engine.md`
  - 单 Agent ReAct 执行引擎详细设计
- `nop-ai-agent-async-tool-execution.md`
  - 异步工具执行模型：等待期唤醒轮语义、占位协议三不变量、超时分层与心跳兜底、runInBackground 后台模式（M1 实施契约权威）
- `nop-ai-agent-hook-skill-engine.md`
  - Hook / Skill 的引擎层组织方式
- `nop-ai-agent-session-engine.md`
  - Session 的引擎层设计
- `engine-lifecycle.md`
  - 引擎生命周期终止入口（`IAgentEngine.close`）与 checkpoint cache 有界化（`ICheckpointManager.remove` terminal-only 调用门）
- `engine-class-split.md`
  - **类结构治理**：`ReActAgentExecutor`（3728 行）/`DefaultAgentEngine`（3681 行）/`TeamTaskSchedulerDaemon`（1108 行）的 design-first 拆分决策——提取类清单与职责、成员级去向（映射表详见 daily log）、行数预算、嵌套类裁定、语义对比方法学（MA4.2-05）

## 语义映射层

- `nop-ai-agent-runtime-semantics.md`
  - 解释 DSL 如何映射到运行时行为

## 策略层

- `nop-ai-agent-session-and-storage.md`
  - Session、快照、分叉、Session Tree、压缩回写、存储边界
- `nop-ai-agent-security-and-permissions.md`
  - 安全与权限：四层接口组织（Layer 1 deny/allow → Layer 2 分级策略+内容护栏 → Layer 3 审批治理+拒绝账本 → Layer 4 沙箱+审计）
  - 纵深防御：注入检测、敏感路径保护、通道权限矩阵、审批流
  - 渐进式增强：从最小 deny/allow 到完整安全体系，只通过 XDSL 配置逐步引入
  - 调研来源：OpenSquilla、VoltAgent、opencode、PilotDeck 等 15+ 框架
- `nop-ai-agent-reliability.md`
  - 错误分类、压缩、超时、回退、恢复、崩溃恢复模型
- `nop-ai-agent-branch-affinity-scheduling.md`
  - 分支亲和调度、工作空间隔离、子 Agent worktree、提交与合并模型、双环境共存
- `nop-ai-agent-build-scheduling.md`
  - 构建调度与 Maven 仓库隔离：不定制 mvnd（外层排队 + mvnd 仅作 daemon 执行器）、ResourceGuard 构建并发配额、per-worktree 构建锁、受保护分支决定发布目标（共享仓库 vs worktree 本地仓库）、播种策略、Java/Node 工具链边界
- `nop-ai-shell-design.md`
   - nop-ai-shell 模块设计：与 nop-ai-toolkit 接口对齐、命令分层、混合执行模式
- `nop-ai-tool-filesystem-design.md`
   - IToolFileSystem 设计：方法集与分类、安全模型（isPathAllowed）、IResourceStore 对比、VFS/ToolFileSystem 双存储模型、LocalToolFileSystem 实现分析、已知缺口
- `apply-delta-multi-format-design.md`
   - apply-delta 多格式契约：`format` 属性 + 后缀自动识别（xml/json/yaml）、XNode 紧凑 DSL 编码、`x:override` 保真、dryRun 与原子写回边界
- `nop-ai-shell-syntax-spec.md`
  - nop-ai-shell 语法规范：支持的 bash 子集（Tier 1/2/3）、变量展开、命令行为约定
- `skill-system-design.md`
  - Skill 系统三层表示（SSL 参照）、匹配机制

## 集成层（Gateway / 应用层）

- `nop-ai-agent-remote-service-platform.md`
  - 远程多用户异步任务调度平台层：服务面（ORM 实体 + BizModel 任务提交/进度查询）、git 分支与 DB 元数据双轨交付边界、密钥三层不可见边界（LLM → agent 执行环境 → 服务进程）、模型共享语义（凭证归属 + RBAC）、定时入口（nop-job）、资源配额一等公民纪律
- `nop-ai-agent-channel-connector.md`
  - 外部信道连接器设计：飞书/钉钉/企微/Webhook 等通用连接抽象
  - IChannelAdapter 接口、信道会话映射、消息流转、与 IMessageService 的关系
  - Gateway 层设计，不属于引擎 Layer 1~4

## 评测层

- `nop-ai-agent-eval-design.md`
  - Agent 端到端行为评测：声明式 YAML eval 描述（`*.eval.yaml`）、steps 驱动 + assertions 断言、gate/soft 二分、LLM-judge、verdict 三态
  - 走真实 agent session（非 mock），与 AutoTest（方法层录制回放）互补

## 愿景层

- `nop-ai-agent-actor-runtime-vision.md`
  - Platform Layer 具体架构：ActorRuntime、MessageRouter、TeamManager、RecoveryManager、ResourceGuard
- `nop-ai-agent-roadmap.md`
  - **分层架构与实施路线**：四层接口组织（Core → Execution → Reliability → Platform），扩展通过添加接口实现

---

## 阅读顺序

**必读路径**（理解设计原则 → 架构 → 执行模型）：

1. `00-vision.md` — 设计原则和约束
2. `01-architecture-baseline.md` — 架构基线和核心决策
3. `02-execution-model.md` — 执行模型
4. `03-extension-matrix.md` — 扩展点全景与闭合度（架构审计/扩展点查询入口）

**按需深入**：

5. `nop-ai-agent-llm-layer.md` — LLM 层接口设计
6. `nop-ai-agent-usage-and-billing.md` — 用量追踪与按模型计费
7. `nop-ai-agent-context-model.md` — 上下文模型（含 §8 引用式压缩/快照归档增量设计）
8. `nop-ai-agent-context-compaction-economics.md` — 上下文压缩与计价增强（KV 前缀保持/阴影计价/spill）
9. `04-tool-invocation.md` — 工具调用架构
10. `nop-ai-agent-dsl.md` → `nop-ai-agent-plan-dsl.md` → `nop-ai-tool-dsl.md` → `nop-ai-call-agent-dsl.md` — DSL 详细设计
11. `nop-ai-agent-react-engine.md` → `nop-ai-agent-hook-skill-engine.md` → `nop-ai-agent-session-engine.md` — 引擎详细设计
12. `nop-ai-agent-runtime-semantics.md` — DSL 到运行时的语义映射
13. `nop-ai-agent-multi-agent.md` — 多 Agent 协同
14. 策略层：`nop-ai-agent-session-and-storage.md`、`nop-ai-agent-security-and-permissions.md`、`nop-ai-agent-reliability.md`、`nop-ai-agent-branch-affinity-scheduling.md`、`skill-system-design.md`

**扩展方向**：

15. `nop-ai-agent-actor-runtime-vision.md` — Platform Layer 组件设计
16. `nop-ai-agent-channel-connector.md` — 外部信道连接器设计
17. `nop-ai-agent-roadmap.md` — 分层架构与实施路线
18. `nop-ai-agent-eval-design.md` — Agent 端到端行为评测系统
