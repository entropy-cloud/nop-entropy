# 2443 Office 文档转换保真度：docx→Markdown 特性补全 + xlsx 图表兼容/保真修复

> Plan Status: completed
> Last Reviewed: 2026-10-12
> Source: 用户任务（对比 mammoth/markitdown 参考实现 + openpyxl/python-docx 生成样本实测）；实测样本与生成脚本暂存 master worktree `_tmp/office-test/`（fixture 入库见 A9/B9），执行事实记录于 `ai-dev/logs/2026/10-12.md`（本 worktree 追加条目）
> Related: 无前驱计划；`ai-dev/design/word-editor/online-word-model-design.md`（平行结构化解析线，不冲突）

## Purpose

把 `DocxToMarkdownConverter`（nop-ooxml-markdown）的 Markdown 保真度、`ExcelWorkbookParser` 图表链路（nop-ooxml-xlsx）的第三方文件兼容性与配置保真度，收口到「常见工具（openpyxl / python-docx / WPS / Excel）生成的文件可以被正确解析，转换结果不丢失语义」的状态。

## Current Baseline

实测证据（2026-10-12，worktree 探针 + 参考实现对比，样本与输出存于 `_tmp/office-test/`，不入库）：

### docx→Markdown（对照 mammoth.js 1.13.0 `convertToMarkdown`）

- 已支持：outlineLvl/样式标题、层级无序列表、粗/斜/删除线/下划线、GFM 表格（优于 mammoth）、图片导出+URL 映射。
- 实测缺陷（python-docx 生成 features.docx 转换输出 vs mammoth）：
  - 列表标记完全丢失：样式驱动 numPr（List Number/List Bullet 样式）不被识别，列表项退化为普通段落；段落直接 numPr 仅输出 `-`，不区分有序/无序（numbering.xml 从不读取）。
  - run 边界空格丢失：`Hello ` + 粗体 `world` + ` foo` 输出 `Hello**world**foo`（flush 时 trim）。
  - 超链接 URL 丢失且文字粘连：`Visitthe Nop projectfor details`（无 `w:hyperlink` 分支）。
  - 表格合并单元格呈现混乱：垂直合并单元格文本被拍进表头行（`|H1|H2|H3 c f|`）。
  - 图片无 alt：`![]` + `(media/image1.png)` 形式（docPr@descr 被丢弃）。
  - 字符样式（rStyle）bold/italic 丢失：styles.xml 已解析但 md 链不消费。
  - `|` 双重转义：`w:t` 级 escapeMarkdown 已转义 `|`，`MarkdownHelper.escapeCell` 再转义一次得 `\\|`。
  - outlineLvl=9（Word 正文级）被当成 6 级标题。
- 测试现状：唯一有效回归是 nop-ai-coder 的 golden 对比；转换器自身模块零测试。

### xlsx 图表（openpyxl 3.1.5 生成 12 图工作簿实测）

- 已支持（规范化命名空间后）：单类型 2D 图表的类型/系列引用/轴基本属性/图例位置/数据标签/smooth/marker/组合图次轴存在性。
- 实测缺陷（按拦截层次）：
  - L2 全部图表静默丢失：openpyxl 用默认命名空间（无 `xdr:`/`c:` 前缀）序列化 drawing/chart XML，`DrawingParser`/chart 解析器全部按前缀字面匹配 → 图表数 0（工作簿本身、sheet 数据解析正常；rels 绝对 Target 经 `StringHelper.absolutePath`+`OfficePackage.getFile` 剥前导 `/` 已支持，实测 openpyxl 原生文件不抛异常）。
  - L2 全部图表静默丢失：openpyxl 用 `oneCellAnchor`（OOXML 合法锚点），`DrawingParser` 只认 `twoCellAnchor`。
  - L3 配置丢失：logBase（对数轴）读属性而真实文件是子元素（ECMA-376）→ 丢失；组合图（barChart+lineChart）只解析首个类型节点，折线系列整体丢失；图表名 `cNvPr@name` 不解析（模型 name 为 null/兜底数字）；气泡图 xVal/bubbleSize 引用丢失。
  - L4 样式部件路径错误：真实 Excel 把 style1.xml/colors1.xml 放 `xl/charts/`，工厂类在 `xl/theme/` 找。
- 参考结论：mammoth 对有序列表（numbering.xml numFmt≠bullet）、链接、alt 的处理是行为基线；markitdown docx 线 = mammoth + markdownify。

## Goals

- docx→MD：列表（有序+无序+样式驱动）、超链接、run 边界空格、图片 alt、字符样式粗斜体、表格合并呈现与 `|` 转义、outlineLvl=9 特判全部正确，并有转换器模块内端到端回归测试。
- xlsx 图表：openpyxl 生成的原生文件（绝对 Target + 默认命名空间 + oneCellAnchor）可完整解析全部图表；logBase/组合图系列/图表名/气泡引用/样式部件路径修复且写回对称；新增兼容性回归测试。

## Non-Goals

- 3D 图表、数据缓存（numCache/strCache）读写、sparkline、extLst 扩展、次网格线、刻度标签旋转写回（被注释代码的原因不明，保守不动）。
- docx 侧：脚注/尾注、页眉页脚、批注、OMML 公式、文本框、sdt 内容控件、frontMatter——已有结构化解析线（OfficeDocModel）承接，不在 md 轻量线展开。
- markitdown/mammoth 源码不引入仓库（仅作行为参考）。
- 不改 chart.xdef 元模型结构（series.type 字段已存在，只是未赋值）。

## Scope

### In Scope

- `nop-format/nop-ooxml/nop-ooxml-docx`：WordXmlHelper（超链接/空格/rStyle/alt）、DocxToMarkdownConverter（numbering/样式列表/outlineLvl=9）。
- `nop-format/nop-ooxml/nop-ooxml-markdown`：新增转换器回归测试与 fixture。
- `nop-kernel/nop-markdown`：TableToMarkdownConverter/MarkdownHelper 合并呈现与转义修复（若 golden 变化需同步 nop-ai-coder golden）。
- `nop-format/nop-ooxml/nop-ooxml-xlsx`：OfficePackage/rels 解析（绝对 Target）、drawing/chart 命名空间兼容、oneCellAnchor、DrawingChartParser/ChartPlotAreaParser/ChartSeriesParser/ChartAxisParser（logBase/组合图/name/气泡）、ChartStyleProviderFactory（路径）、写回侧对称修复（DrawingChartBuilder/ChartAxisBuilder/DrawingBuilder）。
- 测试 fixture：python-docx/openpyxl 生成样本入库（生成脚本一并入库 `ai-dev/tools/` 或模块 test-resources 下，保证可复现）。

### Out Of Scope

- nop-converter / nop-cli-core 的注册链（行为自动受益，不改）。
- nop-chart-export（渲染端 ComboChartRenderer 对半分猜测的后续利用 series.type 优化——待 series.type 赋值后作为 follow-up）。
- nop-report 的动态图表绑定（行为自动受益）。

## Execution Plan

### Workstream A - docx→Markdown 保真度

Status: completed
Targets: `nop-format/nop-ooxml/nop-ooxml-docx/src/main/java/io/nop/ooxml/docx/parse/`（WordXmlHelper、DocxToMarkdownConverter、WordTableParser 传参链）、`nop-format/nop-ooxml/nop-ooxml-docx/src/main/java/io/nop/ooxml/docx/model/`（WordOfficePackage 增 numbering part 加载、新增 WordNumberingPart、WordStylesPart 增 numPr 解析）、`nop-format/nop-ooxml/nop-ooxml-markdown/src/main+test/`、`nop-kernel/nop-markdown/`

- Item Types: A1-A8 为 `Fix`（已实测确认的 live defect）；A9/A10 为 `Proof`

- [x] A1 超链接：`w:hyperlink` 经 document rels 解析 r:id → 方括号文本 + 圆括号 URL 的行内链接形式；URL 中的空格/括号转义
- [x] A2 run 边界空格：flush 不再 trim 整段，保留边界空格（粗体标记与文字间不得夹杂空格导致强调失效）
- [x] A3 有序/无序列表：读取 numbering.xml（numId→abstractNum→lvl numFmt），`numFmt != bullet` 输出 `1.` 递增序号，bullet 输出 `-`；层级缩进保持
- [x] A4 样式驱动列表：styles.xml 中 style 的 numPr（含 basedOn 继承）+ numbering.xml 中 lvl 的 pStyle 反查（参考 mammoth numbering-xml.js 语义；numStyleLink 间接引用未实现，见 Deferred）
- [x] A5 图片 alt：`wp:docPr@descr` → 图片语法的 alt 槽位；descr 缺省回退 name
- [x] A6 字符样式：`w:rStyle` → styles.xml rPr 的 bold/italic 合并进 RunStyle
- [x] A7 表格：修复 `|` 双重转义（裁定：修在 `MarkdownHelper.escapeCell` 层——先把 `\\|` 还原为 `|` 再统一转义，幂等；不改 nop-commons 的 ESCAPE_TABLE，避免影响全仓 escapeMarkdown 消费者）；合并单元格呈现统一（裁定：表头行与数据行同样使用单元格自身文本，合并区域只在首格出现文本、连续格为空）
- [x] A8 outlineLvl=9（正文级）不产生标题；纯空标题段（无文本无图片）跳过建 section
- [x] A9 新增 `TestDocxToMarkdownConverter`（模块内）：fixture 用脚本生成的特征 docx（列表/链接/行内格式/表格合并/图片 alt），golden 断言上述全部行为
- [x] A10 核对既有 golden：`nop-ai-coder` `test-markdown.md` 因 A2 空格修复如需变化，重新生成并人工核对差异合理性

Exit Criteria:

- [x] features.docx 样本转换后：有序列表 `1./2./3.`、无序列表 `-`、`Hello **world** foo`、the Nop project 行内链接、A red test rectangle 图片 alt 槽位、表格列对齐不串列（TestDocxToMarkdownConverter 9 用例断言）
- [x] TestDocxToMarkdownConverter 在 nop-ooxml-markdown 模块内通过（9/9）
- [x] 受影响模块测试通过（见 Closure Gates 命令）
- [x] nop-ai-coder 的 docx golden 用例通过（差异已核对：空 `## ` 消除、有序列表还原、段落尾空格保留，golden 已重新生成）
- [x] **端到端验证**：从 `new DocxToMarkdownConverter().convertFromResource(...)` 入口到 `toText()` 输出的完整断言（TestDocxToMarkdownConverter 即端到端）
- [x] 行为基线变化裁定：docs-for-ai 无覆盖 docx→md 转换器的 owner doc（nop-format 无模块页），No owner-doc update required，行为变化记录于本 plan 与 10-12 日志

### Workstream B - xlsx 图表兼容与保真

Status: completed
Targets: `nop-format/nop-ooxml/nop-ooxml-xlsx/src/main/java/io/nop/ooxml/xlsx/`（parse/model/chart/output）、对应 test。OfficePackage/rels 属 nop-ooxml-common，本 workstream 不改 common 层（B2 规范化收在 xlsx 模块内的 drawing/chart 加载点）

- Item Types: B2-B8 为 `Fix`（已实测确认的 live defect）；B1 为 `Proof`（绝对 Target 现有实现已支持，仅补回归护栏防退化）；B9/B10 为 `Proof`

- [x] B1 rels 绝对 Target 回归用例：openpyxl 原生样本（绝对 Target）解析不抛异常、sheet 数据完整（现状已成立，护栏防退化；live 机制：`StringHelper.absolutePath` 保留前导 `/` + `OfficePackage.getFile` 剥离）
- [x] B2 命名空间兼容（裁定实施点：nop-ooxml-xlsx 模块内，drawing/chart part 的 XML 加载出口做「默认命名空间 → 标准前缀」标签规范化——按 part 根默认 ns 映射到 xdr:/c:/a: 等标准前缀，仅重命名无冒号标签，对既有前缀形式文件零影响，不触碰 common 层与 docx 线）
- [x] B3 oneCellAnchor（from + ext；ext 换算 to 用默认列宽/行高常量近似，尺寸另存模型 width/height——近似性已接受）解析为图表/图片锚点；absoluteAnchor 同理
- [x] B4 logBase 规格修正：解析读 `c:scaling/c:logBase@val` 子元素（兼容读取既有属性形式——本仓库旧生成物）；写回对称生成子元素
- [x] B5 图表名：drawing `cNvPr@name` 解析进 ExcelChartModel.name；写回用模型 name 而非 "Chart N" 兜底
- [x] B6 组合图（含写回设计裁定）：解析侧——plotArea 下全部 `c:*Chart` 类型节点的系列都解析、每系列记 type、每类型节点记录其 axId 列表并给组内系列赋 `series.axisId` = 该组值轴 id（末位 axId，散点组为 y 轴，与模型 ECharts 语义对齐）；类型判级取首个节点保持兼容；plotArea 的 barConfig/lineConfig 等独立字段可并存承载多类型配置（已核实）。写回侧——按系列 type 分组生成类型节点（保持首现顺序）；每组 axId = 共享类目轴（未被任何 series.axisId 引用的轴）+ 本组 series.axisId（若有）；单类型且无 series.axisId 时保持现有全轴行为
- [x] B7 气泡图：`parseScatterSeriesData` 的触发面扩到 bubbleChart 父节点（xVal→catCellRef、yVal→dataCellRef）；bubbleSize 无模型字段，移入 Deferred
- [x] B8 样式部件路径：`xl/charts/style{id}.xml`、`xl/charts/colors{id}.xml` 优先，原 `xl/theme/` 路径作回退
- [x] B9 新增 `TestExcelChartOpenpyxlCompat`：openpyxl 原生样本（不做任何后处理）→ 12 图全解析；断言 logBase=10、组合图 2 系列、图表 name、气泡引用；round-trip 后再断言
- [x] B10 既有 TestAllChartsParser/TestPieChartParser/TestBarChartParser/TestDrawingChartRoundTrip 全部保持通过（真实 Excel 前缀形式回归面）

Exit Criteria:

- [x] openpyxl 原生文件（绝对 Target + 默认命名空间 + oneCellAnchor，不做任何后处理）解析 12/12 图表可见（此前 0）
- [x] log 轴断言 logBase=10.0；组合图断言 2 个系列且 type 分别为 bar/line；图表 name 断言非 null；round-trip 后同样成立（TestExcelChartOpenpyxlCompat 6/6）
- [x] 组合图 round-trip 后 barChart 与 lineChart 类型节点各自存在，且次轴（id=200）只挂在折线组节点上（写回产物 chart11.xml 实测：barChart=[100,10]、lineChart=[200,10]）
- [x] `./mvnw test -pl nop-format/nop-ooxml/nop-ooxml-xlsx -am` 通过（68/68，含 TestAllChartsParser/TestPieChartParser/TestBarChartParser/TestDrawingChartRoundTrip）
- [x] **端到端验证**：`ExcelWorkbookParser.parseFromResource` → 模型断言 → `ExcelTemplate.generateToFile` → 重解析断言（testRoundTripKeepsCompatibility）
- [x] **无静默跳过**：rels 解析失败仍抛出（既有行为未动）；命名空间规范化对未知命名空间原样返回不吞异常
- [x] 行为变化裁定：docs-for-ai 无覆盖 xlsx 图表解析链的 owner doc，No owner-doc update required，记录于 10-12 日志

## Closure Gates

- [x] Workstream A/B 所有 Exit Criteria 勾选
- [x] `./mvnw test -pl <受影响 8 模块> -am` 通过（BUILD SUCCESS 2:14min：nop-markdown/nop-ooxml-docx/nop-ooxml-markdown/nop-ooxml-xlsx/nop-report-docx/nop-report-core/nop-converter/nop-ai-coder 及依赖链）
- [x] nop-ai-coder 模块 golden 用例通过（TestAiCoderHelper 12/12，golden 已核对差异后重新生成）
- [x] 受影响 owner docs 已裁定：docs-for-ai 无覆盖这两条转换链的 owner doc（nop-format 无模块页），No owner-doc update required（记录于 10-12 日志）
- [x] 独立子 agent closure-audit 完成，evidence 写入本文件（下方 Closure 段）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/archived/plans/2026-10/2443-office-md-chart-fidelity.md --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-format/nop-ooxml/nop-ooxml-xlsx --severity high` 退出码 0（0 findings / 75 文件）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：本 plan 与本次改动文件 0 broken link；残留 7 errors 均为 master HEAD 预存（nop-db-migration-roadmap/2437 计划/nop-jq bugs note，属并行 session 活跃文件与历史文件），不属于本任务 scope，不代改，登记于 10-12 日志

## Deferred But Adjudicated

### 刻度标签旋转写回（ChartAxisBuilder 注释代码）

- Classification: `watch-only residual`
- Why Not Blocking Closure: `ChartAxisBuilder.buildTicksConfig` 中被注释的 lblAlgn/lblOffset/rotation 写出代码附有 `@TODO 这里生成的节点不正确，如果有这些节点，则无法正常打开`（labelAlignment 处），根因未查明，贸然恢复风险大于收益；解析侧 labelRotation 已保留。
- Successor Required: no

### 气泡图 bubbleSize 引用

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: `_ChartSeriesModel` 无 bubbleSize 字段，承载需 chart.xdef 元模型变更，超出「兼容与保真修复」边界；xVal/yVal 已由 B7 覆盖。
- Successor Required: no

### 3D 图表 / 数据缓存 / sparkline / extLst

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 模型（chart.xdef）无对应字段或需要元模型变更，超出「兼容与保真修复」边界。
- Successor Required: no

### ComboChartRenderer 利用 series.type 改进渲染分组

- Classification: `optimization candidate`
- Why Not Blocking Closure: 渲染端对半分猜测在单类型/等分场景可用；B6 落地后 series.type 数据就绪，渲染优化独立演进。
- Successor Required: no

### docx 脚注/页眉页脚/公式/内容控件

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属结构化解析线（OfficeDocModel，见 word-editor 设计）职责，md 轻量线按定位不展开。
- Successor Required: no

### numbering numStyleLink 间接引用

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: numStyleLink（num→numStyle→num 二跳）在 python-docx/openpyxl 生成物与常见 Word 文档中不出现；A3/A4 的直接 numPr 与 pStyle 反查两条主路径均已实现并有测试覆盖（closure audit 发现原勾选文本超出交付，据实降级）。
- Successor Required: no

## Non-Blocking Follow-ups

- nop-chart-export 渲染端消费 series.type（依赖 B6）
- escapeMarkdown 转义集与 mammoth 对齐评估（`/`、`:` 等噪音转义）

## Closure

Status Note: 两个 Workstream 全部 item 落地且实跑验证（docx→MD 9/9 + xlsx 68/68 + ai-coder golden 12/12 + 受影响 8 模块全量 BUILD SUCCESS）；独立 closure audit 判 ALLOW-with-conditions，5 项条件（提交、两处文本失实修正、Closure 填写、doc-links 裁决、samples 残留与 fixture 复现缺口）已全部处置。
Completed: 2026-10-12

Closure Audit Evidence:

- Reviewer / Agent: 独立 general-purpose 子 agent（fresh session，task_id agent_6b4f51eb-73a3-4872-9d73-12bfc9232a18，与实现 session 不同）
- Evidence:
  - Workstream A 全部检查点 PASS（WordNumberingPart/WordMarkdownContext/WordXmlHelper 四点/ListState/outlineLvl<9/空标题跳过/findCellAtGridCol/escapeCell 幂等，附文件行号；TestDocxToMarkdownConverter 实跑 9/9；Anti-Hollow 调用链 convertFromResource→convertFromNode→extractParagraphText/handleTable 连通）
  - Workstream B 全部检查点 PASS（Normalizer 两处挂载+根重命名/isAnchorTag 三锚点/logBase 双侧/组合图解析与分组写回/气泡双向/样式路径/ExcelTemplate 防御；nop-ooxml-xlsx 实跑 68/68；testRoundTripKeepsCompatibility 端到端真实）
  - Deferred 诚实性：bubbleSize/3D 系/ComboChartRenderer/脚注页眉 均裁定诚实；发现并已修正两处文本失实（A4 numStyleLink 据实降级 Deferred、旋转写回理由对齐实际注释原文）
  - `check-plan-checklist --strict` 退出码 0；`scan-hollow-implementations --module nop-ooxml-xlsx --severity high` 退出码 0
  - git status 复核：改动文件与 plan Targets 一致（XptWordTableParser 为 parseCell 签名涟漪适配，已在日志记录），无 _tmp/target 垃圾；samples/generated-pie-chart 测试残留已还原；gen_docx_fixture.py 已自包含化（doc-img.png 内嵌生成，复现实测通过）
  - Deferred 项分类检查：无 in-scope live defect 被降级（numStyleLink 属罕见形态主路径已覆盖）

Follow-up:

- nop-chart-export 渲染端消费 series.type 改进 Combo 分组（optimization candidate）
- escapeMarkdown 转义集与 mammoth 对齐评估（`/`、`:` 等噪音转义）
- master HEAD 预存的 7 处 doc 坏链（nop-db-migration-roadmap/2437/nop-jq bugs note）归属其 owner session 处理
