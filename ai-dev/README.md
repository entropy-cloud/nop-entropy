# ai-dev — nop-entropy 平台开发文档

> **受众**：开发 nop-entropy 平台本身的 AI 和开发者。如果你在使用 Nop 构建业务应用，请参考 `docs-for-ai/`。

## 定位

本目录包含 nop-entropy 平台开发过程中的设计、计划和记录。

| | `docs-for-ai/` | `ai-dev/`（本目录） |
|---|---|---|
| **面向** | 使用 Nop 构建业务应用 | 开发 Nop 平台本身 |
| **读者** | 业务应用开发者 / AI | 平台开发者 / AI |

**规范性 vs 过程记录**：`design/`（架构决策、使用契约）是规范性的 source of truth；`logs/`、`bugs/`、`plans/` 是开发过程记录。

## 目录结构

| 目录 | 用途 | 入口文件 |
|------|------|---------|
| `plans/` | 执行计划（含 status、exit criteria） | `plans/00-plan-authoring-and-execution-guide.md` |
| `logs/` | 每日开发上下文、决策记录 | `logs/00-log-writing-guide.md` |
| `design/` | 架构决策 + 使用契约 + 需求规格 | `design/00-design-writing-guide.md` |
| `backlog/` | Roadmap（按子系统/主题的执行路线图，状态索引；mission 的 `roadmapPath` 指向此处） | `backlog/*-roadmap.md` |
| `analysis/` | AI 调研、对比、评估 | `analysis/00-analysis-writing-guide.md` |
| `articles/` | 技术论述与评析文章 | `articles/grc-universal-software-construction-theory.md` |
| `discussions/` | 人与 AI 多轮对话，澄清模糊需求 | `discussions/00-discussion-writing-guide.md` |
| `bugs/` | 复杂 bug 的修复记录 | `bugs/00-bug-fix-note-writing-guide.md` |
| `lessons/` | 跨会话 durable 实践规则 | `lessons/00-lesson-note-writing-guide.md` |
| `audits/` | 代码和设计审计记录 | `README.md` |
| `lessons/` | 经验教训索引 | `README.md` |
| `skills/` | 可复用的审计/review prompt 模板（含 `invariant-loop-audit-prompt.md` 不变式闭环方法论） | — |
| `references/` | 外部论文/资料存档（PDF + Markdown） | `references/README.md` |
| `issues/` | 未决问题来件（外部报告与 AI 自动发现；未决时登记，路由/退出见契约） | `issues/00-issue-writing-guide.md` |
| `handbook/` | 内部工程手册（runbook、走查、现场手册、领域教程、查询路由；只链接规则） | `handbook/README.md` |
| `registries/` | 人工维护、机器可读的权威登记数据（schema + validator） | `registries/README.md` |
| `generated/` | 由 docs/registries 派生的只读索引与报告（可重生成、不手改） | `generated/README.md` |
| `age-guides/` | AGE 方法指南路由索引（各目录 `00-*-guide.md` 仍是本地格式权威） | `age-guides/README.md` |

## AGE 0.2 分类映射（nop-entropy 适配）

| AGE 0.2 角色 | nop-entropy `ai-dev/` 位置 | 说明 |
| --- | --- | --- |
| `age-guides/` | `age-guides/README.md` + 各目录 `00-*-guide.md` | 方法指南路由集中索引；每目录的本地编写指南保持原位与权威 |
| `context/` | 仓库根 `AGENTS.md` + `ai-dev/README.md` | 最小必读与路由在根上下文；不另建 context 目录 |
| `roadmaps/` | `backlog/` | 保留 `backlog/` 名称；mission 的 `roadmapPath` 契约指向此处 |
| `plans/` | `plans/` | 同名 |
| `requirements/` + `design/` + `architecture/` | `design/` | 需求规格、架构决策与使用契约同置 `design/`（按子系统分目录） |
| `issues/` | `issues/` | AGE 0.2 未决问题来件契约 `issues/00-issue-writing-guide.md` |
| `handbook/` | `handbook/` | 项目内部工程手册；规则链接到 `design/` 与 `AGENTS.md` |
| `references/` | `references/` | 外部收集资料 |
| `skills/` | `skills/` | 可复用审计/review prompt 货架 |
| `registries/` | `registries/` | 权威机器可读登记数据（schema + validator） |
| `generated/` | `generated/` | 派生只读索引/报告 |
| `input/` | `inputs/` | 保留 `inputs/` 名称（既有输入归档） |
| `audits/` `analysis/` `bugs/` `discussions/` `lessons/` `logs/` `testing/` | 同名 | 直接映射 |
| legacy | `archive/` `archived/` `articles/` | 历史遗留形态；fix-on-touch，不批量迁移 |

## 约定

- `docs/` 是历史遗留目录，不接收新内容；AI 开发文档一律放在本目录（`ai-dev/`）下。
- 所有 AI 开发计划必须写在 `plans/` 下，禁止写入 `docs/plans/`。
- 每个子目录的 `00-*-guide.md` 或 `README.md` 是该目录的入口和规范。
- 按时间组织的内容（logs、bugs）采用逆序排列（最新在前）。

## 归档规范

当 `plans/` 或 `audits/` 目录下文件数量过多时，将已完成的旧文件归档到 `archived/` 目录：

```
ai-dev/
├── plans/                  # 活跃的 plans
├── audits/                 # 活跃的 audits
└── archived/
    ├── plans/
    │   └── YYYY-MM/        # 按月归档
    └── audits/
        └── YYYY-MM/        # 按月归档
```

`archived/missions-2026-11-22/` 存放已退役的 mission 配置，与文档归档并列，不纳入 `plans/` / `audits/` 的月份分片。

### 归档策略

- **按实体类型为第一级分类**，按月份（YYYY-MM）为第二级分类
- 采用 `archived/{type}/YYYY-MM/` 而非 `archived/YYYY-MM/{type}/`
- 使用 YYYY-MM 单层目录，字母序天然按时间排列

### 设计理由

1. 实际使用中以类型查找为主（"找某个 plan"比"找某个月的所有东西"更常见）
2. 与源目录结构对称：`plans/` → `archived/plans/`，归档脚本简单
3. plans 和 audits 生命周期可能不同，按类型分开便于独立管理清理策略

### 归档时机

将已标记为 completed/done 且超过活跃期的文件移动到对应月份的归档目录：

```
plans/已完成旧文件 → archived/plans/2026-04/
audits/已完成旧文件 → archived/audits/2026-05/
```
