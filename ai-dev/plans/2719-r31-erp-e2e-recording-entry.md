# 2719 — R3.1 ERP 真实 E2E 录制入口

> Plan Status: active
> Plan ID: 2719
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.1（deps R2 ✓ 全部 closed）
> Owner doc: flux nop-debugger panel（recording-tab）；nop-app-erp flux E2E 面

## Purpose

在真实 ERP flux E2E 套件中增加至少一个显式开启录制的业务场景：开始/停止录制必须由真实页面上的
debugger 控件触发（测试代码不得绕过浏览器直接发 `record.*`），并按真实用户交互走业务页面。
产物保存 `recordingSessionId`、Bundle 路径与 manifest、该场景**按请求/多条 trace 的索引**
（不能只留一个顶层 traceId）；测试结束后可从产物清单追溯。

## Baseline（已核验事实）

- flux `nop-debugger` 有真实面板 UI：`src/panel/recording-tab.tsx`（录制控件）+
  `gateway-panel`——真实页面控件触发 record.start/stop 的载体存在。
- 后端链路（R2.1-R2.4）真宿主全通：四头注入、kind=session 上行、export、回放、脱敏。
- **ISS-0002 已 RESOLVED**（review-2719 M-1 修正）：根因是**服务端**
  `RecordingHttpServerFilter.captureRequestBody` 在 IO 线程 `syncGet` 自锁（"SPA 环境问题"假设
  不成立），修复 commit `3958e7f79e`（recorder 内，本 E2E 基线已含）+ 回归
  `pendingAsyncBodyMustNotBlockFilterThread`；r22 真宿主 drill PASS。SPA 页面真实交互路径不再被
  服务端阻塞面挡住。
- **Panel 挂载是未建工作**（review-2719 M-2 修正）：flux 面板控件齐全
  （`src/panel/recording-tab.tsx:81-94` start/mark/stop/abort/export，data-testid 完整，经
  gateway-controller:455/466 发 record.*），但 nop-app-erp 无任何页面 import
  `NopDebuggerPanel`——真实页面控件触发要求把最小 panel 接入 ERP 页面作为显式 Feature 工作。
- traceId 索引数据充足：request-correlation 每请求注入 nop-id + W3C traceparent（:228），R1.3
  getTrace（plan 2713）提供 span 树查询面，r22 已证 interactionId/recordingSessionId 同键合并。
- Harness：`nop-entropy-e2e/tests/e2e/flux/*.flux-spec.ts`（auth-login 等 10+ 真实 ERP 页面 spec，
  run-flux-test.sh + flux-test-server launcher）——注意 auth-login 注释：headless 登录走 mock
  fallback RPC，选业务页面/交互路径时须核验真实表单面可用。
- ERP SPA 业务页面形态待核验（nop-app-erp 是否加载 flux debugger panel 的页面；登录后主页面路由）。

## Goals（Item Types: `Feature`）

1. flux E2E 场景：真实 ERP 页面 → 真实控件开启录制 → 真实用户交互（表单/查询类业务操作）→
   真实控件停止 → 测试产物含 recordingSessionId + Bundle 路径 + manifest + per-request traceId 索引。
2. 产物清单可追溯（测试结果文件落盘，非聊天/手写说明）。

## Scope / Phases

### Phase 1 - ERP SPA 页面最小 panel 接入（Feature）

Status: active

Targets: nop-app-erp SPA 页面、flux NopDebuggerPanel

- [x] ISS-0002 确认：已 RESOLVED（`3958e7f79e` 服务端 IO 线程阻塞修复，E2E 基线已含；回归在测）。
- [x] ERP SPA shell 源码**已定位**（本轮决定性发现）：shell 前端源码 =
      `nop-chaos-flux/apps/playground`（`@nop-chaos/flux-playground`，rolldown 构建产物提交至
      nop-entropy `nop-frontend-support/nop-web-site/src/main/resources/META-INF/resources/assets/`
      ——即运行时 `/assets/index-*.js`；历史 commit `0f65e0f94e`"刷新 nop-chaos-next 前端站点资源"
      与 `35f20f0537` 实证该链路）。**面板接入已存在于 shell 源**：`App.tsx:63-110` `DevToolsHost`
      懒加载 `NopDebuggerPanel`（控件 start/stop 完整），开关 `__FLUX_DEVTOOLS__`
      （vite.config.ts:19：production=false / dev=true）+ 网关经 `window.__NOP_DEBUGGER__.gateway.url`
      opt-in。**Phase 1 收缩为**：确认 served shell 构建含 devtools host（production 构建当前
      strip——需裁定：换 dev 构建/或在 production 打开该 flag 的安全通道），并把
      `window.__NOP_DEBUGGER__.gateway.url` 指向 ERP 网关。
- [ ] 选定并核验真实业务页面/交互路径（真实表单/查询操作可用，非 mock fallback 面）。

Exit Criteria:

- [ ] 真实 ERP SPA 页面渲染 debugger 录制控件（真实控件点击可 start/stop）；业务页面交互路径
      核验落 plan；无臆测接口。

### Phase 2 - flux E2E 录制场景（Feature）

Status: planned

Targets: flux E2E 套件（真实 ERP 页面 + debugger 控件交互）

- [ ] E2E：控件开启录制 → 真实交互业务操作 → 控件停止 → 断言产物四件套
      （recordingSessionId/Bundle 路径/manifest/per-request traceId 索引）。

Exit Criteria:

- [ ] E2E PASS + 产物清单落盘可追溯 + 证据归档（evidence pack，校验 exit 0）。

### Phase 3 - 收口

Status: planned

- [ ] roadmap R3.1 勾选（closure audit 后）；`check-doc-links --strict` exit 0；daily log；
      独立 closure audit。

## Closure Gates

- [ ] 全部勾选 + checklist --strict exit 0
- [ ] record.* 仅由真实页面控件触发（测试代码零直接 RPC）
- [ ] 产物四件套可追溯
- [ ] 独立子 agent closure audit + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

（无新增。ISS-0002 已 RESOLVED（3958e7f79e），不再作为本 plan 依赖面。）

## Closure

Status Note: 未关闭。

Closure Audit Evidence:

- Reviewer / Agent:（closure 后填写）
- Evidence:

## Optional Sections

### Risks And Rollback

- ERP SPA 面板接入若与现有页面样式/路由冲突：最小化挂载面（状态条 + 两个控件），不重构页面。
- headless 下登录/页面行为走 mock fallback：选交互路径时逐项核验真实数据面，不可核验的交互
  更换页面，不以 mock 冒充。
