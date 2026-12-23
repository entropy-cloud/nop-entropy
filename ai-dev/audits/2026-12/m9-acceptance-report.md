# M9 验收报告（N9.7，plan 41）

> Date: 2026-12-23
> Verdict: **不达标（部分达标）** → 缺口回灌登记（见下）
> Inputs: m9-scoring.md（场景 A）、m9-scenario-b-scoring.md（场景 B）、m9-index-build.md（Phase 0）

## 场景 A（平台知识获取，20 题 × 2 arm，盲评）

| 维度 | nop-code arm (arm1) | 基线 arm (arm2) | 判定 |
|------|--------------------|-----------------|------|
| 准确性 | **39/40**（avg 1.95） | 37/40（avg 1.85） | **达标 ✓**（nop-code 不低于基线） |
| 引用正确性 | 40/40 | 39/40 | 达标 ✓ |
| 工具调用次数 | 95 | 53 | **不达标 ✗**（要求 nop-code 优 ≥20%，实际劣 ~79%） |

## 场景 B（应用开发任务，5 任务 × 2 arm，盲评；两 arm 均 BUILD SUCCESS）

| 维度 | nop-code arm (arm1) | 基线 arm (arm2) | 判定 |
|------|--------------------|-----------------|------|
| 总分（完成度+合规，max 20） | 16 | **18** | **不达标 ✗**（基线胜） |
| 具体 | batch.xdef 根级 `<listener>` schema 违规；`@BizModel("/demo/...")` 前缀违规；XPL 未用 c:for | batch 属性误用（minor）；其余合规 | 平台合规是 nop-code arm 主要失分点 |

## 根因分析

1. nop-code 的查询面是**符号/图族**（symbol find/outline/refs），缺内容/XML/文档级搜索——场景 A 中 xdef/xml/docs 类问题退化为 grep 且调用次数翻倍；场景 B 中合规样例（xdef 真实形态、注解惯例）检索不便，导致 XML 合规失分。
2. 索引面仅覆盖 Java（`--file-pattern "*.java"`，XML/xmeta 资产不在索引面）——场景 B 的合规校验对象恰是 XML。

## 达标判定

- 准确性不低于基线：**达标**
- 工具调用效率优 ≥20%：**不达标**
- 场景 B 完成率/合规率：**不达标**（基线胜）
- 总判定：**不达标 → 缺口回灌（下）**

## 缺口回灌（N9.7 登记 → roadmap 新增 todo WI）

| 缺口 | 回灌 WI | 内容 |
|------|--------|------|
| 内容/XML/文档级搜索查询面缺失 | N12.1 | nop-code 新增内容/资源搜索查询命令与 GraphQL 面（覆盖 XML/xmeta/docs），使 xdef/xml/docs 类问题无需退化为 grep |
| 平台合规自检面缺失 | N12.2 | nop-code 新增 xdef 校验命令（对 ORM/WF/batch XML 产物离线 xdef 校验），支持开发 arm 自检平台合规 |

（WI 编号 N12.x 顺延，登记于 roadmap M10 之后新增 M12 里程碑组。）

## Token 估算对照表（R-audit-1 F2：必填，估算口径见下）

| 维度 | nop-code arm (arm1) | 基线 arm (arm2) | 口径 |
|------|--------------------|-----------------|------|
| 工具调用次数 | 95 | 53 | arms 自报 footer 合计 |
| 单次调用典型返回体 | CLI JSON（symbol find 单次返回体可达数 KB，如 3 items ≈ 2-4KB） | grep 行级命中/文件读取片段（数百字节-数 KB） | 抽样观察 |
| 估算单题输入 token 量级 | 高（CLI JSON 冗长，且 symbol find 高频返回无关 PROPERTY 噪声） | 中低（grep 精确命中） | 定性估算 |
| 估算结论 | token 效率劣于基线（与调用次数劣化同向，且 CLI JSON 返回体进一步放大差距） | — | 定性 |

精确 tokenizer 计量未纳入本次（Non-Blocking Follow-up）；上表为执行后定性估算，结论与工具调用次数判据一致：nop-code arm 在当前查询面（符号族 + JSON 冗长返回）下 token 效率劣于基线。

## 环境与限制声明

单次对照实验、无统计显著性；两 arm 各为独立 fresh subagent 会话（leakage 控制见 plan 41 协议）；工具调用次数为 arms 自报 footer 合计；token 效率仅估算口径（未纳入判定）；索引面 = Java-only（XML 资产排除，见 m9-index-build.md 尝试记录）。
