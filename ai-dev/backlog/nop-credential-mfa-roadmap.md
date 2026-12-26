# 加密凭证库 + 多因子验证 Roadmap（nop-credential + nop-auth MFA）

> Status: active
> Last updated: 2026-08-19（EXECUTE 轮：A3-audit `done` + **★★ 二期 milestone 派生 done**——二期收官：审计目录 `ai-dev/archived/audits/2026-08/2026-08/2026-08-19-0621-phase2-closure-a3`；主门 2 例 nop-stream-runtime 负载 flake 隔离复跑绿分诊 + 等价证据链（全仓 skipTests install SUCCESS + 受影响族 32 项目逐模块全绿）+ mission 门全绿；V2 零明文 9/9 + V3 一期零回归 11/11（fresh 子 agent）+ V4 deferred/watch 零悬挂 + V5 派生判定；no-fix-required；候选池 2 项；closure audit 证据见 plan。同日早前 EXECUTE 轮：A2-followup-2 `done`——四 Phase 全落地（Phase 1 D2-F2 登录级 mfaVerifyAsync scene/verifiedAt 纪律（拒他场景/已转票 token 不消费）+ 钉定测试改写 + 设计 §3.5 再裁定回写；Phase 2 路由项 1（removeWebauthnCredential @MfaRequired + 容器正例 5→6 + rename 负例钉定）+ D5-F3（@MfaRequired+@BizAction/@BizLoader 构建期 fail-fast，两组合扩至四组合）；Phase 3 add-key-while-enabled 正门（SCENE_WEBAUTHN_ADD 双 challenge 行 ceremony 双端点 + 零副作用 + 步骤序执行期定稿（读路径前置持有证明——signCount 条件 UPDATE 乐观锁版本冲突，生产级）+ TestWebAuthnAddKeyE2E 6 用例）；Phase 4 全量回归收口；7 新测试 + 4 改写；nop-auth-service 389/0 + sso 5/0 + nop-credential 215/0 + graphql-core 全绿 + mission 门全绿（1 例 -T 1C displayName 竞态 flake 隔离复跑绿）；hollow 0 NEW；owner docs + 设计 §10.2 successor-B 节回写；独立 closure audit 证据见 plan Closure 段。A3-audit 保持 `todo`——两 successor 均已落地，可下轮起草。同日早前 EXECUTE 轮：A2-followup-1 `done`——三 Phase 全落地（Phase 1 八表通用 CRUD 写路径收口（`MfaSensitiveTableBizModel` + TrustedDevice 管理端 delete carve-out + 管理页只读化）+ Phase 2 验证语义加固（D1-1 TOTP 失败计数（REQUIRES_NEW 防回滚吞计数 + bindToken 作废/冷却窗口双语义）/D3-F2 恢复码条件写（4 线程并发双花恰一次）/D1-3 proof 三事件面）+ Phase 3 敏感面收敛（D1-7 phone 结构性排除（schema 无 field）/W12 路由项 3 联系方式拦截（非 admin 拒 + admin 审计留痕 + 受限链双门断链））；16 新测试；nop-auth-service 379/0 + sso 5/0 + nop-credential 215/0 + mission 门 `:nop-auth,:nop-ai-gateway,:nop-nosql -am -T 1C` 全绿；hollow 0 NEW（单条 high 为 pre-existing HEAD 对照证实）；owner docs + 设计 §10.1 七项裁定回写；独立 closure audit 证据见 plan Closure 段。2026-08-18（DRAFT 轮：A2-followup-1 + A2-followup-2 两 successor plan 起草并经两轮独立 fresh subagent 对抗 review 共识后 `planned`（执行序 followup-1（N=1）→ followup-2（N=2），plan 文件 `2026-08-18-1924-{1,2}-*.md`；review 修复要点：D1-7 脱敏载体裁定改结构性排除（masked 标签仅 SQL 日志脱敏的防再犯注记）+ followup-1 超规模显式裁定注记 + followup-2 add-key 双 challenge 行拓扑与部分失败语义定稿；A3-audit 保持 `todo`，待两 successor 落地后下轮起草）。同日早前 EXECUTE 轮：W16-impl-ext `done`——四 Phase 全落地（五家族 credentialId 接线分层时序 + feishu/oss 配置键（OSS @ConfigField camelCase 实测）+ 五类型实例（八类型全量）+ 五 consumerRef token + fail-closed 矩阵 + Email MFA 发码链 E2E + §七#1/#6/#7 裁定收口 + owner docs/设计回写；76 新测试；七模块门 + nop-integration 11 子模块 + mission 门全绿），独立 closure audit 13 区域全 PASS 0 Blocker/0 Major，证据见 plan Closure 段。A3 收口前提满足：二期 impl 工作项全部 done（W9-W16 含 ext + A1/A2 done），A3-audit 为二期最后未决项。同日早前 EXECUTE 轮：A2-audit `done`——三 Phase 全落地（审计章程 + 七维度 fresh 子 agent 对抗审计 + P1×2 修复（D2-F1 Redis CAS 裁决原子性/D3-F1 credential 三失效边界物理删除）+ 独立修复复核 PASS + 裁决表零悬挂 + 3 项路由 deferred 终局裁定 + owner docs/设计 §十 回写；39 findings（P0×0/P1×2 已修/P2×7/P3×30）；nop-auth 360/0 + nop-credential 209/0；successor 登记 A2-followup-1（治理族）/A2-followup-2（操作级补全）——均不阻塞 A3），独立 closure audit 证据见 plan Closure 段。同日早前 DRAFT 轮：A2-audit + W16-impl-ext 两 plan 起草并经两轮独立 fresh subagent 对抗 review 共识后 `planned`（执行序 A2（N=1）→ W16-impl-ext（N=2），plan 文件 `2026-08-18-0904-{1,2}-*.md`；两者无依赖、变更面无交集 nop-auth vs nop-integration；A3-audit 依赖 A2 done 与 W16-impl-ext 登记保持不变）。同日早前 EXECUTE 轮：W16-impl `done`——三 Phase 全落地（首批：共享解析支持 + SPI 增量（CredentialData.typeName + 迁移支持 SPI）+ SMS×2 接线 + metadata 单点解析/管理动作对/批量迁移 + 三类型实例 + runbook；73 新测试 + owner docs/设计 03 号文回写），独立 closure audit 证据见 plan Closure 段；扩展批次 W16-impl-ext 登记确认在案（A3 依赖其登记而非完成）。W15-impl `done`——三 Phase 全落地（EmailCodeStore 三实现 + email 因子全链 + 登记通道 email 解锁 + NopAuthMfaTrustedDevice + 指纹豁免/登记/撤销矩阵 + 51 新测试 + owner docs/设计 §5.3.7/§6.6 回写），独立 closure audit 证据见 plan Closure 段。W14-impl `done`——四 Phase 全落地（库选型 POC + NopAuthMfaCredential + 三 ceremony + 防重放矩阵 + 41 新测试 + owner docs/设计 §5.3.6 回写），独立 closure audit READY_TO_CLOSE，证据见 plan Closure 段。前序 2026-08-17：DRAFT 轮 W14-impl/W15-impl/W16-impl 三 plan 起草并经独立 draft review 两轮共识后 `planned`（执行序 W14→W15→W16，plan 文件 `2026-08-17-2212-{1,2,3}-*.md`；W16 批次裁定首批 + 配套登记扩展批次新工作项 W16-impl-ext + A3 依赖注记）；C1-hardening `done` 合并登记——C1a `done`（plan 2026-08-17-1345-1 四 Phase 全落地——25 finding ID + 观察 2 修复收口，独立 closure audit 通过）+ C1b `done`（plan 2026-08-17-1345-2 两 Phase 全落地——@MfaRequired 四动作标注（reencryptAll/delete/grant/revoke）+ 依赖边 nop-credential-service → nop-biz-auth-api 显式化（API-only）+ 容器级元数据断言/负例/零介入回归 + owner docs 章节改写，独立 closure audit 零技术阻塞，证据见两 plan Closure 段）；W16-design 早前 `done`——迁移二期设计文档落盘（03-integration-metadata-migration-design 八节），四主题独立 review 全 PASS；W13-impl 早前 `done`）
> Sources（设计已达成共识，实施前必读）：
> - `ai-dev/design/nop-credential/00-vision.md` + `01-architecture-baseline.md`（凭证库，三期审查达成共识）
> - `ai-dev/design/nop-auth/00-vision.md` + `01-architecture-baseline.md`（MFA，五期审查达成共识）

**Why**：geekai/n8n 对比调研（`~/ai/agent-survey/`）识别出平台两大真实差距——①无加密凭证库（NopAiModel.apiKey 明文存 DB、集成密钥明文配置）；②无短信验证码登录与多因子验证（MFA）。两份设计文档已定稿，本 roadmap 驱动其落地。

## Work Items

> **这是唯一动态状态块。状态只在这里更新。**
> 人工设定条目与顺序；AI 取第一个 `todo`，起草/执行计划，closure audit 通过后标 `done`。

- W1. nop-credential 模块骨架 + 密码学层（cv1 格式/密钥管理/主密钥配置）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-12-0615-1-nop-credential-module-skeleton-and-crypto-layer.md`
- W2. nop-credential类型注册 + 数据模型 + 消费 SPI：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-12-0615-2-nop-credential-type-registry-data-model-spi.md`
- W3. nop-credential 管理 API + 明文边界 + Web 动态表单：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-12-0615-3-nop-credential-management-api-plaintext-boundary-web.md`
- W4. MFA 数据模型 + TOTP 验证器 + 存储组件（MfaChallengeStore/SmsCodeStore）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-12-1229-1-mfa-data-model-totp-stores.md`
- W5. MFA 登录流程两阶段改造 + 短信验证码登录（loginType=5 + dict 修复）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-12-1229-2-mfa-login-two-stage-sms-login.md`
- W6. MFA 用户自助/管理员 API + nop-ai-gateway 扫码适配：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-13-1118-1-mfa-user-admin-api-scan-adaptation.md`（4 Phase 全部落地：`NopAuthUserBizModel` bindMfa/confirmMfa/unbindMfa/generateRecoveryCodes/getMfaStatus + `resetUserMfa`（requireAdmin 运行时校验 + NopAuthOpLog 审计）；`ScanLoginResult` 新增 mfaRequired/challengeToken/mfaType/loginType 可选字段（向后兼容），`loginByScanAsync` 同步 try/catch 捕获 `ERR_AUTH_MFA_REQUIRED`；独立 closure audit 两轮收口——首轮 3 阻塞项（补日志 + 补 `TestMfaLoginE2E.testPasswordLoginMfaSmsFullChain` SMS 全链用例）处置后复核通过，证据见 plan Closure 段）
- W7. 存量迁移（NopAiModel.apiKey）+ docs-for-ai 同步：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-13-1118-2-legacy-migration-docs-sync.md`（Phase 1 仅依赖 W2 可先行；Phase 2/3 docs 引用 W6 live 产物，含 repo-observable W6 gate——**gate 已满足（2026-08-14 W6 closure 通过）**）
- W7-successor. NopAiModel.credentialId 运行时消费读取切换（credentialId → ICredentialProvider）+ 集成点裁决：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-13-1118-3-nop-ai-model-credential-runtime-consumption.md`（W7 deferred 项的最后一公里接线：IAiModelCredentialResolver SPI + AiModelCredentialResolverImpl + ChatServiceImpl 钩点，优先级链 accountKey > credentialId > resolveApiKey，强 fail-closed，引用计数 ai:NopAiModel:<id>）
- W8. **MFA 存储数据库实现 + store-type 默认 db**：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-13-0900-1-mfa-db-store-and-default-db.md`（用户 2026-08-13 裁决：缺省不使用 Redis；所有存储必须有基于数据库的实现——新增 `DbMfaChallengeStore`/`DbSmsCodeStore` 两 ORM 实体表 `nop_auth_mfa_challenge`/`nop_auth_sms_code`；默认 `store-type` 由 `local` 改 `db`；`MfaStoreProvider` 改 collect-beans name-prefix 声明式装配 + 条件式 Redis 注册守住类加载安全不变式 ai-dev/lessons/15）
- ★ **Milestone: 安全能力一期落地**（W1-W8 + W7-successor 全部 done）：`done`（2026-08-14，W6 closure audit 通过后 W1-W8 + W7-successor 全部 done，派生状态自动满足）

---

## 二期工作项（设计 → 实现交错，审计穿插；状态同为唯一动态状态块，2026-08-14 新增）

> 二期边界来源：`ai-dev/design/nop-credential/00-vision.md` §三/§四（归属统一/RBAC/OAuth/KMS）、`ai-dev/design/nop-auth/00-vision.md` §三 + `01-architecture-baseline.md` §四（操作级 MFA/角色级策略/WebAuthn/邮件码/可信设备）、一期各 W out-of-scope、W6 plan Non-Blocking Follow-ups。执行规则：每个 design 工作项先产出设计文档并 review，再进入对应 impl；**取第一个 `todo` 优先，组间交错仅在满足依赖下作为可选策略**（凭证库组 → MFA 组 → 迁移组），组内顺序执行；审计工作项在组内 impl 全部 done 后启动。范围说明：W6 plan 遗留的"绑定流程 provisioning URI 二维码生成"已裁定属前端业务层（`Successor Required: no`），不在本 roadmap 二期范围。**用户裁决（2026-08-14）：凭证模块不做租户隔离**——租户为 Nop 平台全局可开启能力；凭证归属只需统一"系统级 + 用户级"两种场景（同一密钥管理服务可能被多个外部系统共用，系统级凭证 = 共享/管理员管理，用户级凭证 = 个人私有）。

### 凭证库二期组（nop-credential）

- W9-design. 凭证库二期设计文档（OAuth 流程引擎 + 外部 KMS/HSM + 凭证归属统一（系统级/用户级）+ RBAC 细粒度授权 四主题合一设计，落 `ai-dev/design/nop-credential/02-phase2-design.md`）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-14-2012-1-credential-phase2-design.md`（2026-08-14 执行收口：粒度裁决单文件；四主题小节各经独立 review 回修；usageScope 裁定废弃、归属由 scope/ownerId 承载；`OAuthLoginServiceImpl` 裁定仅协议级参照；独立 closure audit READY_TO_CLOSE，证据见 plan Closure 段。依赖：W1-W3 done。归属主题含用户裁决：不做租户隔离（平台全局能力），统一系统级/用户级两种归属，覆盖"多系统共用同一密钥管理服务"场景）
- W9-impl. OAuth 流程引擎实现（出站 OAuth 2.0 客户端：授权码换取/刷新闭环/自动续期。注意 `nop-auth-sso` `OAuthLoginServiceImpl` 为**入站 SSO 登录服务**（单一 `SsoConfig`），凭证库需要的是出站客户端——设计裁定仅**协议级参照**不组件级复用，见 `ai-dev/design/nop-credential/02-phase2-design.md` §三）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-14-2342-1-credential-oauth-flow-engine.md`（2026-08-16 执行收口：authType=oauth2 类型声明扩展 + state 新 ORM 实体（`nop_credential_oauth_state`，DB 载体裁定回写设计 §八）+ 授权码闭环（发起 mutation 登录态 → publicAccess 单一回调 WebContentBean 跳转页 → token 加密回写保留字段，30x 偏离标注回写设计 §3.3）+ 惰性刷新（DB 行级锁跨副本互斥，并发刷新恰一次）+ saveCredential 分组写/保留字段拒绝 + disabled 全路径拒绝；一期契约锚点零回归。独立 closure audit 通过（发现并修复 1 个 Blocker：CredentialOAuthApiBizModel 未注册 beans 文件——NopIoC 无注解扫描，补注册 credential-defaults.beans.xml + 容器接线测试），证据见 plan Closure 段。依赖：W9-design done）
- W10-impl. 外部 KMS/HSM 集成实现（`ICredentialKeyProvider` 扩展 SPI：Vault/云 KMS 主密钥来源，本地文件/环境变量路径保留为默认实现）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-14-2342-2-credential-external-kms-key-provider.md`（2026-08-16 执行收口：参照实现模块 `nop-credential-kms-vault`（Vault KV v2 材料交付、经 IHttpClient 零 SDK——设计 §4.1 结论 5 细化偏离回写标注）+ 同名 bean `nopCredentialKeyProvider` 门控覆盖（app- 前缀自动装载）+ default-bean 缺失守卫（修正设计 §4.3 "模块缺失即启动失败"的 NopIoC 兜底语义前提，回写标注）+ 启动期 fail-closed 校验组（不可达/401/403/404/材料非法/来源混合/残余含 active，无本地降级、运行期零托管端调用）+ 迁移残余列表（只解不加密 + WARN 审计）+ reencryptAll 分页完备性修复（§4.3 一期已知限制收口：orderBy credentialId + keyset 游标翻页）；一期契约锚点零回归。独立 closure audit 通过（0 Blocker/0 Major，1 Minor 文案笔误当场修复），证据见 plan Closure 段。依赖：W9-design done）
- W11-impl. 凭证归属统一（系统级/用户级）+ RBAC 细粒度授权实现（NopCredential 归属字段 scope/ownerId 落库；`ICredentialProvider` 消费侧归属+授权校验；BizModel 按归属过滤 CRUD；多系统共用密钥服务的归属语义）：`done` — **Part A 已收口**（归属统一）：plan `ai-dev/archived/plans/2026-08/2026-08-14-2342-3-credential-scope-ownership.md`（2026-08-16 执行收口：scope/ownerId ORM 列（NULL 视同 system，DDL 无默认值裁定）+ provider per-method 归属矩阵（明文出口 owner 唯一/管理面 owner+admin，解密前 fail-closed 先序 delFlag）+ BizModel 两层防御（defaultPrepareQuery 结构性读过滤 + 写分级 + 单条越权归一"不存在"）+ 六旁路动作收口（update/batchDelete/updateByQuery/deleteByQuery/copyForNew 禁用、batchGet 过滤语义）+ usage 查询面/reencryptAll 限管理员（`nop.credential.admin-roles` 配置）+ action-auth delta（saveCredential/mutation 对登录用户开放）+ W9 beginOAuthFlow 归属校验回补 + Web 归属最小面；一期契约锚点零回归，证据见 plan Closure 段）。**Part B 已收口**（RBAC 细粒度授权）：plan `ai-dev/archived/plans/2026-08/2026-08-16-2321-1-credential-rbac-grant-authorization.md`（2026-08-17 执行收口：新 ORM 实体 `NopCredentialAuth`（(credentialId, roleId) 唯一/物理删除/凭证删除物理级联清理——biz 级联 tag 与子 delete 禁用互斥的父侧清理实现裁定回写设计 §6.3）+ provider 明文出口 §6.3 判定矩阵串联（默认开放可选收紧：无记录=一期行为/有记录+无上下文放行（服务级信任）/有记录+有上下文角色求交、admin 不豁免；引擎内部通道豁免裁定以可达性事实回写 §6.3）+ 独立 `NopCredentialAuthBizModel` 授权管理面（admin-only 查询面 + grant/revoke 幂等契约 + 七旁路动作禁用，载体裁定回写 §6.3）+ action-auth delta 收紧 admin + Web 凭证详情页授权编辑（角色选择器/手工输入 + usage 引用共可见）；一期零回归（nop-credential 166/32/1 + nop-ai 消费链全绿），证据见 plan Closure 段。**双 plan closure audit 均已通过——W11-impl `done` 判定条件满足**）— 依赖：W9-design
- A1-audit. 凭证库二期安全审计（明文边界回归/密钥轮换/多 key 并存/KMS 故障路径 fail-closed/授权与归属绕过对抗探查）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-0447-1-credential-phase2-security-audit.md`（2026-08-17 执行收口：六维度 fresh 子 agent 对抗探查（D1 明文边界/D2 OAuth 引擎/D3 KMS fail-closed/D4 归属授权绕过/D5 密钥轮换密文兼容/D6 nop-ai 消费链 + SPI 零变更）32 findings（P0×0/P1×3 同根因×2/P2×7/P3×22）+ 七回归锚点全 PASS（两处诚实保留）+ **P1 修复×2 根因**（`NopCredentialOauthStateBizModel` 裸 CRUD 面双层收口——admin-only 查询 + 7 mutation 禁用 + delta roles=admin + 5 用例测试；`AiModelCredentialResolverImpl` bean 注册缺位——`app-service.beans.xml` 注册 + 容器级 wiring 测试 3 用例）经独立复核 VERIFIED；adjudication.md 零悬挂（fixed 5 组/successor 25 条→C1-hardening/deferred 2 条）+ 8 项路由 deferred 终局裁定（@MfaRequired 应标注→C1、措辞治理 fixed、其余再延含理由）+ owner-doc/design drift 修复 5 文件；独立 closure audit **Can Close**（0 Blocking），证据见 plan Closure 段。审计记录：`ai-dev/archived/audits/2026-08/2026-08/2026-08-17-0518-deep-audit-nop-credential`）— 依赖：W9-impl, W10-impl, W11-impl
- C1-hardening. 凭证库二期审计加固（A1-audit successor 收口）：`done` — **C1a 已收口**（2026-08-17 执行收口，plan `ai-dev/archived/plans/2026-08/2026-08-17-1345-1-credential-phase2-audit-hardening-c1a.md`：adjudication §1.2 全部 24 行/25 finding ID + 复核观察项 2 落地——P2 五项（D6-02 三删除动作接线 unregisterUsage + mock-verify 测试/D1-01 继承查询动作 data 置空/D1-03=D4-07 写路径三态归一 UnknownEntityException/D3-01 vault active-key-id 回退+冲突 fail-closed/D4-02 delta roles 双源对齐）+ P3 十九项（D1-02/04 delFlag 墓碑防改写、D2-02 clientId 校验、D2-03 无变化跳过回写（引用相等口径）、D2-04 锁内 disabled 复查（2/3-arg 通道分层，saveCredential 豁免边界保持）、D2-05 JS 语境 JSON 编码、D3-02 page-size 下限、D3-03 trim/大小写归一、D3-04 keyId 正则 api 单源、D3-05 vault 请求超时、D4-04 batchGet 语义文档澄清、D4-06 usage 七 mutation 禁用、D5-03 非 cv1 计数信号、D5-05 v1: 强制、D5-06 isBlank×3、D5-07 getMasterKeys 收窄、D6-03 registerUsage 前置校验、D6-04 isBlank×3 点）+ wiring 测试增强（观察项 2 显式断言改写）；新增/改写测试 40+ 用例，一期契约锚点零回归（nop-credential 196/40/2 + nop-ai-core 218 + nop-ai-service 36 全绿）；owner docs（nop-credential.md/nop-ai.md）与设计 02-phase2-design.md 三条 C1a 裁定标注同步）；**C1b 已收口**（2026-08-17 执行收口，plan `ai-dev/archived/plans/2026-08/2026-08-17-1345-2-credential-sensitive-actions-mfa-required-c1b.md`：@MfaRequired 四动作标注（reencryptAll/delete/NopCredentialAuth.grant/revoke，各带 A1 §二#4 缩窄裁定 javadoc 注记；saveCredential/beginOAuthFlow 裁定不标注经负例测试钉死）+ 依赖边 nop-credential-service → nop-biz-auth-api 显式化（version-less compile，API-only，dependency:tree 核实无 nop-auth-service）+ 容器级元数据断言（经 schema loader 含 xmeta/merge 管线，正例 4/负例 3 跨两 BizModel 文件）+ 零介入回归（无 checker 装配四动作行为不变）+ owner docs（nop-credential.md"敏感操作标注"章节改写（受限会话分层措辞对齐）+ nop-auth.md 首批标注清单句）；`./mvnw test -pl nop-credential -am` 全绿（service 199/kms-vault 40/web 2）；scan-hollow C1b 归因新增 0 条（27 条为既有裁定基线）；独立 closure audit 零技术阻塞，证据见 plan Closure 段）。执行顺序 C1a → C1b（roadmap 建议序）。原始范围描述：P2 五项（D6-02 NopAiModel delete 不 unregisterUsage 运维死锁 / D1-01 继承查询动作 data 置空 / D1-03=D4-07 写路径错误码归一 / D3-01 vault active-key-id 配置归一 / D4-02 action-auth 与 admin-roles 双源对齐）+ P3 打包（D1-02/04、D2-02~05、D3-02~05、D4-04/06、D5-03/05/06/07、D6-03/04、wiring 测试增强）+ 可选项（PKCE / oauth2 testCredential 连通性设计 / state 批量清理 / KMS 关窗自动化与 reencryptAll 进度上报——C1a 已裁定再延并登记 Deferred But Adjudicated）+ @MfaRequired 标注缩窄裁定（C1b）。— 依赖：A1-audit done

### MFA 二期组（nop-auth）

- W12-design. MFA 二期设计文档（操作级 MFA + 角色级强制策略 + 因子扩展（WebAuthn/邮件码/外部服务）+ 可信设备 四主题合一设计，落 `ai-dev/design/nop-auth/02-mfa-phase2-design.md`）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-14-2012-2-mfa-phase2-design.md`（2026-08-14 执行收口：粒度裁决单文件；四主题小节各经独立 review 回修（6 Blocker + 15 Major + 23 Minor）；MfaType 裁决保持常量类不枚举化 + §5.3.0 白名单 10 处变更标注；操作级裁 @MfaRequired 注解 + executor 拦截 + MfaChallengeStore 场景化（scene/payload/verifiedAt）；角色策略裁持有约束模型（minMfaLevel + 三层判定矩阵 + 受限会话 + 登记 channel proof 防 enrollment attack）+ OAuth 一期遗留绕过修复纳入 W13；外部 MFA 服务 deferred；独立 closure audit READY_TO_CLOSE（10/10 内容级 live 锚点抽查 PASS），证据见 plan Closure 段。依赖：W4/W5/W6/W8 done）
- W12-impl. 操作级 MFA 实现（会话内敏感操作二次验证，请求级钩子；登录级 `mfaVerify` 链路复用）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-16-2321-2-mfa-operation-level-stepup.md`（2026-08-17 执行收口：Phase 1 框架接线（@MfaRequired + 元数据四触点 + executor 两检查点 + IOperationMfaChecker SPI 可选注入）/Phase 2 store 场景化（scene/payload/verifiedAt + create 重载 + markVerified 三实现原子性 + ORM 加列 + 三方言 DDL + 配置/错误码）/Phase 3（MfaFactorVerifier 三处收敛 + TOTP 窗口统一推进 + OperationMfaCheckerImpl + mfaVerifyOperation 端点 + 首批五动作标注 + 审计四事件）/Phase 4 文档同步与收口。一期零回归（既有 MFA 套件断言零修改）；执行期修复 pre-existing：MfaChallenge/SmsCodeEntry 缺 @DataBean（真实 Redis 序列化会抛错，FakeNosql 绕过未暴露）。设计 §3.6 回写八条 impl 裁定；nop.auth.operation-mfa.enabled 缺省 false 零介入。测试：框架 13 + store 26 + E2E/组件 18 新用例全绿）— 依赖：W12-design
- W13-impl. 角色级 MFA 强制策略引擎实现（策略模型：存储/继承/评估，角色 → 强制因子映射；一期全局开关 + 用户级启用保留兼容）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-0447-2-mfa-role-level-policy-engine.md`（2026-08-17 执行收口：Phase 1 策略模型（NopAuthRoleMfaPolicy model-first + 三方言 DDL + RoleMfaPolicyEvaluator max/AND 合并 + factorLevel 全量表 + saveMfaPolicy/removeMfaPolicy 管理面）/Phase 2 登录链第三态（checkMfaRequired MFA_RESTRICTED + completeLogin 受限变体 + mfaRestricted 先设后存 + Dao-cache 白名单双触点 + round-trip 测试 + LoginResult/ScanLoginResult 可选字段 + IMfaLoginPolicyService SPI + OAuth 绕过修复三分支）/Phase 3 受限会话拦截（executor/checker 双触点 + 白名单短路 + 登记通道 proof token 往返 + confirmMfa 防降级 + 4 错误码 + 审计）/Phase 4 文档同步（nop-auth.md 角色级策略章节 + 设计 §4.6 十条回写）。执行期纠错两例：白名单 `LoginApi__refreshToken` Async 尾缀剥离（schema 注册名核对）；proof 发码审计漏设 userName 致批处理整批回滚（E2E 审计断言暴露）。无策略行 = 一期行为零回归（模块全量 263 用例 = baseline 227 + 新增 36 全绿）；既有泄漏依赖测试根治三例（92c8dc392 疾病家族）。测试：TestRoleMfaPolicy 12 + TestMfaRestrictedLoginE2E 6 + TestMfaRestrictedDaoCache 7 + TestMfaRestrictedSessionE2E 11 新用例全绿）— 依赖：W12-design
- W14-impl. WebAuthn/FIDO2 实现（MfaType 扩展位——live 为 `NopAuthMfaSetting.mfaType` VARCHAR 列 + `NopAuthConstants.MFA_TYPE_*` 字符串常量，非枚举，白名单校验点随 W12-design 清单更新；术语/枚举化裁决留 W12-design；外部 MFA 服务 Authy/Duo 评估后并入或显式 deferred）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-2212-1-mfa-webauthn-fido2-w14.md`（2026-08-18 执行收口：库选型 POC 定稿 Yubico `webauthn-server-core` 2.7.0（依赖只进 nop-auth-service，库 API 执行期核定四处偏差已在封装内消化）；`NopAuthMfaCredential` 实体 model-first + 三方言 DDL；三 ceremony（注册/认证/解绑）——challenge 创建三触点经 `MfaChallengeHelper` 收敛同步（W13 不变式履行）；`MfaFactorVerifier` 五参统一载体（signCount 条件 UPDATE 并发语义内聚组件）；`confirmWebauthnRegistration` 入受限会话白名单 + 不入白名单裁定；sendMfaCode 按 mfaType 分派（CODE_UNSUPPORTED 显式拒绝）；credential 管理三 API（masked 不暴露 credentialId/publicKey + LAST_CREDENTIAL 守卫）；测试 41 新用例（组件 17 + E2E 24——测试侧 EC+CBOR 构造协议合法正例）+ 防重放矩阵六项专项 + 受限升级全链 + OAuth 入口触点③ + 双 credential + 换绑 + 双 ceremony；一期零回归 306/0/0；owner docs WebAuthn 章节 + 设计 §5.3.6 八条裁定回写；独立 closure audit READY_TO_CLOSE（15 Gate 全 PASS + Anti-Hollow 全链追踪），证据见 plan Closure 段）— 依赖：W12-design
- W15-impl. 邮件验证码 + 可信设备实现（复用既有 `nop-integration-api` `IEmailSender`（腾讯实现已在）+ `TencentEmailSender`；可信设备/记住此设备：设备指纹 + 会话策略）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-2212-2-mfa-email-code-trusted-device-w15.md`（2026-08-18 执行收口：Phase 1 email 全链——EmailCodeStore 三实现（接口/Config/Local 在 core + Db/Redis/@DataBean Entry 在 nop-auth-service + `nop_auth_email_code` model-first + 三方言 DDL）+ W8 装配复刻（collect 第三组 map 裁定 + `nopActiveEmailCodeStore` 工厂 bean）+ `MFA_TYPE_EMAIL` 全链接线（白名单 #2/#3/#5/#6/#9/#10 + dict 第四条目 + factorLevel 常量落位）+ 发送链路（`IEmailSender` @Nullable fail-closed + `{code}` 模板配置化 + 收件目标服务端解析）+ email-code 六项配置组（enabled 缺省 false 三发码入口统一前置）+ email+IP 双维度限流 + 登记通道 email 解锁（phone 优先缺失回退 + 双通道 `channel` 参数 + 通道隔离 proof-email key + 邮箱脱敏形态定稿）；Phase 2 可信设备——`NopAuthMfaTrustedDevice`（(userId,deviceHash) 复合唯一免冗余索引 + 物理删除无 delFlag/version）+ `MfaTrustedDeviceManager` 共享组件（指纹（ByteHelper.toHex 为 \xNN 格式执行期改 StringHelper.bytesToHex）/豁免（lastUsedAt 不续 expireAt 固定窗口）/登记（同 hash 复活刷新 + 满员 false + 并发唯一约束归一 update）/撤销 + 审计五事件）+ `checkMfaRequired` headers 增参（loginAsync 真实值/信道路径 null 结构性跳过）+ `policy.allowTrustedDevice` 复合结果首个消费点 + 登记 headers 穿线 `verifySecondFactorAndComplete`（禁放 completeMfaLogin——恢复码结构性排除）+ `MfaVerifyRequest.rememberDevice`/`LoginResult.trustedDeviceRegistered`（attr 回填显式 true/false）+ 撤销矩阵四触发 + list/removeTrustedDevices 管理 API + **OAuth 副本"不加豁免分支"裁定 + 专项回归断言**（W13 同步不变式履行）；Phase 3 文档同步（owner docs 邮件码 + 可信设备章节 + 设计 §5.3.7/§6.6 回写）。测试 51 新用例（store 家族 22 + email E2E 11 + proof email E2E 7 + 指纹单元 5 + 可信设备 E2E 11——收件目标/模板替换/限流三层/fail-closed/固定窗口逐字节断言/撤销矩阵/OAuth 回归/零回归）；全模块 355 tests 0 failures（既有断言零修改）；独立 closure audit 证据见 plan Closure 段）— 依赖：W12-design
- A2-audit. MFA 二期安全审计（因子强度/防重放/恢复通道/策略一致性/操作级钩子全路径覆盖）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-18-0904-1-mfa-phase2-security-audit-a2.md`（2026-08-18 EXECUTE 轮三 Phase 全落地：Phase 1 审计章程 + 攻击面 live 锚点全清单（`ai-dev/archived/audits/2026-08/2026-08/2026-08-18-1244-deep-audit-nop-auth/audit-charter.md`）；Phase 2 七维度 fresh 子 agent 对抗审计（D1-D7 各出 detail 报告——findings 39 条（P0×0/P1×2/P2×7/P3×30），对抗用例结论显式无静默跳过）；**P1×2 修复**——D2-F1 Redis 码 store VALID 裁决改以 removeIfMatch CAS 胜出为前提（败者 EXPIRED，跨实现契约统一）+ D3-F1 webauthn credential 三失效边界（unbindMfa/resetUserMfa/恢复码使用）bulk 物理 DELETE（被窃钥匙不随重绑复活；removeWebauthnCredential 同步物理删除释放 credentialId 唯一键），修复后独立 fresh 子 agent 复核 PASS（`fix-verification.md`）；Phase 3 裁决表零悬挂（`adjudication.md`——fixed×4/successor×2/deferred+watch 带 Why-Not-Blocking）+ 3 项路由 deferred 终局裁定（①remove 应标注→successor-B 落地/rename 不标注；②两副本当前同步+D4-4 新登记 watch；③联系方式 CRUD 敏感化并入 successor-A）+ owner docs/设计 §十 回写；一期契约回归锚点全 PASS（矩阵六行+三附加项）；nop-auth 360/0（+5 审计测试）+ nop-credential 209/0 + graphql-core 80/0；hollow scan 0 NEW；独立 closure audit 证据见 plan Closure 段）— 依赖：W12-impl, W13-impl, W14-impl, W15-impl
- A2-followup-1. MFA 敏感数据治理族（A2 裁决 successor-A）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-18-1924-1-mfa-sensitive-data-governance-a2-followup-1.md`（2026-08-19 执行收口：三 Phase 全落地——Phase 1 通用 CRUD 写路径收口（八表统一基类 `MfaSensitiveTableBizModel` 显式拒绝继承 mutation 面（`ERR_AUTH_MFA_CRUD_DISABLED`）+ 同族边界裁定：三张瞬态码表纳入 + TrustedDevice 管理端 delete carve-out（requireAdmin + manager 物理删除 + revoke 审计）+ 八表管理页收敛只读 + 容器级 E2E `TestMfaCrudLockdownE2E`）；Phase 2 验证语义加固（D1-1 TOTP 绑定/解绑失败计数——setting 行持久化列 TOTP_FAIL_COUNT/TOTP_FAIL_AT + REQUIRES_NEW 独立事务先行落库（防 @BizMutation 回滚吞计数）+ pending 作废 bindToken/enabled 冷却窗口双语义 + 成功清零 + SMS 边界钉定；D3-F2 恢复码 used 条件写（affected-row 并发双花恰一次，4 线程真实并发测试）；D1-3 proof 三事件面补全（verify fail + 发送侧 send-fail））；Phase 3 敏感面收敛（D1-7 结构性排除——ORM not-pub + xmeta 兜底，GraphQL schema 无 phone field；W12 路由项 3 联系方式拦截——preparer 双钩子 + 脏属性判定，非 admin（含本人行）显式拒绝/admin 放行留痕审计/无登录态放行，受限 enrollment 链双门断链）。三方言 DDL `_add_mfa_totp_lockout_nop-auth.sql`；新测试 16 用例（TestMfaCrudLockdownE2E 4 + TestMfaVerificationHardeningE2E 5 + TestRecoveryCodeConditionalWrite 3 + TestMfaSensitiveSurfaceE2E 4）；回归：nop-auth-service 379/0（363 基线 + 16）+ sso 5/0 + nop-credential-service 215/0 + mission 门 `:nop-auth,:nop-ai-gateway,:nop-nosql -am -T 1C` 全绿（含 web 页面 delta 测试）；hollow scan 0 NEW（单条 high 为 nop-auth-sso pre-existing，HEAD stash 对照证实）；owner docs（nop-auth.md 治理章节）+ 设计 §10.1 successor-A 裁定节（A-G 七项）回写；独立 closure audit 证据见 plan Closure 段）。原始范围：D5-F1（4 MFA 表裸 CrudBizModel 通用 mutation 通道收紧，含同族瞬态码表边界裁定）/ D6-1（TrustedDevice 豁免行伪造面）/ D3-F3（恢复码 CRUD 植入）/ D1-7（setting.phone 通用面脱敏——裁定结构性排除 not-pub）/ D1-1（TOTP confirm/unbind 无尝试上限）/ D3-F2（恢复码 used 并发双花条件写）/ D1-3（verifyChannelProof 失败审计）/ W12 路由项 3（联系方式修改通用 CRUD 敏感化）。不阻塞 A3-audit（P2/P3 治理项）。— 来源：`ai-dev/archived/audits/2026-08/2026-08/2026-08-18-1244-deep-audit-nop-auth/adjudication.md`
- A2-followup-2. 操作级 MFA 补全 + webauthn 管理面裁定落地（A2 裁决 successor-B）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-18-1924-2-operation-mfa-completion-webauthn-admin-a2-followup-2.md`（2026-08-19 执行收口：四 Phase 全落地——Phase 1 D2-F2（`mfaVerifyAsync` peek 后 scene/verifiedAt 纪律：仅接受 `scene ∈ {login,null}` 且未转票，不符抛 `CHALLENGE_EXPIRED` 不消费——关闭他场景 challenge token 免第一因子签发会话的挪用面；钉定测试改写为拒绝断言 + 拒绝矩阵（webauthn-register/unbind/channel-proof/webauthn-add + 已转票 token）+ scene=login/null 一期兼容正例；设计 §3.5 再裁定回写（红线创建侧/验证侧区分 + 翻案证据 + 原论证缺陷记录））；Phase 2 路由项 1 + D5-F3（`removeWebauthnCredential` 加 `@MfaRequired`（容器正例 5→6）+ `renameWebauthnCredential` 负例钉定 + 标注行为面测试；`ReflectionBizModelBuilder` @BizAction/@BizLoader 路径构建期 fail-fast（两错误码，构建期约束两组合扩至四组合）+ TestMfaRequiredMetadata +2 断言 + 全仓 grep 无既有误标）；Phase 3 add-key-while-enabled 正门（`MfaChallenge.SCENE_WEBAUTHN_ADD` + `webauthnBeginAddKey`（不标注，双 challenge 行：持有证明/注册，独立 cryptoChallenge）+ `confirmWebauthnAddKey`（@MfaRequired 四参 ceremony：绑定复核 + setting 复核 + attestation（重复拒绝）+ 持有证明 → 落库 enabled → 双 consume + 审计双事件；setting/恢复码/可信设备零副作用；**步骤序执行期定稿：读路径前置持有证明**——signCount 条件 UPDATE 推进乐观锁版本，同会话后置装载 entity-version-changed，E2E 首跑暴露的生产级缺陷）；`TestWebAuthnAddKeyE2E` 新文件 6 用例（全链+零副作用逐项/登录双向回归/负例矩阵×4/守卫×3/attestation+重复/last-credential）+ 容器断言（confirm 正例/begin 负例）+ 受限白名单不入钉定）；Phase 4 全量回归 + 收口。回归：nop-auth-service 389/0（382 + 7）+ sso 5/0 + nop-credential-service 215/0 + graphql-core 全绿 + mission 门 `:nop-auth,:nop-ai-gateway,:nop-nosql -am -T 1C` 全绿（首跑 1 例 TestNopAuthUserBizModel.testJsonRpc `-T 1C` 并行 displayName 竞态 flake——隔离 9/9 复跑全绿；另两例排除项为文档化 pre-existing：rocksdb 基准/`TestFeatureConditionEvaluator`（本 worktree clean HEAD 即失败，实证登记））；hollow scan 0 NEW（单条 high 为 nop-auth-sso pre-existing，本 plan 提交未触碰该模块——git log 证据）；owner docs（nop-auth.md 登录流程 scene 纪律/标注清单六动作/WebAuthn ceremony 第 4 条/管理动作表/受限白名单）+ 设计 §10.2 successor-B 裁定节（A 路由项 1/B D5-F3 四组合/C add-key ceremony 三裁定+步骤序）回写；独立 closure audit 证据见 plan Closure 段）。原始范围：路由项 1 落地 / D2-F2 / add-key-while-enabled 端点（双 challenge 行 ceremony，替代已关闭的"解绑保留行累积"路径）/ D5-F3。不阻塞 A3-audit。— 来源：`ai-dev/archived/audits/2026-08/2026-08/2026-08-18-1244-deep-audit-nop-auth/adjudication.md`

### 迁移二期组（credentialId 深化）

- W16-design. nop-integration / nop-metadata credentialId 深度迁移设计（渠道密钥 / 数据源密码接入凭证库，参照 W7-successor 先例链）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-0447-3-integration-metadata-credential-migration-design.md`（2026-08-17 执行收口：设计文档落 `ai-dev/design/nop-credential/03-integration-metadata-migration-design.md` 八节——引用点基线（integration 7 家族含值供给面 + metadata 14 读点/9 文件全量 live 锚点，行号较起草时漂移已修正）/integration 模型（配置声明 credentialId + 发送期惰性解析，`nop-integration-api` 共享解析支持 + api 边，拒绝 DB 实体/魔法前缀/独立 resolver SPI；解析时序三分层）/metadata 模型（JSON 内 credentialId 键 + buildDataSource 单点解析，**无 ORM/DDL**，14 消费点零改动；`bindCredential`/`unbindCredential` 管理动作对——live xmeta 四禁下唯一受控入口）/横切契约（`credentialId > 静态值` + 强 fail-closed 不静默回退、引用计数 consumerRef 规范、system 级归属 + RBAC 零新增、拒绝全局明文降级开关含同库可用性论证、迁移幂等反查 + per-row 事务同事务清明文）/8 凭证类型 schema（含字段必填性）/out-of-scope 11 项/W16-impl 映射（批次收口硬约束：扩展批次不交付必须登记 roadmap 新工作项）。四主题小节各经独立 fresh subagent 对抗 review（全 PASS 0 Blocker，5 Major + ~14 Minor 回修后复审 9 组全 RESOLVED；NopIoC XML bean @Inject 注入假设经 autowireProps 源码核实成立）；独立 closure audit CAN CLOSE（证据见 plan Closure 段）。纯设计 plan，无代码变更）— 依赖：W2, W7, W7-successor done
- W16-impl. nop-integration / nop-metadata 深度迁移实现：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-17-2212-3-credential-integration-metadata-migration-w16.md`（2026-08-18 EXECUTE 轮三 Phase 全落地（首批：共享解析支持 `CredentialResolutionSupport`（integration-api，五错误码）+ SPI 增量（`CredentialData.typeName` + `ICredentialMigrationSupport`/`CredentialLookup`，实现 bean 落 service）+ SMS×2 发送器接线（credentialId 属性/发送期惰性解析双构造点/@PostConstruct 幂等登记 catch-all WARN）+ metadata 单点解析（`mergeCredentialConfig` + testConnect 白名单结构化映射，14 消费点零改动 git diff 证据）+ bindCredential/unbindCredential/批量迁移（per-row REQUIRES_NEW 幂等反查主源 consumerRef + 软删命中失败清单 + 长名截断哈希）+ delete/deleteByQuery 双覆写 unregister + 三类型实例（tencent-sms/yunpian-sms/jdbc-datasource）+ runbook 落 nop-credential.md 深度迁移章节；新增 73 测试用例（44 integration/credential + 29 metadata），metadata 全量 1077 绿 + credential 209 绿 + nop-auth MFA 家族回归绿；owner docs（nop-credential.md 深度迁移章节 + nop-metadata.md 数据源凭证节）+ 设计 03 号文 impl 裁定回写（§4.1 结论 8 registerUsage 行为更正/§4.3 契约 2 实现通道/§5.1.5 admin 与审计落定/§6.4 反查主源更正/§八 不触碰清单修正 + 落地裁定节）完成，独立 closure audit 证据见 plan Closure 段。执行期定稿与偏离见 plan 各 Phase 标注）— 依赖：W16-design
- W16-impl-ext. 深度迁移扩展批次（Email×2/Feishu/OSS/SFTP 发送器 credentialId 接线 + feishu/oss credentialId 配置键 + 对应凭证类型实例）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-18-0904-2-credential-integration-migration-ext-w16-impl-ext.md`（2026-08-18 EXECUTE 轮四 Phase 全落地：五家族接线按设计 §4.1 结论 6 分层时序（Email×2/SFTP 逐次消费期（JavaEmailSender 解析置于 withTransport 吞异常 try 之前穿透、SftpClient 解析先于 ERR_SFTP_CONNECT_FAIL 包装点码独立）、Feishu start 期解析副本（登记载体裁定 = start 期——结论 8 家族偏差回写）、OSS 构造期（@ConfigField(name="credentialId") 钉住 camelCase 键名——config-prefix 缺省归一 kebab，实测结论回写结论 1））+ 五类型实例（§4.3 八类型全量，typeList 可见 + schema 断言）+ 五枚 consumerRef token（幂等登记 catch-all WARN）+ fail-closed 矩阵负例全家族齐备 + smtp-email 跨字段约束解析侧兜底 + Email MFA 发码链 E2E（TestJavaEmailSenderMfaE2E 3 用例于真实 bindMfa/sendMfaCode 链）+ §七#1/#6/#7 裁定收口（维持 optimization candidate（watch 锚点测试）/再延 out-of-scope（A1 #5 先例）/维持 watch-only + 前提变化登记）+ owner docs（nop-credential.md 深度迁移章节扩展 + source-anchors CRED-007）+ 设计 03 号文 W16-impl-ext 落地裁定节 + 结论 1/8 内联注记；76 新测试用例；七模块门 BUILD SUCCESS（email-tencent 11/email-java 16/feishu 44/oss 15/sftp 12/credential-service 215/auth-service 363）+ nop-integration 11 子模块全绿 + mission 门全绿；独立 closure audit 13 区域全 PASS 0 Blocker/0 Major，证据见 plan Closure 段。DRAFT 轮两轮对抗 review 共识在案）— 依赖：W16-impl + W15-impl done（email 消费链成立后验证面完整）。〔W16-impl plan 批次裁定的配套登记（设计 §八 硬约束：不得静默丢失；A3 收口审计以其登记为前提——A3 依赖其登记而非其完成）〕
- A3-audit. 二期收口全量验证 + 独立 closure audit（全量 build/test + 零明文回归断言 + 一期功能零回归）：`done` — plan: `ai-dev/archived/plans/2026-08/2026-08-19-0515-1-phase2-closure-full-verification-a3-audit.md`（2026-08-19 执行收口：审计目录 `ai-dev/archived/audits/2026-08/2026-08/2026-08-19-0621-phase2-closure-a3`（charter + V2/V3 子 agent 报告 + V4 一致性记录 + summary）。主门全仓 `clean install -T 1C` 失败于 2 例 nop-stream-runtime 负载 flake（clean HEAD 隔离复跑 10/10+1/1 全绿，非二期模块族、非代码缺陷，分诊在案）；等价证据链成立——全仓 `clean install -DskipTests -T 1C` BUILD SUCCESS + 受影响族 32 reactor 项目逐模块 test 全绿（auth-service 389/0 + credential 215/40/2 + metadata 1077 + graphql-core 82 + integration 十子模块 + ai 族 + nosql 族，计数与基线全面一致）+ mission 门 `:nop-auth,:nop-ai-gateway,:nop-nosql -am -T 1C` 全绿。V2 零明文复核 fresh 子 agent ALL-PASS 9/9 锚点（A1/A2 D1 最终态成立 + phase-2 新增面无违规）；V3 一期零回归 fresh 子 agent ALL-PASS 11/11 矩阵行（凭证五行 + MFA 六行 + SPI 零漂移 + @sec: 零耦合 + 断言零修改抽查零违例）；V4 deferred/watch 零悬挂（successor 全落地 + A1/A2 P1 修复 live 在位 + D4-4 两副本同构 A3 复核成立）；V5 派生判定前置满足。no-fix-required（零 confirmed defect；F-1 P3 测试锚点描述漂移 + F-2 环境观测均非阻断，登记候选池）；二期候选池 2 项（summary successor-candidates）。独立 closure audit 证据见 plan Closure 段）— 依赖：全部二期 impl + A1/A2 done；W16-impl-ext 的 roadmap 登记为 A3 收口前提（非其完成）（已满足）
- ★ **Milestone: 安全能力二期落地**（W9-W16 全部 done + A1/A2/A3 通过）：`done`（2026-08-19，A3-audit closure audit 通过后 W9-W16 + A1-A3 全部 done，派生状态自动满足——派生核对表见审计 charter §五 / summary §V5）— 派生：W9-W16 + A1-A3

## Status values

| Status | Meaning |
| --- | --- |
| `todo` | 未开始，无计划 |
| `planned` | 有计划，通过独立 draft review |
| `done` | 完成，通过独立 closure audit |

> Milestone 状态是派生的：一期 = W1-W8 + W7-successor 全部 done 时自动 done；二期 = W9-W16 + A1-A3 全部 done 时自动 done。

## Framework / platform reuse

| Capability | Provider | Notes |
| --- | --- | --- |
| 对称加密原语 | `nop-commons` `AESTextCipher`（v1: 版本化密文） | 凭证密文 `cv1:{keyId}:{v1密文}` 包装复用，不重复造轮子 |
| 配置值加密 | `nop-config` `@sec:`（DefaultConfigValueEnhancer） | 配置文件静态密钥继续用 `@sec:`，凭证库只服务 DB 行级数据 |
| Redis 基础设施 | `nop-nosql`（INosqlKeyValueOperations/NosqlCache/INosqlRateLimiter/INosqlCounter） | MfaChallengeStore/SmsCodeStore 的 Redis 后端复用；原子计数用 INosqlCounter（设计 §3.3 裁决方案 A 默认） |
| 类型注册机制 | register-model.xml + xdsl-loader + `*.credential-type.xml` 实例文件 | 参照 `nop-ai-toolkit` 的 `ai-tool.register-model.xml` 惯例 |
| 短信发送 | `nop-integration-api` `ISmsSender`（腾讯/云片已有实现） | 短信验证码发送通道 |
| 邮件发送 | `nop-integration-api` `IEmailSender`（腾讯实现已有，`TencentEmailSender`） | 二期邮件验证码通道（无需新抽象） |
| OAuth 客户端 | `nop-auth-sso` `OAuthLoginServiceImpl`（授权码换取/Token 解析已实现，**入站 SSO 登录服务**） | 二期 OAuth 流程引擎为**出站**客户端，仅协议级参照（表单构造/Token 响应解析形态/grant 语义），不组件级复用（见 `02-phase2-design.md` §三） |
| 密码哈希 | `IPasswordEncoder`（BCrypt 加盐） | MFA 恢复码哈希存储 |
| 错误码/审计 | `NopAuthErrors` + `NopAuthOpLog` 机制 | MFA 登录/挑战审计 |
| BizModel/GraphQL | `CrudBizModel` + xmeta（`published=false` 明文边界） | 管理 API 与明文不暴露 |

## Current baseline

**Already shipped:**
- `nop-auth` 登录体系：用户名/邮箱/手机+密码（loginType 1/2/3）、SSO(4)、信道登录（20-23，飞书/钉钉/企微/Webhook）、图形验证码（`IVerifyCodeGenerator`）、失败计数、会话/token 签发（`LoginServiceImpl.loginAsync` + `createSessionForUserAsync`）
- `ISmsSender` 短信通道（腾讯/云片）
- `nop-nosql` Redis 基础设施（NosqlCache/INosqlCounter/INosqlRateLimiter）
- `AESTextCipher`（v1: 密文）+ `@sec:` 配置加密

**Main gaps (blocking this roadmap):**
- 无加密凭证库：`NopAiModel.apiKey` 明文列、nop-integration 密钥明文 `@cfg:` 注入、nop-metadata 数据源密码无加密存储
- 无短信验证码登录（无 loginType=5、无 SMS 验证码存储）
- 无 MFA（TOTP、恢复码、challenge 两阶段流程均不存在）
- `login-type.dict.yaml` 与 `AuthApiConstants` 不一致（SSO 4/10、缺 2/3）

## Stages

| # | Stage | Owner plan | Deps | Critical path | Reuse |
| --- | --- | --- | --- | --- | --- |
| 1 | nop-credential 模块骨架 + 密码学层 | plan W1 | — | **Yes** | AESTextCipher |
| 2 | nop-credential 类型注册 + 数据模型 + 消费 SPI | plan W2 | W1 | **Yes** | register-model 惯例 |
| 3 | nop-credential 管理 API + 明文边界 + Web | plan W3 | W2 | Yes | CrudBizModel/xmeta |
| 4 | MFA 数据模型 + TOTP + 存储组件 | plan W4 | — | **Yes**（可与 W1-W3 并行但顺序执行） | nop-nosql/BCrypt |
| 5 | MFA 登录流程两阶段改造 + 短信登录 | plan W5 | W4 | **Yes** | ISmsSender/IUserContextCache |
| 6 | MFA 用户自助/管理员 API + 扫码适配 | plan W6 | W5 | Yes | BizModel/ISessionBootstrap |
| 7 | 存量迁移 + docs-for-ai 同步 | plan W7 | W2 + W5 | No | — |
| ★ | 安全能力一期落地（milestone） | — | W1-W8 + W7-successor done | — | — |
| 8 | 凭证库二期设计（OAuth/KMS/归属统一+RBAC 四主题设计文档） | W9-design | W1-W3 done | — | nop-auth-sso 协议级参照 + RBAC 能力盘点 |
| 9 | OAuth 流程引擎实现 | W9-impl | W9-design | — | nop-auth-sso（仅协议级参照） |
| 10 | 外部 KMS/HSM 集成实现 | W10-impl | W9-design | — | — |
| 11 | 凭证归属统一 + RBAC 授权实现 | W11-impl | W9-design | — | nop-auth RBAC 先例 |
| 12 | 凭证库二期安全审计 | A1-audit | W9-11 impl done | — | — |
| 13 | MFA 二期设计（操作级/角色策略/因子扩展/可信设备四主题设计文档） | W12-design | W4-W8 done | — | — |
| 14 | 操作级 MFA 实现 | W12-impl | W12-design | — | — |
| 15 | 角色级 MFA 强制策略引擎实现 | W13-impl | W12-design | — | — |
| 16 | WebAuthn/FIDO2 实现 | W14-impl | W12-design | — | — |
| 17 | 邮件验证码 + 可信设备实现 | W15-impl | W12-design | — | IEmailSender 既有实现 |
| 18 | MFA 二期安全审计 | A2-audit | W12-15 impl done | — | — |
| 19 | 深度迁移设计（nop-integration/nop-metadata） | W16-design | W2/W7/W7-successor | — | W7-successor 先例链 |
| 20 | 深度迁移实现 | W16-impl | W16-design | — | — |
| 21 | 二期收口全量验证 + 独立 closure audit | A3-audit | 二期全 done | — | — |
| ★★ | 安全能力二期落地（milestone） | — | W9-W16 + A1-A3 | — | — |

## Stage details

### 1. nop-credential 模块骨架 + 密码学层

> Status: see Work Items above

**Goal:** 创建 `nop-credential` 独立可复用模块骨架（api/dao/meta/service/web + model/orm.xml），实现凭证密文格式与多密钥管理。

**Deliverables:**
- 模块 pom（参照 nop-retry/nop-file 惯例）+ 根 pom `<modules>` 注册
- `cv1:{keyId}:{v1密文}` 密文格式：`CredentialCipher`（解析 keyId 委托 `AESTextCipher` 解内层 v1 密文）+ `ICredentialKeyProvider`（active key + 多 key 并存）
- 主密钥来源：环境变量/独立配置文件（`NOP_CREDENTIAL_MASTER_KEYS` 或 `credential-keys.yaml`，格式 `keyId:passphrase`，keyId 限 `[A-Za-z0-9_-]`）
- `nop-credential-api` 骨架（零业务依赖：仅 nop-api-core/nop-commons）

**Out of scope:** 凭证类型注册、ORM 实体、BizModel（W2/W3）；归属统一/RBAC/OAuth/KMS（二期）

**Module / area:** `nop-credential/`（新建）、`nop-commons`（复用不修改）

### 2. nop-credential 类型注册 + 数据模型 + 消费 SPI

> Status: see Work Items above

**Goal:** 凭证类型声明式注册 + `NopCredential`/`NopCredentialUsage` 实体 + 消费 SPI。

**Deliverables:**
- `credential-type.xdef` 元模型 + register-model.xml（xdsl-loader fileType="credential-type.xml"）+ 示例类型实例文件（`_vfs/nop/credential/types/`）
- ORM 实体：`NopCredential`（data 加密列、status/deleted/usageScope/lastUsedAt/expireAt/testResult 等）+ `NopCredentialUsage`（credentialId + consumerRef 唯一约束）；model-first（`nop-credential/model/nop-credential.orm.xml` 源 → codegen → DDL 迁移，**禁止手编 `_gen/` 与 `_` 前缀文件**）
- `ICredentialProvider` SPI（接口在 api，实现+唯一解密点在 service）：getCredential/getCredentialData/testCredential/mask/registerUsage/unregisterUsage
- 软删除语义（fail-closed）+ 引用计数（registerUsage/unregisterUsage）
- xmeta：`data` 列 `published="false"`（明文边界结构性强制）

**Out of scope:** BizModel/GraphQL API、Web 页面（W3）

**Module / area:** `nop-credential/`（api/dao/meta + model/orm.xml）

### 3. nop-credential 管理 API + 明文边界 + Web 动态表单

> Status: see Work Items above

**Goal:** 管理 CRUD（GraphQL/REST）+ 动态表单页面，明文不跨出服务进程。

**Deliverables:**
- `NopCredentialBizModel`：save/delete/get/findPage/maskList/typeList/test/reencryptAll（data 恒脱敏，findPage 强制置空）
- 明文边界验证：REST/GraphQL 层无法取得明文（xmeta published=false + BizModel 层置空 + maskList 输出）
- Web 管理页（`nop-credential-web`）：AMIS 动态表单（typeList() 返回字段 schema → 前端动态渲染；字段 type 枚举 string/password/number/select/boolean/textarea，password 打码回显）
- `reencryptAll` 批量重加密（断点续跑，仅 admin）
- 测试：加密存储 round-trip、明文边界（GraphQL 不透明文）、引用计数删除拦截、动态表单 schema

**Out of scope:** RBAC 授权/归属统一（二期；租户隔离明确不做——租户为平台全局能力）

**Module / area:** `nop-credential/`（service/web）

### 4. MFA 数据模型 + TOTP 验证器 + 存储组件

> Status: see Work Items above

**Goal:** MFA 领域基础：数据模型 + RFC 6238 TOTP + challenge/短信码存储（Local + Redis 双实现）。

**Deliverables:**
- ORM 实体：`NopAuthMfaSetting`（userId PK/mfaType/secret 加密/status pending|enabled|disabled/bindToken/phone/lastVerifiedWindow/lastVerifiedAt）+ `NopAuthMfaRecoveryCode`（codeHash BCrypt 加盐/used/usedAt/expireAt）；`nop-auth/model/nop-auth.orm.xml` 源编辑 → codegen → DDL 迁移
- `TOTPAuthenticator`（RFC 6238：HMAC-SHA1/6 位/30s/±1 窗口；provisioning URI 生成；防重放基于 lastVerifiedWindow——通过时更新、拒绝时不更新）
- `MfaChallengeStore`（create/peek/incrFailCount/consume；peek 不刷新 TTL；Local 实现 + Redis 实现复用 nop-nosql；**原子计数裁决：默认复用 `INosqlCounter`（方案 A），若实施期裁定不可接受再扩展 `INosqlKeyValueOperations.incrementAsync`（方案 B，plan-first + 两个实现类同步）**——见设计 §3.3）
- `SmsCodeStore`（send/verify/consume；verify=校验+成功原子消费+失败内部计数；key=`login:{phone}`/`mfa:{userId}` 隔离；Redis 写走 putExAsync、读用不刷新 TTL 的 get——见设计 §3.3 写路径约束）
- 测试：TOTP 算法（RFC 向量/窗口偏差/防重放）、challenge 生命周期（peek/consume/超限作废）、SmsCodeStore 三态

**Out of scope:** 登录流程改造（W5）；绑定/解绑 API（W6）

**Module / area:** `nop-auth`（dao/model + nop-biz-auth-core）+ `nop-nosql`（复用）

### 5. MFA 登录流程两阶段改造 + 短信验证码登录

> Status: see Work Items above

**Goal:** 登录两阶段化（第一因子→challenge→第二因子）+ loginType=5 短信登录 + dict 修复。

**Deliverables:**
- `LoginServiceImpl.loginAsync` 改造：凭证校验 → `mfaConfig.enabled` 开关 → MFA 设置检查（status==enabled 口径）→ 因子等同分支（PHONE_SMS + mfaType==SMS 不重复验证）→ `MfaChallengeStore.create` → 抛 `ERR_AUTH_MFA_REQUIRED`（errorParams 携带 challengeToken/mfaType/loginType）
- `createSessionForUserAsync` 改造：SSO/信道同样拦截（loginType 参数化，审计不失真）
- `mfaVerify`：peek → setting 复核（null/!enabled 作废 challenge）→ recovery 分支（BCrypt 比对/used 统一 MFA_FAIL/成功后 consume + status=disabled 强制重绑）→ TOTP/SMS 分支（成功后 consume）→ 失败 incrFailCount 超限作废
- `completeLogin` 公共方法抽取（三处复用：loginAsync/createSessionForUserAsync/mfaVerify；含 autoLogout + runWithTenant；mfaVerify 成功路径 = buildUserContext → saveSession → 按 loginType 签发 accessToken 或 accessCode）
- `loginType=5`（`LOGIN_TYPE_PHONE_SMS`）：`sendSmsCode`/`sendMfaCode`/`mfaVerify` 接口（LoginApiBizModel，publicAccess）；短信发送限流（60s 间隔/日上限/IP 上限/防枚举统一响应）
- `login-type.dict.yaml` 修复：补 2/3/5 条目、SSO 统一为 4（以 `AuthApiConstants` 为准）；存量 loginType=10 迁移核对
- 配置项（`nop.auth.mfa.*`/`nop.auth.sms-code.*`）+ 错误码（`NopAuthErrors` 新增 MFA/SMS 系列）
- 测试：两阶段登录 E2E（密码→MFA→token）、短信登录 E2E、恢复码登录、失败计数分界、未启用 MFA 零回归

**Out of scope:** 绑定/解绑/恢复码管理 API（W6）；nop-ai-gateway 扫码适配（W6）

**Module / area:** `nop-auth`（service/biz + nop-biz-auth-api）

### 6. MFA 用户自助/管理员 API + nop-ai-gateway 扫码适配

> Status: see Work Items above

**Goal:** 用户自助绑定/解绑/恢复码 + 管理员重置 + 扫码登录 MFA 适配。

**Deliverables:**
- `NopAuthUserBizModel`：bindMfa（pending+bindToken）/confirmMfa（bindToken 定位+校验+enabled+生成恢复码）/unbindMfa（验证当前因子+作废恢复码）/generateRecoveryCodes（重置作废旧码）/getMfaStatus（不返回 secret）
- 管理员 `resetUserMfa`（NopAuthUserBizModel 或 NopAuthUserMaintenanceBizModel，admin 权限）
- `nop-ai-gateway` `ChannelLoginApiBizModel.loginByScan` 适配：捕获 `ERR_AUTH_MFA_REQUIRED` → `ScanLoginResult.mfaRequired`；扫码时序（手机输码 → mfaVerify → 返回 accessCode → PC 轮询 getLoginResultAsync）——**跨模块公共 API 变更，plan-first**
- 测试：绑定状态机 E2E（bindMfa→confirmMfa→登录拦截）、解绑/换绑原子性、恢复码重置、管理员重置、扫码 MFA 全链

**Out of scope:** WebAuthn/邮件验证码/操作级 MFA/可信设备（二期）

**Module / area:** `nop-auth`（service）+ `nop-ai-gateway`（跨模块）

### 7. 存量迁移 + docs-for-ai 同步

> Status: see Work Items above

**Goal:** 存量明文密钥迁移路径落地 + 平台文档同步。

**Deliverables:**
- `NopAiModel` 增加可选 `credentialId` 字段（关联凭证库），apiKey 列保留兼容；迁移工具/脚本 + 迁移文档
- nop-integration 静态密钥改用 `@sec:` 加密的说明文档（立即可做项）
- `docs-for-ai/03-modules/nop-auth.md` 补充 MFA 章节；`docs-for-ai/02-core-guides/auth-and-permissions.md` 补充两阶段登录说明；新增 docs-for-ai/03-modules/nop-credential.md（W7 待产出）
- 设计文档收口（Open Questions 全部关闭）+ `ai-dev/design/README.md` 索引更新
- `docs-for-ai/04-reference/source-anchors.md` 更新（若锚点变化）

**Out of scope:** nop-integration/nop-metadata 深度迁移（credentialId 引用，二期）

**Module / area:** `nop-ai`（model/dao）、`docs-for-ai/`、`ai-dev/`

### 8. 凭证库二期设计（W9-design）

> Status: see Work Items above

**Goal:** 一份设计文档收敛四个二期主题（OAuth 流程引擎 / 外部 KMS / 凭证归属统一（系统级+用户级）/ RBAC 细粒度授权），裁定各主题的实现边界与复用路径，供 W9-impl/W10-impl/W11-impl 执行。**分节产出：每主题独立小节 + 独立 review 门槛；预估超单 plan 规模时先行拆分裁定（plan-first）。**

**Deliverables:**
- `ai-dev/design/nop-credential/02-phase2-design.md`：OAuth 流程引擎（授权码换取/刷新闭环/自动续期；出站 OAuth 客户端——`OAuthLoginServiceImpl` 为入站 SSO 服务，仅协议级参照，见设计 §三；Token 加密存储语义不变）；外部 KMS/HSM 集成 SPI（`ICredentialKeyProvider` 扩展：Vault/云 KMS 主密钥来源，本地实现保留为默认，轮换/fail-closed 语义）；凭证归属统一（系统级 + 用户级：归属维度字段设计（`scope=system|user` + `ownerId`）、`ICredentialProvider` 用户上下文与消费侧归属校验、BizModel 按归属过滤 CRUD、`usageScope` 语义定稿（**裁定：废弃**——live 列无默认值、全仓库无取值消费，"一期占位（`instance`）"措辞与 live 不符；归属语义由新字段 scope/ownerId 承载）、同一密钥管理服务被多个外部系统共用的归属语义；**不做租户隔离**——租户为平台全局能力）；RBAC 细粒度授权（凭证级授权模型"谁可以用哪个凭证"、消费侧校验点、与归属模型的组合规则、与 nop-auth RBAC 复用边界）
- 各主题 out-of-scope / deferred 裁定 + 与一期密文格式 `cv1:` 的兼容性确认

**Module / area:** `ai-dev/design/nop-credential/`

### 9-11. 凭证库二期实现（W9-impl / W10-impl / W11-impl）

> Status: see Work Items above

**Goal:** 按 W9-design 落地三个主题的实现，每个 impl 工作项 = 一个 execution plan。

**Deliverables:**
- W9-impl：OAuth 流程引擎（凭证类型声明 OAuth 认证方式 → 授权码换取 → 刷新闭环 → Token 自动续期入库）
- W10-impl：外部 KMS/HSM 集成（新 `ICredentialKeyProvider` 实现类 + 配置切换 + KMS 故障 fail-closed 测试）
- W11-impl：凭证归属统一 + RBAC 细粒度授权（NopCredential 归属字段 ORM 变更（scope/ownerId）+ BizModel 按归属过滤 CRUD + `ICredentialProvider` 消费侧归属/授权校验 + 归属隔离测试；若执行时预估超出单 plan 规模（5-15 文件/200-500 行/1-4 phases），先行拆分裁定（plan-first），不硬撑单文件）

**Module / area:** `nop-credential/`（api/service）

### 12. 凭证库二期安全审计（A1-audit）

> Status: see Work Items above

**Goal:** 独立审计三个实现的安全属性与一期契约回归。

**Deliverables:** 明文边界回归、密钥轮换/多 key 并存、KMS 故障路径 fail-closed、授权绕过对抗探查、密文格式兼容性；finding 裁决表零悬挂。

### 13. MFA 二期设计（W12-design）

> Status: see Work Items above

**Goal:** 一份设计文档收敛四个二期主题（操作级 MFA / 角色级强制策略 / 因子扩展（WebAuthn + 邮件码 + 外部服务）/ 可信设备），供 W12-impl ~ W15-impl 执行。**分节产出：每主题独立小节 + 独立 review 门槛；预估超单 plan 规模时先行拆分裁定（plan-first）。**

**Deliverables:**
- `ai-dev/design/nop-auth/02-mfa-phase2-design.md`：操作级 MFA（请求级钩子、敏感操作清单、会话内二次验证与登录级链路复用）；角色级强制策略（策略模型：存储/继承/评估；与全局开关 + 用户级启用兼容）；因子扩展（MfaType 扩展/枚举化裁决（live 为 VARCHAR 列 + 字符串常量）、WebAuthn 挑战/断言、邮件码走既有 `IEmailSender`、外部服务 Authy/Duo 评估）；可信设备（设备指纹 + 会话策略、绑定入口）
- 各主题 out-of-scope / deferred 裁定 + 与 W4-W8 落地契约的兼容性确认

**Module / area:** `ai-dev/design/nop-auth/`

### 14-17. MFA 二期实现（W12-impl ~ W15-impl）

> Status: see Work Items above

**Goal:** 按 W12-design 落地四个主题，每个 impl 工作项 = 一个 execution plan。

**Deliverables:**
- W12-impl：操作级 MFA（请求级钩子接线 + 敏感操作清单 + E2E）
- W13-impl：角色级强制策略引擎（策略模型 + 评估 + 强制拦截 + 兼容测试）
- W14-impl：WebAuthn/FIDO2（挑战/断言验证 + 绑定/登录链路；外部服务评估结论并入或显式 deferred）
- W15-impl：邮件验证码（`IEmailSender` 接线 + 邮件码 store）+ 可信设备（指纹 + 会话策略）

**Module / area:** `nop-auth`（service/biz）+ `nop-integration-api`（复用）

### 18. MFA 二期安全审计（A2-audit）

> Status: see Work Items above

**Goal:** 独立审计四个实现的安全属性与一期契约回归。

**Deliverables:** 因子强度评估、防重放、恢复通道、策略一致性、操作级钩子全路径覆盖、登录级链路零回归；finding 裁决表零悬挂。

### 19-20. 深度迁移二期（W16-design / W16-impl）

> Status: see Work Items above

**Goal:** nop-integration 渠道密钥与 nop-metadata 数据源密码接入凭证库（一期只迁移了 `NopAiModel.apiKey`）。

**Deliverables:**
- W16-design：迁移方案（引用点枚举、优先级链、fail-closed、回滚路径；参照 W7-successor `IAiModelCredentialResolver` 先例链）
- W16-impl：两模块接线实现 + 迁移工具 + 文档同步

**Module / area:** `nop-integration/`、`nop-metadata/`、`nop-credential/`

### 21. 二期收口验证（A3-audit）

> Status: see Work Items above

**Goal:** 二期全量收口：全量 build/test、零明文回归断言、一期功能零回归、二期 milestone 派生判定；独立 fresh session closure audit。

## Dependency graph

```mermaid
graph TD
    W1["W1 模块骨架+密码学层"]
    W2["W2 类型注册+数据模型+SPI"]
    W3["W3 管理API+明文边界+Web"]
    W4["W4 MFA模型+TOTP+存储"]
    W5["W5 登录两阶段+短信登录"]
    W6["W6 用户/管理API+扫码适配"]
    W7["W7 迁移+文档同步"]
    W8["W8 存储DB实现+默认db"]
    W7S["W7-successor 运行时消费切换"]
    M["★ 安全能力一期落地"]
    W1 --> W2 --> W3
    W4 --> W5 --> W6
    W2 -.-> W7
    W5 -.-> W7
    W3 --> M
    W6 --> M
    W7 --> M
    W8 --> M
    W7S --> M

    D9["W9-design 凭证库二期设计"]
    I9["W9-impl OAuth 流程引擎"]
    I10["W10-impl 外部 KMS/HSM"]
    I11["W11-impl 归属统一+RBAC授权"]
    A1["A1 凭证库二期安全审计"]
    D12["W12-design MFA 二期设计"]
    I12["W12-impl 操作级 MFA"]
    I13["W13-impl 角色级策略引擎"]
    I14["W14-impl WebAuthn/FIDO2"]
    I15["W15-impl 邮件码+可信设备"]
    A2["A2 MFA 二期安全审计"]
    D16["W16-design 深度迁移设计"]
    I16["W16-impl 深度迁移"]
    A3["A3 二期收口验证"]
    M2["★★ 安全能力二期落地"]
    W1 --> D9
    W2 --> D9
    W3 --> D9
    D9 --> I9
    D9 --> I10
    D9 --> I11
    I9 --> A1
    I10 --> A1
    I11 --> A1
    W4 --> D12
    W5 --> D12
    W6 --> D12
    W8 --> D12
    D12 --> I12
    D12 --> I13
    D12 --> I14
    D12 --> I15
    I12 --> A2
    I13 --> A2
    I14 --> A2
    I15 --> A2
    W2 --> D16
    W7 --> D16
    W7S --> D16
    D16 --> I16
    A1 --> A3
    A2 --> A3
    I16 --> A3
    A3 --> M2
```

## Cross-cutting concerns

| Concern | Notes |
| --- | --- |
| 生成文件纪律 | 所有 ORM 变更走 `model/*.orm.xml` 源 → codegen → DDL 迁移；**禁止手编 `_gen/` 与 `_` 前缀文件**（AGENTS.md 硬停止规则） |
| Protected Area | `ISessionBootstrap`/`LoginApi`/`LoginResult`/`ScanLoginResult`/`INosqlKeyValueOperations` 均为跨模块公共 API，变更需 plan-first + migration plan |
| 明文边界 | 凭证明文与 TOTP secret 只存在于服务进程内；REST/GraphQL 结构性不可达（xmeta published=false + BizModel 层置空） |
| 兼容性 | 未启用 MFA 用户登录流程零感知；凭证库不破坏既有 `@sec:` 配置加密 |
| 验证命令 | W1 落地前 `nop-credential` 模块不存在，`-pl nop-credential` 会失败——W1 计划实施后需更新 mission commands 加入 `nop-credential`；test 范围 `nop-auth,nop-ai-gateway,nop-nosql -am` 覆盖 MFA 全链 |
| 设计引用 | 实施前完整读取两份设计文档（W1-W3 读 nop-credential、W4-W6 读 nop-auth）——设计含实施裁决点（Redis 原子计数方案 A/B、动态表单字段枚举等），以设计文档为准 |
| 二期跨模块公共 API / ORM | W9-impl（OAuth 引擎）/ W11-impl（NopCredential 归属字段 ORM 变更）/ W12-impl（请求级钩子）/ W13-impl（角色→因子策略新 ORM 实体）/ W14-impl（MfaType 扩展）/ W15-impl（可信设备指纹新实体/列）/ W16-impl（nop-integration/nop-metadata 接线）均可能触碰跨模块公共 API 或 ORM 模型（Protected Area），实施前 plan-first + migration note（同 W6 `ScanLoginResult` 先例） |
| 二期审计门禁 | A1/A2/A3 审计工作项走独立 fresh session；finding 裁决表零悬挂；P0/P1 不静默降级 |

## Rules

- 本文件是状态索引与粗分解，不是执行计划；每个 `planned` 条目由其 execution plan 所有
- 状态只在 Work Items 块更新；milestone 是派生的（一期 = W1-W8 + W7-successor 全 done；二期 = W9-W16 + A1-A3 全 done）
- 每个 W 的规模 = 一个 execution plan 可完成（5-15 文件、200-500 行、1-4 phases）
- AI 取第一个 `todo`，不跳序、不重新仲裁优先级；closure audit 未过不标 done
- 禁止在 stage details 中放 checkbox 或实现步骤
- 二期规则：design 工作项先行（产出设计文档 + review 通过后才标 done）；**默认取第一个 `todo` 顺序执行，组间交错仅在满足依赖下作为可选策略**；impl 按组内顺序执行；审计工作项（A1/A2/A3）在对应 impl 全部 done 后启动，closure audit 通过前对应里程碑不标记 done
