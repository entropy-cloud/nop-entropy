# 2674 WI6 Phase 1→5（E-2 矩阵 7 行）本地实测记录

- Date: 2026-12-24（跨 23:00 前后至 12-25 凌晨）
- Status: done（Phase 1-5 执行完毕；6 行 PASS / E-2.2 blocked；G-5 gating 保持，终局裁定建议 deferred 待 coordinator）
- Executor: exec-2674（subagent of lead，plan 2674 WI6）
- 产物性质: 时效性实测记录；agent 接入指南整理归 WI7
- 仓库: `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`（master，工作区直改，未 commit）

## 1. 环境与进程/端口台账

| 项 | 值 |
|---|---|
| 主后端 | `/opt/homebrew/bin/llama-server`，`StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf`，`--alias startlux-decision`，`-c 32768`，127.0.0.1:**8096**（进程 pid 见 `_tmp/wi6-e2/pids.txt`，启动记录 `llama-main.log`：`model loaded` + `listening on http://127.0.0.1:8096`） |
| 备用后端（E-2.5/2.6/2.7 备胎形态裁定） | **OpenAI-compatible stub server**（`_tmp/wi6-e2/stub-standby.js`，node http，127.0.0.1:**8097**）：流式/非流式 `/v1/chat/completions` + `/v1/models`，响应 content 带前端可辨识前缀 `STANDBY`，每请求落 `stub-standby.log`（路由旁证）。裁定依据 = plan Phase 3「备胎允许 OpenAI-compatible stub server（无 27B 双实例内存压力）」；**主后端为真实 llama-server**（Closure Gate 形态合规） |
| 网关 | `nop-demo/nop-spring-gateway` exec jar（本轮 package，含全部部署面变更），Tomcat **8095**，工作目录 `_tmp/wi6-e2/gw`（独立 H2 `./db/demo-service`），日志 `_tmp/wi6-e2/logs/gateway.log` |
| Keycloak | `deploy/keycloak-e3` docker compose（realm `e3`），宿主 **8090**；实测前 realm `accessTokenLifespan` 60s→**3600s**（agent 全链临时放宽，测后恢复并复核，E-3 §7 注记 2 先例） |
| agent | opencode v2.4.5、dsh 0.3.0-rc.3（headless）；ZCode 按 D2/D5 显式 blocked（见 E-2.2 节） |
| pid 台账 | `_tmp/wi6-e2/pids.txt`；行结束 kill 本行进程（D4），收尾统一清理清单见末节 |

### 1.1 部署配置面变更（全部为 `nop-demo/nop-spring-gateway` deployment 面，非产品代码）

| 文件 | 变更 |
|---|---|
| `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/ai/llm/llama-local.llm.xml` | baseUrl 8092→**8096**；新增 `<accounts><account id="standby" apiKey="sk-wi6-standby" baseUrl="http://127.0.0.1:8097"/></accounts>`（candidate 无 accountRef 时解析期展开为「主账号 + 账号链」= 双候选，`LlmConfigHelper.resolveModelClassCandidates` 语义） |
| `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/ai/llm/_default.model-class.xml` | 未改（单 candidate `provider=llama-local model=startlux-decision`，展开后即双候选） |
| `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/beans/wi6-e2.beans.xml`（新建） | ① D3 熔断覆盖 bean（见 §2）；② deployment-only 证据 bean `wi6CandidateLogInterceptor` |
| `nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/app.gateway.xml` | 拦截器链挂载 `wi6-candidate-log`（failover 之后），落 `wi6-candidate:` 证据日志 |
| `nop-demo/nop-spring-gateway/src/main/resources/application.yaml` | `nop.ioc.app-beans.files` 追加 `wi6-e2.beans.xml`；actuator exposure `health,metrics`（metrics 面最终被 SB4.1.1 网关进程暴露面限制未生效，候选证据改由 wi6-candidate 日志承载，如实注记） |
| `src/main/java/io/nop/spring/gateway/wi6/Wi6CandidateLogInterceptor.java`（新建） | deployment-only 证据拦截器：落 `wi6-candidate: provider/model/accountKey(尾4位)/baseUrlOverride/attempt`（密钥不落本体，尾 4 位掩码） |

踩坑注记：llm.xml 注释内出现 `--alias` 触发 XML 注释 `--` 非法 → 运行时 400 解析错误（`读取到的后续字符串不是期待的字符串[-->]`），修正为 `alias`。教训：xml 配置错误只在运行时暴露（评审 Minor 预判命中，本次即被 nop-ib check 放行、首请求才暴露）。

### 1.2 被测身份与绑定行（H2 `_tmp/wi6-e2/gw/db/demo-service`，seed 脚本 `_tmp/wi6-e2/seed.sql`）

`nop_ai_user_account`（类级绑定 model=NULL，provider=llama-local，modelClass=tier-local，全部 enabled=true）：

| user | accountBaseUrl | 用途 |
|---|---|---|
| alice | http://127.0.0.1:8096 | E-2.1/2.4（Keycloak JWT） |
| dsh-user | http://127.0.0.1:8096 | E-2.3（dsh 虚拟 key） |
| user-A | http://127.0.0.1:8096 | E-2.5 主验（虚拟 key + JWT 各一形态） |
| user-B | http://127.0.0.1:8097 | E-2.5 主验 |
| fo-user | **NULL** | E-2.6（baseUrl 不覆盖 → 跟随候选 accountBaseUrl：主 8096/备 8097；若绑定带 baseUrl 则切换候选后仍指死原后端，failover 语义要求 NULL 绑定） |

`nop_ai_gateway_token`（SHA-256 hex 小写，不过期）：`sk-wi6-dsh`→dsh-user、`sk-wi6-ua`→user-A、`sk-wi6-ub`→user-B、`sk-wi6-fo`→fo-user（scope 均为 `startlux-decision`）。无绑定 403 反例 user：`no-binding-user`（不建行）。

## 2. D3 熔断裁定（Decision 落档）

**核实**：`ai-gateway-defaults.beans.xml:200` 的 `nopFailoverCircuitBreaker` 用 `ThresholdBreaker` 无参构造（缺省 failureThreshold=3 / cooldownMs=60s / probeTimeoutMs=90s，`ThresholdBreaker.java:111-123`）；application.yaml 无该键（计划已核实）。

**裁定选择**：**delta beans 覆盖构造参数**（部署面）——`wi6-e2.beans.xml` 以 `ioc:allow-override="true"` 同 id 覆盖 `nopFailoverCircuitBreaker`，constructor-args：failureThreshold=**100000**（实测矩阵期间故障注入不 OPEN 整池）、cooldownMs=**5000**、probeTimeoutMs=90000（缺省）。产品缺省值不改（Non-Goal 合规）；重启网关进程仍为兜底纪律（D4）。

**部署面验证证据**：
- 启动日志 `nop.bean.override:id=nopFailoverCircuitBreaker,locA=[200:6:0:0]/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml,locB=[15:6:0:0]/nop/main/beans/wi6-e2.beans.xml`（gateway.log:525）。
- 行为验证（放宽后连续上游失败不再整池 OPEN）：归并 E-2.6 执行（主后端被 kill + 切换 + 后续请求继续可达），见 §5.2。

## 3. 双后端部署与候选面验证（Phase 1 Exit 对应）

- curl 直打两端口均 200：8096 `GET /health → {"status":"ok"}`；8097 `GET /v1/models → {"object":"list","data":[{"id":"startlux-decision","owned_by":"stub-standby-8097"}]}`。
- `/v1/models` 经网关（vkey `sk-wi6-dsh`）：200 `{"object":"list","data":[{"id":"startlux-decision","object":"model","owned_by":"tier-local"}]}`（模型 id 聚合面单 id；双候选经 wi6-candidate 日志观测，下条）。
- 网关日志候选面含两 account：同日 23:22 连续两请求
  - `wi6-candidate: provider=llama-local, model=startlux-decision, accountKey=main(null), baseUrlOverride=http://127.0.0.1:8096, attempt=1`（user-A → llama 8096，llama-main.log slot release 旁证）
  - `wi6-candidate: ..., accountKey=main(null), baseUrlOverride=http://127.0.0.1:8097, attempt=1`（user-B → stub 8097，`stub-standby.log: REQUEST POST /v1/chat/completions auth=Bearer sk-wi6-standby`——备用候选 apiKey 直沉 accountKey 的 W6 语义同时被旁证）

无轮换语义下普通请求恒选首个健康候选（主账号）；「命中不同后端」由 user 绑定的 accountBaseUrl 覆盖实现（`AiGatewayFailoverInterceptor.sinkCandidate` credential.accountBaseUrl 覆盖点，评审 Major 裁定形态），与计划裁定一致。

## 4. E-2.2 前置：tool-call 模型摸底（D2② 选型结论）

直连 8096 curl（`tools=[get_weather]` + `tool_choice=auto`）：

```json
{"role":"assistant","content":"","tool_calls":[{"type":"function","function":{"name":"get_weather","arguments":"{\"city\":\"Paris\"}","id":"bcq2Ud9OSX7JBRLVROdHoFz1V3vs1Gxl"}}]}
finish_reason=tool_calls
```

**选型结论**：`StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M` 对 curl 直连 prompt 产出**合法 tool arguments** + `finish_reason=tool_calls`（llama-server `--jinja` 类工具模板通道在此启动参数下生效）。D2② 模型能力面初判成立；G-2 时 agent 面「缺起始 `{`」失败需在 Phase 4 以 agent 直连对照组 + 经网关复验归因（网关 converter 已有空对象回退修复）。无可选备选 GGUF 需求（当前模型直连已合法），不换模型。

## 5. E-2 矩阵逐行实测（Phase 2-4）

### 5.1 E-2.1 基础对话+流式（opencode → llama-server，HEAD 复跑）— PASS

非 403 前置检查（alice JWT，经网关非流式）：`alice-jwt-gateway=200`；直连对照 `alice-jwt-direct=200`。

| case | 命令 | 结果 |
|---|---|---|
| 直连对照组 | `_tmp/wi6-e2/agents/oc-direct/opencode.json`（baseURL `http://127.0.0.1:8096/v1`）+ `opencode run "只输出两个字：你好"` | exit 0，输出「你好」 |
| 经网关（主验） | `_tmp/wi6-e2/agents/oc-gw/opencode.json`（baseURL `http://127.0.0.1:8095/v1`，apiKey=alice JWT）+ 同 prompt | exit 0，输出「你好」 |

网关侧证据（gateway.log 23:28:15-16）：`e3-userPrincipal: userId=alice, roles=[ai-user]` → `wi6-candidate: accountKey=main(null), baseUrlOverride=http://127.0.0.1:8096, attempt=1` → `nop.gateway.streaming-response` 聚合帧含 `delta.content:"你好"` + `finish_reason:"stop"` + `usage{completion_tokens:15,prompt_tokens:12403,total_tokens:12418}`。

三项验证点：SSE 透传（agent 终端逐步收到输出，字节到达 + 连接终止，D1 修复后形态）✅；usage 回传（聚合帧 usage 完整）✅；finish 归一（finish_reason=stop chunk 送达客户端）✅。HEAD 差异对照 G-2/E-3 旧证据：无行为差异；观察项⑧（非流式 wire `id:null`）在 §5.0 curl 中仍可见（不阻塞，照录）。

### 5.2 E-2.4 Keycloak JWT（opencode 全链 + 过期 401）— PASS

- agent 全链主验：即 §5.1「经网关」case（opencode v2.4.5 + password flow JWT + `stream:true` 全链）PASS。
- 过期 401（60s lifespan 临时切回）：`accessTokenLifespan 3600→60`（admin REST 204）→ 取 token 立即用 = 200 → sleep 70s 重放 = **401** + OpenAI error wire `{"error":{"message":"Gateway rejected request: 401","type":"authentication_error","code":"invalid_api_key"}}`；gateway.log `Token resolver [KeycloakJwtTokenResolver] rejected key: eyJh***len=1014`。
- 重新签发恢复：lifespan 恢复 3600s（204）→ 新 token 即打 = **200**。
- lifespan 纪律：60s 用例后已恢复 3600s（agent 全链形态），矩阵收尾恢复 60s 并复核（见 §7）。

### 5.3 E-2.3 dsh 虚拟 key 全链 — PASS

dsh 配置面（`~/.dsh/profiles/headless/cordis.patch.yml`，测后恢复，备份 `.bak-wi6e2`）：`llm-pi-ai` entry `config.providers.nopg6`（`api: openai-completions`，baseURL `http://127.0.0.1:8095/v1`，`apiKeyEnv: NOPGW6_API_KEY`，`models:[startlux-decision]`）+ `direct6`（baseURL 8096 直连）+ `agent-default-model` entry。踩坑注记：patch 层用 `patch:` 键对该插件不生效（NO_ADAPTER），需用 `config:` 键且 provider 需声明 `models` 数组，如实照录。

非 403 前置：`dsh-vkey-gateway=200`（sk-wi6-dsh 非流式 curl）。

| case | 命令 | 结果 |
|---|---|---|
| 直连对照组 | `DIRECT6_API_KEY=sk-direct-ctrl dsh --profile headless "只输出两个字：你好"` | exit 0，「你好」 |
| 经网关全链（主验） | `NOPGW6_API_KEY=sk-wi6-dsh dsh --profile headless "只输出两个字：你好"` | exit 0，「你好」；网关日志 `e3-userPrincipal: userId=dsh-user, scope=startlux-decision` → `wi6-candidate: accountKey=main(null), baseUrlOverride=http://127.0.0.1:8096` → `nop.gateway.streaming-response` 聚合帧（虚拟 key → token → userPrincipal → 绑定后端账号完整链） |
| 无效虚拟 key 401 | `sk-wi6-wrong` curl | **401** + OpenAI error wire（防枚举同形态，照 E-3 C8b） |

### 5.4 E-2.5 多用户分账（真实双后端）— PASS

双后端：主 8096 真实 llama-server + 备 8097 OpenAI-compatible stub（Phase 3 备胎形态裁定落档，主后端真实形态合规）。并发形态（curl & 同时发起，各自流式）：

| 形态 | user-A（绑定 8096） | user-B（绑定 8097） |
|---|---|---|
| 虚拟 key（sk-wi6-ua / sk-wi6-ub） | SSE 流完成，usage 帧 `prompt_tokens:59`（llama 计数）→ **命中 8096** | SSE 流完成，`chatcmpl-stub-*` id + finish stop → **命中 8097**（stub log `REQUEST POST ... auth=Bearer sk-wi6-standby`） |
| Keycloak JWT（user-A/user-B，KC admin REST 建号 + ai-user 角色） | 同上命中 8096（llama usage 帧） | 同上命中 8097（stub STREAM-COMPLETE） |

网关侧证据：`e3-userPrincipal: userId=user-a/user-b`（vkey 形态 userId=user-A/user-B 自 token 表）+ `wi6-candidate: baseUrlOverride=http://127.0.0.1:8096 / 8097` 双候选面。互不越权：user-B 请求零触达 8096（llama slot 日志无对应 task），user-A 零触达 8097（stub REQUEST 计数不增）。

**403 反例（live 复验，对照 2673 stub 级）**：无绑定 JWT user（KC `nobind`，H2 无行）→ **HTTP 403** + `{"error":{"message":"No backend account binding for user: nobind","type":"authentication_error","code":"invalid_api_key"}}`；零触达零 attempt 消费（stub REQUEST 8→8、llama slot release 22→22 双侧计数不变）。

踩坑注记（非缺陷）：KC 26 用户名统一小写（`user-A`→preferred_username `user-a`），H2 绑定行按精确 userId 等值匹配 → 首轮 JWT 形态 403（fail-closed 语义正确触发）；补建小写绑定行后 PASS。部署知识：multi-user 绑定面 userId 建议全小写。

### 5.5 E-2.7 并发饱和（钉死断言）— PASS（可测半行）

- 部署形态：`llama-local.llm.xml` 根 `concurrencyLimit="1"`（主账号 + standby 账号均回退该值；E-2.7 收尾已还原为不限制并重建 jar）。
- 命令形态：同 vkey（sk-wi6-ua）先后错峰 3s 发起 3 个流式请求（llama 慢流 + stub 12s 慢流占满两候选各 1 permit）。第 1/2 请求分别占候选 main / standby（`wi6-candidate` log：attempt=1 accountKey=main(null) ×2 + accountKey=***ndby），第 3 请求全池饱和：
  - 网关日志：`errorCode=nop.err.ai.model-class.saturated,params={modelClass=tier-local},desc=No candidate is currently available for model class: tier-local`（fail-loud，`ERR_AI_MODEL_CLASS_SATURATED`）。
  - **wire 形态（如实照录，非 5xx）**：HTTP **400** + `{"error":{"message":"No candidate is currently available for model class: tier-local","type":"invalid_request_error","code":"invalid_request"}}`（平台既有映射把饱和归入 invalid_request/400——与计划预设「server_error/5xx 或平台既有映射」的后者一致，如实记录）。
- 方法注记：饱和为选择期尽力而为预检（`GatewayStreamingLifecycleListener` GW-A6/B-13 明示「不承诺硬上限」）——3 请求同时发起会全部在选择窗口内通过预检（实测 r1/r2/r3 并发齐发全部 PASS）。钉死断言须错峰使 acquire 先于后续 selection 落账。
- 半行移交：虚拟 key token 配额执行与上游 429→RATE_LIMITED 不测（WI7，Deferred #1）。

### 5.6 E-2.6 failover 中断流（真实双后端，窗口内/外对照 + D3 行为验证）— PASS

前置：fo-user 绑定 accountBaseUrl=NULL（跟随候选 accountBaseUrl：main→8096 / standby→8097），D3 熔断覆盖 bean 在位。llama 直连实测首 token 延迟 ~+0.46s（hi）/ +0.66s（count prompt）；缓冲窗口 = 10 元素 / 1000ms（route streaming 配置）。

| case | 注入 | 客户端观测 | 语义判定 |
|---|---|---|---|
| **窗口内 kill**（+0.55s，首 token 已缓冲未转发） | kill -9 主 llama | 客户端收到**完整续传流**：字节 6128，全部为备用 stub 帧（`chatcmpl-stub-*`，S0..S39 + usage + finish stop + 正常终止，t=13.1s）；**llama 前缀零泄漏**（reasoning_content 计数=0，已缓冲元素丢弃语义验证）；**备胎收到重订阅请求**（stub log `REQUEST POST` 15:55:41.588——接线验证 rule #23 运行时触发证据） | W7 规格窗口内重选 + 重订阅 PASS；客户端不感知中断（内容换源除外）；缺陷⑤旁证形态：切换决策无原始错误日志（`nop.err.http.error` ERROR 单行 + stub 收流旁证），照录 |
| fetch 期 kill（kill 早于首 token：+0.5/+0.7s 两次） | kill -9 主 llama | 客户端 0 业务字节，直接 200 SSE 终止性 error wire `upstream_transient_error` + `[DONE]`（G-2 缺陷⑥修复后形态）；**无重订阅**（stub 零请求） | 首元素前（fetch 期）失败不进缓冲窗口重试路径——如实记录为窗口语义的边界（`handleError` 仅在 attempt 流已订阅后可达；fetch future 失败走平台错误出口） |
| **窗口外 kill**（+3s，已转发/窗口已关） | kill -9 主 llama | 客户端先收到 llama 真实前缀流（reasoning+content，8373 字节），随后 200 SSE 终止性 error wire `upstream_transient_error` + `[DONE]`，连接正常终止（t=3.08s）；无重订阅 | W7 窗口外断流语义符合规格（不 consult 重试回调，原样转发错误降级终止） |

**D3 行为验证（回填 Phase 1 Exit）**：上述故障序列（多次 kill 主后端 + 切换 + 连续失败记账）之后不重启网关，连续 3 个新请求全部自动选中备用候选成功（3× `chatcmpl-stub-*` 完成）——放宽阈值后**连续上游失败不再整池 OPEN**，D3 部署面裁定行为成立；对照 G-2 观察项⑦（缺省 threshold=3 时单次失败序列即 OPEN 需重启）。


### 5.7 E-2.2 tool_calls 多轮（ZCode 矩阵名义 → D2② opencode/dsh 替代主验）— **FAIL（网关面 live defect 已登记）**

三面证据：

| 面 | case | 结果 |
|---|---|---|
| 模型能力面（直连对照，风险 2） | opencode 直连 llama（`oc-direct`/`oc-direct2`，经 capture 代理 8099）：「Use the list tool …」真实工具环 | **PASS**：模型产出合法 tool call（Read 工具被执行）→ 环闭合 → 输出「1」。同模型同任务模型能力成立（§4 curl 直连合法 arguments 相互印证） |
| 网关 curl wire 面（G-2 §3 形态 HEAD 复验） | 经网关 curl：tool_calls 单轮 + 多轮回传（assistant tool_calls + tool + user） | **PASS**：单轮 `finish_reason=tool_calls` + 合法 arguments `{"city":"Paris"}`；多轮回传闭合（最终回答「巴黎现在天气晴朗，气温18摄氏度。」finish=stop） |
| **agent 经网关面** | opencode 经网关（alice JWT→主后端）同任务 | **FAIL（多次复现）**：模型产出缺起始 `{` 的非法 tool arguments（`Input excerpt: "path":"."}`、`"pattern":"*","path":...}`——G-2 §4 同签名），harness 拒收 → 工具环失败；随后 `OpenAI Chat stream ended without finish_reason`（网关对该非法轮次的流式重建响应无 finish 帧——次生观察） |

**归因（D2 裁定分支：直连 PASS + 经网关 FAIL → 网关面）**：capture 代理双向取证（`_tmp/wi6-e2/logs/capture.log` 网关路径 / `capture-direct.log` 直连路径，同一 capture 代理形态）显示网关转发面的 tools 数组/schema 与直连一致（12 tools 完整）、工具面 wire 正确——差异在**消息序列重建形态**：网关路径多轮请求含相邻双 assistant 消息（`roles=['system','user','assistant','assistant','tool','user']`，其中前一 assistant 为非法 arguments 经空对象回退修复的重建产物）+ `tool_choice:null` 显式键；该重建序列诱发模型 tool-call 模板产出非法 arguments（直连单轮 2 消息形态则合法）。行级根因（相邻 assistant 消息 vs 其他 wire 差异谁是诱因）未钉死——**登记为 live defect（Fix 类，successor 待 owner），本计划不修产品代码（D2/D3 纪律）**。证据文件：`capture.log`/`capture-direct.log`/`e26-dbg.txt` 及 gateway2.log。

**次生观察（照录）**：非法 tool call 被拒后，网关对该轮流式重建响应出现「stream ended without finish_reason」（客户端 opencode 报错）；与观察项④（无 `[DONE]` 终止帧）相邻，归同一 successor 分析面。

**行判定**：E-2.2 = **blocked-on-gateway live defect**（模型能力面 PASS + wire 面 PASS + agent 经网关面 FAIL 已登记）。按 D5 语义不以 curl wire 子集冒充全量。

#### 5.7.1 E-2.2 修复与补测（2026-12-25，fix-e22 Deferred #5 补测）— **PASS**

**根因（wire 逐字节 diff + llama-server 重放钉死，非模型模板局限）**：

| # | 缺陷面 | 证据 | 影响 |
|---|---|---|---|
| ① | **网关流式 tool_call 首 arguments 分片丢失**（primary） | 同一 SSE 首帧（id+name+arguments 首片`"{"`）三态对照：直连 8096 流首片 `"arguments":"{"`；修复前网关 8095 流首片 `"arguments":""`（`AiDialectBackendMessageConverter.toFrontendStreamChunk` 用单 chunk 契约 `parseStreamChunk`——plan 2519 已裁定其截断到首条增量，多 chunk 通道 `parseStreamChunks` 才枚举全部；`toToolCallChunks`（plan 2670 WI2 修复）把 ADDED 帧拆为结构 chunk + `{"` DELTA chunk，单 chunk 路径恰好丢掉第二条） | 客户端重组出缺起始 `{` 的非法 arguments（E-2.2 原始签名 `"path":"."}`）→ harness 拒收 → 多轮 FAIL。**模型能力与 chat-template 无关**：捕获的网关路径 round-1 body 直连重放 8/8 合法 arguments |
| ② | **多轮重建序列违反 OpenAI wire 契约**（secondary，replay 面） | `OpenAiDialect.parseRequestBody` 把直连 wire 形态 assistant{reasoning_content, tool_calls} 拆为 ChatReasoningMessage + ChatToolCallMessage；`buildMessages` 重建产出相邻双 assistant，首条仅非标 `thinking` 键（无 content/tool_calls）→ llama-server 400 "Assistant message must contain either 'content' or 'tool_calls'!"（E-2.2 捕获的 round-2 转发 body 原样重放实证，capture.log 16:22:32 形态 vs capture-direct.log 16:26:16 直连单 assistant 形态） | 模板畸变/硬拒 → 后续轮次持续劣化；`tool_choice:null` 显式键未出现（两路径均无），name 字段无差，排除 |

**修复（最小面，两处）**：
1. `AiDialectBackendMessageConverter#toFrontendStreamChunk`（nop-ai-gateway）：改用 `AbstractLlmDialect#parseStreamChunks` 多 chunk 通道（外部 dialect 回退单 chunk 契约，与 ChatServiceImpl 同形态）；同事件多增量合并进单个前端 delta（tool_calls 按 index 拼接 arguments、content/reasoning 拼接、finish_reason/usage 透传）——首帧 arguments 首片存活。
2. `OpenAiDialect#buildMessages`（nop-ai-core）：新增 `mergeReasoningIntoFollowingAssistant`——thinking-only assistant 与紧随 assistant 合并，reasoning 以 `reasoning_content` 键寄居 tool_calls/content 消息，与直连 wire 形态一致；空 assistant 剔除逻辑（plan 2671）不变。`{}` arguments 回退（G-2 裁定）不动。

**补测**：
- **JUnit 回归钉**（D1 形态防复红）：`AiDialectBackendMessageConverterTest` +2（`toBackendRequest_openaiToOpenai_noAdjacentThinkingOnlyAssistant` 重建序列断言；`toFrontendStreamChunk_firstToolCallFrameKeepsArgumentsFirstSlice` 重放式首帧断言）31/31 PASS；`TestOpenAiDialect` +2（直连形态往返单 assistant 断言 + thinking-only 合并断言）——类内仅 2 个**既有红**失败（`testParseResponseMalformedToolArgumentsIsNotSilentlySkipped`/`testWakeupRequestFormToolMessagesFollowToolCalls`，对 HEAD 代码即红：测试期望 null/5 消息 vs 已提交 G-2 行为 `{}`/剔除空 assistant，非本修复引入，留 owner 裁定）。
- **重放实证**：capture 双路径 4 形态 ×3 直连重放——round-1 网关形态 3/3+5/5（stream/非流）合法 arguments（证明 round-1 FAIL 非请求 wire 形态诱发）；round-2 网关重建形态 llama-server 直接 400（钉死②）。
- **真实冒烟（agent 经网关面，对照 §5.7 同 case）**：llama-server 8096 + 网关 8095（workspace 重建 exec jar：nop-ai-core+nop-ai-gateway `ib-run mvn install` → spring-gateway `package`，Keycloak down 用 H2 虚拟 key `sk-wi6-ua` 路径，鉴权链 E-2.3 已验等价）→ opencode v2.4.5 真实工具环两 case **PASS**：「Use the list/read tools… count of files」→ `Read .` 工具执行 → 环闭合 → 输出「1」；「list *.md → count」→ `Glob *.md` 执行 → 「0」。curl 流式对照：网关流首片 `"arguments":"{"` 与直连逐字节一致。

**行判定更新建议**：E-2.2 的 agent 经网关面缺陷已修复 + 补测 PASS（本节），Status 翻转与 G-5 重判留 coordinator。ZCode 前端 blocked（§5.8，Deferred #3）不受影响。

### 5.8 ZCode 形态显式 blocked（D5 语义，照录 G-2 §6）

- 现状：`/Applications/ZCode.app`（electron）无 CLI/headless 形态；provider 接入需 GUI 配置（`~/.zcode/v2/provider_config.json` 用户活跃配置面，agent 不改写）。
- 缺失环境：ZCode headless/CLI 运行面（或人工 GUI 配置后的会话）。
- 解除条件：ZCode 提供 CLI/headless，或人工配置 provider（baseURL `http://127.0.0.1:8095/v1`，model `startlux-decision`）后人工补测。
- 本计划与 G-5 判定中保持显式 blocked，不冒充全量（Deferred #3）。


## 6. Phase 5 矩阵判定总表与 G-5

### 6.1 E-2 矩阵 7 行判定总表

| # | 矩阵行 | 判定 | 归因 / 记录锚点 |
|---|---|---|---|
| 1 | E-2.1 基础对话+流式（opencode→本地后端，D1 裁定后端=llama-server） | **PASS** | 直连+经网关双 PASS；SSE/usage/finish 三点全绿（§5.1） |
| 2 | E-2.2 tool_calls 多轮（ZCode 名义 → D2② opencode 替代主验） | **blocked（网关面 live defect）** | 模型能力面 PASS + curl wire 面 PASS + agent 经网关 FAIL（缺起始 `{` 非法 arguments，直连同任务合法）→ 网关 Fix 已登记（§5.7）；ZCode 前端 blocked 照录（§5.8） |
| 3 | E-2.3 虚拟 key 接入（dsh 全链） | **PASS** | dsh headless → sk-wi6-dsh → dsh-user → 主后端；无效 vkey 401 反例（§5.3） |
| 4 | E-2.4 Keycloak JWT（opencode） | **PASS** | JWT 全链 + 过期 401（60s lifespan 形态）+ 重签恢复（§5.2） |
| 5 | E-2.5 多用户分账（真实双后端） | **PASS** | vkey+JWT 双形态并发各自命中 8096/8097、互不越权；无绑定 403 零触达 live 反例（§5.4） |
| 6 | E-2.6 failover 中断流（真实双后端） | **PASS** | 窗口内 kill 切备胎续传、前缀零泄漏、备胎收到重订阅（rule #23）；窗口外断流语义符合 W7；fetch 期边界形态如实记录；D3 行为验证通过（§5.6） |
| 7 | E-2.7 配额/并发 | **PASS（可测半行）** | 并发饱和：concurrencyLimit=1 打满全池 → `ERR_AI_MODEL_CLASS_SATURATED` fail-loud + wire HTTP 400 invalid_request_error（平台既有映射照录）；配额拒绝 + 上游 429 半行 → WI7（Deferred #1）（§5.5） |

### 6.2 G-5 判定

- **判定：G-5 未达成全量 PASS → gating 保持。** 7 行中 6 行（1/3/4/5/6/7 可测半行）PASS；E-2.2 一行 blocked（网关面 live defect：agent 经网关 tool_calls 形态失败，直连同任务 PASS——§5.7 已登记，successor = nop-ai-gateway converter/buildMessages 分析修复）+ ZCode 前端形态显式 blocked（Deferred #3）。
- 按 plan Goals：存在 blocked 行 → 本计划按 2671 D5 模式取 **deferred** 终态；G-5 保持 gating；blocked 项移入 Deferred But Adjudicated（#5）。
- **G-5/E-2.7 收敛裁定建议文案（coordinator 记录项）**：见 §6.3。

### 6.3 G-5/E-2.7 判定语义收敛裁定（供 coordinator 落 roadmap 状态块/plan，评审 Major3 对应项）

> 建议文案：「E-2.7 的『虚拟 key token 配额拒绝语义』与『上游 429→RATE_LIMITED』半行归 WI7 successor（roadmap line 34/123，配额执行未实现 + llama-server 不产 429，本计划面内验证对象不存在——Deferred But Adjudicated #1）。**WI6 done 条件 = 其余 6 行全 PASS + E-2.7 并发饱和半行（`ERR_AI_MODEL_CLASS_SATURATED` fail-loud + OpenAI error wire，Phase 3 钉死断言）PASS**；当前状态：6 行 PASS + E-2.7 并发半行 PASS 满足，但 E-2.2 存在网关面 live defect（blocked），故 WI6 维持 planned（不提前宣告 done），G-5 gating 保持，直至 E-2.2 缺陷修复后补测通过。」

（该裁定未由 coordinator 记录前 roadmap WI6 状态不变——本 executor 不动 roadmap。）

### 6.4 agent 配置样例（随记录入库，roadmap WI6 交付要求）

- opencode 经网关（JWT）：`_tmp/wi6-e2/agents/oc-gw/opencode.json`（provider `@ai-sdk/openai-compatible`，baseURL `http://127.0.0.1:8095/v1`，apiKey=Keycloak password-flow access_token）。
- opencode 直连：`_tmp/wi6-e2/agents/oc-direct/opencode.json`（baseURL `http://127.0.0.1:8096/v1`）。
- dsh 经网关（虚拟 key）：`~/.dsh/profiles/headless/cordis.patch.yml`（`llm-pi-ai` entry `config.providers.nopg6`：`api: openai-completions` + `baseURL: http://127.0.0.1:8095/v1` + `apiKeyEnv: NOPGW6_API_KEY` + `models:[{id: startlux-decision}]`；`agent-default-model` entry `config: {provider: nopg6, model: startlux-decision}`；注意必须用 `config:` 键而非 `patch:` 键、provider 必须声明 `models` 数组——踩坑照录 §5.3）。
- 备胎 stub server：`_tmp/wi6-e2/stub-standby.js`（node，OpenAI-compatible 流式/非流式 + /v1/models）。

## 7. 进程清理

- 全部实测进程已统一 kill（D4；末轮在册 pid——网关 exec jar 56728、llama-server 50465、stub-standby 6129、capture 代理 61823/63380；全过程台账 `_tmp/wi6-e2/pids.txt`）。
- Keycloak：`docker compose down`（deploy/keycloak-e3）；realm `accessTokenLifespan` 已恢复 60s 并复核 password grant 正常。
- 部署面还原：`llama-local.llm.xml` baseUrl 还原 8096（E-2.2 capture 代理 8098 绕行已撤销）、concurrencyLimit 已移除，exec jar 已按还原配置重建；H2 绑定行 accountBaseUrl 还原 8096；dsh `cordis.patch.yml` 已从备份 `.bak-wi6e2` 还原。
- 测试数据保留：`_tmp/wi6-e2/`（H2 db、seed 脚本、capture 取证、SSE 输出、gateway/llama/stub 日志）——时效性证据，不清理。

## 8. 相关文档

- Plan: [2674-wi6-e2-live-matrix](../plans/2674-wi6-e2-live-matrix.md)
- 先例记录: [2026-12-23-wi3-g2-live-test](2026-12-23-wi3-g2-live-test.md) / [2026-12-24-wi4-e3-keycloak-live-test](2026-12-24-wi4-e3-keycloak-live-test.md)
- roadmap: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md`（WI6/G-5，coordinator 串行写）

## 9. Closure audit 补注（closure-audit-2674, 2026-12-25）

- M2：§5.5 引用的网关日志行 `errorCode=nop.err.ai.model-class.saturated` 所在网关实例日志未留存（E-2.7 发生于更早网关实例），该判定以留存的 wire 工件 e27-r3.txt（HTTP 400 invalid_request_error "No candidate..."）为准。
- M4：§1.1 部署配置清单补列——app.gateway.xml 的 route invoke url 由 8092 变更为 8096（实测后端端口，已随 deployment 面保留）。
- M1：G-5/E-2.7 收敛裁定已由 coordinator（lead）确认并落 plan 2674 Phase 5 首项与 Closure 段。
