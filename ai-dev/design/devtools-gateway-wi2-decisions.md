# DevTools 网关 WI2 设计决策（plan 2597）

> 记录架构决策与使用契约；代码层事实以源码为准（`nop-dev-tools/nop-devtools-gateway`）。

## D1 织入面选择：IServiceAction 装饰器（nop-core 既有 SPI）

- **选**：`ServiceBoundaryActionDecorator implements io.nop.core.context.action.IServiceActionDecorator`（nop-core 既有接口 + `MultiServiceActionDecorator` 组合语义）。
- **理由**：零 protected-area SPI 变更（AGENTS.md `nop-api-core`/框架核心 plan-first 红线）；biz/GraphQL 装配链天然消费该 SPI（先例 Transaction/CacheActionDecorator）。
- **拒绝**：`IGraphQLHook`（观察型语义，无法承载阻塞等待 resolve）；`IRpcServiceInterceptor`（CompletionStage 异步契约与 WI1 引擎同步阻塞语义不兼容，独立 successor）；字节码织入（仓库无既有 AOP 基建）。

## D2 服务名解析归宿主

`IServiceAction#decorate` 不携带服务名。装饰器依赖 `ServiceNameResolver`（宿主注入，返回 null = 不参与织入，快速路径）。宿主接线（nop-biz `IActionDecoratorCollector` 注册）为显式 Non-Goal（宿主集成 WI）。

## D3 显示快照与 patch 目标分离（B1 裁定）

`InterceptFrameEngine` 双载荷形态：帧显示走 `displayValue`（`ValueSnapshotGuard` 截断快照，截断标记内嵌 `_devtoolsTruncated` 节点，不触碰 M0 payload `additionalProperties:false`），patch/MODIFIED 走 `patchTarget`（真实对象）。截断不影响 modify 生效、业务返回值不被快照污染。WI1 单载荷签名保留并委托。

## D4 interactionId 默认语义 = traceId

仓库无 spanId/OpenTelemetry；`IServiceContext` 静态类型不继承 `IContext`，运行时上下文均为 BaseContext 子类——按 `instanceof IContext` 取 `getTraceId()`，不可用则无 interactionId。前端 §10.3 时间轴以同键关联。会话级显式映射待 WI4 裁定。

## D5 同步面有界阻塞（§11 偏差裁定）

`IServiceAction#invoke` 为同步契约：织入面在业务线程内有界阻塞等 resolve（默认 3000ms，runtime `interceptTimeoutMs` 构造参数），未命中/无会话零阻塞。异步编排 + 独立线程池为 optimization successor。

## D6 多会话单目标投递（N2 裁定）

注册表保持 WI1 全局共享语义；phase 帧投递给最近 attach 且未关闭会话（`DevToolsSessionManager.latestAttached()`，O(1) volatile 读）。

## D7 非 Map result 的 modify 降级（M3 裁定）

WI1 patch 引擎单层 Map 语义；after 帧 resolve=modify 而 result 非 Map 时，边界层捕获 `PATCH_INVALID` → 出站 `intercept.degraded`（reason=`patch-target-not-object`）+ 审计环记录 + 放行原 result（业务不失败、决议不静默）。

## D8 协议扩展（M0 红线处置）

新增网关侧查询方法 `intercept.auditQuery` / `correlate.spansQuery`（devtools:debug gating）：已回写 flux 仓库 M0 `methods.schema.json`（methods 枚举 + 2，minItems 9→11，新增四 definitions）与共享 `fixtures.json`，Java 模块测试资源快照同步、两端符合性用例更新；前端 vitest 符合性面同步在 flux 仓库 roadmap 台账登记（前端消费方接线归 WI4）。
