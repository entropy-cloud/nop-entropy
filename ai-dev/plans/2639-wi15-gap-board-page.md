# 2639 WI15 未解析引用/知识缺口看板页面

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI15（M4，诚实信封看板）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.5/§5（缺口看板：UnresolvedRef + gap analyzer 结构化诚实信封）
> Related: 依赖 WI12（2635 completed）、WI11（2620 completed）；数据面 getGraphGaps 已落地
> Review: 第 1 轮独立对抗性审查完成（2026-12-19，verdict executable-as-is，2 处 must-fix 吸收）：①响应契约不对称——heuristicEdges[] 项仅 from/to/extractorId 3 列（无 edgeType/deltaLayer，BizModel L258-260），看板按 3 列渲染不复用 unresolved 5 列模板；stub 的 unresolved item 须补齐 extractorId/deltaLayer 5 keys。②fetch 复用——applyGaps 目前丢弃 edge 数组，扩展 state.gapsRaw 保留完整 payload，看板优先读 state、为空才 fetch（角标与看板一次请求，计数一致天然成立）。

## Purpose

把 WI11 的缺口数据面（getGraphGaps）渲染为工作台**缺口看板**：unresolved 边表 +
heuristic 近似边表 + 固定 `provenComplete=false` 信封头，显式声明盲区、不宣称完整。

## Current Baseline

（2026-12-19 live 核对）

- 数据面已齐：`getGraphGaps(indexId)` 返回 `{ unresolvedEdges[], heuristicEdges[], summary:{unresolvedCount, heuristicCount, provenComplete:false} }`（`@Auth(roles="admin")`）；gaps 角标已在工作台常显（WI12）。
- 工作台已有底部抽屉（WI14）与全息卡、traced 高亮等交互模式；data.js 纯函数层 + node 测试 16/16。
- WI11 定义的 coverage gap（死模型检测）与 precision gap 自动检测属 WI8 follow-up（nop-code.md 已注明），**不在本 plan scope**——看板先呈现已落库的两类结构化缺口。

## Goals

- 抽屉新增「知识缺口」区：unresolved 边表（from/to/edgeType/extractorId/deltaLayer，行点击图上高亮+开全息卡）、heuristic 边表、信封头（计数 + provenComplete=false 徽标 + 文案「以下为静态分析盲区，不宣称完整」）。
- data.js `toGapBoard` 纯函数 + node 测试。

## Non-Goals

- 死模型/coverage gap 自动检测（WI8 follow-up，另行裁定）；缺口修复建议生成；看板导出。

## Scope

### In Scope

- 前端 only：抽屉缺口区 + toGapBoard + node 测试 + stub 扩展 + 浏览器冒烟。
- Owner doc：nop-code.md WI15 段（看板 = getGraphGaps 渲染契约 + 盲区声明文案）。

### Out Of Scope

- 后端改动（零 Java 变更——数据面 WI11 已完成并审计）。

## Execution Plan

### Phase 1 - 缺口看板区（前端）

Status: completed
Targets: 工作台前端（workbench.mjs / lib/data.js / index.html）、node 测试、owner doc

- Item Types: `Feature`、`Proof`

- [x] `toGapBoard(gaps)`：getGraphGaps 响应 → 看板视图模型；契约校验（summary.provenComplete 必为 boolean 且恒 false——若为 true 显式抛错：诚实信封不允许宣称完整）；unresolved（5 列：from/to/edgeType/extractorId/deltaLayer）/heuristic（3 列：from/to/extractorId——响应无 edgeType/deltaLayer，审查 ①）分表
- [x] **（审查 ②）fetch 复用**：applyGaps/state 扩展 `gapsRaw` 保留完整 payload，看板优先读 state.gapsRaw、为空才 fetch——一次请求服务角标+看板
- [x] 抽屉「知识缺口」区：信封头（unresolvedCount/heuristicCount/provenComplete=false 徽标）+ 两张表；行点击 → 图上 traced 高亮（unresolved 边若不可高亮——toPath 为 bizObjName 非路径——显示显式说明而非静默无效果）
- [x] node 测试：toGapBoard 契约（含 provenComplete=true 抛错、heuristic 3 列不对称）、分表正确性
- [x] 浏览器冒烟（stub 扩展：unresolved item 补齐 extractorId/deltaLayer 5 keys）：看板渲染 → unresolved 行点击高亮/说明 → 与 WI12 角标计数一致（同源 gapsRaw）
- [x] Owner doc：nop-code.md 增 WI15 段

Exit Criteria:

- [x] node 测试全绿；**端到端验证**：browser-use 冒烟看板三交互走通
- [x] **无静默跳过**：provenComplete=true 抛错；不可高亮行显式说明
- [x] Owner doc 已更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 端到端：看板冒烟三交互走通
- [x] focused verification：node 测试全绿（无 Java 变更，No owner-build required）
- [x] 无静默降级（provenComplete 契约硬校验）
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：toGapBoard 被看板运行时调用
- [x] No Java build required（纯前端变更）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- coverage/precision gap 自动检测（WI8 follow-up 同源）。

## Optional Sections

（暂无）

## Closure

Status Note: WI15 落地——toGapBoard（provenComplete=true 显式抛错的诚实信封硬校验 + unresolved 5 列/heuristic 3 列不对称契约）+ 抽屉缺口看板区（信封头徽标/盲区文案/行点击高亮+开卡/不可高亮显式说明）+ gapsRaw fetch 复用。纯前端变更（零 Java）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - data.js toGapBoard 契约逐项核（data.js:342；validateGaps 先行、true 抛错、5/3 列不对称）；applyGaps state.gapsRaw（:145-148）
  - workbench.mjs loadGapBoard 先读 state 后 fetch（:238）、行点击两分支、btn-gaps 接线（:473-474）；index.html gap-box 就位
  - 工具：node --test 17/17 exit 0；checklist --strict exit 0；doc-links --strict exit 0（仅无关 plan 2636 既有 warning）
  - 零 Java 断言核：fff2f6a9e7 --stat 仅前端/docs/plan 文件
  - Docs 一致：nop-code.md:230 WI15 段与 live 吻合；daily log 条目吻合
  - CLOSURE_APPROVED
