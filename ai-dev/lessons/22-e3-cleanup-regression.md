# 22: E3 修复引入回归 — "两分支相同"的 dead conditional 可能是语义必需

> Date: 2026-11-29
> Severity: Medium — WI6 链头提升循环清理导致 3 个 runtime acceptance E2E 回归（endpoint not mapped）

## 场景

E3 R2 审查将 `IrJobGraphCompiler` 链头提升循环中的

```java
if (!headSet.add(n.getId())) { grew = true; } else { grew = true; }
```

标记为 dead conditional（Minor：两分支行为相同）。修复时改成 `grew = headSet.add(n.getId());`——字面上等价、语义上不同：**当 add() 返回 false（id 已入队但尚未处理）时不再置位 grew，外层 while 提前终止**，新晋链头不被展开，下游顶点映射缺失。

## 根因

1. "无条件置位"不是冗余，而是**不动点迭代的推进保证**——已入队未处理的头需要强制再跑一轮。
2. 审查建议只看两分支字面相同，未推演 grew 在不动点循环中的收敛语义；修复者按字面等价替换，编译期与单测（该路径无直达用例）均不能拦截。

## 教训

1. **清理"两分支相同"的条件前，先证伪"无条件副作用"在所处循环/迭代中的角色**——reducer 式 `x = add()` 与 `add(); x = true;` 在不动点循环里收敛行为不同。
2. E3 修复本身也要走回归验证：本轮由全量 sweep 抓出（单测无覆盖的路径靠模块 sweep 兜底）。
3. 审查 finding 的修复 PR 应在描述中声明"未改变语义"的证据方式，不能只凭字面等价。
