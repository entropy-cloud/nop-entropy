# 2634 observability WI2 — biz action 级触达 span 补齐

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` WI2；`ai-dev/design/nop-api-core/trace-observability-design.md` §5、§8
> Related: `ai-dev/plans/2633-wi1-otel-import-scan-ci.md`（WI1，已交付 043bb0a566）

## Purpose

经 `IActionDecoratorCollector` 装饰器机制为**本地 biz 调用（非 RPC 暴露路径）与 xbiz action** 建立触达 span（属性沿用 `TraceAttributes`：bizMethod/moduleId/tenantId），消除 observability-trace WI4 仅覆盖 ROOT 入站 RPC 面、watch-only 缺口导致的触达集合假阴性。仅 span 覆盖，不建触达账本/持久化（归 WI3+）。

## Current Baseline

以下事实均已对 live repo 核验（2026-12-19）：

- 现有 biz 触达 span 仅 `TraceRpcServiceOnGraphQLInterceptor`（nop-observability，Plan 2622）：挂在 `nopRpcServiceOnGraphQL` 的 `IRpcServiceInterceptor` 链上（biz-defaults 按 `name-prefix="nopRpcServiceOnGraphQLInterceptor_"` collect），只覆盖 ROOT 入站 RPC-over-GraphQL 调用；`GraphQLEngine.makeRpcProxy` 路径拦截器链为空（既有已声明缺口）。本地 `BizObjectImpl.method_invoke`（`BizObjectManager` 分发、xBiz/XPL 内部调用）与被 biz 层直接引用的 action **不经该链，无 span**。
- `BizInterceptorModel`（xbiz `<interceptors>`）仅存在于生成模型类 `_BizModel`/`_BizInterceptorModel`（parse 面），nop-biz 无任何运行期消费代码——**不是可用挂接点**，roadmap WI2 行文中的 `BizInterceptorModel` 字样按本计划裁定改走装饰器机制（见 Key Decisions）。
- 活的挂接机制是 `IServiceActionDecorator` / `IActionDecoratorCollector`（`nop-biz/io.nop.biz.decorator`），build 期在 `BizObjectBuildHelper` 应用：xbiz `BizActionModel` 路径经 `BizObjectBuilder.buildServiceAction`（L381，本地 actions map）与 `BizModelToGraphQLDefinition.toOperationDefinition`（L97，GraphQL operation）统一 `decorateAction`；装饰后的 action 是同一实例，因此 GraphQL fetcher、`BizObjectImpl.method_invoke`、proxy 全部收口。
- Collector 装配面：`biz-defaults.beans.xml` 两处 `ioc:collect-beans by-type="io.nop.biz.decorator.IActionDecoratorCollector"`（`nopBizObjectManager.actionDecoratorCollectors` + `nopCrudBizInitializer.decoratorCollectors`）；仓内先例 collector 为 `TransactionActionDecoratorCollector`（biz-defaults 内、`ioc:default="true"` + on-bean 守卫）。
- `IActionDecoratorCollector.collectDecorator(BizActionModel, ...)` 与 `BizObjectBuildHelper.decorateAction` 均不携带 bizObjName/moduleId；但调用点均在作用域内有：`BizObjectBuilder.buildServiceAction` 有 `bizObj.getBizObjName()`/`getModuleId()`，`BizModelToGraphQLDefinition.toOperationDefinition` 有 `bizObjName` 形参，`BizObjectBuildHelper.addDefaultAction`（@BizModel bean 路径）有 `bizObj.getBizObjName()`。
- `TraceAttributes`（nop-observability）已定义 `ATTR_BIZ_METHOD`/`ATTR_MODULE_ID`/`ATTR_TENANT_ID` 与 `moduleIdFromServiceMethod`（`bizObj__action` 形状取首个 `__` 前段）、`currentTenantId()`。
- **@BizModel 注解 bean 路径（问题 a，已核验为覆盖）**：`BizObjectManager.delayInit` 收集 `bizModelBeans`（biz-defaults 按 `by-annotation=BizModel` collect）→ `GraphQLBizModels.build` 经 `ReflectionBizModelBuilder` 构建 `GraphQLBizModel` → `BizObjectBuilder.buildOperations` L348 `BizObjectBuildHelper.addDefaultAction(bizObj, gqlBizModel, collectors, ...)` → bizActions 走 `buildAction(BeanMethodAction, collectors)`、query/mutation 走 `mergeBizModel`→`buildFetcher`，均经装饰器。即 @BizModel bean（如 `DevTraceBizModel`）的 action 与 xbiz action 同链覆盖；须以测试实证（Phase 2）。
- **query loader 路径（问题 b，已核验为不覆盖）**：`BizModelToGraphQLDefinition.toBuilder`（`BizObjectBuilder.buildBizLoaders` 调用）签名无 collectors，`BizLoaderModel` 走 `IDataFetcher` 不经装饰器；`IActionDecoratorCollector.collectDecorator(BizLoaderModel, ...)` 是空 default。
- **依赖事实（问题 c）**：`nop-biz/pom.xml` 已含 `nop-observability` **compile** 依赖（WI4/WI13 Plan 2622/2630 落地，注释在案）；`nop-observability/pom.xml` 不依赖 nop-biz——无环。`scan-otel-imports` CI 门禁护栏含 nop-biz（禁 OTel import），nop-observability 为合规适配层。
- **`IServiceActionDecorator` 可达性事实（Round-1 review 核验）**：`IServiceActionDecorator` 位于 `nop-kernel/nop-core`（`io.nop.core.context.action`，仅依赖 nop-api-core 的 `IOrdered`）。`nop-observability/pom.xml` 现有依赖仅 `nop-api-core` + OTel 三件；`nop-api-core` 自身依赖只有 jakarta/jackson/slf4j，**不传递引入 nop-core**——即 nop-observability 当前编译不可达 `IServiceActionDecorator`，需为 nop-observability 新增一条对 `nop-core` 的 compile 依赖（无环：nop-core pom 无 observability 依赖；nop-core 为 JDK-only 护栏模块，不引 OTel，`scan-otel-imports` 门禁不受影响）。
- nop-observability 的 bean 文件先例：`_vfs/nop/observability/beans/app-observability.beans.xml`（`nopRpcServiceOnGraphQLInterceptor_nopTrace` 按 name-prefix 入链）。
- SQL span 先例开关：`nop.trace.sql-span.enabled`（Plan 2623）；本计划沿用同形开关。

## Key Decisions

1. **挂接机制改走 `IActionDecoratorCollector`，放弃 roadmap 行文里的 `BizInterceptorModel`**：后者 parse 后无任何运行期消费，选它需先在 nop-biz 造整套拦截器机制（更大核心面改动）；装饰器是活的、已覆盖全部调用收口点的既有机制。裁定记录于本节与 owner doc §5（Phase 3 同步），roadmap 文本不改（状态勾选由 coordinator 串行写）。
2. **依赖方向拆分：span 采集（decorator）在 nop-observability，collector 壳在 nop-biz**：`IActionDecoratorCollector` 是 nop-biz 接口，若 collector 落在 nop-observability 需要反向边 nop-observability→nop-biz，与既有 nop-biz→nop-observability compile 依赖构成 Maven 环，不可构建。落地形态：`TraceBizActionDecorator`（实现 nop-core 的 `IServiceActionDecorator`，span 创建经 `TraceFacade`/`TraceAttributes`）留在 `io.nop.observability.trace`——span 采集语义留在 observability，符合 roadmap「采集代码放 nop-observability」的实质意图；`TraceBizActionDecoratorCollector`（实现 `IActionDecoratorCollector`，读 `nop.trace.biz-span.enabled` 开关、携带 bizObjName/actionName 构造 observability decorator）落在 nop-biz（`io.nop.biz.decorator`，`TransactionActionDecoratorCollector` 同包先例），bean 注册进 `biz-defaults.beans.xml`。代价是一条新增 pom 边 `nop-observability→nop-core`（decorator 需实现 `IServiceActionDecorator`，核验不可达后新增；无环）。**已否决替代：A. collector+decorator 全部落 nop-biz**——pom 零改动，但 span 创建代码进核心模块，roadmap 偏差更大；**B. collector 落 nop-observability**——依赖环，不可行；**C. 放弃 roadmap 行文中的 BizInterceptorModel 机制**（Key Decision 1，parse 后无运行期消费者）。roadmap 偏差裁定：span 采集在 observability、因依赖方向 collector 壳在 nop-biz，本条即裁定记录，closure audit 按此核对。
3. **bizObjName 传参走 collector 接口扩展（default 方法，向后兼容）**：`collectDecorator(BizActionModel,...)` 增加携带 bizObjName 的 default 重载，三个调用点传入；不破坏既有 `TransactionActionDecoratorCollector` 等实现。已否决替代：从 BizActionModel 的 VFS location 反解 bizObjName——对 @BizModel bean/动态模型不可靠，否决。
4. **开关门控**：新开关 `nop.trace.biz-span.enabled`（缺省 true，与 sql-span 缺省行为对齐其落地语义；关闭时 collector 返回原 action 不建 span）。
5. **覆盖面如实声明**：@BizModel bean action 覆盖（Phase 2 测试实证）；BizLoaderModel loader 路径**不在本计划覆盖**（见 Out Of Scope 与 Deferred）。

## Goals

- 经装饰器机制，xbiz action 与 @BizModel bean action 在**所有**调用路径（GraphQL fetcher、`BizObjectImpl.method_invoke`、proxy）上创建触达 span，属性为 `bizMethod`（`{bizObj}__{action}`）、`moduleId`（`TraceAttributes.moduleIdFromServiceMethod` 口径）、`tenantId`（`currentTenantId()`）；异常路 `recordError`，async/同步均正确 close。
- 与 RPC 入站拦截器不重复建 span 的边界明确（本地 span 只在装饰器层，一次调用一个 action span）。
- Wiring、focused、端到端三层测试实证（含规则 #23/#25）。

## Non-Goals

- 不建触达账本、不做持久化、不绕采样器（WI3+）。
- 不覆盖 `BizLoaderModel` query loader 路径（`toBuilder` 无装饰器；见 Deferred）。
- 不改变 `TraceRpcServiceOnGraphQLInterceptor` 现有覆盖与 `makeRpcProxy` 链为空的既有裁定。
- 不做方法内/语句级粒度（roadmap 已裁定不做）。
- 不修改 roadmap 文件的 Work Item 状态（coordinator 串行写）。

## Scope

### In Scope

- nop-observability：新增 `TraceBizActionDecorator`（span 创建，`io.nop.observability.trace`）。
- nop-biz：`IActionDecoratorCollector` 增加 bizObjName 携带 default 方法；`TraceBizActionDecoratorCollector` 薄壳（开关 + 构造 observability decorator）落 `io.nop.biz.decorator`；`BizObjectBuilder`/`BizModelToGraphQLDefinition`/`BizObjectBuildHelper` 三处调用点传参（窄传参，不改装饰语义）；`biz-defaults.beans.xml` 注册 collector bean。
- nop-observability pom：新增 `nop-core` compile 依赖（唯一新 pom 边，无环，理由见 Key Decision 2）。
- owner doc：`ai-dev/design/nop-api-core/trace-observability-design.md` §5 biz 方法行更新为落地态（装饰器机制 + 覆盖面 + 开关）。
- 测试：collector 单测 + 装配接线测试 + `BizObjectImpl.method_invoke` span 断言 + @BizModel bean 路径实证。

### Out Of Scope

- BizLoaderModel loader 的 span（`toBuilder` 路径）。
- `GraphQLEngine.makeRpcProxy` 链（既有 watch-only）。
- 触达账本采集/查询/静态对拍（WI3–WI6）。

## Execution Plan

### Phase 1 - bizObjName 传参 + observability 装饰器与装配

Status: completed
Targets: `nop-service-framework/nop-biz/src/main/java/io/nop/biz/decorator/IActionDecoratorCollector.java`、`io/nop/biz/decorator/TraceBizActionDecoratorCollector.java`（新增）、`io/nop/biz/impl/BizObjectBuilder.java`、`io/nop/biz/impl/BizModelToGraphQLDefinition.java`、`io/nop/biz/impl/BizObjectBuildHelper.java`、`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml`、`nop-observability/src/main/java/io/nop/observability/trace/`（TraceBizActionDecorator 新增）、`nop-observability/pom.xml`（+nop-core）

- Item Types: `Feature | Decision`

- [x] `IActionDecoratorCollector` 增加携带 bizObjName 的 default 方法（向后兼容既有实现），`BizObjectBuilder.buildServiceAction`（传 `bizObj.getBizObjName()`）、`BizModelToGraphQLDefinition.toOperationDefinition`（传形参 bizObjName）、`BizObjectBuildHelper.addDefaultAction`/`buildFetcher`/`buildAction`（传 `bizObj.getBizObjName()`）三链路传参
- [x] nop-observability 新增 `TraceBizActionDecorator`（实现 nop-core `IServiceActionDecorator`）：span 名 `{bizObj}__{action}`，属性 bizMethod/moduleId（`TraceAttributes.moduleIdFromServiceMethod` 口径）/tenantId（`TraceAttributes.currentTenantId()`），异常 `recordError`，同步与异步路径均正确 `close`，无重复包装
- [x] nop-biz `io.nop.biz.decorator` 新增 `TraceBizActionDecoratorCollector`（实现 `IActionDecoratorCollector`，`TransactionActionDecoratorCollector` 同包先例）：`@InjectValue("@cfg:nop.trace.biz-span.enabled|true")` 读开关（`@cfg:` 前缀 + 缺省值语法，`DownloadTempReconciler` 先例），false 时返回原 action 不建 span；构造并返回 observability 的 `TraceBizActionDecorator`（携带 bizObjName/actionName）；`collectDecorator(BizLoaderModel,...)` 保持 default 空实现并在 javadoc 声明 out-of-scope（非静默缺口：这是显式裁定，不是遗漏）；属性键不重复定义，仅引用 `TraceAttributes`
- [x] `biz-defaults.beans.xml` 注册 collector bean（`ioc:default="true"`，id `nopTraceBizActionDecoratorCollector`，先例如需 on-bean/条件守卫则同形），确认被 `nopBizObjectManager` 与 `nopCrudBizInitializer` 两处 by-type collect 覆盖（CrudBizModel base 路径同样生效）
- [x] `nop-observability/pom.xml` 新增 `nop-core` compile 依赖并核对无环（nop-core 无 observability 依赖）；`scan-otel-imports.mjs` 对改动模块（含 nop-core 自身源码）不新增违例

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 三链路（xbiz action 本地 actions map、GraphQL operation、@BizModel bean 经 `addDefaultAction`）的 decoration 调用点均携带 bizObjName，grep 可核
- [x] `nop.trace.biz-span.enabled=false` 时 collector 明确跳过建 span（返回原 action），非吞异常/静默 no-op 的 placeholder 形态（跳过是显式开关语义，见 Minimum Rules #24 边界说明并附 javadoc）
- [x] **接线验证**（Minimum Rules #23）：`TestBizDefaultsBeansWiring` 同型的装配测试或 collector 单测证明 collector bean 被 `BizObjectManager` 的 by-type collect 实际收集且 `collectDecorator` 被调用（计数器/标志位断言），非仅 bean 定义存在
- [x] **无静默跳过**（Minimum Rules #24）：开关关闭路径为显式配置语义（javadoc + 配置项可 grep）；collector 对 null bizObjName 的行为有显式定义（降级为仅 action 名，不抛、不吞）
- [x] **新功能测试**（Minimum Rules #25）：collector/decorator 单测覆盖——span 属性三键断言、异常路 recordError+close、开关 off 路径、async 路径 close
- [x] `~/nop-ib/bin/ib-run check --paths <变更文件> --json` 通过（nop-biz、nop-observability 编译绿）
- [x] No owner-doc update required（owner doc 更新归 Phase 3 统一落地态改写）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 运行时实证（本地调用 / @BizModel bean / 端到端）

Status: completed
Targets: `nop-observability/src/test/java/io/nop/observability/trace/`、`nop-service-framework/nop-biz/src/test/java/io/nop/biz/`

> 执行注记：nop-biz 测试编译依赖已安装的 nop-observability 产物（WI9 曾因此 testCompile 失败，已由 `3446d9ad1a` nop-observability pom 修复）；Phase 2 若遇 nop-biz 测试编译找不到 observability 类，先经 nop-ib 刷新/安装 nop-observability 再跑 nop-biz 测试，不得误归因为本计划代码。

- Item Types: `Proof`

- [x] **本地调用 span 断言**：构造带 TraceFacade stub（记录 startSpan 属性）的最小容器/手工装配，经 `BizObjectManager.getBizObject(...).method_invoke("action", ...)` 调用 xbiz action，断言产生 span 且 bizMethod=`{bizObj}__{action}`、moduleId、tenantId 正确——证明非 RPC 暴露路径已被覆盖（本计划核心目标）
- [x] **@BizModel bean 路径实证**：测试 bean（仿 `DevTraceBizModel` 的 `@BizModel` 注解形态）经 `BizObjectManager` 构建后调用其 action，断言同样产生 span——实证 Current Baseline 中问题 (a) 的覆盖结论
- [x] **端到端验证**（Minimum Rules #22）：从本地调用入口（`method_invoke`，不经 GraphQL/RPC 入站链）到 span 结束落至 stub/`SpanSummaryBuffer` 同型出口的完整路径测试通过，证明装饰器在真实运行链上被触发而非仅单测内手工调用
- [x] **开关端到端**：`nop.trace.biz-span.enabled=false` 下同一路径不产生 span（配置语义在装配态生效，非仅单测构造）
- [x] **去重边界证明**：RPC 入站调用的预期形态是**两个可区分 span**（入站边界 span 在拦截器链、action span 在装饰器层、嵌套不重复包装）——按重叠语义裁定分支执行并写入测试注释（属性名/名称可区分即合格）；不做「仅一个 span」的不可能断言
- [x] **新功能测试**（Minimum Rules #25）：上述每项均为新增测试；现有 nop-biz/nop-observability 测试无回归
- [x] `~/nop-ib/bin/ib-run check --paths <测试文件> --json` 通过

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `method_invoke` 本地路径 span 断言测试存在且通过（含属性三键）
- [x] @BizModel bean 路径 span 断言测试存在且通过
- [x] **接线验证**（Minimum Rules #23）：上述测试从 `BizObjectManager` 真实装配链触发（非手工 new decorator），证明 bean collect → build 期 decoration → 运行期 invoke 全链连通
- [x] **端到端验证**（Minimum Rules #22）：入口到 span 出口完整路径已验证（见上 checklist）
- [x] 开关 off 的装配态测试通过
- [x] **新功能测试**（Minimum Rules #25）：新增测试清单与本 Phase 执行项一一对应，无「仅原有测试通过」的空项
- [x] No owner-doc update required（owner doc 更新归 Phase 3）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - owner doc 落地态同步与收口

Status: completed
Targets: `ai-dev/design/nop-api-core/trace-observability-design.md`（§5 biz 行）、`docs-for-ai/02-core-guides/service-layer.md`（装饰器机制如有涉及）

- Item Types: `Proof | Follow-up`

- [x] owner doc §5「biz 方法」行改写为落地态：挂接机制为 `IActionDecoratorCollector` 装饰器（含 Key Decisions 1/2/4/5 的裁定与覆盖面声明，含 BizLoaderModel 不覆盖、makeRpcProxy 既有缺口），删除「此缺口首版如实声明」的过时表述
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] doc-redundancy 棘轮：`node ai-dev/tools/scan-doc-redundancy.mjs` 无新增违例（如命中，同变更内 `--update` 收缩基线）
- [x] `ai-dev/logs/` 收口条目已更新（含 Record-note 评估结论：是否需要 bug note / lesson，含否定结论）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] owner doc §5 与 live baseline 一致（机制、开关名、覆盖面均可 grep 到对应代码/配置）
- [x] `check-doc-links.mjs --strict` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Execution Deviations（落地事实与计划文本的差异）

1. **buildFetcher serviceAction 接线缺口（运行时测试抓出，已修复）**：初版装饰器只装饰 fetcher、未同步 `field.setServiceAction(decorated)`——本地 `BizObjectImpl.method_invoke`/proxy 读 getServiceAction()，永远绕过装饰器。`TestBizTouchSpanRuntime`（Phase 2 端到端）先红后绿实证修复。这正是 Phase 2 运行时实证 vs 组件级单测分层设计的价值证据。
2. **collector null-funcModel 语义修正**：显式 actionName + null funcModel 为合法形态（标识齐即建 span），初版守卫过严，测试驱动修正。
3. **去重边界裁定**：按 plan 预设的「重叠语义裁定」分支收敛——RPC 入站调用形态为两个可区分 span（入站边界 span 在拦截器链、action span 在装饰器层，父子嵌套、属性可区分），结论记录于 `TestBizTouchSpanRuntime` javadoc；RPC 链运行时复测在本 worktree 被既有 datasource 配置缺失阻塞（`TestTraceRpcInterceptorWiring` 等 3 类为既有环境失败，differential 已证与本次变更无关）。
4. **既有环境失败 differential 证明**：撤销本计划 beans.xml 改动复跑，nop-biz 失败集合不变（run 179 failed 10 / 184 failed 10 同集合）——本计划零回归。
5. **计划编号碰撞**：另一并行会话创建了 `2634-wi12-graph-workbench-base.md`，与本 plan（`2634-wi2-biz-touch-span.md`）同号不同名；文件名可区分，编号规则按「当前最大编号+1」在并行会话下存在窗口，登记为流程 watch-only。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。关闭流程详见 plan guide 的 `When Closing The Plan` 和 `Closure Audit Rule`。

- [x] 所有 in-scope confirmed live defects 已修复（本地调用无 span 的触达假阴性缺口已闭合）
- [x] 所有 in-scope confirmed contract drifts 已收敛（owner doc §5 与 live 行为一致；BizInterceptorModel 字样裁定已记录）
- [x] 本地 biz 调用与 xbiz/@BizModel action 的 span 覆盖行为已达成且属性符合 TraceAttributes 约定
- [x] 必要 focused verification 已完成（Phase 2 三类测试 + 开关 + 去重边界）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift（BizLoaderModel 为 scope 外显式裁定，见 Deferred）
- [x] 受影响 owner docs 已同步到 live baseline（Phase 3）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（写入下方 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）collector bean 在运行时确实被 by-type collect 且装饰器在真实 invoke 链上触发（非类型系统存在），（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] `~/nop-ib/bin/ib-run check --paths <全部变更文件> --json` 通过（或 `-pl` 等价模块级验证）
- [x] `~/nop-ib/bin/ib-run test` 涉及模块（nop-biz、nop-observability）通过
- [x] checkstyle / 代码规范检查通过

## Deferred But Adjudicated

### BizLoaderModel query loader 路径 span

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: loader 是对象字段级 data fetcher（`toBuilder`/`IDataFetcher`），非 biz action；WI5 reconciliation 的 join 键是 bizMethod（`{bizObj}__{action}` 形状），loader 不在静态图 biz action 节点全集内，缺 span 不产生触达假阴性；`collectDecorator(BizLoaderModel,...)` 已是显式空 default（既有接口设计），本计划不扩大装饰器接口语义。
- Successor Required: `no`（若 WI5 实测发现 loader join 需求，由该 plan 重新裁定）

### GraphQLEngine.makeRpcProxy 拦截器链为空

- Classification: `watch-only residual`
- Why Not Blocking Closure: Plan 2622 既有裁定，与本计划无交互（本计划装饰器在 biz 层，proxy 经 `BizObjectImpl` 同样被覆盖），不新增缺口。
- Successor Required: `no`

## Non-Blocking Follow-ups

- span 名/属性聚合面（如 spanSummaries 过滤维度）是否需要为 biz action span 增加专属归类，待 WI4/WI5 查询面需求落地后评估。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2634-closure-auditor`（fresh session，未参与起草/审查/实现）
- Audit Session: plan-2634-closure-auditor
- Evidence:
  - Phase 1/2/3 全部 Exit Criteria PASS：三链路传参（BizObjectBuilder.java:381 / BizModelToGraphQLDefinition.java:97 / BizObjectBuildHelper.java:139,180）；关键接线 `buildFetcher` 同步装饰后 serviceAction（本地 method_invoke 读 getServiceAction() 的缺口已闭合，审计者独立追踪 BizObjectImpl.getAction L180-185 确认）；审计者自跑 `ib-run test`：nop-biz run 184 failed 10（全部为既有环境失败类，不在本计划变更集）、nop-observability run 115 failed 0，新测试类全绿（TestTraceBizActionDecorator 6、Collector 5、TouchSpanRuntime 4、BizDefaultsBeansWiring 2）
  - Closure Gates 全部 PASS：doc-links strict exit 0；scan-otel-imports exit 0；hollow scan（nop-biz, high）0；check-plan-checklist --strict exit 0（warning-only）；Anti-Hollow：运行链由 TestBizTouchSpanRuntime 经真实 BizObjectManager 装配触发，legacy 单参 no-op 覆写为显式裁定（javadoc 注明）非 placeholder
  - 文本一致性 PASS：plan 状态/checkbox/daily log 三方一致；Execution Deviations 逐条对照 live code 属实；Deferred 分类诚实（BizLoaderModel=toBuilder 无 collector 路径、makeRpcProxy=Plan 2622 既有 residual）
  - Deferred 项分类检查：无 in-scope live defect 被降级

Follow-up:

- - biz action span 聚合面归类维度（WI4/WI5 查询面需求落地后评估）；计划编号并行碰撞 watch-only（2634-wi12 另一会话）
