# nop-db-migration 设计

本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织：Vision 层定义方向与不可违反的性质，Architecture Baseline 层定义系统组成与对象契约，专题层定义模型、方言、执行与恢复的具体语义。

## 文档结构

| 文档 | 层级 | 职责 |
|---|---|---|
| [00-vision.md](00-vision.md) | Vision | 定位、吸引子（必须成立的性质）、成功判据、Non-Goals、收敛路径、须由人裁决的门 |
| [01-architecture-baseline.md](01-architecture-baseline.md) | Architecture Baseline | 分层、核心对象职责、命令生命周期、账本与状态机、锁与事务、失败恢复、模块边界、入口与配置 |
| [02-migration-model.md](02-migration-model.md) | 专题 | 迁移 DSL、方言中立变更分类、EQL 一等公民、SQL 逃生舱、语义校验和、可逆性契约、前置条件、发现与 Delta |
| [03-dialect-and-ddl.md](03-dialect-and-ddl.md) | 专题 | 方言能力模型、DDL 渲染管线、`DdlSqlCreator` 复用、不支持能力的失败语义、零裸 JDBC 约束与证明方式、多库验证 |
| [04-execution-recovery-and-operations.md](04-execution-recovery-and-operations.md) | 专题 | 幂等/重放算法、检查点协议、崩溃恢复、补偿与回滚、validate/repair/baseline/out-of-order、CLI/启动/API、可观测性、三路径共存、安全 |

## 阅读顺序

1. 必读：`00-vision.md` → `01-architecture-baseline.md`。
2. 按需深入：迁移模型（`02`）→ 方言与 DDL（`03`）→ 执行与运维（`04`）。

## 职责边界

- 本目录只记录架构决策、使用契约与约束边界，不记录实现代码、执行过程或变更历史。
- 平台使用规范（API、开发模式）在 `docs-for-ai/`；本目录是平台开发决策的权威来源。
- 数据搬迁（分片扩容、CDC、机房迁移）由 `nop-orm-migration` 负责，本目录不定义其语义。
- `docs/db-migration/*` 是历史设计稿，不是权威来源。
