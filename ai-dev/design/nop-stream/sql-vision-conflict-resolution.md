# sql-vision-conflict-resolution——SQL 范围治理裁定（D2 收窄表述）

> Status: active

## 1. 裁定结论

| 项 | 内容 |
|---|---|
| 裁定点 | SQL 能力边界的治理表述范围：全解除 / 收窄表述 / 保留（阻塞） |
| 结论 | **收窄表述**——vision 等文档按「窄范围 SQL 口径」的断言全集逐条对齐 |
| 效果 | 窄范围 SQL（单表、等值 join、窗口聚合等）纳入规划；「保留 → 除基础能力外全 blocked」分支未触发 |

## 2. 范围原则

- **窄范围纳入**（标注「规划」，状态见 AI 开发记录区对应 roadmap）：单表查询、静态维表 lookup join、双流**等值** join（hash / window merge 两种）、窗口与分析窗口聚合。
- **保持排除**（不放松）：代价优化器；非等值 / 范围 join；广播 join 与 BroadcastState（§七 #G36 永久排除不变）；Flink SQL / Table 栈复刻与方言全覆盖；CEP 级复杂编排；异步算子。
- 不改 `00-vision.md` §三 约束与 §八 15 条设计不变量（它们是被验证对象）。

## 3. 断言口径（承载于各 owner 文档的当前文本）

以下 owner 文档按上述收窄口径承载对应对齐文本，以各文档当前内容为准：

- `00-vision.md` §四/§五/§六/§七：join 行名收窄为「非等值 / 范围 / 广播 join」，等值 join（hash / window）与静态维表 lookup 纳入规划；SQL API 行收窄为「Flink SQL / Table 栈复刻、代价优化器、方言全覆盖」排除，窄范围流 SQL（EQL 复用）纳入规划，GraphQL 仍为主 API；收敛路径含窄范围 SQL 编译层与 join 算子阶段（复用既有语义，「不可逆序」不变）；裁决记录中的模型落点统一解释为 GraphIR 节点/spec 与 normalize 声明展开，不再授权 Transformation 活对象或 StreamComponents 第二语义源；「去除复杂 Join」限定为非等值 / 范围。
- `comparison.md` §4.1/§5.1/§14.2：SQL、双流 Join、TwoInputStreamOperator、声明式编排各行按 ⚠️ 规划口径标注（窄范围等值 join + 静态维表 lookup + 窄范围流 SQL；等值 join 需双输入算子；XDSL 编排已落地）。
- `component-roadmap.md` §1：「复杂 Join」限定为非等值 / 范围，等值 join 与窄范围流 SQL 纳入规划。
