# 21: 计划检查器的节定位用 content.indexOf(标题原文)——前缀标题（"## Closure Gates" vs "## Closure"）碰撞使 Closure 内容解析错位

> Date: 2026-11-28
> Severity: Low — plan 2597/2598 closure 收口期，`check-plan-checklist.mjs --strict` 对**内容完全合规**的 plan 报假阴性（Missing "Status Note:"/… 全套七条），实为节内容切片错位；plan 文本本身零问题

## 场景

plan 2598（nop-devtools-gateway WI3）收口时 `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 报七条 "Missing … in Closure section"，但该节 Status Note / Reviewer / Evidence 全部真实在文件里。排查发现 `parseSections` 的节范围用 **`content.indexOf(line)`（标题原文全文首现位置）** 做 `startIndex`：plan 同时存在 `## Closure Gates` 与 `## Closure` 两个标题，而 `## Closure` 的原文首次出现在**更早的 "## Closure Gates" 标题行内**（前缀包含），于是 `/^Closure$/` 命中的 Closure 节的 `startIndex` 被定位到 Gates 节——切片内容是 Closure Gates 的 checklist，自然"没有" Status Note。workaround：把 `## Closure` 节移到 `## Closure Gates` 之前（首个文本出现位置即真实节）即可让 strict 通过。

同日另一处相关信号：plan 2597 收口时同一检查器直接通过——彼时 plan 的 Closure 节恰好也在 Gates 节**之后**且 indexOf 前缀碰撞同样存在，但 2597 的 Closure 文本里含 "Closure Audit Evidence"/"closure audit" 字样恰好落在（错位后更长的）切片里，掩盖了错位。**同一缺陷，两种表现：一假阳一假阴**。

## 根因

1. **节定位以"标题原文在全文中的首现 index"为锚**，而 Markdown 标题存在前缀包含关系（`Closure` ⊂ `Closure Gates`）——`indexOf` 语义（找文本首现）与意图（找该标题**行**的位置）不一致。
2. **假阴/假阳双面性**：错位切片既可能吞掉真节内容（本例，报假阴性 Missing），也可能把相邻节的 checklist 计入本节（反向场景：Gates 的未勾项算到 Closure 头上）。依赖此工具做 `--strict` 关门判定时，工具缺陷直接污染 plan 收口的机器判据。

## 正确做法

1. **短期（已验证的 workaround）**：让 `## Closure` 节在文件中先于 `## Closure Gates` 出现（或改名避免前缀包含），使 `indexOf` 首现即真实节位置。
2. **根修（follow-up）**：`parseSections` 改用**行号切片**——section 边界 = 该标题行的行 index（`lines` 数组里已有 `startLine`/`endLine`），切内容用 `lines.slice(startLine, endLine).join('\n')`，彻底不依赖文本 indexOf；或对标题匹配加 `^\n` 锚（`content.indexOf('\n' + line + '\n')` 类行级定位）。
3. **防回归**：给 `check-plan-checklist.mjs` 补一条合成夹具测试——plan 同时含 `## Closure Gates` 与 `## Closure`（Gates 在前），断言 Closure 节切片含 Status Note/Evidence 且 strict 通过（先红后绿）。

## 判定规则

> **凡以"文本首现位置"为锚的解析逻辑，必须先确认锚文本不存在前缀包含的兄弟形态**（标题/键名/标记符）；存在即改行级定位或显式全行匹配。工具是门禁判据时，假阴性（漏报）与假阳性（误报）同为缺陷——本次假阴性差点让合规 plan 被迫回退状态。

## Preventive Checklist

- 新写/修改任何"按标题/标记切节"的脚本：先枚举全部标题，检查前缀包含关系；
- 治理工具的行为变更必须带合成夹具回归测试（先红后绿），门禁工具自身也要有回归面；
- 遇到门禁工具输出与文件实文矛盾时，先怀疑解析错位（打印切片内容验证），再怀疑文件本身——本次七条 "Missing" 全部为切片错位的影子。

## Related

- `ai-dev/plans/00-plan-authoring-and-execution-guide.md` 规则 #26（checklist 工具为 completed 关门判据——工具缺陷影响关门语义）；
- lesson 18（治理文本的静默替换失配——同族"工具静默行为污染治理判据"）。
