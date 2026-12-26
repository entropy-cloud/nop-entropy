# 2672 WI4 IGatewayTokenResolver SPI：VirtualKeyTokenResolver + KeycloakJwtTokenResolver 替换 AiAuthGatewayInterceptor 静态白名单

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI4（G-3 阻塞门）+ `ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md` §3.1/3.1.1/3.2/3.3/3.4/3.5/3.6（实现契约，以该档为准）
> Related: plan 2671（WI3 error wire 出口，auth 401/403 接入形态的 owner）

## Purpose

把 WI4 收口到：`nop-gateway` 内 `AiAuthGatewayInterceptor` 的静态 key 白名单判定替换为 `IGatewayTokenResolver` resolver 链；`nop-ai-gateway` 提供两个实现（虚拟 key 查表 + Keycloak JWT 验签），全部 fail-closed；部署模式配置项 `nop.gateway.ai-auth.multi-user` 就位；401/403 出口接入 WI3 统一 error wire 形态。roadmap G-3（两种 token 形态 E2E + 过期/无效 fail-closed）的完整判定保持 gating（同 plan 2671 D5 语义）。

## Current Baseline

- 替换对象：`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/interceptor/AiAuthGatewayInterceptor.java`——`validKeys` 静态白名单（:20），`validKeys.contains(token)` 判定（:53），缺失/无效 Authorization 均 `GatewayRejectException` + 401（:45-49、:56-58），`maskKey` 只记前 4 位 + 长度（:64-72），`skipPathPatterns` 白名单路径跳过（:35-37、:74-84）。
- bean 装配：`nop-service-framework/nop-gateway/src/main/resources/_vfs/nop/gateway/beans/gateway-defaults.beans.xml:50-53`——`nopAiAuthGatewayInterceptor` bean，`validKeys` 读 `@cfg:nop.gateway.ai-auth.valid-keys|`，未配置为空集合 = 拒绝全部（fail-closed），注释明令禁止硬编码默认 key。
- 拦截器挂载（MOUNT CONTRACT：bean 注册 ≠ 生效）：`nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/app.gateway.xml:18-20` `<interceptor id="wi3-ai-auth" bean="nopAiAuthGatewayInterceptor"><match path="/v1/**"/>`；schema 为 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/gateway.xdef:99-118`（`<interceptors>` 顶层列表、`id`+`bean` 属性、`<match>` 执行条件）。
- SPI 分层裁定核实仍成立：`nop-service-framework/nop-gateway/pom.xml` 无任何 nop-ai-* 依赖（grep 为空，零 AI 依赖原则在 live pom 成立）→ `IGatewayTokenResolver`（纯 JDK 类型）必须下沉 nop-gateway 作为挂接契约；两个实现落 `nop-ai-gateway`（该模块 pom.xml:57 已依赖 `nop-ai-dao`，先例 `ChannelSessionStoreImpl`）。
- 错误码规范先例：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/error/NopAiGatewayErrors.java:20、:27`——`ErrorCode.define("nop.err.ai.gateway.*")` 形态（plan 2671 新增段，WI4 新错误码沿用）。
- WI3 error wire 出口已落地：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/error/OpenAiErrorWire.java`（AUTH_INVALID→401/authentication_error/invalid_api_key，:36、:81；HTTP→classification 归一 401/403→AUTH_INVALID，:209-220）；流式/出口拦截器 `OpenAiErrorWireGatewayInterceptor.java` 已挂载（app.gateway.xml:30-32，挂载序 auth → failover → error wire）。auth 拒绝属 SSE 首字节前失败：真实 HTTP status + 裸 `{"error":{...}}`，经 nop-gateway 最小错误响应映射扩展点（bean 约定 `nopGatewayErrorResponseMapper_<routeId>`，plan 2671 落码结论，契约 owner 见 03-design §五）。
- 用户身份传递机制：`IGatewayContext extends IServiceContext`（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/context/IGatewayContext.java:18`），`GatewayContextImpl` 全部走 `getAttribute/setAttribute`（:24 javadoc 约定）——`userPrincipal` attribute 传递不新增成员变量。
- ORM 模块现状（先例 + model-first 形态）：源模型 `nop-ai/model/nop-ai.orm.xml:1419`（`NopAiChannelSession` entity 声明，:1418 为注释块）；`nop-ai/nop-ai-dao/src/main/resources/_vfs/nop/ai/orm/app.orm.xml` 仅 `<entities/>` + `x:extends="_app.orm.xml"`；`_app.orm.xml` 与 `nop-ai/nop-ai-dao/src/main/java/io/nop/ai/dao/entity/_gen/_NopAiChannelSession.java` 均为生成物（禁止手改）。新增 `nop_ai_gateway_token` 表按 model-first：编辑 `nop-ai/model/nop-ai.orm.xml` → 按上述 codegen 链重生成 `_app.orm.xml` + `_gen` 实体。
- JWT/JWKS 依赖现状：`nop-ai/nop-ai-core/pom.xml`、`nop-ai/pom.xml`、`nop-ai/nop-ai-gateway/pom.xml` grep jjwt/nimbus/jose4j/jwt 全部为空——**平台当前无任何 JWT 库依赖**，Phase 2 需引入新依赖（pom 变更 → `~/nop-ib/bin/ib-run model refresh` 刷新构建事实）；JWT 验签单测用本地生成密钥对（roadmap WI4 出口项已注明，不依赖 Keycloak）。
- 部署模式配置项：`nop.gateway.ai-auth.multi-user` 当前不存在（全仓 grep 无命中；`ai-auth` 段仅 `valid-keys` 一项，见 beans xml:48、:53）——需新增，默认 `false`（单用户零回归，03-design §3.1.1）。
- docker 可用性：已实测 `docker --version` = 29.1.5、`docker info` 正常（DOCKER_OK）——E-3 Keycloak 本地实测**当前环境可行**，不预置 blocked；但 E-3 仍按独立 Phase 带显式 blocked 语义（若执行时环境失效，按 plan 2671 D5 模式记录，不静默跳过）。
- 边界基线：`IUserModelCredentialResolver` / `IUserModelEntitlement` / `nop_ai_user_account` 属 WI5，本计划不触及；既有 `IAiModelCredentialResolver`（`nop-ai-service/infra/AiModelCredentialResolverImpl.java`，provider+model 二元）保持零改动。

## Goals

- `IGatewayTokenResolver` 纯 JDK 接口落 `nop-gateway`（token → 身份，supports/resolve + not-supported 语义），实现落 `nop-ai-gateway`。
- `VirtualKeyTokenResolver`：`nop_ai_gateway_token` 表（hash 不存明文、userId、scope、过期、配额上限、启停——配额字段就位，配额**执行**延后至 WI7），hash 等值查表，fail-closed。
- `KeycloakJwtTokenResolver`：JWKS 本地缓存（TTL + kid 未命中失效刷新）、iss/aud/exp 校验、`preferred_username`（缺失回退 `sub`）→ userId、`realm_access.roles` → roles、结果缓存 TTL = min(剩余寿命, 配置值)。
- `AiAuthGatewayInterceptor` key 判定改为按序 resolver 链：解析顺序契约 = 注册序尝试，第一个「适用且成功」胜出，「适用但失败」即拒绝不继续（03-design §3.1）；链空或全 not-supported → 401 fail-closed。
- `nop.gateway.ai-auth.multi-user` 配置项落地（默认 false 零回归）+ `userPrincipal` 经 `IGatewayContext` attribute（键 `nop.gateway.ai-auth.userPrincipal`）传递。
- 401 出口接入 WI3 统一 error wire 形态（AUTH_INVALID，统一文案防枚举：不区分「token 不存在 / 无效」；403 仅保留 error wire 形态支持，本计划无生产者——Decision #6）。
- 每个新功能配 JUnit；JWKS 验签单测用本地生成密钥对。

## Non-Goals

- `IUserModelCredentialResolver` / `IUserModelEntitlement` / `nop_ai_user_account` / failover per-attempt 凭据动态化（WI5 owner）。
- 虚拟 key 配额**执行**（计量窗口、429 出口，WI7 owner；本计划只落表字段与 scope 判定所需的元数据读取）。
- 管理端 CRUD / token 自助生成页面（WI7；本计划表模型就位即可，测试用直接 DAO 初始化）。
- Keycloak 侧改造（仅作 JWT issuer 实测对象）。
- 跨实例缓存广播 / 集中化共享状态（03-design §3.7 non-goal）。
- Responses 前端方言与 wire 编解码（WI2/WI3 已收口，不新增路径）。

## Decision

1. **SPI 分层**（03-design §四.4 已裁定，本计划遵守不再议）：接口下沉 `nop-gateway`（纯 JDK 类型，零 AI 依赖核实仍成立，见 Current Baseline）；实现 + DAO 查表落 `nop-ai-gateway`（复用其既有 `nop-ai-dao` 依赖，先例 `ChannelSessionStoreImpl`）。跨层状态码契约：resolver 抛出的异常统一携带 `NopException` 建议 httpStatus（401/403），nop-gateway 拦截器只读建议码转出口，不感知实现模块错误码段（03-design §3.2）。
2. **白名单过渡形态**：既有 `validKeys` 配置保留为过渡期等价内置静态 resolver（03-design §3.3 迁移规则），在 resolver 链末位兜底；最终删除在其 successor（WI7 管理面收口后）裁定，本计划保留其测试面（`AiAuthGatewayInterceptorTest` / `AiAuthGatewayInterceptorDefaultAssemblyTest` 既有 8 case 不回退）。
3. **JWT 库选型**在 Phase 2 内以最小依赖面裁定（候选 nimbus-jose-jwt / jjwt，倾向 nimbus：JWKS 拉取内建、Spring 生态主流、单 jar 依赖）；选型记录进 daily log 与本计划 Decision 附录；pom 变更后跑 `ib-run model refresh`。
   - **裁定（2026-12-24 执行落定）**：`com.nimbusds:nimbus-jose-jwt`，版本由 quarkus-bom 4.0.0.Beta1 管理 @10.9.1（不本地钉）。理由：JWKS 拉取/解析内建（jjwt 无内建 JWKS 拉取）、单 jar、Spring/Quarkus 生态主流；`dependency:tree` 核实 nop-ai-gateway 引入前零 jwt/jose/jwk 依赖（Current Baseline 中「平台无 JWT 库依赖」已过时：nop-dependencies 现有 jjwt-impl 0.12.6 管理条目（WI10 plan 2444），但无任何消费者，未选用）。
4. **虚拟 key hash 算法裁定**：存库值 = `SHA-256(normalizedToken)` 的 hex 小写（无盐——查表等值匹配禁止 per-token salt；HMAC-SHA-256 + 全局 secret 为部署侧可选增强，缺省关闭）。归一规则：trim 前后空白后按原样编码（**不**改大小写——token 是大小写敏感凭据）；secret 若启用经 `nop.gateway.ai-auth.hash-secret` 注入，绝不落日志。禁止把「不存明文」降级理解为任何 hash 形态即可——测试断言库中字段值 == SHA-256 hex。
5. **token 表 ORM 走 model-first**（AGENTS.md 生成文件硬规则）：只编辑 `nop-ai/model/nop-ai.orm.xml`，重生成 `_app.orm.xml` / `_gen`，不手改任何 `_` 前缀文件。
6. **scope 语义裁定（评审 Major-3）**：本计划 scope 仅作元数据透传（resolver 结果携带 scope，供 WI7 配额执行与后续 scope 判定消费），**不落 403 scope 不足出口**——本计划无 scope 校验调用点，落了即 hollow 死路径；403 形态由 WI3 error wire 出口支持，本计划不产生 403 生产者。scope 字段格式 = 逗号分隔的路由组/模型名 string 列，格式细化随 WI7 消费时演进。
7. **E-3 blocked 语义**（同构 plan 2671 D5）：Keycloak 实测为独立 Phase；执行时 docker/Keycloak 环境不可用则为显式 blocked 项（写明缺失环境与解除条件），不以单测子集冒充 E2E；G-3 完整判定按 roadmap 决策门保持 gating。当前 docker 可用（29.1.5，已核实），预期能执行。

## Execution Plan

### Phase 1 - SPI 接口 + VirtualKeyTokenResolver（token 表 model-first）

Status: completed
Targets: `nop-service-framework/nop-gateway`（接口）、`nop-ai/model/nop-ai.orm.xml`、`nop-ai/nop-ai-dao`（重生成物）、`nop-ai/nop-ai-gateway`（实现）

- Item Types: `Feature`（SPI 接口、resolver、token 表）、`Proof`（单测）

- [x] `IGatewayTokenResolver` 接口落 nop-gateway：`supports(token)` / `resolve(token)` / not-supported 语义（JWT 形态判据 = 恰含两个 '.' 且三段均可 base64url 解码——Minor-5；supports 只做形态判定，禁止查表/网络 I/O 进 supports）（不适用返回 not-supported 让链继续；适用但失败抛 `NopException` 带 401/403 建议 httpStatus；解析结果为空按失败，不产生匿名用户——03-design §3.2 契约）
- [x] resolver 结果类型（userId、roles、token 元数据：过期/scope（逗号分隔 string，Decision #6 仅透传）/配额字段就位）落 nop-gateway，纯 JDK 类型
- [x] `nop_ai_gateway_token` 表 model-first：编辑 `nop-ai/model/nop-ai.orm.xml`（先例 :1419 `NopAiChannelSession`），字段 = token hash（唯一索引，不存明文）、userId、scope、expireTime、quotaLimit、enabled；重生成经既有 codegen 链 `nop-ai-codegen/postcompile/gen-orm.xgen`（nop-ai 无 nop-ib.tasks.json；owner doc model-first-development.md:43 触发面）：优先 `~/nop-ib/bin/ib-run compile --paths nop-ai/model/nop-ai.orm.xml` 触发；若服务不执行该 xgen，回退 `./mvnw install -pl nop-ai/nop-ai-codegen -am`（最终打包类 mvn 场景，AGENTS 允许面）——**严禁手改 `_` 生成物**；ORM 模型属 Protected Area（plan-first），本计划即该裁定载体
- [x] `VirtualKeyTokenResolver` 实现（nop-ai-gateway）：hash 等值查表、过期/启停校验、scope 元数据随结果返回（配额执行不在本计划）；查无/停用/过期一律拒绝且对外同形态（防枚举）
- [x] 单元测试（guide rule #25）：SPI not-supported/适用失败/空身份三分支；hash 查表 hit / miss / 停用 / 过期；DB 侧沿用 `nop-ai-dao` 测试先例（`TestNopAiOrmEntityMapping`）验证表映射
- [x] 新错误码落 `nop.err.ai.gateway.*` 段（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/error/NopAiGatewayErrors.java` 沿用 `ErrorCode.define` 形态）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `IGatewayTokenResolver` 在 nop-gateway 源码中存在且为纯 JDK 类型（无 nop-ai-* import）；nop-gateway pom 依赖面零变化（grep 无 nop-ai 新增）
- [x] `nop_ai_gateway_token` 在 `nop-ai/model/nop-ai.orm.xml` 有 entity 定义；`_app.orm.xml` / `_gen` 实体由 codegen 重新生成（git diff 显示生成物与模型一致），无手改生成文件
- [x] `VirtualKeyTokenResolver` 单测覆盖：hash 命中→身份返回；停用 token → 401 形态失败；过期 → 401；不存在的 hash → 与「无效」同形态失败（防枚举断言）
- [x] **无静默跳过**：resolver 失败路径抛异常（带建议 httpStatus），不返回 null/空对象当成功（rule #24）
- [x] focused tests（nop-gateway + nop-ai-dao + nop-ai-gateway 相关模块）经 nop-ib 服务全绿（偏差注记：nop-ib check 的全仓 scope 被共享 worktree 中其他 agent 未完成的 nop-cli-core 编译错误阻塞，nop-gateway/nop-ai-dao/nop-ai-gateway 三模块改走直接 Maven（`./mvnw -o test -pl ... -Dtest=...`），全部全绿——同 12-23/12-24 daily log 先例）
- [x] No owner-doc update required（03-design 已含 token 表字段契约 §3.3；实现落地不改变设计结论）
- [x] `ai-dev/logs/2026/12-24.md`（或实际执行日）条目已更新

### Phase 2 - KeycloakJwtTokenResolver（JWKS 缓存验签）

Status: completed
Targets: `nop-ai/nop-ai-gateway`（实现 + pom）、`nop-ai/pom.xml`（依赖管理）

- Item Types: `Feature`、`Decision`（JWT 库选型）、`Proof`（本地密钥对单测）

- [x] JWT/JWKS 依赖引入（最小依赖面；先核对 transitive classpath——nop-ai-gateway 已依赖 nop-auth-api/nop-biz-auth-core，`mvnw dependency:tree -pl nop-ai/nop-ai-gateway | grep -iE 'jwt|jose|jwk'` 确认无既有库再引入），pom 变更后 `~/nop-ib/bin/ib-run model refresh`；选型裁定（Decision #3）落 daily log
- [x] `KeycloakJwtTokenResolver` 实现：JWKS 拉取 + 本地缓存（TTL 配置 + kid 未命中强制刷新一次）、iss/aud/exp 校验（配置项注入 issuer/audience）、claims 映射 `preferred_username`→userId（缺失回退 `sub`）、`realm_access.roles`→roles
- [x] 解析结果缓存（仅 JWT 侧）：键 = token hash（对齐 03-design §3.5 owner 表），TTL = min(剩余寿命, 配置值)；签名失败/过期不缓存。**VirtualKeyTokenResolver 不做解析结果缓存**（查表本身廉价 + token 表启停需即时生效，无失效广播手段——显式裁定，非遗漏）
- [x] JWKS 端点不可达 / kid 持续未命中 / claims 缺失：fail-closed 拒绝（401 形态），不降级放行
- [x] 单元测试（本地生成 RSA/EC 密钥对自签 JWT，起本地 JWKS 端点 stub，不依赖 Keycloak）：验签通过/签名篡改/exp 过期/iss 不符/aud 不符/kid 轮换刷新/结果缓存 TTL 取 min 语义/JWKS 不可达 fail-closed

Exit Criteria:

- [x] 依赖面记录在案（引入的 artifact + 版本 + 引入理由），nop-ib model refresh 已执行且构建事实恢复快路径
- [x] kid 轮换场景单测：旧 kid 缓存命中后新 kid token 进来触发 JWKS 刷新并验签成功
- [x] 缓存 TTL 单测：长寿命 token 缓存 TTL = 配置值；短寿命 token 缓存 TTL = 剩余寿命（不过期 token 被缓存续命）
- [x] 全部失败路径单测断言 401 形态异常，无静默跳过（rule #24）
- [x] focused tests（nop-ai-gateway）经 nop-ib 服务全绿（同上偏差注记：直接 Maven 兜底，全部全绿）
- [x] No owner-doc update required（JWKS 缓存/claims 映射契约 03-design §3.3 已定义）
- [x] `ai-dev/logs/` 对应日期条目已更新（含 JWT 库选型裁定）

### Phase 3 - 拦截器迁移 + 部署模式配置 + 单测接线

Status: completed
Targets: `nop-service-framework/nop-gateway`（AiAuthGatewayInterceptor）、`nop-ai/nop-ai-gateway`（beans 装配）、`nop-demo/nop-spring-gateway`（部署验证面）

- Item Types: `Feature`（resolver 链 + 配置项 + attribute 传递）、`Fix`（白名单静态判定的替换）、`Proof`

- [x] `AiAuthGatewayInterceptor` 迁移：`validKeys.contains` 判定点（现 :53）改为注入 resolver 列表按注册序尝试；「适用但失败」即拒绝；链空/全 not-supported → 401；`skipPathPatterns` / maskKey 纪律 / 缺失 Authorization 401 行为保持
- [x] 过渡期内置静态 resolver 消费既有 `validKeys` 配置（Decision #2），链末位兜底
- [x] resolver 实现 bean 装配落 `nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml`（`ioc:type` 指向 nop-gateway 接口；注意 nop-ai-gateway 依赖 nop-gateway，接口注入方向成立）；`IGatewayTokenResolver` 注入形态支持多实现按序（bean 列表/order 属性）
- [x] `nop.gateway.ai-auth.multi-user` 配置项接入拦截器（默认 false）；**resolver 链构成裁定落地**（评审 Major-2）：两种取值下链的 bean 构成显式化——multi-user=false：链 = [VirtualKeyTokenResolver（启用判据 = 配置项 `nop.gateway.ai-auth.token-table.enabled`，默认 true 当且仅当部署提供了 token 表 DAO 数据源配置；无该配置面时 bean 不注册）, 静态白名单过渡 resolver（兜底）]。注：单用户模式下 validKeys 与 token 表并存时，plain token 若非 JWT 形态即被 VirtualKey「适用但失败」拒绝、触不到白名单——该混合配置行为是有意裁定（防降级绕过），零回归钉子测试覆盖「仅 validKeys」配置面（token-table 未启用）；multi-user=true：链 = [VirtualKeyTokenResolver, KeycloakJwtTokenResolver]（静态白名单退出链）。**静态过渡 resolver supports 语义 = 仅当 validKeys 非空**（空集合 = not-supported，维持 fail-closed 空集合拒绝现状）；**VirtualKeyTokenResolver supports = token 形态判据（评审 Minor-5）**，查表绝不放入 supports——supports 仅做形态判定（不匹配 JWT 三段式且非空即视为虚拟 key 形态候选），失败一律走 resolve 失败路径（防「查表失败折叠成 not-supported」降级绕过）。零回归钉子：multi-user=false + 仅 valid-keys 配置下，既有 plain token 行为与今日逐字节一致（回归测试）
- [x] 身份解析失败语义 fail-closed（403 scope 出口裁定见 Decision #6；「无绑定」判别属 WI5 路由阶段，不在本计划）
- [x] `userPrincipal` 经 `IGatewayContext.setAttribute`（键 `nop.gateway.ai-auth.userPrincipal`）传递（03-design §3.4），后端组件不重复解析 token
- [x] 401 出口接入 WI3 error wire：auth 拒绝（SSE 首字节前）真实 HTTP status + 裸 error body，走 plan 2671 已落 `nopGatewayErrorResponseMapper_<routeId>` 扩展点，AUTH_INVALID 统一文案防枚举（403 无本计划生产者，Decision #6）
- [x] 单元测试：resolver 链顺序（第一个适用且成功胜出；适用但失败不降级到后续 resolver）；链空 401；静态白名单过渡 resolver 兜底语义；multi-user=false 与 =true 的行为差异；userPrincipal attribute 写入断言；既有 `AiAuthGatewayInterceptorTest` 8 case 语义等价迁移（fail-closed/掩码/缺失 header 不回退）

Exit Criteria:

- [x] **接线验证**（rule #23）：端到端测试（nop-ai-gateway 既有 gateway 测试基建，`wi3-openai.gateway.xml` 挂载形态）证明拦截器在运行时确实调用 resolver 链——用计数/标志断言 resolver 被消费，且 `/v1/**` 请求经 auth → failover → error wire 挂载序完整走通
- [x] **端到端验证**（rule #22）：虚拟 key 形态从 `Authorization: Bearer <virtual-key>` 入口 → resolver 查表 → userPrincipal attribute → 路由放行 全链测试通过；无效 token → 401 + AUTH_INVALID error wire 形态断言
- [x] 静态白名单零回归：未配 resolver、仅配 `valid-keys` 的部署行为与迁移前等价（既有装配单测 `AiAuthGatewayInterceptorDefaultAssemblyTest` 语义保留并适配）
- [x] **无静默跳过**：无 resolver 适用时显式 401，不静默放行（rule #24）
- [x] focused tests（nop-gateway + nop-ai-gateway）经 nop-ib 服务全绿（同上偏差注记：直接 Maven 兜底）；`nop-spring-gateway` 部署面 `app.gateway.xml` 无需变更（bean id 不变）（bean id 不变）或有变更时部署验证通过
- [x] `docs-for-ai/03-modules/nop-ai-gateway.md`（或 nop-gateway owner doc）如涉及使用面变化已补 ≤3 行摘要链接 03-design；`docs-for-ai/INDEX.md` / `source-anchors.md` 如锚点变化已对账；doc link checker 0 error
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - E-3 Keycloak 实测（roadmap WI4 出口项）

Status: completed（2026-12-24：curl 面全 PASS + fail-closed 全 PASS；D2 装配缺陷已修 + 回归钉子；D1 流式悬挂缺陷已修（commit 0e337a11ad）+ 真实冒烟 PASS（llama-server + 网关 + 虚拟 key 流式 curl HTTP 200 全量送达连接正常终止）+ 新增 servlet 级回归钉子 TestGatewayFilterNormalStreamingEndToEnd；nop-gateway 166/166 绿。详见 testing 记录 §6）
Targets: `ai-dev/testing/`、`deploy/`（docker-compose 如需新增）

- Item Types: `Proof`

- docker-compose/realm-import 沉淀已列为 Phase 4 执行项交付物（`deploy/keycloak-e3/`），不再是独立 follow-up（评审 watch-only #2 一致性修正）
- [x] 真实 agent（预期 opencode，auth.provider 钩子取 JWT）打网关：身份解析正确（userId 来自 preferred_username）、后端路由可达 —— **部分通过（2026-12-24）**：curl 矩阵覆盖同一验收语义全 PASS（password/client_credentials flow → 身份解析 preferred_username→userId、后端路由可达，见 testing 记录 §3 C1/C5）；真实 agent 接入被流式路由缺陷 D1 阻塞（agent SDK 仅 stream:true，网关流式响应永不下发客户端，非环境 blocked，属产品 live defect 登记）——D1 修复后补测
- [x] 过期/无效 token → 401 + 统一 error wire；刷新后恢复（C2 过期 401 AUTH_INVALID / C3 篡改 401 / C4 垃圾 JWT 形态 401 / C6 重新签发恢复 200 / C9b Keycloak 停机 JWKS 不可达：缓存 TTL 窗内 200（结果缓存 min(剩余寿命,配置值) 设计行为）、TTL 过后 401 fail-closed）
- [x] 虚拟 key E2E（G-3 另一半）：**curl 面通过**（C8a 虚拟 key → 200 + userPrincipal=vkey-alice/scope 透传；C8b 查无 hash → 401 防枚举同形态）；「真实 agent 以虚拟 key」子项同被 D1 阻塞，随 agent 补测面一并收口
- [x] 全部结果（含命令与输出）落 `ai-dev/testing/` 记录（`ai-dev/testing/2026-12-24-wi4-e3-keycloak-live-test.md`；含 Keycloak KC26 VERIFY_PROFILE 声明式踩坑沉淀与 D2/D1 缺陷记录）

Exit Criteria:

- [x] G-3 两半（两种 token 形态 E2E + 过期/无效 fail-closed）在 testing 记录中逐项 PASS/FAIL 如实落档（JWT 形态 PASS、虚拟 key 形态 PASS、fail-closed PASS；agent/流式面 FAIL 归因 live 缺陷 D1，如实登记，不改标全量通过）
- [x] **Blocked 语义（显式，同 plan 2671 D5，不得静默跳过）**：执行时 docker 29.1.5 / Keycloak 镜像 / 网关 / 后端全部可用，**无环境 blocked 项**；agent 侧不可达系产品 live 缺陷 D1（流式响应不下发）而非环境缺失，按「可用子集如实记录为部分通过」处理（testing 记录 §6）；**D1 已修复（commit 0e337a11ad + servlet 级回归钉子）并按记录自述解除条件完成补测（§7：C7 JWT 流式 curl + opencode 真实 agent 流式全链 PASS）**，本 Phase 标 completed，G-3 判定依据齐备
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-24 顶部条目）

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。E-3（Phase 4）blocked 时本计划终态为 `deferred`，不进入 completed 流程（同 plan 2671 D5 约束）。

- [x] 所有 in-scope confirmed live defects 已修复（静态白名单无法区分用户的 WI4 范围内缺口收敛）
- [x] 所有 in-scope confirmed contract drifts 已收敛（SPI 分层 = 03-design §四.4 裁定；resolver 失败语义 = §3.2；迁移规则 = §3.3）
- [x] 行为/契约结果已达成：resolver 链替换白名单、fail-closed、multi-user 配置项、userPrincipal 传递、401 统一 error wire 形态（403 无本计划生产者，Decision #6）
- [x] 必要 focused verification 已完成：Phase 1-3 单测 + 接线/端到端，Phase 4 E-3 实测（或显式 blocked 记录）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（`docs-for-ai` owner doc 摘要 + INDEX/source-anchors 对账，或明确写明 No owner-doc update required）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（含 roadmap WI4 状态流转裁定——`todo`→`done` 需独立 closure audit 通过，状态本身由 coordinator 串行写共享面）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）拦截器运行时确实调用 resolver 链（接线证据，非仅类型存在），（b）虚拟 key / JWT 两形态从 Authorization 头入口到 userPrincipal/401 出口全链连通，（c）无空方法体/静默跳过/no-op 作为正常实现
- [x] `./mvnw compile`（或 nop-ib check 等价，`-pl` nop-gateway + nop-ai-dao + nop-ai-gateway）
- [x] `./mvnw test`（或 nop-ib test 等价，受影响模块 focused 面）
- [x] checkstyle / 代码规范检查通过（import 分组、错误码英文消息、`ErrorCode.define` 形态）

## Deferred But Adjudicated

### E-3 Keycloak 实测（仅当执行时环境失效）

- Classification: `out-of-scope improvement`（环境依赖项，非 live defect）
- Why Not Blocking Closure: 不适用——本项 blocked 时**不允许**本计划标 `completed`（Phase 4 Exit Criteria 显式约束，终态 `deferred`）。此条目仅作为 blocked 终态的预登记归属位置；当前 docker 可用，预期本项正常执行不入此区
- Successor Required: blocked 时 `yes`
- Successor Path: blocked 时由 coordinator 指派 successor plan 承接 E-3，roadmap G-3 gating 不解除

### 虚拟 key 配额执行（429 / 计量窗口）

- Classification: `out-of-scope improvement`（WI7 owner）
- Why Not Blocking Closure: roadmap WI7 显式承节点；本计划只落表字段（quotaLimit）与 scope 元数据，不落执行点，G-3 判定不依赖配额执行
- Successor Required: `yes`
- Successor Path: roadmap WI7 / 其 owner plan

### validKeys 静态白名单过渡 resolver 的最终删除

- Classification: `watch-only residual`
- Why Not Blocking Closure: 03-design §3.3 迁移规则明文保留过渡期配置；删除时机属管理面（WI7）收口后的清理项，不构成 contract gap
- Successor Required: `yes`
- Successor Path: WI7 管理面收口（token 自助生成上线后删除 valid-keys 配置面）

## Non-Blocking Follow-ups

- JWT 库版本随平台 BOM 升级的常规跟进（`nop-ib model refresh` 后版本钉扎面复核）
- docker-compose/realm-import 沉淀已列为 Phase 4 执行项交付物（`deploy/keycloak-e3/`），不再是独立 follow-up（评审 watch-only #2 一致性修正）

## Closure

Status Note: 四 Phase 全部完成；G-3 满足（E-3 两形态 E2E + 过期/无效/篡改 fail-closed 全 PASS；D1 修复后按解除条件补测 C7 JWT 流式 curl ×2 + opencode 真实 agent 流式全链 PASS，testing 记录 §7）。执行中发现并闭环 2 个 live 缺陷（D2 装配过滤、D1 流式悬挂，均带回归钉子）。nop-gateway 166/166、nop-ai-gateway focused 全绿。整体全仓 check exit 0 未取得（共享 worktree 他人模块 WIP 阻塞），focused 权威轮全绿已如实注记。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2672（独立子 agent，fresh session）+ retest-c7（补测 executor）
- Evidence:
  - 逐 Phase Exit Criteria PASS（审计逐条核对：SPI 分层 pom 零 AI 依赖 grep 空链、链语义/防枚举/JWKS TTL/kid 轮换/claims/SHA-256 断言 TestVirtualKeyTokenResolver:186-188、Decision #1-#7 逐条落实）
  - 门禁：check-plan-checklist --strict exit 0；check-doc-links --strict exit 0
  - Anti-Hollow PASS：TestVirtualKeyAuthChainE2E 接线计数 + E-3 userPrincipal 日志；supports 无查表/网络（源码确认 GatewayTokenShapes 纯字符串）
  - 审计必须修正项 A/B/C 全部完成：AIGW ID 冲突重编号 AIGW-010、Phase 4 文本口径更新、C7+opencode 补测闭合 G-3 解除条件（testing §7）

Follow-up:

- （只记录 non-blocking follow-up；confirmed live defect 不得出现在这里）
