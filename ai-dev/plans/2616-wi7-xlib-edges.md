# 2616 WI7 XPL 模板/xlib 引用边（loader-ref/include）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI7（M2）；Owner design: deep-nop-analysis-design.md（ai-dev/design/nop-deep-analysis/，非链接路径注记）§4.2（「WI7 | §4.2（xlib 边属 loader-ref/include）」）
> Related: 依赖 WI4（2613）/ WI6（2615，XNode 遍历基础设施复用）
> Baseline: 2026-12-19 live 核对（真实引用形态见下）
> Review: 第 1 轮独立审查完成（2026-12-19）：两处 Major 修订吸收（c:include 真实目标全部是 .xpl，扫描不限定扩展名；夹具镜像 web.xlib 真实形态含 .xpl include）。实施期补充裁定：边提取（文件内容级事实）移至组件加载**之前**执行——注册组件模型（如 xlib）加载失败会跳过后续步骤，文件级提取不应受模型加载成败影响
> Review: 第 1 轮独立审查完成（2026-12-19）：两处 Major 修订吸收——(1) `c:include src=` 真实目标全部是 **.xpl**（web.xlib:7 等 20+ 例），扫描不限定扩展名；(2) 夹具改 `c:include src="impl_demo.xpl"`（镜像真实形态；.xpl 是注册 fileType，目标可入 collectedPaths → resolved=true 可达）。Minor：后缀集收窄为 view.xml/page.yaml/flux.yaml/.xlib（去掉无生产引用的 .xbiz/.xmeta）

## Purpose

把 XPL 模板对标签库（xlib）的引用事实入图：`xpl:lib="...xlib"` 属性与
`c:include` 引用 → `INCLUDE` 边（resource→xlib 资源），复用 WI6 的 XNode
遍历设施与 `IResourceEdgeExtractor` SPI。

## Current Baseline

- 真实引用形态（live 核对）：`xpl:lib="/nop/web/xlib/view-gen.xlib"`（`_NopCodeInheritance.view.xml` x:gen-extends/post-extends 内）、`<web:GenPage ... xpl:lib="/nop/web/xlib/web.xlib"/>`（main.page.yaml）；`c:include` 形态存在于 xlib 模板内部。
- WI6 设施可复用：`IResourceEdgeExtractor` SPI（getSupportedFileTypes+extract）、`FluxViewEdgeExtractor` 的 XNode 全树遍历/属性扫描、`resolveRelative`、collectedPaths+VFS 存在性解析基准（WI5 F5 模式）。
- xlib 文件在 collectedPaths 中以 `.xlib` 后缀出现（`/nop/web/xlib/*.xlib` 等，VFS 资源）。
- 字典 `code/edge-type` 含 `INCLUDE`(30)（WI1 全集注册）——xlib 引用按设计归 INCLUDE，无需新字典值。

## Goals

- 新增 `XlibRefEdgeExtractor`（service，实现 IResourceEdgeExtractor）：后缀 = `view.xml`/`page.yaml`/`flux.yaml`/`.xlib`：
  - XNode 路径（view.xml）：全树扫描 `xpl:lib` 属性 → INCLUDE 边 toPath=该 xlib 路径；
  - 文本路径（page.yaml/flux.yaml/.xlib）：文本扫描 `xpl:lib="...xlib"` 与 `c:include src="..."`（**不限定扩展名**——真实目标全部是 .xpl）；
  - 相对路径解析（基于所在目录，复用 WI6 resolveRelative 语义）；目标存在性（collectedPaths+VFS）→ resolved；不存在 → resolved=false（诚实信封）。
- 集成：注册为 bean，经既有 edge-extractor 分派自动生效（无新增服务代码）。
- 测试：夹具 `demo.view.xml` 增 `xpl:lib="/nop/web/xlib/demo.xlib"` 引用 + 夹具 `demo.xlib`（含 c:include 引用另一夹具 xlib）；断言 INCLUDE 边落库（xlib 引用 + xlib 内 include 链）+ resolved 语义。

## Non-Goals

- xpl 表达式内动态 lib 名（表达式域）；xlib 标签定义的符号化（XLIB_TAG kind 符号留待消费面需要时再做——字典与 kind 已就绪）；`x:gen-extends`/`x:extends` 继承链边（已被 WI2 delta-override 路径规则与 xbiz 自加载依赖覆盖，不重复建边）。

## Scope

### In Scope

- `XlibRefEdgeExtractor` + beans 注册 + 夹具 + 测试 + nop-code.md 一段。

### Out Of Scope

- XLIB_TAG 符号生成；xlib 模板内部宏调用图；WI8 查询。

## Execution Plan

### Phase 1 - 提取器 + 夹具 + 测试

Status: completed
Targets: `XlibRefEdgeExtractor`、夹具、测试

- Item Types: `Feature`

- [x] `XlibRefEdgeExtractor`（XNode 属性扫描 + 文本扫描两路；相对解析；resolved 语义见 Goals）
- [x] 夹具：`demo.xlib`（含 `c:include src="inc.xlib"`）+ `inc.xlib`；`demo.view.xml` 增 `xpl:lib` 引用
- [x] 测试断言：(a) view→demo.xlib INCLUDE 边 resolved=true；(b) demo.xlib→impl_demo.xpl 链边（.xpl 目标）；(c) 不存在目标 → resolved=false；(d) 既有断言零回退

Exit Criteria:

- [x] 测试 (a)–(d) 全绿
- [x] **接线验证**：INCLUDE 边 toPath 指向 collectedPaths 中真实 xlib 资源
- [x] **无静默跳过**：目标不存在 → resolved=false 显式落库
- [x] Owner doc 更新（nop-code.md xlib 边段）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：DSL 资源遍历 → xpl 引用提取 → INCLUDE 边落库 → DAO 回读
- [x] focused verification：新增断言全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：边由资源内引用事实驱动
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### XLIB_TAG 符号生成

- Classification: `optimization candidate`
- Why Not Blocking Closure: 标签定义符号无当前查询消费方（WI8 查询以边为主）；kind 与字典已就绪，需要时零成本补
- Successor Required: `no`

## Non-Blocking Follow-ups

- xpl 表达式内动态 lib 名（表达式域）。

## Closure

Status Note: xlib 引用边全链落地（双路提取/相对解析/三态 resolved）；独立审计 6 门全 PASS + 独立复跑绿（TestXlibRefEdges 与 TestFluxViewEdges 均 0 失败——WI6 零回归确认）；审计 2 Minor（2616 计划号撞号、design 目录注记 stale）已处理后者并记录前者。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - Gate 1–6 全 PASS（双路提取/后缀集/beans/夹具镜像 web.xlib/集成前置 ordering git diff 核实/docs+工具）
  - 独立复跑：nop-ib fresh fork job-mxtrrmlv-2 exit 0——TestXlibRefEdges run=1 failed=0 且 TestFluxViewEdges run=1 failed=0（WI6 零回归）
  - 工具：check-plan-checklist --strict exit 0；scan-hollow 0 findings；check-doc-links --strict exit 0（5068 files）
  - 路径治理：WI5 审计 agent 引入的捏造路径（ai-dev/design/nop-deep-analysis/... 于 source-anchors:136 与 plan 2614 Source）已修正为非链接注记（docs-for-ai 边界规则），目录指向经 F2 核实为 ai-dev/design/nop-deep-analysis/
  - 意外删除事件：docs/roadmaps/deep-analysis-roadmap.md 曾于会话中被外部因素删除（非本任务脚本），已 git restore + 重新勾选（WI6 提交时）
