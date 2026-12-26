# 2672 WI4 Phase 4（E-3）实测记录：本地 Keycloak × KeycloakJwtTokenResolver / 虚拟 key 全链

- Date: 2026-12-24
- Status: 部分通过（G-3 两半 curl 面 + fail-closed 全 PASS；agent/流式面被新登记 live 缺陷 D1 阻塞，见 §6）
- Executor: exec-e3（subagent of lead，plan 2672 WI4 Phase 4）
- 产物性质: 时效性实测记录

## 1. 环境

| 项 | 值 |
|---|---|
| 仓库 | `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`（master，工作区直改，未 commit） |
| Keycloak | `quay.io/keycloak/keycloak:26.0`，docker compose `deploy/keycloak-e3/`（realm `e3` 声明式 import），宿主端口 **8090**（8080 被共享主机其他进程占用），`KC_HOSTNAME=http://127.0.0.1:8090`（token `iss` 稳定），`accessTokenLifespan=60s`（供过期用例） |
| 网关 | `nop-demo/nop-spring-gateway` exec jar（本轮重建，含 WI4 resolver 链），Tomcat **8095**，工作目录 `_tmp/wi4-e3/gw`（独立 H2 `./db/demo-service`），日志 `_tmp/wi4-e3/gw/gateway3.log` |
| 后端 | llama-server `StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf`，`--alias startlux-decision`，host 127.0.0.1:**8096**（app.gateway.xml invoke 已改指 8096） |
| 部署配置 | `application.yaml`：`nop.gateway.ai-auth.multi-user=true`、`token-table.enabled=true`、`jwt.jwks-uri/issuer=http://127.0.0.1:8090/realms/e3/...`、`audience=nop-gateway`；`app.gateway.xml` 挂载链新增 deployment-only 证据拦截器 `wi4E3UserPrincipalLogInterceptor`（auth 之后，落 `e3-userPrincipal:` 日志行） |

最小复现命令见 `deploy/keycloak-e3/README.md`。

## 2. Keycloak 声明面踩坑（ declarative 修复已沉淀进 realm-e3.json）

KC 26 对 import/KCADM 创建的用户在 password grant 报
`invalid_grant: Account is not fully set up`（event `resolve_required_actions`）——根因 =
realm 默认 required action **VERIFY_PROFILE** 对无完整 profile 的用户触发；direct grant
无法 resolve 该 action → 拒绝。修复 = realm import JSON 顶层
`"requiredActions": [{"alias": "VERIFY_PROFILE", "enabled": false}]`（含 `emailVerified:
true`、`requiredActions: []`）。全声明式，`docker compose down && up` 可复现。

## 3. E-3 验收矩阵（curl 直打，网关 8095）

| case | 命令要点 | 结果 |
|---|---|---|
| C1 password flow JWT 非流式 | `grant_type=password client_id=nop-gateway username=alice` → Bearer 打 `/v1/chat/completions` | **PASS**：200 OpenAI wire；网关日志 `e3-userPrincipal: userId=alice, roles=[ai-user], expireTime=..., scope=null`（claims 映射 `preferred_username`→userId 生效） |
| C2 过期 token（lifespan=60s，等过期后重放） | 同上 token，>60s 后重放 | **PASS**：401 + OpenAI error wire `{"error":{"message":"Gateway rejected request: 401","type":"authentication_error","code":"invalid_api_key"}}`；日志 `Token resolver [KeycloakJwtTokenResolver] rejected key`（结果缓存过期后不续命，fail-closed） |
| C3 篡改 token（payload 改字节，签名破坏） | payload 末 2 字节替换 | **PASS**：401 + 同形态 AUTH_INVALID wire（防枚举统一文案） |
| C4 垃圾 JWT 形态（`aaa.bbb.ccc`） | — | **PASS**：401 同形态（supports 形态命中 JWT → 验签失败拒绝，不降级白名单） |
| C5 client_credentials flow | `grant_type=client_credentials client_id=nop-service secret=...` → Bearer | **PASS**：200；`aud=["nop-gateway","account"]` 校验通过；`e3-userPrincipal: userId=service-account-nop-service`（`preferred_username` 回退面：service account 无 user 即 sub 映射） |
| C6 过期后重新签发恢复 | C2 的 alice 重新取 token 再打 | **PASS**：200，userId=alice（kid/iss 不变，JWKS 缓存命中） |
| C7 流式 SSE + JWT | `stream:true` + Bearer | **FAIL（D1）**：auth 面正常（`e3-userPrincipal` 落日志）；网关内部流完成（`nop.gateway.streaming-response` 日志含完整聚合 chunk），但客户端**收不到任何字节且连接永不终止**（curl `--max-time 90` HTTP=000）——见 §6 缺陷 D1 |
| C8a 虚拟 key E2E（G-3 另一半） | H2 直插 `nop_ai_gateway_token`（SHA-256 hex，`sk-e3-virtual-*`）→ Bearer 虚拟 key | **PASS**：200；`e3-userPrincipal: userId=vkey-alice, roles=[], scope=startlux-decision`（scope 元数据透传） |
| C8b 无效虚拟 key | `sk-e3-virtual-wrong`（查无 hash） | **PASS**：401 与「无效」同形态（防枚举） |
| C9a Keycloak 重启后重新签发 | `docker restart keycloak-e3` → 新 token | **PASS**：200 恢复 |
| C9b Keycloak 停机 fail-closed 边界 | 停 KC：缓存 TTL 窗内 200（**设计行为** = 结果缓存 TTL=min(剩余寿命,60s)）；TTL 过后重放 | **PASS**：401（JWKS 不可达 → fail-closed 拒绝，不降级放行） |

G-3 两半判定：JWT 形态 E2E（C1-C6/C9）PASS；虚拟 key 形态 E2E（C8a/C8b）PASS；过期/无效 fail-closed（C2/C3/C4/C8b/C9b）PASS。**完整 G-3 gating 未解除**：agent 真实接入面被 D1 阻塞（见下）。

## 4. 缺陷修复（本 slice 内已修）

**D2（已修）`ioc:collect-beans` 的 `only-concrete-classes="true"` 把 `ioc:type`-only resolver bean 全部过滤 → 部署面 resolver 链恒为空，auth 静默降级到 validKeys 白名单**

- 现象（首轮 C1）：合法 Keycloak JWT 被 401，日志走白名单路径（`Invalid API key: eyJh***`）——resolver 链为空。
- 根因：`nop-gateway` `gateway-defaults.beans.xml` 的 tokenResolvers collect-beans 配置 `only-concrete-classes="true"`；resolver 实现 bean 仅声明 `ioc:type=<接口>`，`BeanDefinition.isConcreteClass()` 只看 beanTypes（被 ioc:type 覆盖为接口，不含实现类）→ 接口类型判为 not concrete → 被过滤。先例未被暴露：`nopChannelConnectorManager` 收集的 `nopFeishuConnector` 未声明 ioc:type，且 Phase 3 接线 E2E 经 `BEANS.put` 直挂拦截器，未走真实 collect-beans 装配（测试盲区）。
- 修复：装配面移除 `only-concrete-classes`（`gateway-defaults.beans.xml`，注释记录根因）。
- 回归钉子：`nop-ai-gateway` `TestTokenResolverBeansWiring`（3 case：导入**真实** gateway-defaults.beans.xml + ioc:type-only stub resolver，断言收集数量/sort-order 链序/JWT 形态 supports）——修复前红（0 collected）、修复后绿。focused 回归：nop-gateway 53 tests / 0 failed（含 AiAuthGatewayInterceptor 既有面）；nop-ai-gateway 50 tests / 0 failed（含 TestVirtualKeyTokenResolver 8 / TestKeycloakJwtTokenResolver 16 / TestVirtualKeyAuthChainE2E 3 / TestOpenAiEntryGateway 8）。
- 证据：修复后重启网关，本表全部 case 按新链路通过；`nop.new-bean:bean[id=nopAiKeycloakJwtTokenResolver]` + `e3-userPrincipal` 日志。

## 5. 其他观察（非网关缺陷）

- 打包面：`./mvnw -o package -pl nop-demo/nop-spring-gateway -am` 在 `nop-dao` 被 `TestSqlLogTraceFields` 2 case 挡住（traceId/spanId 断言，WI4 未触碰 nop-dao，共享 worktree 先在失败）→ 打包走 `-rf :nop-dao -Dmaven.test.skip=true`；属预先存在失败，登记待 owner（nop-dao / observability trace 面）。
- Keycloak KC26 用户面 VERIFY_PROFILE 默认 action 对 password grant 的影响（§2）——部署知识，已声明式沉淀，非平台缺陷。

## 6. 新登记缺陷（未修，待 coordinator 裁定）

**D1（blocker for agent/streaming face）流式路由响应永不下发客户端**

- 现象：`/v1/chat/completions` `stream:true` 请求：auth/链路正常（`e3-userPrincipal` 日志）、后端 llama-server 正常返回流（直接 curl 后端流式正常）、网关内部流完成（`nop.gateway.streaming-response` 日志记录完整聚合 chunk），但 HTTP 客户端收不到任何字节，连接永不终止（curl `--max-time 90` → HTTP=000，无输出文件）。
- 证据：网关线程 dump——`http-nio-8095-exec-N` 永久 park 在 `SpringHttpServerFilterConfiguration$NopHttpServerFilter.doFilterInternal → FutureHelper.syncGet`（nop servlet filter 等待 gateway handler 的 `CompletionStage<Void>` 完成回调，永不触发）；流式完成回调（LoggingInterceptor.onStreamComplete）已执行。
- 影响面：所有流式客户端（opencode/dsh agent 仅流式传输 → G-2 复测与 G-3 agent 面全部阻塞）；G-2（2026-12-23）同部署形态流式 PASS，本日行为回归——疑点指向 12-24 已 commit 的 nop-gateway 流式 seam 变更（`GatewayStreamingConstants.ATTR_FIRST_ELEMENT_EMITTED` / `writeStreamingResponse` mapper fallback，plan 2671 D3 第三 seam）与流式完成回调的接线；未定位到行级根因（nop-gateway 流式引擎属框架核心 plan-first 面，本 slice 不动）。
- owner：nop-gateway `GatewayHttpFilter.writeStreamingResponse` / servlet filter 完成回调链路。
- 解除条件：流式响应字节到达客户端且连接终止；复测 C7 + 一家 agent（opencode）经网关全链通过后，G-3 agent 面补测，plan 2672 Phase 4 才能闭环。

### D1 修复小节（2026-12-24 同日，fixer/fix-d1-streaming）

**根因（已定位并修复）**：`BufferedStreamingPublisher.AttemptSubscriber.onComplete`（nop-gateway `io.nop.gateway.core.executor` 包）在「缓冲区尚有元素 + 下游 demand 耗尽」时走 `pendingComplete` 挂起分支——`enqueueFlushAllLocked()` 已把冲刷元素信号入队，但随即 **`return` 跳过了 `drain()`**。下游 servlet 逐 chunk `request(1)` 反压（`ServletHttpServerContext.sendStreamingResponse` 形态）只有收到字节才再授信，队列从此无人 drain = 永久悬挂：客户端零字节、完成 future 永不触发（servlet filter park 在 `syncGet`）、无任何 WARN/ERROR。触发面 = **窗口期内完成的短流**（元素数 < bufferSize=10 且 < bufferTimeMs=1000ms 全程未越窗）——E-3 的 llama 短应答（~290ms 内完成）恰为该形态。12-24 seam 三变更（ATTR_FIRST_ELEMENT_EMITTED / StreamingProcessor 首元素标记 / writeStreamingResponse 3-arg + fallback）经证据核查**均非根因**（既有 tests 全绿 + 逐路径排除；G-2 12-23 PASS 系上游长流越窗走了 demand 驱动转发路径未踩中此边）。该缺陷为 `pendingComplete`（C3-001）机制自带的悬挂边，非 12-24 引入。

**修复**：`onComplete` 的 `pendingComplete` 挂起路径同样出锁 `drain()`（投递已冲刷元素；终态补发仍由后续 `request()` 冲空缓冲触发，语义不变）。保留 12-24 seam 全部新增能力（终止元素 unwrap / onError mapper fallback / 首元素标记）零改动。

**回归钉子**：`nop-gateway` `TestGatewayFilterNormalStreamingEndToEnd`（3 case，servlet 忠实 mock：逐 chunk `request(1)` 反压 + onComplete 收口，区别于既有 mock 的 `request(Long.MAX_VALUE)` 预取）：
  1. `normalStreamingDeliversAllChunksAndTerminatesUnderServletBackpressure`——bufferEnabled=true、31 元素越窗形态：全 chunk 送达 + 连接终止（修复前绿，非悬挂边）；
  2. `smallStreamCompletingInsideWindowDeliversAllChunksAndTerminates`——**D1 同形**：4 元素窗口内完成；修复前 20s 超时悬挂（复现 D1），修复后绿；
  3. `passthroughStreamingDeliversAllChunksAndTerminatesUnderServletBackpressure`——直通档零回归。

**验证**：
  - nop-gateway 全模块 **166 tests / 0 failed**（nop-ib，含修复后全部既有流式面：StreamingProcessorBufferingTest / TestFailoverPendingComplete_C3_001 等）；
  - nop-ai-gateway focused（nop-ib `--class`）：TestOpenAiEntryGateway **8/8**、TestOpenAiErrorWireContrast、TestAiGatewayFailoverInterceptorStreaming 全绿；
  - **真实冒烟复现→修复→PASS**：llama-server（8096，StartLux Q4_K_M）+ 网关 exec jar（含修复重建，8095）+ 虚拟 key `stream:true` curl：**HTTP 200 / 1.47s / 848 字节 SSE 全部送达客户端、连接正常终止**（修复前同形态 HTTP=000 零字节永不终止）；`data: [DONE]` 不出现于网关出口为平台既有语义（SSE 客户端层 4.3-C3-033 将 `[DONE]` 作为终态标记消费，不作为元素转发），与 G-2 12-23 PASS 行为一致，非本缺陷回归面。
  - 预先存在失败（与 D1 无关，如实注记）：TestVirtualKeyAuthChainE2E（orm-interceptor-cache 同 JVM 重复注册，fork 共享面，去掉本修复同样红）；TestOpenAiInvokeWrapResponse（JdkHttpClient client null NPE，测试支撑面，发生在 InvokeProcessor 非流式路径，与本修复无关）；模块级全量跑时另有 fork 内初始化串扰（commit 87be4165db 时代的验证同为 focused 子集口径）。

## 7. D1 修复后补测（2026-12-24，retest-c7）

- Executor: retest-c7（subagent of lead）；范围 = D1 解除条件复测：C7（JWT 流式 SSE）+ 一家真实 agent（opencode）经网关 JWT 全链。HEAD 含 D1 修复 `0e337a11ad`。
- 环境：与 §1 相同（Keycloak 8090 / 网关 8095 / llama-server 8096，StartLux Q4_K_M）；网关 exec jar 本轮重新 package（`./mvnw -o package -pl nop-demo/nop-spring-gateway -am -Dmaven.test.skip=true -rf :nop-dao`，BUILD SUCCESS）；网关日志 `gateway-retest.log` / `gateway-retest2.log`（重启后）。

| case | 结果 |
|---|---|
| C7-r1 JWT 流式 SSE（首次） | **PASS**：password flow JWT → `curl -N stream:true` → **HTTP 200 / 1.48s / 2590 字节 SSE 全量送达、连接正常终止**（对照 D1 修复前 HTTP=000 零字节永不终止）；`e3-userPrincipal: userId=alice, roles=[ai-user]`；`nop.gateway.streaming-response` 含完整聚合（`delta.content:"OK"` + usage chunk） |
| C7-r3 重启后复测（read-timeout 放宽后） | **PASS**：HTTP 200 / 0.88s / 2586 字节，`finish_reason:"stop"` chunk 送达，curl 正常退出（无超时） |
| opencode 一轮真实 agent（v2.4.5，provider baseURL=`http://127.0.0.1:8095/v1` + Bearer Keycloak JWT，`stream:true`） | **PASS**：`opencode run -m nopgw/startlux-decision "Reply with exactly two characters: OK"` → exit 0，输出 `OK`；网关日志 `e3-userPrincipal: userId=alice` + 请求/`streaming-response` 配对（~5.7s 完成）；流式传输路径全程无悬挂 |

**判定：D1 解除条件满足**——流式响应字节到达客户端且连接终止（C7 两次 PASS）+ 真实 agent（opencode）经网关 JWT 全链通过。E-3 agent 面阻塞解除。

### 补测过程中的两个非 D1 环境面发现（如实注记）

1. **nop http client `read-timeout` 默认 30s 会掐断慢 TTFB 的 LLM 上游流**（`nop-http-api` `HttpClientConfig.readTimeout=30s`）：opencode agent 请求 system prompt ~8k token，llama prompt 处理 >30s，网关 JDK 上游客户端在首字节到达前报 `nop.err.http.error`（`IOException: closed`）并重试。部署面修复：`nop-demo/nop-spring-gateway/src/main/resources/application.yaml` 增加 `nop.http.client.read-timeout: 600s`（本文件同批未 commit 的部署配置面改动，非产品代码；>30s TTFB 属真实 agent 形态，是否上调平台默认值待 owner 裁定）。
2. 测试操作面（非平台缺陷）：补测期间临时经 KC admin REST 将 realm `accessTokenLifespan` 60s→3600s（60s 短寿命会中断真实 agent 会话），测试后已恢复 60s 并复核 password grant 正常；C7 复测用 curl 均为取 token 后立即使用。

## 8. 进程/环境清理

- Keycloak：`docker compose down`（`deploy/keycloak-e3`）；llama-server（8096）、网关（8095）执行结束时统一 kill，pid 清单见执行报告。H2 虚拟 key 测试行随 `gw/db` 目录（`_tmp/`）保留不清理（时效性证据）。
