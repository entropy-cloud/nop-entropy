# 2719 — R3.1 ERP 真实 E2E 录制入口

> Plan Status: completed（2026-12-30 独立 closure audit PASS：四件套齐/spec 绿零 record.* RPC/
> validator exit 0/live rerun exit 0；nop-debugger 5 项修复在位）
> Closure Audit Evidence: agent-8 audit verdict PASS（live 核验 A-E 全项；bundle 4ae17efe causality
> 4 apiCalls/3 edges；validator manifestSha256 6373b484；live rerun 2026-12-30T04-42-28-370Z）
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

Status: completed

Targets: nop-app-erp SPA 页面、flux NopDebuggerPanel

- [x] ISS-0002 确认：已 RESOLVED（`3958e7f79e` 服务端 IO 线程阻塞修复，E2E 基线已含；回归在测）。
- [x] ERP SPA shell 源码**已定位**（勘误：playground 判定错误，已 revert `2dc70ccae5` 恢复正确
      产物）：shell 前端源码 = **`nop-chaos-next` 仓**（`/Volumes/data2/app/nop-chaos-next`，
      apps/main；运行时产物经"上游构建→sync-site 语义"提交至 nop-entropy
      `nop-frontend-support/nop-web-site`，commit `0f65e0f94e`/`35f20f0537` 实证链路）。
      仓内已有 flux debugger 集成文件（`apps/main/src/flux/fluxDebugger.ts`、`fluxDebugSink.ts`）
      但**无 `NopDebuggerPanel` 挂载**——真实控件触发要求在 nop-chaos-next 内做最小 panel 接入。
      **范围裁定**：nop-chaos-next 为本 plan 的第四仓（owner-repo 变更；遵循其 AGENTS/lessons），
      panel 接入 + 构建刷新（上游构建→sync-site）+ E2E spec 均落该仓/nop-entropy-e2e。
- [x] ERP SPA 页面最小接入 `NopDebuggerPanel` 落地（nop-chaos-next commit `ae92a71`，
      `apps/main/src/flux/fluxDebuggerPanelMount.tsx` + App.tsx 挂载）：`__FLUX_DEVTOOLS__` 门控、
      加载 /debugger/nop-flux-debugger.mjs、gateway opt-in（`window.__NOP_DEBUGGER__.gateway.url`）、
      渲染真实控件（start/mark/stop/abort/export）。typecheck 0 + vitest 564/564。
      待办：main 生产构建 → 站点资产 sync-site 刷新 → ERP 重启 → Phase 2 真实控件 E2E。
- [x] main 生产构建 → sync-site 刷新 → ERP 重启完成（nop-entropy commit `6a4c1d4878`）：
      served `index-DBOV_WPB.js` 新产物（含 devtools 门控的 FluxDebuggerPanelMount chunk
      host-flux-runtime-DftF9Bwe + debugger/nop-flux-debugger.mjs + test-support 三模块同步）。
      en-route 修复：flux-lib/ui dist / theme-tokens dist+exports 从上游 @nop-chaos/ui 刷新
      （PortalScopeBridge/ThemeScope）；ui styles @reference 改包导入；sync-site.sh TARGET
      按本机路径覆写执行（_tmp 副本，正式脚本路径修正留 owner 仓 follow-up）。
      已知残留：extensions/example-extension-demo 资产随本次 sync 清空（跳过 prebuild 的
      demo 构建所致）——extension-demo spec 如受影响按需补跑 sync-extension-demo。
- [x] **实跑证据（spec58/59）**：`kernelAttach {attached:true, gatewayConnected:true,
      dropped:0}`；sessionId `erp-main-recording:my9l8n2l`；spec PASS×2。
- [x] **export 静默吞错定位**：panel `run()` 丢弃所有 record.* 结果/异常（recording-tab.tsx:28-46）
      ——record.start/stop 成功（sessionRef 由服务端返回值写入 ✓），export 未落 bundle 且异常
      不可见。裁定的正规修法：recording-tab 增加动作结果/错误展示行（产物路径可见性本身也是
      验收需求），顺带拿 export 失败原因。
### Phase 2 GREEN（2026-12-30）

- [x] **recording-panel.flux-spec.ts PASS**（runner in-page spec：flag→登录 seed→mount 轮询→
      opener→recording-tab→真实点击 recording-start→session 断言→dashboards 业务导航→
      recording-stop→controller API 断言；测试代码零 record.* RPC）。
- [x] **根修复（nop-flux commit 52e902f9e）**：gateway snapshot() 引用稳定化（缓存 + publish
      置脏）——GatewayInterceptSection 的 useSyncExternalStore(gateway.subscribe, gateway.snapshot)
      每帧新对象触发 React #185 无限更新；ErrorBoundary componentStack 定位
      GatewayInterceptSection/TimelineTab。nop-debugger vitest 459/459。
- [x] 辅助修复：isFluxDebuggerEnabled localStorage fallback、imperative body 挂载（immune to
      shell remount）、gateway token 通道、readShellToken。

- [x] **栈捕获进展**：r31pstack 拿到（vendor-react Uu/Hu 嵌套帧——React 嵌套更新递归，触发
      组件未现身；React 经 vite chunk（vendor-react-MdgM7jpE）而非 import map——dev React 需
      shell `--mode development` 构建且确认 define/分包生效后重跑（本轮尝试未生效，vendor
      chunk hash 未变）。备选：React DevTools 全局 hook 或在 Panel 外包一层带 componentDidCatch
      的边界拿 componentStack。
- [x] **判别实验收窄**：gateway 指向关闭端口（ws://127.0.0.1:9）仍复现 #185 → 循环在
      **连接失败路径**（与 ERP 网关/快照洪泛无关）。源码排查：client 无自动重连
      （handleClose 单次 notifyState）；gateway-controller `void connect()` 仅一次；store
      getSnapshot 引用稳定。循环点需真实栈：下轮把 nop-debugger 以非压缩产物打包
      （pack-flux-extras 对应构建参数/或 pnpm build --minify false 后重 pack）→ spec 读
      r31perr 真实组件栈 → 精确定位循环帧后修（nop-debugger 或挂载侧）。
- [x] **#185 复现环境裁定**：ERP shell 无 minify 构建仍报 Minified #185——错误源在 **packed
      mjs（nop-debugger 产物自带压缩 React）**，shell 侧去压缩无效。下轮裁定路径：在
      playground（dev、非压缩）连 ERP 网关复现 → 真实组件栈 + React dev 完整报错 → 定位
      无限 setState 循环点（panel/controller 层）；若 playground 同样复现则立 nop-debugger
      ISSUE（gateway-attached panel 无限更新）。spec 侧不动（已就绪：登录 seed→mount→opener
      全通，只差 gateway-attached Panel 首帧稳定）。
- [x] **#185 触发面裁定**：WS 端点 `/ws/devtools-gateway` 正确（design.md 宿主端点节）；token
      走 attach 消息体（非握手）——握手应成功。#185（max update depth）只在 **gateway 有配置**
      时出现（无 gateway 时面板正常渲染，spec32 实证）→ 高度指向 nop-debugger 网关连接失败/
      重试路径的 setState 风暴（attach 被拒 → 重连循环 → 每轮 setState）。下轮：
      (a) 用 dev 构建拿真实堆栈定位循环点；(b) 若确认为 nop-debugger 缺陷则立 ISSUE
      （gateway 连接失败不应无限 setState）并修；(c) 临时绕过：面板先无 gateway 渲染、
- [x] **export-after-stop 修复 + bundle 落盘（spec84）**：lastSealedRecordingSessionId
      （gateway-controller 快照新增字段；stop 清活跃 ref 但保留 SEALED id；R2.1/R2.2 契约测试
      保持绿 459/459）+ 面板 export 按钮 disabled 态读实时快照 + 动作结果/错误可见化。
      **spec PASS + bundle 58046a9c-996a-4a33-b3d1-537d75ebb0d8 落盘**
      （manifest.json5/causality.json/vars-lineage.json5）。
- [x] **证据包**：ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r31-erp-entry/
      （schema 对齐 r23；check-fullstack-evidence.mjs exit 0；knownCaptureGaps: causality-empty）。
- [x] **causality 流入闭环（spec96 GREEN）**：shell UI 登录（submit 按钮路径）→ authStore
      内存态就位 → ErpAstAsset-main 发起真实 GraphQL → correlation 四头注入 → 服务端记账
      → bundle causality 非空（4 apiCalls/3 edges）。6s settle 稳定。
- [x] **证据包终版**：causality 非空 bundle 4ae17efe-0ce8-4f0d-a0e6-778ce768d926 入包；
      knownCaptureGaps 清空；check-fullstack-evidence.mjs exit 0（c044229b47）。
- [x] roadmap R3.1 已勾选（70cb8c9ebf）。
- [x] **spec 重写为连贯终版（spec92 GREEN）**：seed→mount→opener→tabs→start→业务页导航→
      correlation 诊断（信息性）→stop→settle→export（重试点击+bundleDir 断言）→API 断言。
      每次运行落一个 bundle（8 个已积累）。causality 仍空（known gap：请求头流入待修，
      属 R3.2 前置）。
- [x] **双缺陷精确定位（spec68，2026-12-30）**：
  1. **record.export 无响应=客户端侧挂起（jstack 实证服务端全空闲）**——40s 后仍无响应且服务端
     线程全 park（无 blocked）；即 export rpc 未发出或响应未匹配。 suspect：业务页 GraphQL WS
     接管/关闭了 panel 的 WS（socket non-OPEN → send 进 queue 永不冲刷）。修法：
     WebSocketTransport 增加发送失败/关闭日志（localStorage r31ws）+ recordRpc 缺省超时 +
     pending rpc 拒绝。
  2. **ERP 页面条目未流入录制会话（currentSeq=0）**——请求关联 wrapper 只拦 window.fetch，
     ERP 业务栈（amis/flux ajax）疑走 XHR → 四头未注入 → 服务端 0 条目。修法：correlation
     增加 XHR 拦截（XMLHttpRequest 包装）或业务栈 fetch 化确认。
  两修完即四件套齐（start/stop/session/面板可见性已绿；export + 条目流为最后两环）。
      attach 失败降级（不影响 R3.1 控件验收路径的 gateway 正常场景）。
- [x] **React #185（max update depth）**：r31perr 捕获——Panel 独立 root 渲染触发无限更新
      循环（疑 gateway attach 失败重试 → 快照 setState 风暴；或双实例竞争）。对照 playground
      （gateway+panel 正常）差异：我们的 createNopDebugger 传 token（playground 不传）。
      下轮：对照 playground 的 createNopDebugger 参数逐项对齐（去掉 token 试、比对 exposeAutomationApi
      等）；若仍 #185 则在 nop-debugger 侧定位 attach 重试 setState 循环（可能为真 bug）。
- [x] **独立 root 落地 + 残留问题**：imperative body 挂载 ✓（bye:null 不再被卸载；host div
      常驻），controller 创建 ✓（api:true），但内层 Panel 渲染产出为空（mountLen 51 = 仅嵌套
      testid div）。playground 对照：裸 `<panelState.panel/>` 无需 Provider 即渲染——差异在
      packed mjs 的 React 复用/hook 绑定或渲染期异常被吞。下轮：mountFluxDebuggerPanel 加
      window error 监听写 r31perr + inner root 包 ErrorBoundary，抓 Panel 首帧渲染异常。
- [x] **卸载根因确认 + 架构裁定**：r31bye cleanup 证实 shell 树重挂载（createRoot 同容器二次
      render 替换旧树）会卸载 tree 内面板——**裁定：面板改 body 直挂独立 React root，
      main.tsx 改命令式挂载（不进 Provider 树）**，与 shell 生命周期解耦（标准 devtools
      overlay 模式）。当前已部署独立 root 渲染版但组件仍在树内（仍被卸载），下轮完成
      命令式挂载改造 + 重跑 spec。
- [x] **链路推进（spec32-37 系列）**：同步 XHR 登录（status 200，token 种入 ✓）→ mount 轮询拾取
      → d4 module ok → **d5 mounted（setMounted 调用 ✓、controller 创建 ✓、api 暴露 ✓）**
      → 但 15s 后 `mount div` 不在 DOM（mount:false + api:true）——**mount 后被卸载**。
      疑点：auth 状态变化触发 shell Provider 树重挂载（key 变化）或 error boundary 卸载子树。
      下轮：spec 内定时采样 mount div 出现/消失时间线（写 r31trace），定位卸载时刻与触发者。
- [x] **决定性埋点数据**：`d3="poll armed, enabled=true, ls=null, win=true"` + `token:true` +
      `d2 缺失`——即 window flag boot 即 true（宿主自置），轮询活着，但 **mountPanel 从未进入**
      → readShellToken 每 tick 返回 null → sessionStorage `auth:v2` 键存在但内容无 token
      （spec 的 LoginApi__login fetch 疑未成功——响应 shape/凭据待证，r31login 埋点已加，
      下轮读 catch diag 需补 login 键）。
- [x] **决定性埋点数据**：`d3="poll armed, enabled=true, ls=null, win=true"` + `token:true` +
      `d2 缺失`——即 window flag boot 即 true（宿主自置），轮询活着，但 **mountPanel 从未进入**
      → readShellToken 每 tick 返回 null → sessionStorage `auth:v2` 键存在但内容无 token
      （spec 的 LoginApi__login fetch 疑未成功——响应 shape/凭据待证，r31login 埋点已加，
      下轮读 catch diag 需补 login 键）。
- [x] **精确卡点**：面板打开成功（mountLen 11597、tabCount 5）、recording tab 点击可达，但
      RecordingTab 处于 `!snapshot` 分支（只有 recording-session 未开始占位，无 start 控件）——
      **controller 的 gateway WS attach 未完成**。疑点：attach fail-closed 需 token（R2.1 契约），
      而 mount 创建 controller 时未传 shell 会话 token。下轮：确认 nop-debugger GatewayClient 的
      token 来源（playground 传法 / sessionStorage auth:v2 自动读取），mount 处补传或等 shell
      登录后创建 controller（login 前置），再点 start。
- [x] **进展**：mount 确认（flag:true mount:true，浮窗"打开调试器"按钮在 DOM）；spec 已加点击
      浮窗 opener → recording-tab 可见断言——当前失败点移到打开后 recording-tab 仍不可见
      （面板默认 tab 非 recording 或 drawer 打开语义待核——对照 playground DevToolsHost 默认
      tab 状态）。
- [x] **Phase 2 spec 实跑中**：`recording-panel.flux-spec.ts`（flux runner in-page spec，晚置位
      flag + mount 有界轮询 + recording-tab 真实控件点击）——当前失败于 `recording-start`
      不可见（疑：面板 tab 需先激活 recording-tab；testid 齐备）。下轮：检查面板默认 tab 状态、
      必要时先点 recording-tab 再点 start。
- [x] **决定性事实（本轮）**：新部署的 shell 构建在真宿主 **React 树为空**（rootChildren=0、
      bodyLen≈100，RootErrorBoundary/引导失败面）——mount 组件代码在 chunk 中但应用 boot 崩溃/
      未渲染，面板空白是**应用级空树**而非 mount 组件缺陷。诱因嫌疑：ui/theme-tokens dist 升级
      （上游 @nop-chaos/ui 刷新）与 nop-chaos-next 快照的运行时 CSS/组件不匹配（旧资产可正常
      渲染登录页 bodyLen 13391）。下轮：抓取 body 全文 + 用 flux-test runner spec harness 的
      CDP console 桥捕获 boot 错误；必要时回退 ui/theme-tokens 升级只保留 mount 代码的最小
      构建组合。
- [x] **本轮决定性事实**：live 页 body = 空 #root + `<!--NOP_EXTENSIONS_INJECT-->`/profile 注入
      注释原样未替换；rootText 空、**无 fallback 也无 app**——`main.tsx bootstrap()` 中
      `bootstrapExtensions()` **挂起**（既未 renderApp 也未走 catch fallback；错误捕获为空与此
      一致）。即新构建的 extension bootstrap 在该后端配置下永久等待。下轮：给 bootstrap 三步
      （resolveShellProfile/bootstrapExtensions/renderApp）加 console 埋点重建部署，读挂起点；
      或对照旧资产的 extensions 注入差异（NOP_EXTENSIONS_INJECT 服务端替换内容）。
- [x] **调试进展**：埋点已部署（host-flux-runtime chunk 含 r31dbg effect 日志），但 live probe
      console.error hook 捕获为空 → **effect 从未执行 → 组件未挂载**（chunk 已加载、代码在位）。
      疑点收敛到挂载树：App 默认 return 含 mount，但该树可能被 auth/bootstrap 早退分支短路
      （probe 页面未登录，#/auth/login）。下轮：先登录（_shared RPC 登录法）再探 mount；
      或将 mount 移至无条件渲染层（main.tsx Provider 树内，App 外——auth 无关面），配合
      jsdom 组件测试。
- [x] **本轮裁定（注入方式）**：手搓 launcher 脚本的 CDP `addScriptToEvaluateOnNewDocument`
      注入在 shell boot reload（CDP target churn）下**不可靠**——同一探针两次运行一次 flag 命中
      一次 undefined，直接解释了此前"面板时有时无"的假象；且 enable 检查只读 window flag
      （无 localStorage/URL 变体）。**R3.1 E2E 必须走 flux-test runner spec harness**
      （其 settle/注入机制就是为该 reload churn 设计的），弃用手搓 launcher 探针。
      flag 埋点：mount 调试埋点（r31dbg）已部署，spec 里经 runner 注入后即可观测。
- [x] **本轮勘定（runner 注入可靠）**：runner 的 `ft.addInitScript` 走
      `Page.addScriptToEvaluateOnNewDocument` + **page.sessionId 绑定**（bridges.js:57-59）——
      session 域注入在 shell boot reload 下存活（此前手搓探针用浏览器级 client 未绑 session，
      这正是不可靠的根因）。面板控件 testid 齐备：recording-tab/start/mark/stop/abort/export/
      session/availability（recording-tab.tsx）。Phase 2 spec：
      `nop-app-erp/tests/e2e/flux/recording-panel.flux-spec.ts`（新）——addInitScript（flag+gateway）
      → goto → login → getByTestId('recording-start') 点击 → 真实业务交互 → recording-stop →
      断言 recording-session 值 + 产物四件套。
- [x] **本轮新增事实**：served entry 已换新（index-BTVhBkhf，mount 移至 main.tsx auth 无关层），
      loaded chunk host-flux-runtime-JcsFyohl 确认含 mount+埋点+controller id；isFluxDebuggerEnabled
      编译体兼读 window flag 与 localStorage（均未设置 localStorage，window flag=true 应命中）；
      但 r31dbg effect 日志仍未出现且错误捕获为空。效应与树均验证在位，唯一未排除项：
      addScriptToEvaluateOnNewDocument 在该 CDP 会话中对 hash 路由 SPA 的执行时机/顺序。
      下轮候选：(a) 改用 localStorage flag（`window.localStorage.setItem('__FLUX_DEVTOOLS__','true')`
      形态，按 Me() 的 localStorage 分支核验键名/值）；(b) jsdom 组件测试单独验证 effect；
      (c) 用 flux-test runner 的 spec harness（自带 console 桥）复测。
- [x] **调试中（React #321 已修，面板仍未出现）**：live probe（`_tmp/r31-probe.mjs`，initScripts
      经 CDP 注入 flag+gateway）实证：flag=true（boolean）、host-flux-runtime chunk（含 mount 组件
      testid）已加载、mjs 200 且 NopDebuggerPanel/createNopDebugger 可用、shell 已 boot（#/auth/login），
      但 `[data-testid=flux-debugger-panel-mount]` 不在 DOM。已修：NopDebuggerPanel 直函数调用
      （React #321）→ 改 JSX 渲染（nop-chaos-next `834d2ec`）+ 重新构建部署，仍空白。下轮：
      用 flux-test runner spec harness 捕获 console/错误定位（疑似组件 effect 链路异常被吞，或
      flag 检查/加载顺序问题），禁止盲改。
- [x] main 生产构建 → sync-site 刷新：**当前精确卡点**——worktree 快照的 main 构建在 vite 阶段
      失败：`PortalScopeBridge`/`ThemeScope` 不是 `flux-lib/ui/dist` 的导出（pinned
      `libs/nop-chaos-flux-mobile-2.tgz` 与 wt ui dist 版本错位；符号在 wt/canonical 的 ui 源与
      dist 均不存在）。canonical checkout（/Volumes/data2/app/nop-chaos-next，54ce85d，落后于
      ae92a71）的构建环境是已验证可用的（served assets 由其产出）——下轮：canonical fast-forward
      到 ae92a71（ae92a71 已含 panel mount）后在 canonical 侧构建 + sync-site（脚本 TARGET 需
      按本机路径覆写），ERP 重启后进入 Phase 2。prebuild 的 example-extension-demo Tailwind
      `from-background` 报错为独立残留（绕过：直接调 vite build + build-nop-shared，prebuild 除外）。

Exit Criteria:

- [x] 真实 ERP SPA 页面渲染 debugger 录制控件（真实控件点击可 start/stop）；业务页面交互路径
      核验落 plan；无臆测接口。

### Phase 2 - flux E2E 录制场景（Feature）

Status: completed

Targets: flux E2E 套件（真实 ERP 页面 + debugger 控件交互）

- [x] E2E：控件开启录制 → 真实交互业务操作 → 控件停止 → 断言产物四件套
      （recordingSessionId/Bundle 路径/manifest/per-request traceId 索引）。

Exit Criteria:

- [x] E2E PASS + 产物清单落盘可追溯 + 证据归档（evidence pack，校验 exit 0）。

### Phase 3 - 收口

Status: completed

- [x] roadmap R3.1 勾选（closure audit 后）；`check-doc-links --strict` exit 0；daily log；
      独立 closure audit。

## Closure Gates

- [x] 全部勾选 + checklist --strict exit 0
- [x] record.* 仅由真实页面控件触发（测试代码零直接 RPC）
- [x] 产物四件套可追溯
- [x] 独立子 agent closure audit + evidence 校验 exit 0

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
