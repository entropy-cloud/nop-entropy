# 2671 WI3 Phase 3（G-2）实测记录：独立网关 OpenAI 兼容入口 × 三家 agent

- Date: 2026-12-23
- Status: done（部分通过；ZCode 显式 blocked，见下）
- Executor: exec-g2（subagent of lead，plan 2671 WI3 Phase 3）
- 产物性质: 时效性实测记录；接入指南整理归 WI7（plan Exit Criteria 裁定）

## 1. 环境

| 项 | 值 |
|---|---|
| 仓库 | `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`（master，工作区直改，未 commit） |
| 后端 | `/opt/homebrew/bin/llama-server`，模型 `/Volumes/data2/models/StartLux-Decision-v1.1-27B-AutoThink-GGUF/StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf`（`--alias startlux-decision`，`-c 32768`，host 127.0.0.1:8092） |
| 网关载体 | `nop-demo/nop-spring-gateway`（Spring Boot 独立进程，exec jar，Tomcat 8095），`java -jar nop-spring-gateway-1.0.0-SNAPSHOT-exec.jar --server.port=8095`，日志 `_tmp/wi3-g2/gateway.log` |
| 端口 | llama-server=8092、网关=8095（未用 8091/8093；抓包代理未需要） |
| agent | opencode（`opencode run`）、dsh（`dsh headless`，profile=headless）；ZCode 见 §6 blocked |

## 2. 网关 deployment 配置（wi3 路由落地）

D1 独立网关形态落地于 `nop-demo/nop-spring-gateway`（本模块为独立 pom，不进发布仓）：

- 路由载体 `src/main/resources/_vfs/nop/main/app.gateway.xml`：route `openai-chat`
  （`/v1/chat/completions`，`backendMessageConverter="OPENAI_ENTRY"`，
  `<streaming enabled="${svcCtx.request.data != null and svcCtx.request.data.stream == true}">`，
  `<invoke ... wrapResponse="true"/>`）+ route `openai-models`（GET `/v1/models`）；
  拦截器挂载链（xml 声明序）= logging → auth（`nopAiAuthGatewayInterceptor`）→
  failover（`nopAiGatewayFailoverInterceptor`）→ OpenAI error wire
  （`nopAiOpenAiErrorWireInterceptor`）→ models 短路（`nopAiOpenAiModelsGatewayInterceptor`）。
- LLM provider `src/main/resources/_vfs/nop/ai/llm/llama-local.llm.xml`（`x:extends="default.llm.xml"`，
  `baseUrl=http://127.0.0.1:8092`，`chatUrl=/v1/chat/completions`）。
- 模型归属 `src/main/resources/_vfs/nop/ai/llm/_default.model-class.xml`：
  `tier-local`，members=`startlux-decision`，candidate provider=`llama-local`。
- `application.yaml`：`nop.ai.service.default-llm: llama-local`（failover provider 链 primary 键）、
  `nop.gateway.ai-auth.valid-keys: sk-wi3-live-2026`（D2 静态白名单）、
  `nop.gateway.http-filter.enabled: true`、`nop.gateway.logging.enabled: true`（实测证据日志）、
  `nop.ioc.app-beans.files: /nop/main/beans/wi3-g2.beans.xml`（挂接
  `nopGatewayErrorResponseMapper_openai-models`，使 `/v1/models` 的 401 也走 OpenAI error wire）。
- pom：`nop-demo/nop-spring-gateway` 增加 `nop-ai-gateway` 依赖（显式版本，nop-bom 未收录该新模块），
  移除 demo 的 `nop-tcc-integration`/`nop-tcc-dao`（TCC demo 栈在网关进程中 IoC 循环等待
  `nop.err.ioc.bean-init-self-wait`，与 WI3 无关，独立网关形态不需要）。

## 3. 网关侧验收（curl 直打，全部 PASS）

| case | 命令要点 | 结果 |
|---|---|---|
| /v1/models 聚合 | `GET /v1/models` + Bearer key | 200 `{"object":"list","data":[{"id":"startlux-decision","object":"model","owned_by":"tier-local"}]}` |
| 非流式问答 | POST body `stream:false` | 200，OpenAI chat.completion wire（choices.0.message.content 正确） |
| 流式 SSE | POST body `stream:true` | 200 `text/event-stream`，`data: {...chunk}` 增量 + usage 终帧 |
| tool_calls 单轮 | 带 tools 数组 | 200 `finish_reason:"tool_calls"`，tool_calls wire 完整（id/function/arguments） |
| tool_calls 多轮回传 | assistant(tool_calls)+tool+user | 200，回传链正确（修复后，见 §5 缺陷①②③） |
| auth 401（chat/models） | 错误 key | 401 + OpenAI error wire `{"error":{"message":"Gateway rejected request: 401","type":"authentication_error","code":"invalid_api_key"}}` |
| 后端宕机非流式 | 杀 llama-server 后 POST | 400 OpenAI error wire（熔断饱和语义，形态合规；原始 connect-fail 证据被 failover 重试吞没——见 §5 缺陷⑤观察） |
| 后端宕机流式 | 杀 llama-server 后 stream | 修复前 **FAIL**（平台错误 wire 500）；缺陷⑥按 coordinator 裁定修复后复测：200 SSE `data: {"error":{"message":...,"type":"server_error","code":"upstream_transient_error"}}` + `data: [DONE]` 终止帧（修复点 = `OpenAiErrorWireGatewayInterceptor.onError` 对流式路由全分类产出终止性 OpenAI error wire——该拦截器 onError 由映射链在缓冲层重试预算耗尽后触达，switchable rethrow 只会落入 GatewayHttpFilter 平台错误出口；真实 HTTP status 在本挂接点已不可改，未扩 nop-gateway 面，D3「真实 status」语义留待 coordinator 裁定是否授权第三处 nop-gateway seam） |

## 4. agent 实测矩阵

- agent 传输事实：opencode/dsh 均以 `stream:true` 经网关（gateway request 日志证据
  `_tmp/wi3-g2/gateway.log`，`nop.gateway.request:path=/v1/chat/completions,body={"...","stream":true,...}`）。
  两家 SDK 不提供「强制非流式」开关；非流式 wire 由 §3 curl 案例覆盖。
- 配置样例：opencode `_tmp/wi3-g2/agents/oc-workspace/opencode.json`（provider npm
  `@ai-sdk/openai-compatible`，baseURL `http://127.0.0.1:8095/v1`，apiKey 同白名单 key）；
  dsh `~/.dsh/profiles/headless/cordis.patch.yml`（`llm-pi-ai.providers.nopg2`，
  `api: openai-completions`，`apiKeyEnv: NOPGW_API_KEY`，`agent-default-model: nopg2/startlux-decision`）。

| agent | 非流式问答 | 流式问答 | tool_calls 一轮 | 结论 |
|---|---|---|---|---|
| opencode | N/A（SDK 仅流式；流式 case 覆盖） | PASS：`opencode run "只输出两个字：你好"` → 「你好」 | **FAIL（模型侧）**：模型两次产出缺 `{` 起始的非法 tool arguments（`"path":"..."} `），harness 拒收；网关 wire 面 tool_calls 下发/回传正常 | 部分通过 |
| dsh | N/A（同上） | PASS：`dsh headless "只输出两个字：你好"` → 「你好」 | **FAIL（模型侧）**：同样缺 `{` 的非法 arguments，dsh 报 `INVALID_TOOL_ARGUMENTS`；网关下发链正常 | 部分通过 |
| ZCode | blocked | blocked | blocked | 见 §6 |

说明：模型（StartLux-Decision-v1.1-27B-AutoThink，Q4_K_M）在 agent 工具面反复产出缺起始 `{` 的
arguments JSON；同一模型对 curl 直接 tool_calls prompt 可产出合法 arguments——属模型 tool-call
模板质量问题，非网关/converter 缺陷（converter 对非法 arguments 已按 §5 缺陷②修复为合法空对象回退）。
修复后网关侧 tool_calls 多轮回传（含 tool 结果回传、assistant-tool_calls 原样重建）curl 全绿。

## 5. 发现的产品缺陷/缺口清单（本 slice 内已修 ①②③，④⑤⑥ 登记 follow-up）

1. **[已修] `<invoke>` 缺省把上游 JSON 按 ApiResponse bean 属性展开**：`InvokeProcessor`
   对非 2xx/200 响应 `getBodyAsBean(ApiResponse.class)`，openai wire 的 `choices` 等键
   触发 `nop.err.core.reflect.unknown-bean-prop` → 每请求 fail。deployment 修复 =
   route `<invoke wrapResponse="true">`。**测试盲区**：Phase 1/2 测试经 FakeHttpClient
   注入 ApiResponse，绕过 InvokeProcessor，未覆盖真实 HTTP 装配——建议补 GatewayHttpFilter
   级端到端测试（follow-up）。
2. **[已修] OpenAiDialect tool 消息序列化 `"name":null`**：`buildMessages` 对
   `ChatToolResponseMessage` 无条件 `put("name", toolMsg.getName())`，null 时产出显式 JSON null，
   llama-server 500 `type must be string, but is null`。修复 = name 为 null 时缺省字段
   （OpenAI wire 中 name 可选）。`OpenAiDialect.java` convertMessage tool 分支。
3. **[已修] 非法 tool arguments 级联产出非法 assistant wire**：`parseArgumentsJson` 解析失败
   返回 null → `JSON.stringify(null)` = `"null"` arguments / 或空 assistant 消息 → llama 400
   `Assistant message must contain either 'content' or 'tool_calls'!`，断开 agent 多轮工具修复环。
   修复 = 解析失败回退空对象（`OpenAiDialect.parseArgumentsJson`）+ buildMessages 剔除
   零载荷 assistant 消息（content 空、无 tool_calls/thinking）。
4. **[登记] 流式响应无 `data: [DONE]` 终止帧**：网关流式出口以 usage 帧收尾，缺 OpenAI
   契约的 `[DONE]` 终止事件；严格 OpenAI 客户端可能挂流。owner：nop-gateway
   StreamingProcessor / failover 流式出口（roadmap WI3 follow-up）。
5. **[登记] failover 首次 attempt 错误证据被重试吞没**：attempt0 失败进入切换路径后，
   最终客户端只见重试路径异常（如 saturated），原始上游错误（如 llama 500 wire）无日志落点
   （诊断需临时插桩才能定位）。建议 failover 在 decide*Failure 切换分支 WARN 记录原始错误
   （可观测性缺口）。
6. **[已修，Phase 3 收尾裁定 in-scope Fix] 流式首字节前 connect-fail 走平台错误 wire**：
   修复 = `OpenAiErrorWireGatewayInterceptor.onError` 流式路由全分类产出终止性 OpenAI error
   wire（不再 switchable rethrow——到达该拦截器时缓冲层重试预算已耗尽）；回归钉子 =
   `TestOpenAiEntryGateway.streamConnectRefusalEmitsTerminalOpenAiErrorChunk`。形态偏差（如实）：
   终止帧经既有 unwrap seam 输出为 200 SSE error event，非「真实 HTTP status + Retry-After」
   ——后者需 nop-gateway 侧 filter fallback 挂接 mapper（本轮裁定不扩 nop-gateway 面，留待
   coordinator 裁定）。
7. **[观察] 熔断阈值过敏感**：单次上游 400/500 即 OPEN 整个模型类池（后续请求
   `ERR_AI_MODEL_CLASS_SATURATED`，需重启网关进程恢复），实测期间多次阻断连续测试。
   建议核对 ThresholdBreaker 缺省阈值与冷却配置的部署语义。
8. **[观察] 非流式响应 wire `id:null`**：`buildResponse` 重建后顶层 `id` 丢失（llama 返回
   chatcmpl id），客户端关联性弱化。owner：OpenAiDialect response 元数据回填。

## 6. ZCode blocked（D5 语义）

- 现状：`/Applications/ZCode.app`（electron 4.2.1）存在，但无 CLI/headless 形态——
  `Contents/MacOS/ZCode --help` 仅启动 GUI 进程（实测后即退出，未留驻）；provider 接入
  需 GUI 内配置（`~/.zcode/v2/provider_config.json` template 体系无 CLI 写入口，且属用户
  活跃配置，不宜由 agent 自主改写）。
- 缺失环境：ZCode headless/CLI 运行面（或经 GUI 自动化的人工会话）。
- 解除条件：ZCode 提供 CLI/headless 入口，或人工在 GUI 中将自定义 provider
  （openai-chat-completions，baseURL `http://127.0.0.1:8095/v1`，key `sk-wi3-live-2026`，
  model `startlux-decision`）配置后由人工/后续会话补测三 case。
- 按 D5：本项在 plan Phase 3 checklist 保持 blocked 显式记录；G-2 完整判定按 roadmap 保持 gating。

## 7. 进程清理

- llama-server pid 60427、网关 exec jar 进程（`nop-spring-gateway-1.0.0-SNAPSHOT-exec.jar`）：
  执行结束时统一 kill（见执行报告 pid 清单）；`_tmp/wi3-g2/pids.txt` 留有启动记录。
- dsh profile 配置：`cordis.patch.yml` 原文件备份于
  `~/.dsh/profiles/headless/cordis.patch.yml.bak-wi3g2`（headless profile 原为空 `[]`）。

## 8. 变更面（工作区，未 commit）

- `nop-demo/nop-spring-gateway/`：pom（+nop-ai-gateway、-tcc demo 栈）、
  `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/app.gateway.xml`、`nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/beans/wi3-g2.beans.xml`、
  `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/ai/llm/llama-local.llm.xml`、`nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/ai/llm/_default.model-class.xml`、
  `application.yaml`。
- `nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/dialect/OpenAiDialect.java`：
  缺陷②③修复（name null 缺省、非法 arguments 空对象回退、空 assistant 消息剔除）。
- `nop-ai/nop-ai-gateway`：无产品代码残留变更（诊断插桩已全部还原，`git diff` 干净）。
