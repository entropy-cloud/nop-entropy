# API Workbench 设计骨架独立架构审查 round-1

> Date: 2026-12-21
> Reviewer: 独立子代理 review-design（不共享设计起草上下文）
> 对象: `ai-dev/design/api-workbench/README.md`（骨架 v1）
> 结论: **FAIL — 2 Blocker / 4 Major / 3 Minor**；修复后需复审（第 2 轮）

| 项 | 判定 | 证据 | 修复 |
|---|---|---|---|
| 1a 本机直连可行性 | Minor | AuthHttpServerFilter.java:546-549 从 cookie 取 token；:558 XHR 401 返回 JSON 不重定向；cookie 名 Secure 下为 `__Host-nop-token`（:96-106），骨架写死 `nop-token` | D-04 改为「auth cookie（默认 nop-token，Secure 下 __Host-nop-token）」 ✅ |
| 1b 远程凭证透传 | **Blocker** | AuthHttpServerFilter.java:520-535 header 取 token，透传可行；但 D-05 未定义 header 黑/白名单、凭据注入链 | B1：header allowlist + Host 重写 + 禁 Cookie/hop-by-hop；注入链 localStorage→x-access-token→原样转发 ✅ |
| 2 SSRF 白名单 | **Blocker** | D-07「缺省仅本机」与 Vision「任意 Nop 应用 URL」自相矛盾；内网 deny 方向反了 | B2：三层防护——内网 deny 强制开不可关；allowed-hosts 缺省仅本机；运行时「信任并添加 host」+ limit/trust-extension 开关 ✅ |
| 3 默认 false | Major | 与对标 P0-20「dev 默认启用 + 生产可见性开关」冲突；与 Vision「引 jar 即用」矛盾 | M1：缺省跟随 `nop.profile`（dev/test 启用，其余关闭），显式覆盖 ✅ |
| 4 远端可用性 | Major | DevDoc 全端点 admin（DevDocBizModel.java:62..245）；R-2 降级只覆盖 GraphQL，REST 无降级 | M2：拆 R-2a（GraphQL 手输 query）/ R-2b（REST 手动 path+JSON body + UI 明示）✅ |
| 5 methods 元数据充分性 | Minor | FunctionDefBean{name,description,args,returnType,...}（FunctionDefBean.java:15-21）/FunctionArgBean{name,description,type}（:13-16）够 v1 基础表单；type 字符串泛型无 required/枚举 | D-06 明确「type 只驱动 input 控件族，不承诺 required/枚举级校验」 ✅；OQ-1 保留 D3 实测 |
| 6 遗漏面 | Major | ① 无远端登录引导；② 文件上传未裁定 | M3：D-08 补登录引导两路径（代理调 LoginApi__login / 粘贴 token）+ v1 代理不支持 multipart 裁定 ✅ |
| 7 仓库纪律 | OK | 不碰 nop-api-core / auth 白名单；调试面门控 | — |

Minor 项（cookie 名、OQ-1 控件映射边界）已并入上述修复。新增 OQ-3（LoginApi 经代理的验证码/租户适配，D3 实测）。
