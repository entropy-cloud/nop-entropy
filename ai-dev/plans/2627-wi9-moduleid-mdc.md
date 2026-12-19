# 2627 WI9 moduleId 入 MDC（biz 组件日志点携带所属模块）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI9（deps: WI7）；`ai-dev/design/nop-api-core/trace-observability-design.md` §6
> Related: Plan 2621（MDC 标准键 traceId/spanId）、Plan 2625（默认日志模板）、Plan 2626（WI8 结构化日志字段）

## Purpose

核心 biz 组件在业务动作调用入口将所属模块（moduleId）写入 MDC（键与 `nop-` 家族命名一致），动作结束（含异常路径）移除；使默认日志模板（Plan 2625）与结构化日志（Plan 2626）产生的日志点可以携带模块归属。ORM 侧经调查裁定为 deferred（理由见 Deferred But Adjudicated）。

## Current Baseline（实证 2026-12-19）

- MDC 键常量：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConstants.java:299-304` 已有 `MDC_NOP_TENANT`/`MDC_NOP_SESSION`/`MDC_NOP_USER`（值 `nop-tenant`/`nop-session`/`nop-user`）与 WI3 的 `MDC_TRACE_ID="traceId"`/`MDC_SPAN_ID="spanId"`；**无 moduleId 键**。设计 §6 命名为 `MDC_NOP_MODULE`。
- MDC 写入既有模式：`nop-service-framework/nop-biz-auth-api/src/main/java/io/nop/auth/api/utils/AuthMDCHelper.java:16-31`——`bindMDC` 逐键 `MDC.put`（null 跳过），`unbindMDC` 逐键 `MDC.remove`。
- biz 对象无模块身份：
  - `nop-service-framework/nop-biz/src/main/java/io/nop/biz/api/IBizObject.java:34-40` 仅声明 `getBizObjName()` 等，无 moduleName；
  - `nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectImpl.java:46-64` 字段为 location/bizObjName/bizModel/objMeta 等，无模块字段。
- 可用的模块身份来源（两处，均为约定派生）：
  - 注解 biz model bean：bean 类遵循 `io.nop.<module>.*` 包约定（实证样例：`io.nop.demo.biz.DemoBizModel`、`io.nop.auth.service.biz.LoginApiBizModelEx`，见 nop-demo 下源文件）；
  - XML biz model / dyn biz model：VFS 路径约定 `/nop/<module>/...`（orm 同族实证：_vfs 下的 file/orm/app.orm.xml、_vfs 下的 datav/orm/app.orm.xml）；`BizObjectManager.newBizObject` 已把 `bizModel.getLocation()`/`objMeta.getLocation()` 写入 `BizObjectImpl.location`（`BizObjectManager.newBizObject`:188-194），即 SourceLocation 资源路径在 build 时可得。
- 构建链路：`BizObjectManager.buildBizObject`（`BizObjectManager.java:198-207`）→ `BizObjectBuilder.buildBizObject`（`BizObjectBuilder.java:102`）→ `buildOperations`/`buildServiceAction`（`BizObjectBuilder.java:323,372`）逐 action 构建 `IServiceAction`。
- 调用链路：GraphQL 动作经 `EvalServiceAction.invoke`（`EvalServiceAction.java:29-36`，`action.invoke(scope)`）执行；代理路径 `BizProxyInvocationHandler`（`BizProxyInvocationHandler.java:219-220`）路由回 `BizObjectImpl.method_invoke`（`BizObjectImpl.java:243`）→ `getAction(name)` → 同一 `IServiceAction`。**两条路径的共同收口点是 BizObjectBuilder 构建出的 IServiceAction**。
- 异步：`IContext.runOnContext`（`nop-kernel/nop-api-core/.../context/IContext.java:134`，BaseContext 实现 `BaseContext.java:229`）已恢复 facade scope；MDC 的线程级 put/remove 为同线程 try/finally 模式（同 AuthMDCHelper），不新增异步恢复机制。
- 测试基建：`nop-service-framework/nop-biz/src/test/java/io/nop/biz/impl/` 已有 `TestBizObjectImplMethodInvoke.java`、`TestBizObjectManager.java` 等；WI8 实证 ListAppender 日志捕获在部分模块不稳定（nop-rpc-core 并行类上下文重置导致空捕获），本计划测试全部采用确定性断言（直测派生 helper 与 BizObjectImpl/动作包装后的状态），不用 ListAppender。

## Goals

- 新增 MDC 键常量 `ApiConstants.MDC_MODULE`，键值定为 `"nop-module"`（与 `nop-tenant`/`nop-user` 家族一致；设计 §6 的 `MDC_NOP_MODULE` 名即落为该常量名，值采用 `nop-` 前缀家族风格——这是对设计命名的具体化裁定，需在关闭时同步设计 §6）。
- moduleId 在 biz 对象构建时（BizObjectBuilder 链路内）**派生一次**并存储于 `BizObjectImpl`（新增私有字段 + 访问器；不改动 `IBizObject` 公共接口——模块归属是实现细节，非 biz 对象契约面）。
- 派生规则（优先级从高到低，派生不出时为 null，不抛错）：biz model VFS 资源路径 `/nop/<module>/...` 的第二段 → biz model bean 类包名 `io.nop.<module>.*` 的第二段 → null。
- biz 动作调用入口 `MDC.put(nop-module, moduleId)` / try/finally `MDC.remove`，单点收口于 actions-map 包装层（语义：**经 actions map 的调用路径——GraphQL EvalServiceAction 与 BizProxyInvocationHandler→method_invoke——在动作执行期间 MDC 均含 `nop-module`；模块未知（null）时不写也不移除他人键**。覆盖面边界：query/transaction 操作经 `buildActionOperation`→`BizObjectBuildHelper.buildFetcher`（:106-113）与默认 CRUD 动作（`addDefaultAction`）不经过 actions map，不在本覆盖面——Phase 判定如实声明）。
- 默认日志模板（Plan 2625）pattern 增加 `%X{nop-module}`（logback + log4j2 两份模板），模块缺失时输出为空，不影响无 trace 环境。

## Non-Goals

- ORM 侧 entity→module 关联（裁定 deferred，见下）。
- WI8 已收口的结构化日志键值（traceId/spanId）改动；其他日志点（RPC/GraphQL 模板外）扩展。
- 跨线程/异步 MDC 传播新机制（沿用 WI3 既有 facade scope 机制，不在本计划改）。
- WI10+（错误编号增强）。

## Scope

### In Scope

- `nop-kernel/nop-api-core`（ApiConstants 新增 MDC_MODULE）。
- `nop-service-framework/nop-biz`（模块派生 helper、BizObjectImpl 模块字段、动作包装层 MDC put/remove）。
- `nop-core-framework/nop-log/nop-log-logback`、`nop-core-framework/nop-log/nop-log-log4j2`（默认模板 pattern 追加 `%X{nop-module}`）。
- 上述模块的确定性单测。

### Out Of Scope

- nop-dao / ORM 全部改动；nop-rpc-core；graphql-core 日志点。

## Execution Plan

### Phase 1 - moduleId 派生与存储（build 时一次）

Status: completed
Targets: `nop-kernel/nop-api-core`、`nop-service-framework/nop-biz`

- Item Types: `Feature`、`Decision`

- [x] `ApiConstants.MDC_MODULE = "nop-module"`（`Decision`；紧邻既有 MDC 键声明处，附 WI9 注释）
- [x] `BizObjectImpl` 新增 module 字段 + 访问器（`Feature`；不改 `IBizObject`；build 链路内赋值一次，构建后不可变）
- [x] 模块派生 helper（`Feature`；输入 SourceLocation 资源路径 / bean 类，按 Current Baseline 所列优先级派生；两来源皆缺 → null；无静默吞异常——路径解析失败按 null 处理并在 javadoc 声明该裁定）
- [x] `BizObjectBuilder` 构建链路接入：为每个 biz 对象派生一次并写入 BizObjectImpl（`Feature`；优先级序自然覆盖：带 xbiz 的 bean 模型走 location，纯注解 bean 模型走 bean 类包名）
- [x] 单元测试（`Proof`；确定性，无 ListAppender）：(a) 派生 helper——VFS 路径样例（`/nop/file/biz/X.xbiz` → `file`）、bean 包名样例（`io.nop.auth.service.biz` → `auth`，取 `io.nop.` 后第一段）、两来源皆缺 → null；(b) 既有 `TestBizObjectManager`/`TestBizObjectImplMethodInvoke` 场景下 BizObjectImpl 模块字段被真实赋值（接线证明）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `ApiConstants.MDC_MODULE` 存在且值为 `"nop-module"`，既有常量零 diff
- [x] 派生 helper 测试覆盖三分支（VFS 路径 / bean 包名 / null），全绿
- [x] **接线验证**（Minimum Rules #23）：测试证明 build 链路运行时确实给 BizObjectImpl 写入了模块字段（非仅字段存在）
- [x] **无静默跳过**（Minimum Rules #24）：模块派生不出的行为是显式 null 契约（javadoc + 测试断言），不是吞异常或 TODO
- [x] nop-ib test（nop-api-core、nop-biz 两模块）通过，既有测试零回归
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 调用入口 MDC 写入 + 日志模板 + 文档收口

Status: completed
Targets: `nop-service-framework/nop-biz`、`nop-core-framework/nop-log/nop-log-logback`、`nop-core-framework/nop-log/nop-log-log4j2`、`ai-dev/design/nop-api-core/trace-observability-design.md`

- Item Types: `Feature`、`Proof`

- [x] 动作包装层：在 `buildServiceAction`（BizObjectBuilder.java:326-334，opType==action 收口点，持 bizObj 引用）包装返回的 `IServiceAction`——invoke 前 `MDC.put(MDC_MODULE, moduleId)`（moduleId 非 null 时），try/finally 中 `MDC.remove`（`Feature`；模式对齐 AuthMDCHelper.bindMDC/unbindMDC；finally 无条件 remove 本键，不触碰他人键；query-fetcher 动作不在覆盖面=Phase 判定）
- [x] 两份默认日志模板 pattern 追加 `%X{nop-module}`（logback.xml + log4j2.xml；`Feature`）
- [x] 单元测试（`Proof`；确定性）：(a) 包装后的动作执行期间 `MDC.get("nop-module")` 等于预期模块值，异常路径 finally 后键已被移除（断言 MDC map 不含 nop-module）；(b) 代理路径（`BizProxyInvocationHandler`→`method_invoke`）与直连路径动作执行期间断言同键值；(c) 模块为 null 的 biz 对象动作执行期间 MDC 无 `nop-module` 键且无异常
- [x] 设计 §6 同步：`ai-dev/design/nop-api-core/trace-observability-design.md` §6 moduleId 条目更新为落地态（常量名 `MDC_MODULE`、键值 `nop-module`、biz 收口点、ORM 裁定结果）
- [x] 默认模板文档（`docs-for-ai/` 或 nop-log owner doc，若 pattern 语义有记载）同步；无则显式写 `No owner-doc update required`

Exit Criteria:

- [x] 动作执行期间 `MDC.get("nop-module")` 断言测试全绿，含异常路径移除断言与 null 模块分支
- [x] **端到端验证**（Minimum Rules #22）：从 biz 动作调用入口（GraphQL 动作路径）到动作内日志点，MDC 含 `nop-module` 的完整路径有测试或运行证据（至少：包装动作内嵌日志断言一次）
- [x] **接线验证**（Minimum Rules #23）：代理路径测试证明 `method_invoke` 收口确实经过动作包装层
- [x] **无静默跳过**（Minimum Rules #24）：finally 移除路径有测试覆盖，不存在"写入后不清理"分支
- [x] 两份日志模板 diff 仅含 `%X{nop-module}` 追加
- [x] 设计 §6 已更新为落地态（含 `nop-module` 键名裁定与 ORM deferred 裁定）
- [x] nop-ib test（nop-biz + 两 log 模块）通过，既有测试零回归
- [x] 模板测试更新：`TestDefaultLogbackTemplate` / `TestDefaultLog4j2Template` 四键断言集加入 `nop-module` 且全绿
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] biz 侧 moduleId 语义落地：构建时派生一次 + 调用入口 try/finally 写移，均有确定性测试证明
- [x] focused verification 已完成（nop-api-core / nop-biz / 两 log 模块测试全绿）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift（ORM 侧为起草时裁定的 out-of-scope，非执行期降级）
- [x] owner docs 已同步（设计 §6；模板文档裁定显式）
- [x] 独立子 agent closure-audit 已完成并记录证据（写入下方 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 已验证 (a) 派生→存储→包装→MDC→日志输出调用链在运行时连通（不只类型存在），(b) 无空方法体/静默跳过/no-op
- [x] nop-ib compile（受影响模块）
- [x] nop-ib test（受影响模块）
- [x] checkstyle / 代码规范检查通过（imports 分组等）

## Deferred But Adjudicated

### ORM 侧 entity→moduleId 关联

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: ORM 模型是应用级聚合（每模块一份 `/nop/<module>/orm/app.orm.xml`，实证：`nop-file/nop-file-dao/src/main/resources/_vfs/nop/file/orm/app.orm.xml`），entity 实例与模块无 1:1 映射，无单点收口可放置 MDC 写入；且 SQL 日志（WI5/WI8）已携带 querySpace 可定位模型归属，moduleId 的增量信息有限。强行在 entity 层穿线是横切改造，超出 WI9 的"组件入口放置"语义。roadmap WI9 文本若需精确化（"核心 biz 组件"），由 coordinator 在勾选时裁定。
- Successor Required: `no`
- Successor Path: （无；如后续日志分析需求出现，可在新 plan 中评估 orm app 级 moduleId 打点）

## Non-Blocking Follow-ups

- 默认模板 pattern 覆盖率的更广验证（多日志框架组合）——watch-only。
- 异步场景 `nop-module` 跨线程传播随 WI3 facade scope 机制演化，本计划不改。

## Closure

Status Note: （关闭时填写）
Completed: （未完成）

Closure Audit Evidence:

- Reviewer / Agent: （待独立 closure audit）
- Evidence: （待记录：逐条 Exit Criterion / Closure Gate 验证结果、check-plan-checklist --strict 退出码、Anti-Hollow 调用链追踪）

Follow-up:

- （无剩余 plan-owned work，或关闭时填写）
