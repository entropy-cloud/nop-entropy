# nop-artifact-patch 设计索引

> 本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织。

## 文档结构

| 文档 | 层级 | 职责 |
|---|---|---|
| [nop-artifact-patch-design.md](nop-artifact-patch-design.md) | Vision + Architecture Baseline + 格式与执行契约 | 唯一的规范性事实源：身份模型、patch 格式、布局策略、生成/应用/合并算法、dry-run、安全模型、CLI 契约、模块边界与被拒方案。 |
| [nop-artifact-patch-manifest.schema.json](nop-artifact-patch-manifest.schema.json) | 线格式的机器可读约束 | manifest v1 的结构、字段、op 判别联合、整数/编码范围；跨字段语义不变量仍以设计文档为准。 |
| [nop-artifact-patch-manifest-v2.schema.json](nop-artifact-patch-manifest-v2.schema.json) | 线格式的机器可读约束 | manifest v2 的结构（`kind: dir`、内容判定嵌套、op `method`）与编码范围；跨字段语义不变量仍以设计文档为准。 |
| [nop-artifact-patch-roadmap.md](../../backlog/nop-artifact-patch-roadmap.md) | 时效性（roadmap） | 唯一的动态状态块：Gate、成功 Oracle、分波次 Work Items 与里程碑；不重复格式与算法口径。 |

## 阅读顺序

1. 先读 [设计文档](nop-artifact-patch-design.md) 的“设计结论”与“拒绝了什么”。
2. 实现前读对应的专题章节：身份模型（§三）、patch 格式（§四）、布局策略（§五）、生成（§六）、应用（§七）、安全（§八）、CLI（§九）、模块边界（§十）、dry-run（§十一）、多 patch 合并（§十二）。
3. 需要安排或检查执行进度时读 [roadmap](../../backlog/nop-artifact-patch-roadmap.md)；其 Wave 0 固定了线格式 fixture 与签名测试向量的冻结门。

## 边界

- 本组设计只负责 jar / Spring Boot fat jar 的产物级差异打包与应用，不做包管理、构建调度、运行时插件加载，也不替代 Nop Delta。
- 所有格式、限额、摘要输入与状态机口径只写在本目录的设计文档；roadmap 与使用文档只链接或摘要，以本设计为准。
- 实施阶段的证据报告、裁定与计划放在 `ai-dev/analysis/`、`ai-dev/plans/`、`ai-dev/logs/`；设计文档不承载历史演进。
