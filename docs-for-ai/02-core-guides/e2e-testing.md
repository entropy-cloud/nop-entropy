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

创建 `*.flux-spec.ts` 测试（`default async function (ft)` 形态），按上述 RPC 调用模式编写即可。后端 URL 格式与上面描述一致（`/r/{EntityName}__{action}`）。运行器与页内 driver 随 `nop-frontend-support/nop-flux-test-support` JAR 分发（参见平台参考实现的 `nop-entropy-e2e/scripts/run-flux-test.sh`）；后端启动用 nop-ib dev launcher（改 yaml 即刻生效、免打包）。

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
- **CLI `--spec` 可重复传参**：`--spec A --spec B` 收集为多文件批（去重排序，2026-12-18 起 flux-test-server 支持，见 nop-chaos-flux `docs/plans/flux-test-cli-multispec-cache-endpoints-plan.md`）；`--dir` 仍是目录入口。批跑/复跑前先 `daemon stop`（历史经验；现行 metafile 传递失效缓存理论上已自动失效 helper 变更，若复现旧 bundle 请凭 daemon `GET /cache/stats`、`POST /cache/clear` 端点取证后上报）。
