# Observability Analysis Fusion Roadmap（trace × 静态分析融合）

> 状态约定同 `ai-dev/backlog/observability-trace-roadmap.md`：工作项粒度对应一个
> 可独立交付的 plan（2–6 phases）；完成以 checkbox 勾选为准，勾选以独立审计通过为前提。

## 目的

observability-trace-roadmap（15/15 已交付）落地了 APM 级 trace 底座；deep-analysis-roadmap
落地了静态资源/血缘图（WI1–5）。两条线目前零打通。本 roadmap 补上"trace 作为分析武器"
的第二层：**静态↔动态 reconciliation**（死模型/死方法的动态实证）与**测试期全量触达账本**
（覆盖率语义），外加一处 trace 底座的 CI 门禁欠账。

参照基准（外部 legacy 分析体系的成熟形态）：解释器全事件 trace、零插桩覆盖率（.exec union）、
动静对拍引擎（静态声明点 vs 实际执行差集多归因）、覆盖率战役工具（四态普查/ratchet）。
设计哲学对齐：分析结果显式声明盲区，不宣称 proven+complete。

## 框架复用（不得重建的能力）

- trace 底座：`TraceFacade`/`SpanSummaryBuffer`（nop-observability）、`TraceAttributes`（bizMethod/moduleId 属性已在 span 上）
- 静态图：deep-analysis 已交付的 `NopResourceDependency` + biz/orm 节点 + GraphQL 查询面（WI1–5）
- 全量采集通道：`nop-devtools-recorder` 的 RecordingServiceBoundaryCollector（roadmap 已定位为"开发期深录制补充通道"，本 roadmap 将其扩展为触达账本）
- 诊断面范式：`DevTraceBizModel`/`DevStatBizModel` 的 `@Auth(roles="admin")` GraphQL BizModel
- CI 门禁范式：`compliance.yml` 的 `duplicate-error-codes` job + `ai-dev/tools/check-duplicate-error-codes.mjs`
- 方法内/语句级粒度：**不做**（Java 生态需字节码增强，成本远超收益；维持 javaagent 部署期可选增强的既有裁定）

## 工作项

### M1 — 底座欠账与采集补齐

- [x] WI1 零依赖门禁入 CI：`scan-otel-imports.mjs` 接入 `.github/workflows/compliance.yml`（新增 `otel-import-scan` job，与 `duplicate-error-codes` 同构），核心模块 OTel import 出现即失败（Owner: `ai-dev/design/nop-api-core/trace-observability-design.md` §3.2；deps: 无）
- [x] WI2 biz action 级触达 span 补齐：经 `BizInterceptorModel` 挂接本地 biz 调用（非 RPC 暴露路径）与 xbiz action 的触达记录，消除现有 watch-only 缺口导致的触达集合假阴性；span 属性沿用 TraceAttributes（bizMethod/moduleId/tenantId）（Owner: `ai-dev/design/nop-api-core/trace-observability-design.md` §5；deps: 无）

### M2 — 测试期全量触达账本

- [x] WI3 触达账本采集：扩展 nop-devtools-recorder，录制会话内**绕过采样器**全量记录 biz action / 模型资源触达（不含方法内粒度），落为持久化 union 账本（内存/文件二态，内容寻址可复用 blob 惯例）；生产采样路径不受影响（Owner: 本 roadmap §2；deps: WI2）
- [x] WI4 账本查询面：账本的 GraphQL 查询（touched 集合按 biz/模型维度汇总、按录制会话过滤、union/merge 多会话）（deps: WI3）

### M3 — 静态↔动态 reconciliation

- [x] WI5 DeadSurfaceBizModel：WI3 全量触达账本（dataSource=full，采样通道经语义纪律裁定排除——未见≠没发生）⋈ deep-analysis 静态图 biz/模型节点全集，输出三态——touched / untouched / **静态有入边但运行期零触达**（死方法/死模型动态实证）；name-join 失配（bizMethod 与静态节点对不上）如实落 unresolved 通道，不猜测（Owner: 本 roadmap §3；deps: WI4）
- [ ] WI6 缺口报告：三态结果 + 未解析 join 清单封装为结构化 finding（对齐诚实信封纪律：显式声明采集窗口、采样配置、join 失配率），可作为 KMS 侧 analysis-finding 对象导入（deps: WI5）

### M4 — 展示与后续（裁定挂起项）

- [ ] WI7 分析控制台合并立项：DevTrace 瀑布图（spanSummaries/getTrace 渲染）与三态看板并入 deep-analysis-roadmap WI12 的图工作台（同一前端工作流，不单开页面）——本工作项仅登记对接关系，前端交付归 deep-analysis WI12（deps: WI5；deep-analysis WI12 未启动前本项不启动）
- [ ] WI8 覆盖率战役工具（挂起）：四态普查/门禁 ratchet 类工具依赖 WI3 账本的数据积累，账本落地后按需评估；本项仅为登记占位，启动需重新裁定（deps: WI4）

## 依赖图

```mermaid
graph TD
  WI1
  WI2 --> WI3 --> WI4 --> WI5 --> WI6
  WI5 --> WI7
  WI4 --> WI8
```

## 跨领域关注点

- **语义纪律**：采样 trace 不得用于"从未触达"类结论（未见 ≠ 没发生）；此类结论只出自 WI3 全量账本，查询面需标注数据来源（采样/全量）与采集窗口。
- **诚实信封**：reconciliation 结果必须携带 join 失配清单与采集盲区声明；报告不得宣称 proven+complete。
- **性能隔离**：全量账本仅在录制会话（测试期）开启；生产路径只经采样器，`SpanSummaryBuffer` 有界不变。
- **零依赖原则**延续：新增采集代码放 nop-observability/nop-devtools-recorder，核心模块不加依赖。
- 与 KMS 的对接（finding 导入）沿用 kms 仓 roadmap M3 的 evidence-uri/anchor 协议，本仓不实现 KMS 侧。
