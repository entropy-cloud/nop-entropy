# E2E 测试默认模式

> **受众**：基于 Nop 平台构建业务应用的开发者和 AI。本页描述基于 **flux-test 运行器**的 E2E 测试模式（上游 nop-chaos-flux 已于 E4 移除 Playwright），适用于验证 RPC API 和 Flux 前端页面。

## 何时写 E2E 测试

1. 需要验证 RPC API 端到端正确性（跨 HTTP 层）
2. 需要验证 Flux 前端页面的交互流程（登录、CRUD、搜索）
3. 进程内集成测试不足以覆盖的场景（如前端路由、弹窗、表单提交）

## Nop RPC 调用模式

E2E 测试通过 `POST /r/{EntityName}__{action}` 调用后端：

```typescript
// 1. 登录获取 token
const resp = await request.post('/r/LoginApi__login', {
  data: { principalId: 'nop', principalSecret: '123', loginType: 1 },
});
const { accessToken } = await resp.json();

// 2. 带 token 调用业务 API
const result = await request.post('/r/NopAuthUser__findPage', {
  headers: { Authorization: `Bearer ${accessToken}` },
  data: { query: { offset: 0, limit: 10 } },
});
const json = await result.json();
// json.status === 0 表示成功, json.data 是返回数据
```

## 标准 CRUD 操作

| 操作 | 参数 | 说明 |
|------|------|------|
| `Entity__get` | `{ id }` | 按 ID 查询 |
| `Entity__findPage` | `{ query: { offset, limit, filter? } }` | 分页查询 |
| `Entity__save` | `{ data: { ...fields } }` | 新增（无 id）或全量更新（含 id） |
| `Entity__update` | `{ data: { id, ...fields } }` | 部分更新 |
| `Entity__delete` | `{ id }` | 按 ID 删除 |

## 浏览器 E2E 测试要点

1. **登录**：SPA 前端需要登录才能访问页面（`nop`/`123`）
2. **页面 URL**：`/#/type-hierarchy-main`（不是 `/#/page?pagePath=...`），URL 格式为 `/#/{pageId}`
3. **API 路由**：前端表单 `@query:` API 走 `/graphql`（POST），RPC 测试走 `/r/{operation}`
4. **字段名**：`editMode="query"` 自动加 `filter_` 前缀，`editMode="edit"` 不加前缀
5. **无 meta 表单**：必须在 view.xml `<cells>` 中配置 `domain` 和 `label`，否则字段渲染为只读文本且无标签
6. **BizModel 命名**：方法名不得与标准 CRUD（`get`/`findPage`/`save`/`update`/`delete` 等）重名，否则前端 `@query:` API 参数被忽略

## 在业务项目中搭建 E2E 测试

创建 `*.flux-spec.ts` 测试（`default async function (ft)` 形态），按上述 RPC 调用模式编写即可。后端 URL 格式与上面描述一致（`/r/{EntityName}__{action}`）。

### 前置条件、工具版本与 JAR 分发

- JDK 21+、Node.js 18+；运行器与页内 driver 随 `nop-frontend-support/nop-flux-test-support` JAR 分发（参见平台参考实现的 `nop-entropy-e2e/scripts/run-flux-test.sh`），flux debugger 内核随 `nop-flux-debugger` JAR 分发（静态资源）。
- 后端启动用 nop-ib dev launcher（改 yaml 即刻生效、免打包）；平台启动脚本与 runner 包装见 `nop-entropy-e2e/scripts/`（`e2e-server.sh`、`run-flux-test.sh`）。

## E2E 编写规范（强制）

新写、重写、修复 E2E 用例时，必须遵循以下规范。E2E 强制 flux 渲染模式运行（唯一渲染引擎）。

### PageObject 与 EngineAdapter 分层（强制）

- 页面交互一律封装为 PageObject（如 `BasePage` → `CrudListPage` / `FormDialog`），spec 内**不得内联选择器**。
- 引擎差异封装在底层 `EngineAdapter`：spec 只见业务概念（如 `table()`、`addButton()`、`rows()`、`cellValue(fieldName)`、`formField(name)`），切换引擎只换 adapter 不换测试代码。
- **selector 唯一合法出现位置是 adapter 层**：任何 DOM 细节（`data-slot`、`data-field`、`data-renderer`、`.cxd-*`、`data-testid`、`.nop-*`、`#id`、class 名）只允许出现在 `EngineAdapter` 实现或 PageObject 内部，**不得出现在 spec 文件（含临时/调试 spec）**。
- spec 需要新交互能力时：先在 adapter/PageObject 补充方法；flux 能力先进 `nop-chaos-flux` 测试与契约，再进入共享 e2e 基础设施，禁止在 spec 里直接 `locator(...)` 绕过。
- 调试脚本同规则：网络请求/console 事件观察（`page.on('request'/'response'/'console')`）是合法调试手段，但定位/断言仍须经 PageObject 与 adapter；禁止用裸选择器探查 DOM 代替 adapter 方法。

### 选择器与定位约定

- **e2e 测试代码禁止出现框架特定选择符**（`data-slot`、`.cxd-*`、`data-testid`、`.nop-*` 等一律不进 spec/PageObject 之外的业务代码）；这类 DOM 细节只能存在于 adapter 层。
- **定位用业务名称**：form / grid 控件按 `name` 定位（`getByLabel` / `name` 属性）；表格单元格按列名经 `data-field` 定位，行操作按文本语义定位。
- 语义化 spec（如「新增/Add/添加」文本、`row`、`cellValue`）不感知底层 DOM 细节；adapter 承担引擎差异，禁止在 spec 里混写框架特定选择器。
- flux 内置辅助定位属性（`data-field` 按列名、`data-renderer` 渲染器标记等）的契约见 nop-chaos-flux 仓库文档 flux-guide/13-testing.md「字段定位契约」（跨仓文档，不入本仓链接）；adapter 层实现以该契约为准。

### API 断言

- 页面数据访问一律使用目标应用的页面数据访问约定：用共享 e2e 基础设施的 RPC client 断言页面数据调用；**禁止在 flux 页面断言 GraphQL 请求**（GraphQL 断言仅限服务端集成测试或非页面路径）。

## flux 运行时诊断

当页面交互/弹窗不工作或断言失效时，**先取证再改 spec**：

1. **先查报错**：flux 运行时 monitor 通过 `window.__FLUX_DEBUG__ = true` 开启（必须在导航前由 page fixture `addInitScript` 注入，flux env 首次渲染时读取），所有 ajax 请求/响应、monitor 错误、notify 消息追加到 `window.__fluxDebug`（环形缓冲 200 条）。同时捕获 console / pageerror 与后端服务日志；注意 flux 错误走 env.notify 不一定进 console，monitor 为空不能单独据此判断 action 未执行。
2. **再落盘看数据**：用共享 debug helper 保存完整 page schema JSON（`PageProvider__getPage` 响应）与 `document.body`（或指定 scope）innerHTML 到运行期 `_tmp/e2e-debug/`，返回体积与结构摘要（topKeys / slotCount / rendererCount / fieldCount），而不是在终端 grep 片段。
3. **大文件用子 agent 完整分析**：page schema / innerHTML 可能上百 KB，交给子 agent 按结构化任务分析（定位目标按钮、统计 data-renderer/data-slot、对比工作页面），不要用片段猜测。
4. **稳定属性定位，不猜 selector**：按 `name`/`id`/`data-field`/`data-renderer`/`data-slot`/class 从 innerHTML 实际内容确认元素；DOM 定位只发生在 adapter 层，诊断脚本只用于确认状态，最终断言走 PageObject/adapter。

常见陷阱：侧边栏加载成功 ≠ 主内容区渲染完成（必须检查主内容区 error boundary）；React error boundary 文字直接出现在 DOM 中；不要依赖控制台无报错判断页面正常——须显式经错误通道断言。详细排错条目见 `e2e-testing-troubleshooting.md`。

## 平台内部参考

平台自身在 `nop-entropy-e2e/` 中有完整的 flux-test 参考实现（`_shared.ts` RPC/登录 helpers、`_crud.ts` ft 版 CRUD page helper、11 个 `*.flux-spec.ts`、`nop-entropy-e2e/scripts/e2e-server.sh` nop-ib 启动包装、`nop-entropy-e2e/scripts/run-flux-test.sh` 运行器包装）。详见 `nop-entropy-e2e/README.md`。**注意**：该文档面向平台开发者，路径和模块结构是 nop-entropy 仓库特有的。

## 相关文档

- `../00-required-reading-e2e-testing.md`
- `testing.md`（单元/集成测试）

## flux-test 运行面要点（平台实测约定）

- **打包与启用分离**：debugger 内核随 `nop-flux-debugger` JAR 分发（静态资源），ft driver 随 `nop-flux-test-support` JAR 分发；页面默认不暴露内核，测试用 `ft.evaluate('window.__FLUX_DEVTOOLS__ = true')` + hash 路由 remount 启用（`FluxRouteRenderer` 每次 mount 都会尝试装内核）。
- **页内导航规则**：`ft.goto` 目标与当前 URL 差异超过 fragment 会触发整页 reload，runner 会重注入并重跑 spec——spec 必须幂等（登录用「RPC 登录 + localStorage token + 一次 reload + 提前 return」模式）；路由切换只用 fragment-only 的 goto。
- **不要用登录表单**：会落入 shell 的 mock 兜底会话；一律页内 `fetch('/r/LoginApi__login')`。
- **mock 策略**：断言真实后端（nop-ib dev 模式改 yaml 即生效）；如需拦截，用 `nop-devtools-gateway` 的 M0 `intercept.*`（协议变更须上游先行）。
- **多 worker 并行与会话**：同一账号重复登录默认会挤下线该账号既有会话（单会话策略）——并行 worker 互踢导致间歇 `roles=[]` no-permission。e2e 并行执行需开启 `nop.auth.login.allow-multiple-sessions-same-user=true`（JVM `-D` 注入优先）；详见排障指南「同账号并行登录互踢」。
- **CLI `--spec` 可重复传参**：`--spec A --spec B` 收集为多文件批（去重排序，flux-test-server 支持）；`--dir` 仍是目录入口。批跑/复跑前先 `daemon stop`；若复现旧 bundle 请凭 daemon `GET /cache/stats`、`POST /cache/clear` 端点取证后上报）。
