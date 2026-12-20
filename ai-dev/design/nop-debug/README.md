# nop-debug

本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织，承载 `nop-debug` 子系统的规范性设计：调试期诊断产物、其索引与读取契约。

## 文档

| 文档 | 层级 | 职责 |
|---|---|---|
| [dump-manifest-design.md](dump-manifest-design.md) | Vision + Architecture Baseline 双职 | `_dump` 清单（manifest）的产物契约、源路径逆映射、层归属算法、生成时机、门控关系、并发与错误语义、与 actuator/差量层 getter 的边界。 |

## 阅读顺序

1. `dump-manifest-design.md`（必读）：先读“设计结论”与“背景与动机”建立边界，再读“核心设计”。
2. 需要平台使用面时，读 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`；完整契约以本目录为准。

## 层级说明

`dump-manifest-design.md` 同时承担 Vision（清单要回答什么、不回答什么）与 Architecture Baseline（产物契约与算法规则）；后续若出现独立的调试面设计（如 dump 读取、清理、端点契约），再按 `ai-dev/design/00-design-writing-guide.md` 的层级规则拆分。
