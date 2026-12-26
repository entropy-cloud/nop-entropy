# nop-xlsx-chart 图表支持完善路线图（Chart Type & Property Completeness）

> **来源**：plan 2443（`ai-dev/archived/plans/2026-10/2443-office-md-chart-fidelity.md`，已完成）执行期与收口审计沉淀的缺口清单 + 2026-10-12 两份链路探索报告（mammoth/markitdown 对比、openpyxl 实测）
> **基线锚点**：worktree 分支 `office-md-chart-fidelity` HEAD（含 plan 2443 全部修复），后续 WI 起草前须按本图 Current Baseline 对 master HEAD 复核
> **Last updated**：2026-10-13
> **状态机**：`todo` / `ready` / `planned` / `done`（`tools/mission-driver/src/roadmap-check.mjs` 的 `VALID_STATUSES`）；draft review 通过 → `todo` 改 `planned`，独立 closure audit 通过 → `planned` 改 `done`，不得提前

## Purpose —— 定位声明（先读这一节）

**本工具链是一条「报表生成 / 导出」管线，不是通用图表文件编辑器。**

涉及组件：`ExcelWorkbookParser`（解析 xlsx 模板 → ChartModel）→ `ExcelTemplate`（模型 → 生成 xlsx 报表）→ `nop-chart-export`（模型 → JFreeChart 渲染 PNG）。数据流是单向的：**模型/生成器把数据写进工作簿单元格，图表通过单元格引用取数；单元格引用是图表数据的唯一真相源**。

由此产生两条设计裁定，本文档全程有效：

1. **数据缓存（`c:numCache` / `c:strCache` / `c:lit`）的读写是 by-design 非目标，不是缺陷**。报表由本工具生成时，数据必然已在单元格里；Excel/WPS 打开文件后按引用自行计算。缓存的有无不影响报表语义，"round-trip 丢缓存"不进入任何 WI、不作为验收项。本条 **supersede plan 2443 `Deferred But Adjudicated` 中"数据缓存"项的 out-of-scope 定性**——不是"暂缓做"，是"明确不做"。
2. **评价写回质量的唯一标准是生成的报表文件能被 Excel/WPS/openpyxl 正确打开且图表语义保真**，不是与原文件的逐字节一致。样式注入、节点形态差异只要语义等价即接受（但语义不等价的缺失——如次轴挂错组、类型折叠成 2D——必须修）。

本路线图要交付的：**剩余图表类型的完整支持 + 已解析属性与模型字段的写回闭环 + round-trip 属性级验证基建**。

## Work Item Status

> **全文件唯一的动态状态区。更新状态只改这里。** 状态必须是该行最后一个反引号 token。

- **WI0** HEAD 基线复核 + 图表属性矩阵落盘（对 Current Baseline 逐行复验，产出「类型 × 属性 × 解析/写回」覆盖矩阵存 `ai-dev/audits/`）: `todo`
- **WI1** round-trip 属性级断言硬化（验收基建，先行）：TestAllChartsParser 等弱断言升级为逐属性快照对比: `todo`
- **WI2** 写回属性保真批：styleId 回写、series idx/order 保留、图例非法子节点清除、cat numRef/strRef 判定、轴 numFmt+sourceLinked、轴标题 overlay、line/area dropLines、line hiLowLines/upDownBars、单类型图 axId 配对: `todo`
- **WI3** 刻度标签旋转/对齐/偏移写回：根因分析（ChartAxisBuilder 注释代码为何"节点不正确无法打开"）+ 修复 + 复活: `todo`
- **WI4** chart.xdef 元模型扩展批次（⚠️ Protected Area：nop-xdefs 公共 schema + `nop-excel/_gen` 手动重生成，阻塞门 G-1）: `todo`
- **WI5** 3D 图表：bar3D/pie3D/line3D/area3D 类型保真（is3D 解析+写回）+ view3D（rotX/rotY/perspective/hPercent）+ doughnut 3D 死检测清除: `todo`
- **WI6** 股价图 stockChart：OHLC 系列语义（open/high/low/close 四系列）+ 类型节点配置: `todo`
- **WI7** 复合饼图 ofPie：ofPieType（bar/pie）、secondPieSize、splitType/splitPos: `todo`
- **WI8** 曲面图 surface：wireframe 解析+写回 + HEATMAP 映射渲染语义确认: `todo`
- **WI9** 气泡图补全：bubbleSize/bubbleScale/sizeRepresents/bubble3D（依赖 WI4 字段）: `todo`
- **WI10** 解析侧低频属性：c:legendEntry、单点 c:dLbl 覆盖、chart/plotArea 级 dLbls、系列级 explosion、manualLayout layoutTarget/xMode/yMode（部分依赖 WI4）: `todo`
- **WI11** 富文本保留：标题/系列名多段富文本（现为纯文本压平，部分依赖 WI4）: `todo`
- **WI12** 写回结构鲁棒性：drawing rels id 消除 `"rId"+(index+1)` 猜测、默认样式注入收敛（spPr 膨胀治理）: `todo`
- **WI13** 渲染端消费 series.type：nop-chart-export ComboChartRenderer 消除"对半分"猜测（数据已由 plan 2443 备好）: `todo`
- ★ **里程碑：M1 写回保真**（WI0 + WI1 + WI2 + WI3 全部 done）: `todo`
- ★ **里程碑：M2 图表类型完备**（M1 + WI4 + WI5 + WI6 + WI7 + WI8 + WI9 全部 done）: `todo`
- ★ **里程碑：M3 属性完备与鲁棒**（M2 + WI10 + WI11 + WI12 + WI13 全部 done）: `todo`

## Current Baseline

> 口径：分支 `office-md-chart-fidelity` HEAD（plan 2443 修复后）。WI0 须对 master 合入后 HEAD 复验。

| 域 | 基线 |
|---|---|
| ✅ 已支持（2443 后） | 单类型 2D 十类解析（bar/line/pie/doughnut/scatter/bubble/area/radar/surface→HEATMAP/stock+ofPie→COMBO）；组合图全部类型节点系列解析 + series.type/axisId + 分组写回（共享轴挂各组、组值轴只挂本组，次轴语义保真实测）；图表名解析+写回；logBase ECMA 子元素形式双向；oneCellAnchor/absoluteAnchor；默认命名空间（openpyxl）兼容；rels 绝对 Target；气泡图 xVal/yVal 双向；样式部件 `xl/charts/` 优先；标题/图例/数据标签/轴基本属性/趋势线/数据点/marker/smooth/invertIfNegative/varyColors |
| 图表类型余量 | **3D 全部折叠为 2D**（`mapChartType` 把 bar3DChart→BAR 等；`is3D` 字段从不赋值→写回恒 2D 标签；`c:view3D` 零解析且模型无字段；doughnut 3D 检测查 OOXML 不存在的 `c:doughnut3DChart`，死代码）；**stockChart 映射 COMBO 无 OHLC 语义**（四个系列即四条普通线，高低收开语义丢失，`hiLowLines/upDownBars` 仅 log）；**ofPie 映射 COMBO 无专有配置**（ofPieType/secondPieSize/splitType/splitPos 全丢）；**surface 的 wireframe 仅 log 不存** |
| 写回余量（M1 目标） | `c:style` 硬编码 2 / `c14:style` 硬编码 102（模型 styleId 已解析不回写）；series `c:idx/c:order` 按列表下标重编号（原值不读不存）；图例写非标准子节点 `c:align`/`c:verticalAlign`（非 `c:legend` 合法子元素，Excel 修复提示风险）；`c:cat` 恒写 strRef（`isNumericReference` 恒 false）；轴 numFmt 的 `sourceLinked` 硬编码 "1"；轴标题 overlay 写回被注释；line 的 dropLines/hiLowLines/upDownBars、area 的 dropLines 模型有字段但不写；**单类型图 buildAxisIds 把全部轴塞进唯一类型节点**（2443 只修了多类型分组路径，单类型 + 次轴场景仍错——一个 chart group 只能引用自己的 1-2 根轴）；刻度标签 rotation/alignment/offset 写回被注释（`ChartAxisBuilder` `@TODO 这里生成的节点不正确，如果有这些节点，则无法正常打开`） |
| 解析余量（M3 目标） | `c:legendEntry`（图例单项删除/样式）、单点 `c:dLbl` 覆盖、chart/plotArea 级 dLbls（模型字段在、解析未填）、系列级 `c:explosion` 解析后 TODO 丢弃、manualLayout 的 layoutTarget 与 x/y/w/hMode 显式忽略、标题/系列名富文本多段压平为纯文本 |
| 结构鲁棒性 | drawing XML 图表引用 id 用 `"rId"+(index+1)` 猜测、rels 由 `OfficeRelsPart.newId()` 顺序分配，两侧靠计数一致、无显式校验；解析时 `styleProvider.getDefaultStyle("series")` 给无样式系列注入默认 spPr（主题色 bake 成具体颜色，生成物 spPr 膨胀） |
| 渲染端 | `ComboChartRenderer` 按系列数对半分猜测柱/线（series.type 已可用但未消费） |
| 测试现状 | `TestAllChartsParser`/`TestPieChartParser`/`TestBarChartParser` 只断言"图表非空"；属性级断言仅 plan 2443 引入的 `TestExcelChartOpenpyxlCompat`（6 用例，openpyxl 兼容面）；真实 Excel 前缀形式的属性级 round-trip 断言为零 |
| By-design 非目标 | 数据缓存读写（见 Purpose 定位声明）；sparkline（cell 级迷你图，非 chartSpace 图表对象）；theme/style 部件创作（只读消费）；docx→Markdown 方向（另一条轻量线，已由 plan 2443 收口） |

## 前置决策门（Gate）

| Gate | 问题 | 阻塞 | 为什么阻塞 | 裁决人 |
|---|---|---|---|---|
| **G-1 chart.xdef 变更批次策略** | WI5-WI11 需要的新模型字段（view3D、bubbleSize、ofPie 配置、explosion、legendEntry、富文本分段等）是**一次批次扩齐**（WI4 打包，后续 WI 消费）还是**按 WI 增量扩**（每次改 xdef + 重生成）？改动对象 `nop-kernel/nop-xdefs/.../chart.xdef` 是公共 schema（Protected Area，plan-first），且 `nop-format/nop-excel/pom.xml` **无 codegen 插件**——`_gen` 类必须官方生成器手动重生成、禁止手改 | WI4（及依赖它的 WI5/WI7/WI8/WI9/WI10/WI11 的字段部分） | 批次策略决定 WI 拆分是否成立：若裁决"按需增量"，WI4 降级为各 WI 内嵌前置项，依赖矩阵重排 | 平台负责人 |
| **G-2 写回验收证据档位** | M1"写回处理好"的验收证据用什么档位：(a) 仅自研 round-trip 重解析属性断言（零新依赖）；(b) 加第三方回读验证（openpyxl/POI 重新加载不报错且语义可见）；(c) Excel/WPS 人工抽验（不可自动化）。建议 (a) 为门槛 + (b) 为 CI 可选项 | WI1（断言形态）、WI2/WI3（出口证据） | 不同档位的测试基建投入差别大；(b) 会引入新测试依赖 | 平台负责人 |

## 依赖与门控矩阵

| ID | 交付物（可验证） | 依赖 | 阻塞门 | Protected Area |
|---|---|---|---|---|
| WI0 | HEAD 复核清单 + 类型×属性×解析/写回覆盖矩阵（存 `ai-dev/audits/`） | — | — | 否（只读） |
| WI1 | 属性级 round-trip 断言：test-all-charts 18 图逐属性快照对比（类型/系列引用/轴 scale/图例/dLbls/marker/smooth/grouping） | WI0 | G-2（断言形态） | 否 |
| WI2 | 写回保真批全部项落地；既有 fixture round-trip 属性 diff 无回退 | WI1 | G-2（出口证据） | 否 |
| WI3 | 刻度 rotation/alignment/offset 写回可用（根因记录 + 修复 + 断言） | WI1 | G-2 | 否 |
| WI4 | chart.xdef 扩字段 + `nop-excel/_gen` 官方生成器重生成 + 生成物 diff 核对 | WI0 | **G-1** | ⚠️ **是**：公共 schema 变更 plan-first；⛔ 禁止手改 `_gen` |
| WI5 | 3D 类型双向保真 + view3D 双向 + doughnut 死检测清除 | WI4 | — | 否（消费 WI4 字段） |
| WI6 | 股价图 OHLC 系列语义（解析+写回+渲染侧识别） | WI4（若需新字段；否则无依赖） | — | 条件式 |
| WI7 | ofPie 专有配置双向 | WI4 | — | 否 |
| WI8 | surface wireframe 双向 + 渲染语义确认 | WI4 | — | 否 |
| WI9 | 气泡图 bubbleSize/bubbleScale/sizeRepresents/bubble3D 双向 | WI4 | — | 否 |
| WI10 | legendEntry/dLbl 覆盖/级联 dLbls/explosion/manualLayout modes 解析（+可写回部分） | WI4 | — | 否 |
| WI11 | 标题/系列名富文本分段保留（解析+写回） | WI4 | — | 否 |
| WI12 | rels id 显式对齐（消除猜测）+ 无样式系列不注入默认 spPr | WI2 | — | 否 |
| WI13 | ComboChartRenderer 按 series.type 分组渲染 | — | — | 否（渲染端独立） |
| ★ M1 | = WI0 + WI1 + WI2 + WI3 全部 done | — | G-2 裁决完毕 | — |
| ★ M2 | = M1 + WI4..WI9 全部 done | M1 | G-1 裁决完毕 | — |
| ★ M3 | = M2 + WI10..WI13 全部 done | M2 | — | — |

## Phase Details

> 实现细节属于各 WI 的执行计划（`ai-dev/plans/`），此处只锁交付物与出口。所有涉及 chart.xdef 的 WI 起草计划前必须先过 G-1。

### WI0 — 基线复核 + 覆盖矩阵（只读前置）

- 对 Current Baseline 逐行 live 复验（2443 已合并后的 master HEAD）；产出「图表类型 × 属性 × 解析侧/写回侧」三态矩阵（✅ / ❌ / N/A）存 `ai-dev/audits/`，作为后续所有 WI 的验收分母。
- 出口：矩阵落盘且与本文档 Current Baseline 无矛盾。

### WI1 — round-trip 断言硬化（验收基建）

- `TestAllChartsParser`（18 图 fixture）从"图表非空"升级为逐属性断言：解析 → `ExcelTemplate.generateToFile` → 重解析 → 关键属性逐项 equals（类型、每系列 name/nameRef/cat/data/type/axisId/smooth/marker、轴 min/max/logBase/orientation/标题/numFmt、图例位置、dLbls 开关、grouping/gapWidth/overlap、holeSize/firstSliceAng、锚点）。
- 出口：18 图全部属性级断言通过；故意破坏一个属性的变异测试能红（防"断言恒真"）。

### WI2 — 写回属性保真批

- styleId：模型 `styleId` 回写 `c:style`（无值时才用默认）；idx/order：解析读取并保留，写回用原值；删除图例的 `c:align`/`c:verticalAlign` 非法节点；`c:cat` 按 catCellRef 指向列的数据形态判定 numRef/strRef（保守：引用列全数值才 numRef，或显式模型标记）；轴 numFmt 的 `sourceLinked` 按解析值回写；轴标题 overlay 写回；line dropLines/hiLowLines/upDownBars、area dropLines 按模型字段写；**单类型图 axId 只挂本类型实际引用的轴**（复用 2443 组合图的 appendGroupAxisIds 语义：series.axisId 有值按引用，无值保持现状全轴）。
- 出口：WI1 断言扩到上述属性后全绿；`c:legend` 子节点全部合法（对照 CT_Legend 序列）。

### WI3 — 刻度标签旋转/对齐/偏移写回

- 先根因分析：`ChartAxisBuilder` 注释称生成的节点导致文件无法打开——候选根因：`a:bodyPr@rot` 单位（OOXML 用 1/60000 度，模型可能存的是度数）、`c:txPr/a:bodyPr` 插入位置违反 CT_CatAx/CT_ValAx 子元素序列、或 `c:lblAlgn` 只允许 catAx/dateAx 写在 valAx 上。根因写进执行计划与代码注释。
- 修复后复活三处注释代码（rotation/alignment/offset），WI1 断言扩展覆盖。
- 出口：带旋转/对齐/偏移的轴 round-trip 属性保持；根因记录在案。

### WI4 — chart.xdef 元模型扩展批次（G-1 裁决后执行）

- 按 G-1 裁决的批次形态，一次性/分批扩展：`view3D`（rotX/rotY/perspective/hPercent/rAngAx）、series 级 `bubbleSizeCellRef`、bubbleConfig 的 `bubbleScale/sizeRepresents/bubble3D`、ofPieConfig（ofPieType/secondPieSize/splitType/splitPos）、surfaceConfig 的 `wireframe`、pie/barConfig 的 `explosion`、legendEntry/dLbl 覆盖所需结构、富文本分段结构。
- ⚠️ 改 `nop-kernel/nop-xdefs/.../chart.xdef` 后用官方生成器重生成 `nop-format/nop-excel/.../chart/model/_gen/`（该 pom 无 codegen 插件，不会自动重生成）；生成物 diff 逐类核对。
- 出口：新字段可解析可序列化（chart.xdef ↔ `_gen` 一致）；既有模型序列化兼容（无字段文件加载不回归）。

### WI5-WI9 — 图表类型补全

- **WI5 3D**：`mapChartType` 不再折叠 3D 标签（`is3D` 随类型置位）；view3D 双向；写回按 is3D 生成 `c:bar3DChart` 等标签；删除 doughnut 3D 死检测（OOXML 无 `c:doughnut3DChart`，Excel 不支持 3D 圆环）。出口：3D fixture（可用 openpyxl 生成 bar3d/pie3d/line3d）round-trip 保持 3D 类型与 view3D 参数。
- **WI6 股价图**：stockChart 四系列 OHLC 语义进模型（或按 series 顺序约定 + 类型标记），`hiLowLines/upDownBars` 存模型并写回（line 侧归 WI2，stock 侧归本 WI）。出口：OHLC fixture round-trip 系列语义不丢。
- **WI7 ofPie**：专有配置双向；映射从 COMBO 独立出来（或保留 COMBO + 专有配置字段，G-1 裁决时定）。出口：ofPie fixture round-trip 配置保持。
- **WI8 surface**：wireframe 双向；与 HEATMAP 渲染映射的语义确认（渲染端是否按曲面/等高线呈现，还是保持热力图语义——在执行计划中裁定并记录）。出口：surface fixture round-trip wireframe 保持。
- **WI9 气泡补全**：三个 bubble 专有属性 + bubbleSizeCellRef 双向；渲染端（nop-chart-export BubbleChartRenderer）消费 bubbleSize 数据。出口：气泡 fixture round-trip 全部引用保持。

### WI10-WI13 — 属性完备与鲁棒

- **WI10**：解析侧低频属性按 WI4 字段落地；能写回的对称写回，模型无对应写回结构的显式记入覆盖矩阵为"解析-only"。
- **WI11**：富文本分段保留——标题/系列名保留多段 run 样式（至少保文本与换行，样式段尽量保留）；写回对称。出口：多段富文本标题 round-trip 文本不丢、段落结构保持。
- **WI12**：`DrawingBuilder` 的图表引用 id 改用 rels 分配返回的真实 id（显式传递，消除 `"rId"+(index+1)` 猜测）；`ChartSeriesParser` 无 spPr 时不再注入默认样式（由渲染端/样式提供者按需取默认，写回侧不 bake）。出口：无样式系列的生成文件 spPr 节点数与源文件一致（不再膨胀）；rels 引用错位类缺陷无复现路径。
- **WI13**：`ComboChartRenderer` 按 `series.type` 分组选择柱/线渲染器，删除对半分猜测。出口：组合图 PNG 渲染柱线归位（可视化断言或渲染器选择逻辑单测）。

## 排序原则

- **先有验收基建，再做修复**（WI1 先于 WI2/WI3）：属性级断言不存在时，"写回处理好"不可验证。
- **元模型批次先行**（WI4 先于消费它的 WI5+）：避免多次触碰公共 schema + 多次手动重生成 `_gen`。
- **单类型路径与组合路径同权**：2443 修了组合图分组挂轴，单类型 + 次轴场景同样错，WI2 一并收敛，不留"只有组合图对"的半态。
- **by-design 非目标不进 WI**：数据缓存读写在任何 WI 中出现即视为 scope 违例（Purpose 定位声明）。

## Non-Goals（by-design，永不做）

- **数据缓存读写**（`c:numCache`/`c:strCache`/`c:lit`）——见 Purpose 定位声明第 1 条；supersedes plan 2443 对应 Deferred 项。
- **sparkline**：cell 级迷你图（`x14:sparkline` 扩展），非 chartSpace 图表对象，与报表图表管线不同构。
- **theme/style 部件创作**：`xl/charts/` 目录下的 style、colors 部件只读消费（2443 已修加载路径），不生成。
- **逐字节 round-trip 保真**：语义保真即达标（Purpose 第 2 条）。
- **docx→Markdown 图表/公式方向**：属另一条线（plan 2443 Non-Goals + word-editor 设计）。

## Roadmap Closure 前置

- mission 配置（`missions/*.json`）未创建；若要走 mission 驱动，创建时 `roadmapPath` 指向本文件。
- 每个进入 `planned` 的 WI 须有独立执行计划（`ai-dev/plans/`，编号顺延），并遵守 Protected Area 门（chart.xdef 变更 plan-first）。
