# 2612 WI3 GraphQL 查询面扩展（getResourceDeps / getReverseResourceDeps / getDeltaOverrides）

> Plan Status: completed
> Last Reviewed: 2026-12-18
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI3（M1）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §2 L3 / §5 查询包络约束
> Related: 依赖 WI1（2610 completed）/ WI2（2611 completed）

## Purpose

把资源依赖图暴露为 GraphQL 查询面：`getResourceDeps`（正向依赖）、
`getReverseResourceDeps`（反向被依赖）、`getDeltaOverrides`（Delta 覆盖关系），
复用 BizModel 机制，**不复用** `exportGraph` 的 50000 边截断通道（设计 §5）。

## Current Baseline

（2026-12-18 live repo）

- WI1/WI2 落地：`NopResourceDependency` 实体（LOADER_REF + DELTA_OVERRIDE + load-failure self-edge），`ResourceDependencyIndexService` 可构建并增量维护边集合。
- 既有 BizModel：`NopResourceDependencyBizModel`（codegen 生成的 CrudBizModel）；主索引面 `NopCodeIndexBizModel`（exportGraph :336 等，50000 截断通道经 `CodeRelationGraphLoader`，本 plan 不触碰）。
- 无资源图查询方法（getResourceDeps/getReverseResourceDeps/getDeltaOverrides 全仓 grep 无命中）。
- 包络约束（设计 §5）：资源/血缘查询单独走**有界出口**（每页硬上限 + 分页），不得复用截断契约。

## Goals

- 新增 `NopCodeResourceGraphBizModel`（`@BizModel("NopCodeResourceGraph")`）三个 `@BizQuery`：
  - `getResourceDeps(indexId, path, limit)`：fromPath=path 的边（正向依赖），按 toPath 排序；
  - `getReverseResourceDeps(indexId, path, limit)`：toPath=path 的边（反向被依赖），按 fromPath 排序；
  - `getDeltaOverrides(indexId, path, limit)`：path 的 Delta 覆盖关系——fromPath 或 toPath 命中且 edgeType=DELTA_OVERRIDE 的边，按 layerPriority 排序（覆盖链视角）。
- 有界出口：limit 缺省 100、硬上限 `@cfg:nop.code.resource-index.query-limit|1000`，超限抛 `ERR_CODE_QUERY_LIMIT_EXCEEDED`（新增于 NopCodeErrors，fail-fast 与 WI1 包络纪律一致）；indexId/path 必填校验同径；返回轻量 DTO（fromPath/toPath/edgeType/deltaLayer/layerPriority/resolved/heuristic/extractorId）。
- `@Auth(roles = "admin")`（审查裁定：对齐 NopCodeIndexBizModel 既有角色惯例；测试 enableActionAuth=false 不受影响）；纯查询 BizModel 无 xbiz（SiteMapApiBizModel 先例）；DAO 经注入 IDaoProvider 访问实体（不 setEntityName）。

## Non-Goals

- k 路径查询/影响分析（WI8/WI9）；跨 Java/模型层传播（WI8+）；UI（WI12+）。

## Scope

### In Scope

- `nop-code-service` 新增 `NopCodeResourceGraphBizModel` + 返回 DTO。
- 单元测试：经 GraphQL 引擎 rpc 形态（参照 `TestCodeIndexExporterE2E.rpc` 模式）或直接 BizModel 调用，三查询各有断言 + limit 超限 fail-fast 断言。

### Out Of Scope

- `NopCodeGraphBizModel` 统一聚合面（跨层查询属 WI8+ 再建）；前端页面。

## Execution Plan

### Phase 1 - 查询面 + 测试

Status: completed
Targets: `nop-code-service`（新 BizModel + DTO + 测试）

- Item Types: `Feature`

- [x] DTO `ResourceDependencyEdgeDto`（轻量字段集，见 Goals）
- [x] `NopCodeResourceGraphBizModel` 三查询（DAO eq 查询 + 排序 + limit 缺省/硬上限 fail-fast；indexId+path 必填校验）
- [x] beans.xml 注册（对齐 `_service.beans.xml` 既有 BizModel 惯例）
测试数据复用 WI2 夹具 `resdep-models`（含 `_delta` 覆盖资源）；经 GraphQL rpc 形态（`NopCodeResourceGraph__getResourceDeps` 等，参照 TestCodeIndexExporterE2E.rpc）。建索引后 (a) getResourceDeps 返回 child 的 LOADER_REF 出边；(b) getReverseResourceDeps 返回 base 的入边（含 DELTA_OVERRIDE 来源）；(c) getDeltaOverrides 返回 L001/L002 覆盖边按 layerPriority 排序；(d) limit 超硬上限抛错；(e) delta-override 孤儿边 resolved=false 可查

Exit Criteria:

- [x] 测试 (a)–(e) 全绿
- [x] **接线验证**：查询面读取的是 `NopResourceDependency` 实体表（非内存集合）
- [x] **无静默跳过**：超限 fail-fast 抛错而非截断
- [x] Owner doc：`docs-for-ai/03-modules/nop-code.md` 查询面清单加三查询（一段式，含 limit 语义）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：索引构建 → GraphQL 查询回读三面（正向/反向/覆盖）
- [x] focused verification：新增测试全绿 + 既有 8 用例零回退
- [x] 无静默降级
- [x] Owner docs 已同步（nop-code.md）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：BizModel → DAO → 实体表链路连通
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- 游标分页深翻页（设计 §5 的完整有界分页协议）在 WI12 图工作台按需扩展；本 plan limit 出口已满足查询面最小闭环。

## Closure

Status Note: 三查询（正向/反向/Delta 覆盖）落地并有界 fail-fast；rpc 形态真接线验证 + limit 错误路径测试 2/2 绿（audit 独立复跑 job 125 确认）；不复用 exportGraph 截断通道。audit 条件（提交 + Closure 块填写）在本提交内满足。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - Gate 1 实现 PASS（三 @BizQuery/@Auth(admin)/limit 包络/错误码 NopCodeErrors:19/DTO 映射/beans 注册 :9）
  - Gate 2 测试 PASS（rpc 真引擎 + _cases 产物；audit 独立复跑 run:2 failed:0）
  - Gate 3 Anti-Hollow PASS（BizModel→IDaoProvider→实体表链路；无 CodeRelationGraphLoader 引用；scan-hollow 0 findings）
  - Gate 4 Docs PASS（nop-code.md 查询面段落 + check-doc-links --strict exit 0）
  - Gate 5 工具 PASS（check-plan-checklist --strict exit 0）
  - Gate 6 Deferred 诚实 PASS（游标分页归 WI12 follow-up）
  - 全模块既有测试零回退（本 WI 仅新增，无既有断言改动）
