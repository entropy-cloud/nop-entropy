# nop-entropy 设计文档目录

本目录是 `nop-ontology` 模块（Palantir 等价本体层）的设计文档集。

**本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织**：每篇文档是各自主题的权威源（owner doc），执行与审计以其为基准；执行计划见 `ai-dev/backlog/nop-ontology-roadmap.md`。

## 文档结构与阅读顺序

| 文档 | 层级 | 职责 | 状态 |
|---|---|---|---|
| `00-vision.md` | Vision | 产品定位、成功标准、不可违反约束、non-goals、设计收敛路径 | active |
| `01-data-model.md` | Architecture Baseline（持久化面） | 本体原语→落地形态映射契约、模块自身数据库设计（动能面三实体）、绑定路径数据含义 | active |
| 02-dsl-design.md（待产出） | DSL 层 | ontology.xdef 原语语法与验收标准（发布物化格式 + 导入通道），roadmap WI5 | 未产出 |
| 03-codegen-pipeline.md（待产出） | 生成管线层 | 发布物化→orm/xmeta/xbiz 的展开与生成物策略，roadmap WI4 | 未产出 |

Architecture Baseline 中运行时部分（类型注册表、ObjectSet 执行、动作分发器）随 M1–M3 实现补齐为 04-runtime-baseline.md；当前以 `01-data-model.md` + roadmap 的全局设计约束为准。

> 注：上方两行"待产出"文档按仓库书写约定不加反引号（check-doc-links 将反引号路径视为必须存在的仓库内链接）。

## 必读路径

新读者：`00-vision.md` → `01-data-model.md`。
实施者：追加 roadmap `ai-dev/backlog/nop-ontology-roadmap.md`（含全局设计约束，所有 WI 必须遵守）。

## 与其他模块设计的关系

- `ai-dev/design/nop-metadata/` — 上游现状与瘦身对象：M5 迁移后其定义面废弃、治理运行时保留并指向本体对象身份。
- `ai-dev/design/nop-ai-agent/` — AI 消费面：M4 的工具暴露/OAG 与其 guardrails 体系衔接。
