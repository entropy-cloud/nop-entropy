# 2638 WI14 Delta 覆盖矩阵与影响分析面板

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI14（M4，对标 cobol data coupling 矩阵 / impact 面板）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §5 视图表
> Related: 依赖 WI12（2635 completed）、WI9（2618 completed）；下游 WI15
> Review: 第 1 轮独立对抗性审查完成（2026-12-19，verdict executable-as-is，4 处吸收）：①`getDeltaMatrix` 内 DELTA_OVERRIDE 用 service 层字面量（`"DELTA_OVERRIDE"`，与 getDeltaOverrides 查询一致）——禁止引用生成的 `_NopCodeDaoConstants.EDGE_TYPE_DELTA_OVERRIDE="10"`（陈旧字典发散值），代码注明；②矩阵查询必须 `order by toPath`（行界+total 语义确定性）；③ENDPOINTS 增 `matrix`/`impact` 两键（impact=/r/NopCodeResourceGraph__getTraceImpact，注意与现有 trace=findTracePath 不同端点）；④toImpactView 的 depth 为可选键（getTraceImpact 非 ImpactedNode 回退分支无 depth），面板落位定为可折叠底部抽屉（避开 #detail 右侧 overlay），前端对 maxHops≤12/limit≤1000 镜像 fail-fast。夹具核：resdep-models _delta L001/L002 产 2 条 basePath（child 跨两层 resolved、orphan unresolved）足够测试。

## Purpose

在工作台上补齐两个分析面板：**Delta 覆盖矩阵**（哪些 Base 模型被哪些层覆盖，`getDeltaOverrides`
的聚合视图）与**影响分析面板**（`getTraceImpact` 的方向语义可视化 + riskLevel 展示）。

## Current Baseline

（2026-12-19 live 核对）

- 后端已齐：`getDeltaOverrides(indexId, path, limit)`（DELTA_OVERRIDE 边，按 layerPriority 排序，
  path 命中正/反向）与 `getTraceImpact(indexId, path, direction, maxHops)`（双向传播 + 方向选择，
  down=upstream 列表，riskLevel 双向计算）。**均为单 path 查询，无矩阵聚合出口**。
- WI12 工作台已落地（分区加载/着色/legend/血缘聚焦/全息卡）；data.js 纯函数层 + node 测试 13/13。
- 前端表格组件：工作台为纯手写 HTML/JS（无 UI 框架依赖），矩阵用原生 table 渲染（对齐全息卡
  fields 表先例）。

## Goals

- 后端：`getDeltaMatrix(indexId, limit)`——聚合所有 DELTA_OVERRIDE 边为矩阵行（basePath、
  覆盖层列表、每层一条含 layerPriority/deltaLayer/existence），有界出口（limit 包络 fail-fast，
  与既有纪律一致），不做无界全量。
- 前端：Delta 矩阵面板（行=basePath、列=Delta 层，单元格=覆盖状态；点行高亮图上节点）+
  影响面板（输入 path+direction → impactedNodes 列表 + riskLevel + 方向语义说明；点结果节点
  打开全息卡）。
- data.js 扩展 `toDeltaMatrix`/`toImpactView` 纯函数 + node 测试。

## Non-Goals

- 缺口看板页面（WI15）；矩阵单元格内的层间 diff（覆盖内容差异属模型 diff 域，非本图事实）；
  impact riskLevel 算法调优（WI9 follow-up 保持）；真实部署全栈 E2E（沿用两层缝合裁定）。

## Scope

### In Scope

- nop-code-service：`getDeltaMatrix` BizQuery（返回 `{ rows:[{basePath, overrides:[{layer, layerPriority, fromPath, resolved}]}], total }`，行数有界 limit 缺省 100/硬上限 fail-fast）+ JUnit（聚合正确性/包络/空矩阵）。
- 工作台前端：两面板 UI（原生 table + 现有交互模式）；stub 扩展；浏览器冒烟（矩阵渲染 + 行点击高亮 + 影响面板列表 + 结果节点开卡）。
- node 测试：toDeltaMatrix（行聚合/层排序/空态）、toImpactView（方向标签/down=被影响者语义文案/riskLevel 透传）。
- Owner doc：nop-code.md WI14 段。

### Out Of Scope

- 矩阵导出 CSV；面板与全景着色联动布局优化。

## In-Plan Fixes（执行期确认，2026-12-19）

1. **Fix：`addOrderField(name, desc)` 语义误用**——boolean 是 **desc** 而非 asc；WI12/WI13
   新增查询（getResourceGraphPage 游标序 / getResourceNodeDetail 相邻边与符号序 /
   computeFullGraphFingerprint 四键序）与本次 getDeltaMatrix 一并改正为 asc。测试锚定：
   TestDeltaMatrix 断言 layerPriority 升序失败暴露；改后 TestResourceGraphPage（游标无重/终止）、
   TestGraphFingerprint（稳定性）、TestResourceNodeDetail 等 5 类回归 exit 0。既有指纹哈希值
   随排序方向变化（仍确定性稳定，漂移检测语义不变）。

## Execution Plan

### Phase 1 - getDeltaMatrix 聚合出口

Status: completed
Targets: `NopCodeResourceGraphBizModel`、JUnit

- Item Types: `Feature`

- [x] `getDeltaMatrix(indexId, limit)`：DELTA_OVERRIDE 边（service 层字面量 "DELTA_OVERRIDE"，禁止引用生成的 DAO 常量——发散值 "10"）按 toPath（basePath）聚合行，**order by toPath asc**（行界+total 语义确定性，审查 ②）；行内 overrides 按 layerPriority 升序；行数 ≤ limit（缺省 100、硬上限 fail-fast 同既有纪律）；返回 total（命中行总数，即便超出 limit 也如实报告总数供分页裁定——只报告数字不吐超出数据）
- [x] JUnit：(a) 聚合与排序正确（用 resdep-models `_delta` 夹具）；(b) limit 越界 fail-fast；(c) 无 Delta 夹具索引返回空 rows 非异常；(d) total 与行数语义正确
- [x] **接线验证**：读 NopResourceDependency DELTA_OVERRIDE 行（同 getDeltaOverrides 数据源）
- [x] **无静默跳过**：越界抛错

Exit Criteria:

- [x] 测试 (a)–(d) 全绿，既有测试零回退
- [x] No owner-doc update required（Phase 2 一并写）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 矩阵面板 + 影响面板

Status: completed
Targets: 工作台前端、node 测试、owner doc

- Item Types: `Feature`、`Proof`

- [x] Delta 矩阵面板（**落位：可折叠底部抽屉**，避开 #detail 右侧 overlay——审查 ⑤）：列 = 矩阵 rows 出现过的 Delta 层并集（升序），行 = basePath；单元格 = 层覆盖标记（resolved=false 显示 unresolved 标记，诚实信封）；行点击 → 图上高亮 basePath 节点（复用 traced class）
- [x] 影响面板：输入 path + direction(up|down) + maxHops → getTraceImpact → impactedNodes 表（nodeId/depth）+ riskLevel + 方向语义固定文案（down=「字段→页面找被影响者」即 upstream 列表）；行点击开全息卡
- [x] data.js：ENDPOINTS 增 `matrix`（__getDeltaMatrix）与 `impact`（__getTraceImpact——与现有 trace=__findTracePath 是不同端点）；`toDeltaMatrix`（响应→行列模型 + 契约校验）、`toImpactView`（响应→视图模型 + direction 校验非法值显式抛错对齐后端 fail-fast；depth 可选键——后端非 ImpactedNode 回退分支无 depth，审查 ④；前端镜像 maxHops≤12 校验）+ node 测试
- [x] 浏览器冒烟（stub 扩展 matrix/impact 样例）：矩阵渲染 + 行点击高亮 + 影响面板列表 + 结果行开卡，全走通
- [x] Owner doc：nop-code.md 增 WI14 段（getDeltaMatrix 契约 + 两面板说明）

Exit Criteria:

- [x] node 测试全绿（含新增矩阵/影响用例）
- [x] **端到端验证**（页面级）：browser-use 冒烟两面板交互全走通
- [x] **接线验证**（后端级）：Phase 1 JUnit 证明矩阵出口 DAO 连通；前端 ENDPOINTS/参数名与 BizModel @Name 一致（node 测试断言）
- [x] **无静默跳过**：矩阵/影响响应缺字段显式报错；direction 非法前端即报（不等后端）
- [x] Owner doc 已更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 端到端：页面级两面板冒烟 + 后端 JUnit 两层缝合完成
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级；unresolved 覆盖在矩阵中可见（诚实信封）
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：toDeltaMatrix/toImpactView 被面板运行时调用；getDeltaMatrix 被前端调用
- [x] nop-ib `check`/`test` 通过（nop-code-service）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- 矩阵分页（行数超一页时的游标——首版 total 报告 + limit 有界已够管理级使用）。
- 影响面板与符号级 call 边融合（WI8 follow-up 同源）。

## Optional Sections

（暂无）

## Closure

Status Note: WI14 全链落地——getDeltaMatrix 聚合出口（service 层字面量 + distinct toPath asc 有界 + countByQuery total）+ 工作台底部抽屉两面板（矩阵 unresolved 诚实信封标记/行点击高亮；影响面板方向语义文案/结果行开全息卡/前端镜像 fail-fast）。执行期 Fix：addOrderField desc 语义误用全量改正。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - G1 后端 PASS：getDeltaMatrix :447-530（字面量+发散常量禁用注记、distinct toPath asc、layerPriority asc、total countByQuery、包络 fail-fast）；TestDeltaMatrix 断言逐项核（child L001+L002/orphan unresolved/行序/total/limit/空索引）
  - G2 前端 PASS：ENDPOINTS matrix/impact 与 trace=findTracePath 区分；参数名与 @Name 全吻合；toDeltaMatrix/toImpactView/checkMaxHops 契约；stub 显式测试分支
  - G3 工具 PASS：node --test 16/16 exit 0；checklist --strict exit 0；doc-links --strict exit 0；hollow-scan 0 findings
  - G4 Anti-Hollow PASS：loadMatrix/loadImpact 运行时调用链完整，无死代码
  - G5 Docs/一致性 PASS：nop-code.md:228 WI14 段与 live 一致；plan/log 两阶段条目吻合
  - G6 In-Plan Fix PASS：addOrderField ", true)"（desc）在两文件零残留
  - 审计 Minor：closure-audit 门在审计前预勾选——本报告即证据，审计后一致
  - CLOSURE_APPROVED
