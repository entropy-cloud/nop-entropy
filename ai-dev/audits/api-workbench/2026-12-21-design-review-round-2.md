# API Workbench 设计复审 round-2

> Date: 2026-12-21
> Reviewer: 独立子代理 review-design-r2（未共享前轮上下文）
> 对象: `ai-dev/design/api-workbench/README.md`（round-1 修复后）
> 结论: **FAIL — 2 Major / 3 Minor(watch-only)**；round-1 五项修复方向均已消解原问题
> 预算裁定: 审查预算 ≤2 轮已用满；2 个 Major 当轮吸收修复（不开启第 3 轮），3 个 Minor 登记 watch-only

| 项 | 判定 | 证据 | 修复（当轮吸收） |
|---|---|---|---|
| B1 header allowlist + 凭据注入链 | OK | D-05 与 F5 一致 | — |
| B2 SSRF 三层防护 | OK | 内网 deny 强制开 + allowed-hosts + 信任添加；任意 URL 矛盾消除；rebinding 留 A1 | — |
| M1 缺省跟随 nop.profile 的 beans 表达 | **Major** | BeanConditionEvaluator.java:324-343 `checkProperty` 单值精确比较；on-expr 未启用（:222）；仓内无 profile 集合 condition 先例（app-actuator.beans.xml:13-15 单值布尔） | 采纳路径②：beans 仅 `if-property nop.api-workbench.enabled`，缺省由模块内 ICoreInitializer 按 profile 集合计算写入（已写入 D-02）✅ |
| M2 降级拆分 | OK | R-2a/R-2b 与 D-06 一致 | — |
| M3 登录引导 + multipart | OK | D-08 两路径闭合；OQ-3 覆盖 | — |
| trust-add 持久性 | Minor(watch-only) | 未说明内存态/持久化 | D-07 补「内存态、不持久化、重启失效、UI 重连提示」 ✅ |
| header allowlist 非 X- 前缀场景 | Minor(watch-only) | v1 可接受 | D3 实测如现需求，白名单改「全量可配列表，X- 前缀为缺省值」（登记 D3 检查项） |
| 决策表自洽 | OK | D-02/04/05/07/08 分工无重叠，allowed ⊇ trusted 成立 | — |
| 风险/OQ 覆盖 | **Major** | XSS → localStorage token 窃取面未覆盖 | 新增 R-6：CSP + text 渲染禁 innerHTML + token 掩码 + residual risk 文档化 ✅ |
| 仓库纪律 | OK | 不碰 Protected Areas | — |

Watch-only 清单（移交 D3/实现期）：① 非 X- 前缀自定义头需求实测；② 信任集内存态的 UI 重连提示交互；③ OQ-3 远端 LoginApi 验证码/租户适配。
