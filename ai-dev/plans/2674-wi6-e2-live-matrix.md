# 2674 WI6 本地 LLM 实测中转验证（E-2 矩阵 7 行）

> Plan Status: active
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI6 + G-5 + 风险 2；`ai-dev/testing/2026-12-23-wi3-g2-live-test.md`；`ai-dev/testing/2026-12-24-wi4-e3-keycloak-live-test.md`；`ai-dev/plans/2673-wi5-credential-entitlement-spi.md`；`ai-dev/design/nop-ai-gateway/02-account-failover-requirement.md`
> Related: plan 2671（WI3，deferred 终态，D5 模式）、plan 2672（WI4）、plan 2673（WI5，completed）

## Purpose

执行 roadmap WI6 的 E-2 端到端实测矩阵（7 行）：本地 LLM 服务作后端、真实 coding agent 作前端、经 nop 网关全链路实测，全部记录落 `ai-dev/testing/`，满足 G-5（实测矩阵 E-2 全 PASS）——不能 PASS 的行按 2671 D5 模式显式 blocked/deferred 裁定，不以子集冒充全量。

## Current Baseline（逐项核实，带 file:line）

### 实测资产现状（大量已建好，可直接复用）

- 网关载体与路由：`nop-demo/nop-spring-gateway` deployment（独立 Spring Boot exec jar，Tomcat 8095），route `openai-chat`（`/v1/chat/completions`，OPENAI_ENTRY converter + 流式标志）+ `openai-models`，拦截器挂载链 = logging → auth → failover → OpenAI error wire → models 短路：`ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §2。
- LLM provider 配置：`nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/ai/llm/llama-local.llm.xml`（`baseUrl=http://127.0.0.1:8092`，`chatUrl=/v1/chat/completions`）+ `_default.model-class.xml`（`tier-local`，members=`startlux-decision`）。**当前单 provider 单 baseUrl——E-2.5/E-2.6 双后端需扩展 deployment 配置（第二个 account/provider），属部署配置面非产品代码**。
- beans：`src/main/resources/_vfs/nop/main/beans/wi3-g2.beans.xml`、`wi4-e3.beans.xml`（E-3 证据拦截器 `wi4E3UserPrincipalLogInterceptor`）。
- 部署配置：`application.yaml` 已含 `nop.gateway.ai-auth.multi-user=true` + `token-table.enabled=true` + Keycloak JWKS/issuer（8090）+ `nop.http.client.read-timeout: 600s`（>30s TTFB 慢 LLM 修复，`ai-dev/testing/2026-12-24-wi4-e3-keycloak-live-test.md` §7 注记 1）。
- Keycloak：`deploy/keycloak-e3/`（docker-compose.yml + realm-e3.json 声明式 import，宿主 8090，`accessTokenLifespan=60s`；复现命令见 `deploy/keycloak-e3/README.md`）。
- 本地后端：`/opt/homebrew/bin/llama-server`，模型 `StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf`（`--alias startlux-decision`），G-2 用 8092、E-3 用 8096。
- 直连对照组工具（风险 2 要求，可直接复用）：`ai-dev/testing/fixtures/e1/tools/capture_proxy.mjs` + `run_capture.sh`（三家 agent 直连录制用抓包代理）；fixtures 目录结构 `ai-dev/testing/fixtures/e1/{dsh,opencode,zcode}/{qa,tool-loop,reasoning[,image]}/`。
- WI5 双用户绑定机制（E-2.5 机制基础）：`nop_ai_user_account` 表（model-first 生成，H2 DDL 可建）+ `DbUserModelCredentialResolver`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/credential/DbUserModelCredentialResolver.java`）+ `IUserModelEntitlement` 候选过滤 + 无绑定 403 零触达零 attempt 消费——plan 2673 全部 completed（`ai-dev/plans/2673-wi5-credential-entitlement-spi.md` Status Note）。**但双用户分账 E2E 是 stub 后端级**（`TestMultiUserCredentialChainE2E`，`twoUsers_routeToDifferentBackendAccounts_viaBindings`，2673 line 124；"真实本地多后端实测留 WI6 E-2.5" 2673 line 41/52）。
- failover 流式中断切换机制（E-2.6 机制基础）：W7 网关形态 `BufferedStreamingPublisher`（首段缓冲窗口 N=10 元素/T=1000ms，窗口内失败 → 重选 + 重订阅，已缓冲元素丢弃）+ `bufferEnabled`（缺省 false）——`ai-dev/design/nop-ai-gateway/02-account-failover-requirement.md:100`。**机制存在但从未做过真实双后端进程级实测**。
- 并发/饱和语义（E-2.7 可测部分）：`CandidateHealth.concurrencyLimit`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/CandidateHealth.java:23`）+ 429 → RATE_LIMITED 分类（`AiGatewayFailoverInterceptor.java:416-417`）+ 全池饱和 `ERR_AI_MODEL_CLASS_SATURATED` fail-loud。**虚拟 key 配额执行属 WI7，未实现**（roadmap line 34/123）。
- 流式链路健康：E-3 D1（流式响应悬挂）已修复并有真实冒烟 PASS（`2026-12-24-wi4-e3-keycloak-live-test.md` §6 D1 修复小节 + §7 C7-r1/r3/opencode JWT 全链 PASS）。

### 矩阵逐行现状裁定

| 行 | 现状证据 | 裁定 |
|---|---|---|
| E-2.1 基础对话+流式（opencode→本地后端） | G-2 opencode 流式经网关→llama-server PASS（`2026-12-23-wi3-g2-live-test.md` §4）；E-3 §7 opencode JWT 流式再次 PASS | **复跑补记录**（复跑原因：G-2 之后网关流式引擎有 D1 修复 + seam 变更，需在 HEAD 重验并产出本计划的时效性记录）。后端名义「ollama」按 Decision D1 裁定为 llama-server（矩阵允许面次选） |
| E-2.2 tool_calls 多轮（ZCode→本地 OpenAI-compatible） | G-2 时模型侧 tool arguments 非法 FAIL（缺起始 `{`，`2026-12-23-wi3-g2-live-test.md` §4/§5 说明），网关 wire 面 curl 全绿（§3 tool_calls 单轮/多轮 PASS）；ZCode 前端 blocked（§6，无 CLI/headless） | 双重 blocked 面：①前端 ZCode 无 CLI（外部条件，D5 先例）；②模型 tool-call 模板质量（能力面）。处理 = 换支持 tools 的 llama-server 参数/模型重试 + 直连对照组剥离网关因素 + wire 正确性证据（curl）入档；ZCode 前端按 D5 显式 blocked，不冒充全量（Decision D2） |
| E-2.3 虚拟 key 接入（dsh） | E-3 C8a/C8b 虚拟 key curl 冒烟 PASS（`2026-12-24-wi4-e3-keycloak-live-test.md` §3），**dsh 全链未测** | **补 dsh 全链**（baseURL=网关 + credential 头 → token→user→共享后端账号） |
| E-2.4 Keycloak JWT（opencode） | E-3 §7 opencode JWT 全链 PASS（C7-r1/r3 + opencode run PASS） | **复跑补记录**（同 E-2.1 理由：HEAD 重验 + 时效性记录归属本计划） |
| E-2.5 多用户分账（user-A+user-B、本地后端×2） | WI5 双用户分账 E2E stub 级 PASS（2673 line 124），真实双后端未测 | **本计划新建真实双后端实测**：两个 llama-server 端口（或 llama-server + stub server），两个测试用户 `nop_ai_user_account` 绑定到不同后端账号，验证各自路由到授权后端、互不越权 |
| E-2.6 failover 中断流 | W7 机制存在（`BufferedStreamingPublisher`，见上），无真实双后端实测 | **真实双后端实测**：杀主后端进程，验证首段缓冲内切备胎续传；窗口外断流语义一并记录 |
| E-2.7 配额/并发 | 虚拟 key 配额执行在 WI7（未实现）；并发饱和语义：全候选 concurrencyLimit 打满 → `ERR_AI_MODEL_CLASS_SATURATED` fail-loud；429→RATE_LIMITED 仅当上游产出 429（llama-server 不产，本计划不可测） | **裁定**：本计划可测部分 = 并发饱和（断言钉死见 Phase 3 执行项）+ 错误 wire 正确；「配额拒绝语义」（token 配额）与「上游 429→RATE_LIMITED」半行显式移交 WI7——见 Deferred But Adjudicated #1 |

### 已知缺陷/观察项对本矩阵的影响

- ④ 流式无 `data: [DONE]` 终止帧（`2026-12-23-wi3-g2-live-test.md` §5.4，登记未修）：矩阵各行流式判定以「字节到达 + 连接终止 + 语义完整」为准，不以 `[DONE]` 为 PASS 条件（现状：E-3 D1 修复小节确认 `[DONE]` 不出现于网关出口为平台既有语义）。
- ⑤ failover 切换路径原始错误证据被吞（§5.5，未修）：E-2.6 记录时需临时插桩或以网关日志 + 后端进程退出记录旁证，证据形态在记录中如实注记。
- ⑦ 熔断阈值过敏感——单次上游失败即 OPEN 整池、需重启网关恢复（§5.7，观察未裁定）：**直接威胁 E-2.5/E-2.6 的多后端实测设计**（杀主后端可能触发整池 OPEN 导致备胎也不可达）——Phase 1 必须先裁定熔断阈值部署语义（Decision D3）。
- ⑧ 非流式 wire `id:null`（§5.8，未修）：不阻塞矩阵，记录中如实注记。

## Goals

- E-2 矩阵 7 行每行产出 `ai-dev/testing/` 时效性实测记录（含命令、输出、进程/端口清单），可 PASS 的行 PASS，不可 PASS 的行显式 blocked/deferred（D5 语义）。
- 每行先有「直连后端（绕网关）对照组」证据，再走网关（roadmap 风险 2），对照差异如实归因（网关缺陷 vs 模型/agent 能力）。
- E-2.5/E-2.6 完成真实双后端（两个 llama-server 进程/端口）下的多用户分账与 failover 中断流实测——把 WI5 stub 级 PASS 与 W7 机制存在升级为 live 证据。
- G-5 判定收敛：全 PASS → roadmap WI6 具备 `planned`→`done` 条件；存在 blocked 行 → 本计划按 2671 D5 模式取 `deferred` 终态，G-5 保持 gating。

## Non-Goals

- 不实现虚拟 key 配额执行（WI7）、per-user 用量记账、管理端页面。
- 不修 WI3 遗留观察项④⑤⑦⑧（除非 Phase 1 D3 裁定要求最小部署面调整；产品代码缺陷修复走独立 bug/successor 流程）。
- 不做 ZCode GUI 自动化接入或改写用户活跃配置面（`~/.zcode/v2/provider_config.json`）——ZCode 相关行按 D5 显式 blocked。
- 不重做 failover/routing 机制本体（owner：failover roadmap）；本计划只做真实环境验证。
- 不引入新的本地 LLM 服务种类（vLLM 等）除非 E-2.2 换模型裁定无法用 llama-server 达成。

## Decision

- **D1（E-2.1/2.3/2.4 后端裁定）**：矩阵表格名义「ollama」在现有资产面不可行（ollama dialect 未在任何实测环境部署；llama-server OpenAI-compatible 通道已三度实测绿）。裁定：E-2 全矩阵后端统一用 llama-server（OpenAI-compatible 本地 server），符合 roadmap WI6 line 117 明文允许的「次选：任一 OpenAI-compatible 本地 server（验证 WI2 wire codec 在非 ollama 方言下的正确性）」。ollama dialect 真机通道降级为 out-of-scope improvement（Deferred #2）——不影响「本地 LLM 实测中转」的验证目标成立。
- **D2（E-2.2 双重 blocked 裁定）**：①模型能力面：先以 llama-server 启动参数/备选模型（支持 tool-call 模板的 GGUF）+ 直连对照组重试；若直连对照组本身能产出合法 tool_calls 而经网关失败 → 网关缺陷（`Fix`，升级 bug 笔记）；若直连也失败 → 如实记录模型局限 + 以 G-2 curl tool_calls wire 全绿证据（`2026-12-23-wi3-g2-live-test.md` §3）作为网关 wire 正确性证据，行裁定为「模型能力受限、网关面 PASS」，并在 G-5 判定中按 blocked-on-environment 处理。②前端面：ZCode 无 CLI（G-2 §6 先例），E-2.2 前端按 D5 用 opencode/dsh（openai-compatible 指网关）替代主验，ZCode 形态保持显式 blocked 项（缺失环境 + 解除条件照录），不静默跳过。
- **D3（熔断阈值部署裁定，Phase 1 前置）**：G-2 观察⑦（单次上游失败即 OPEN 整池 + 需重启恢复）与 E-2.5/E-2.6 实测设计直接冲突。裁定路径：Phase 1 先核实 `ThresholdBreaker` 缺省阈值/冷却配置的部署可调性；可调机制二选一（application.yaml 无该键——已核实）：demo 侧 delta beans 覆盖 `nopFailoverCircuitBreaker`（constructor-args 注入阈值/冷却）或注入自定义 breaker；备胎侧亦可在 60s 冷却 + HALF_OPEN probe 后自愈（重启为兜底纪律）。裁定动作 = 以部署配置调整到适合多后端实测的形态（记录进测试记录），产品缺省值不改；若不可调 → E-2.5/E-2.6 需在每次故障注入后重启网关进程的流程下执行（记录如实注记），并登记观察项⑦为 E-2.6 的 successor 输入。**本裁定只动部署面，不动产品代码。**
- **D4（资源隔离与执行顺序纪律）**：E-2.6 故障注入（杀进程）与其余各行严格资源隔离：E-2.6 用独立端口段（主 8096/备 8097 + 网关重启后验证），执行顺序上 E-2.6 放最后；每行结束统一 kill 本行启动的进程（pid 清单入记录，G-2 §7 先例）。每行先直连对照组再走网关；对照组录制可复用 `capture_proxy.mjs`（`ai-dev/testing/fixtures/e1/tools/`）。

## Execution Plan

### Phase 1 - 环境与部署准备（双后端形态 + D3 裁定）

Status: in progress
Targets: `nop-demo/nop-spring-gateway`（deployment 配置面）、`ai-dev/testing/`（记录）

- Item Types: `Decision | Proof | Follow-up`

- [ ] D3 裁定：核实 `ThresholdBreaker` 阈值/冷却的部署可调性，落地部署配置调整或重启流程纪律，写进测试记录环境节
- [ ] 双后端部署形态落地：第二个后端账号/端口（llama-server ×2：主 8096 + 备 8097，一次钉死）；`llama-local.llm.xml`/`_default.model-class.xml`/`application.yaml` 扩展为双候选（同 provider 双 account 或双 provider 链），验证 `/v1/models` 聚合与路由候选面
- [ ] **全被测 user 绑定行**（评审 Blocker）：multi-user=true 全局生效下，无绑定 user 一律 403——H2 `nop_ai_user_account` 为**全部被测身份**建绑定行：user-A/user-B（E-2.5/2.6，各指向不同后端账号）、alice（JWT，E-2.1/2.4）、dsh 虚拟 key 的 userId（E-2.3），均指向可用后端账号（复用 WI5 DAO/BizModel 形态，2673 交付物）；虚拟 key token 表建对应行
- [ ] **token lifespan 纪律前置**（评审 Minor）：过期用例用 curl + 60s lifespan；agent 全链临时放宽 realm accessTokenLifespan（3600s）、测后恢复并复核（E-3 §7 注记 2 先例）
- [ ] E-2.2 前置：llama-server tool-call 能力摸底（备选 GGUF/参数直连 curl 探测），产出 D2② 的模型选型结论
- [ ] 进程/端口台账建立（每行 pid 清单模板，G-2 §7 形态）
- [ ] 部署配置面变更经 nop-ib `check --paths <变更资源文件>`（xml 配置错误只在运行时暴露，评审 Minor）

Exit Criteria:

- [ ] D3 裁定结论落测试记录（可调配置名或重启流程纪律），且有部署面验证证据（如放宽后连续上游失败不再整池 OPEN，或重启流程可复现）
- [ ] 双后端同时在线：curl 直打两端口均 200；可观测判定（评审 Major 改）：`/v1/models` 聚合含双候选 + 网关日志候选面含两 accountKey——无轮换语义下普通请求恒选首个健康候选，「命中不同后端」验证归并双用户绑定条目
- [ ] 双用户绑定生效：user-A/user-B 虚拟 key/JWT 经网关请求分别命中各自绑定后端（网关日志 accountKey/baseUrl 证据）
- [ ] E-2.2 模型选型结论落记录（选定模型直连 tool_calls curl 产出合法 arguments，或确认无可选模型 → D2② blocked 分支）
- [ ] 端到端验证：网关→双后端路由链从 agent 请求入口到不同后端账号出口完整走通（含 user 维度）
- [ ] 部署配置面变更经 nop-ib `check --paths` 证据（或如实注记 direct Maven 兜底，先例 12-23/12-24）
- [ ] No owner-doc update required（纯部署配置面 + 测试准备；`nop-demo/` 为独立 demo pom 非发布仓 owner 面）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - E-2.1/E-2.3/E-2.4（复跑补记录 + dsh 虚拟 key 全链）

Status: planned
Targets: ai-dev/testing/ 下 wi6-e2-matrix 系列记录文件（创建后路径回填）

- Item Types: `Proof`

- [ ] E-2.1 复跑：opencode（静态 key 或 JWT）经网关→llama-server 流式问答，SSE 透传、usage 回传、finish 归一三项验证点逐一记录（对照 G-2/E-3 旧证据，HEAD 差异如实注记）
- [ ] E-2.4 复跑：Keycloak JWT（password flow）+ opencode 全链 + 过期 401（复用 `deploy/keycloak-e3`，accessTokenLifespan 60s 用例形态照 E-3 C2）
- [ ] E-2.3 dsh 虚拟 key 全链：dsh（baseURL=网关 + credential）→ 虚拟 key → userPrincipal → 共享后端账号，流式问答 PASS；无效虚拟 key 401 反例
- [ ] 每行前置直连对照组：agent 直连 llama-server 同 case 先行（绕网关），结果入记录作归因基线（风险 2）
- [ ] **每 case 前置非 403 检查**（评审 Blocker 配套）：multi-user=true 下被测 user（alice/dsh vkey user）已建绑定行（Phase 1），case 开始先验证经网关非 403 才进入正式判定

Exit Criteria:

- [ ] E-2.1/E-2.3/E-2.4 三行各有完整命令 + 输出 + 结果判定的测试记录段落；每行含对照组对照结论
- [ ] **端到端验证**：三行均为「agent 进程 → 网关 8095 → llama-server → SSE 字节回到 agent 终端输出」完整路径（D1 修复后形态：字节到达 + 连接终止）
- [ ] 三行 PASS 判定明确（或 blocked 显式记录 + 解除条件），usage/finish/userPrincipal 网关日志证据齐备
- [ ] No owner-doc update required（时效性测试记录，接入指南整理归 WI7）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - E-2.5/E-2.6/E-2.7（真实双后端分账 / failover 中断流 / 并发上限）

Status: planned
Targets: ai-dev/testing/ 下 wi6-e2-matrix 系列记录文件（创建后路径回填）；依赖 Phase 1 双后端形态 + D3 裁定

- Item Types: `Proof | Follow-up`

- [ ] E-2.5：user-A+user-B（虚拟 key 与 JWT 各验一形态）并发/先后请求，验证各自路由到授权后端、互不越权（网关日志后端账号证据 + 后端进程日志旁证）；无绑定用户 403 零触达反例复验（live 环境，对照 2673 stub 级）
- [ ] E-2.6：流式请求经网关，窗口内 kill 主后端进程（8096），验证 BufferedStreamingPublisher 切备胎（8097）续传、客户端流完整不重复前缀（已缓冲元素丢弃语义）；窗口外 kill 断流语义对照记录；缺陷⑤（切换路径错误证据被吞）的旁证形态如实注记
- [ ] **E-2.6 备胎形态与预热裁定**：备胎允许 OpenAI-compatible stub server（无 27B 双实例内存压力）；若用真实双 llama-server 则先完成备胎预热（模型加载分钟级）再执行窗口内 kill
- [ ] E-2.7 并发饱和断言（钉死）：双候选 concurrencyLimit 配置为 1 → 并发打满全池 → 断言 `ERR_AI_MODEL_CLASS_SATURATED` fail-loud + OpenAI error wire 形态正确（SATURATED→server_error/5xx 或平台既有映射，以实际 wire 形态如实记录）；虚拟 key token 配额项与上游 429→RATE_LIMITED 半行不测（llama-server 不产 429；WI7，Deferred #1）
- [ ] 执行顺序纪律：E-2.6 最后执行，独立端口段，每行结束 kill 本行进程（D4）

Exit Criteria:

- [ ] E-2.5 双用户路由互不越权有网关 + 后端双侧日志证据；403 反例 live 复验 PASS
- [ ] **端到端验证（E-2.6）**：主后端进程被 kill 后，同一客户端 SSE 流在首段缓冲窗口内切备胎续传到最终输出完整（客户端不感知前缀重复/中断），或窗口外断流语义符合 W7 规格并如实记录
- [ ] E-2.7 饱和断言有可复现命令 + `ERR_AI_MODEL_CLASS_SATURATED` wire 证据；配额项与 429 半行显式标注 deferred→WI7
- [ ] 接线验证（rule #23）：failover 流式重订阅在真实双后端环境被运行时触发（备胎后端收到第二次请求的日志证据），非仅机制代码存在
- [ ] 资源隔离核验：E-2.6 执行后其余行环境未被污染（E-2.6 置于最后的执行顺序 + pid 清单证明）
- [ ] No owner-doc update required（若 E-2.6/2.7 揭示产品缺陷 → 按 guide 升级 bug 笔记，不在本计划内修）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - E-2.2 tool_calls（模型能力 + 前端替代 + ZCode blocked 语义）

Status: planned
Targets: ai-dev/testing/ 下 wi6-e2-matrix 系列记录文件（创建后路径回填）（或并入 part1/2 记录）；依赖 Phase 1 模型选型结论

- Item Types: `Proof | Fix | Follow-up`

- [ ] 直连对照组先行：选定模型 llama-server 直连 + 真实 agent（opencode 或 dsh，openai-compatible 指后端）tool_calls 多轮，判定模型能力面是否成立
- [ ] 经网关 tool_calls 多轮（ZCode 矩阵名义 → D2② 裁定：opencode/dsh 主验）：tool 参数分片重组、多轮执行闭环；若直连 PASS 而经网关 FAIL → 定位网关缺陷升级 `Fix`（bug 笔记流程）
- [ ] 网关 wire 正确性证据固化：curl tool_calls 单轮/多轮/回传链在 HEAD 复验（G-2 §3 形态照录）
- [ ] ZCode 形态显式 blocked 记录（缺失环境 + 解除条件照录 G-2 §6，不静默跳过，D5 语义）

Exit Criteria:

- [ ] E-2.2 行判定落记录：模型能力面（直连对照组结论）+ 网关面（经网关结果或 curl wire 证据）双面归因明确
- [ ] 若发现网关 live defect：已登记（bug 笔记或 follow-up 路径明确），不静默降级；若模型能力受限：blocked-on-environment 显式记录 + G-5 gating 语义写明
- [ ] ZCode blocked 项在本计划与 G-5 判定中显式保留（不冒充全量）
- [ ] 端到端验证：tool_calls 多轮（经网关 PASS 分支时）为「agent 发起 → 网关 → 后端 → tool 结果回传 → 网关 → 后端 → 最终回答」完整闭环
- [ ] No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - 矩阵收口与 G-5 判定

Status: planned
Targets: 本 plan、`ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md`（G-5 判定结果，由 coordinator 串行写状态块）

- Item Types: `Decision | Proof`

- [ ] **G-5/E-2.7 判定语义收敛裁定（coordinator 记录项，评审 Major3）**：由 coordinator 在 roadmap 状态块/本文件显式记录「E-2.7 配额半行归 WI7 successor；WI6 done 条件 = 其余 6.5 行全 PASS + E-2.7 并发半行（饱和判定见 Phase 3 钉死断言）PASS」——该裁定未记录前 roadmap WI6 状态不得变动（防静默放宽 G-5）
- [ ] 7 行判定总表落最终测试记录（每行 PASS / blocked / deferred 及归因），agent 配置样例随记录入库（roadmap WI6 交付要求）
- [ ] G-5 判定：全 PASS → 建议 roadmap WI6 具备 `planned`→`done` 条件；存在 blocked 行 → 本计划 `deferred` 终态（2671 D5 模式），G-5 gating 保持，blocked 项移入 Deferred But Adjudicated
- [ ] WI7 依赖项显式移交：E-2.7 配额执行补测写入 Deferred But Adjudicated #1（successor = WI7 owner plan）
- [ ] 本计划状态终局裁定（completed 或 deferred），不 commit（按任务约束留给 coordinator）

Exit Criteria:

- [ ] 矩阵 7 行判定总表完整、每行可与对应记录段落互查
- [ ] G-5 判定结论明确且与 roadmap 门表语义一致（不提前宣告 done）
- [ ] 本计划 Plan Status / Phase Status / Exit Criteria / Closure Gates / daily log 五处文本一致（guide rule #19）
- [ ] `ai-dev/logs/` 收口条目已更新

## Closure Gates

- [ ] 矩阵 7 行每行有 `ai-dev/testing/` 实测记录（PASS 或显式 blocked/deferred + 归因），无静默跳过
- [ ] 每行有直连对照组（绕网关）证据先行（风险 2）
- [ ] E-2.5/E-2.6/E-2.7 完成真实双后端环境实测（主后端必须真实 llama-server；E-2.6 备胎 stub 形态按 Phase 3 裁定如实记录，不计 stub 级）
- [ ] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift（实测发现的网关缺陷全部登记且归属明确）
- [ ] G-5 判定落定：PASS 或 blocked 项显式 deferred（2671 D5 模式），WI6 roadmap 状态不提前改 done
- [ ] Pure documentation/test-recording plan：无产品代码变更（除 Phase 1 部署配置面），`./mvnw compile/test` 不适用本计划 Closure Gates；若实测过程产生产品代码修复 → 修复项拆独立 successor，不在本计划面内
- [ ] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（本计划为实测验证型计划，audit 核对记录完整性与归因诚实性）
- [ ] check-doc-links（`node ai-dev/tools/check-doc-links.mjs --strict`）通过（新增记录文件含链接）

## Deferred But Adjudicated

### 1. E-2.7 虚拟 key 配额拒绝语义（token 配额执行）

- Classification: `out-of-scope improvement`（功能未实现，非本计划可测面）
- Why Not Blocking Closure: 虚拟 key 配额执行属 WI7 交付（roadmap line 34/123），当前网关无该执行点，E-2.7 的「配额拒绝语义」验证对象不存在；本计划已测并发饱和（`ERR_AI_MODEL_CLASS_SATURATED`，Phase 3 钉死断言）覆盖矩阵行可测部分；上游 429→RATE_LIMITED 半行同为 llama-server 不可测面，随本项归 WI7。非 live defect、非 contract drift——是 roadmap 内的 WI 间依赖顺序。
- Successor Required: `yes`
- Successor Path: WI7 owner plan（配额实现后补测 E-2.7 配额拒绝半行）

### 2. ollama dialect 真机通道（E-2 后端名义「ollama」）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: D1 裁定后端统一 llama-server（roadmap line 117 明文允许的次选形态），本地 LLM 中转验证目标不受影响；ollama 通道属 dialect 多样性增强，平台已有 ollama dialect 注册（`LlmDialectFactory`），缺的只是真机部署验证。
- Successor Required: `no`（可作为独立小实测任务随时补）

### 3. ZCode 矩阵形态接入（E-2.2 前端名义 + G-2 遗留 blocked）

- Classification: `watch-only residual`（外部条件依赖）
- Why Not Blocking Closure: ZCode 无 CLI/headless 形态、provider 接入需改写用户活跃配置面（G-2 §6 先例，外部条件不因本计划执行而消除）；本计划以 opencode/dsh 主验 + ZCode 显式 blocked 保真，G-5 gating 语义不受掩盖。
- Successor Required: `yes`
- Successor Path: ZCode 提供 CLI/headless 或人工 GUI 配置后的补测会话（与 G-2 ZCode 补测同批）

### 4. WI3 遗留观察项④⑤⑦⑧（若 D3 裁定为产品面）

- Classification: `watch-only residual`
- Why Not Blocking Closure: ④⑤⑧为已登记的 WI3 follow-up（不改矩阵行 PASS 判定，记录中如实注记）；⑦若 D3 裁定产品缺省值需调整 → 属产品代码变更，拆 successor（failover/nop-gateway 面），本计划只以部署面绕行完成实测。
- Successor Required: `yes`（⑦ 视 D3 结论）
- Successor Path: nop-gateway/nop-ai-gateway 观察项处置（failover roadmap 或独立 bug 流程）

## Non-Blocking Follow-ups

- agent 配置样例整理进 `docs-for-ai` 接入指南归 WI7（roadmap WI6 line 118 交付归属）
- 实测期间发现的打包面预先存在失败（nop-dao `TestSqlLogTraceFields`，E-3 §5 注记）继续待 owner

## Closure

Status Note: （收口时填写）
Completed: YYYY-MM-DD

Closure Audit Evidence:

- Reviewer / Agent: （待独立 closure audit）
- Evidence: （待填）

Follow-up:

- （收口时按实际填写）
