# 独立证明空间：statemachine.yaml + XLang 表达式子集的可证明业务知识模型

> Status: open
> Date: 2026-12-20
> Scope: nop state-machine.xdef、XLang 表达式子集、形式化语义载体选型（Lean4/TLA+/K/Dafny/Rattle/MoonBit）
> Conclusion: 该目标下证明对象是 DSL 语义模型本身而非 Java 代码，形式化成本可控；推荐 TLA+/TLC 做具体业务状态机的性质快检（L1），Lean 4 做正式语义定义与全称证明（L2），Dafny/生成式参考解释器打通与 nop 的 Java 边界（L3）；Rattle 降级为可选实验路线。

## Context

- 前置分析：`ai-dev/analysis/2026-12/2026-12-20a-rattle-proof-mechanism-nop-statemachine-verification.md`（结论基于"证明 Java 解释器"的假设，本文按新目标重新评估并取代其结论部分）。
- 新目标：业务分析产出业务知识 → 写成 `statemachine.yaml` 类文件，只用 XLang 的简单表达式子集 + 少量具有明确定义的对象调用；围绕这个**封闭的证明空间**做完全证明。Java 运行时不在证明范围内。
- 证明空间三要素：
  1. DSL 结构：状态、转移、guard、action（对应 `state-machine.xdef` 的 state/transition/actions 结构）；
  2. 表达式语言：XLang 子集（字面量、算术/比较/逻辑、变量与属性访问、白名单纯函数调用）；
  3. 效果面：少量对象调用，每个调用以 `requires/ensures` 契约声明（契约即公理，独立空间内可接受）。

## 一、目标重述对评估的根本影响

- 20a 的核心障碍是"Java 程序无法被 Rattle 等工具端到端证明"。新目标下 Java 完全退出证明范围，障碍消失。
- 证明对象变为：**DSL 的形式语义 + 具体业务定义在语义上的命题**。命题分两类：
  - **具体定义的命题**：对某个 statemachine.yaml 证"无死锁""终态可达""guard 互斥且完备""不变式保持""给定输入序列的 trace 符合业务预期"。
  - **语义元性质**：step 关系确定性、表达式求值纯性/终止性、类型安全。
- 形式化工作量对标 exprc（算术表达式语言 + 解释器，实现 712 行、证明约 1,400 行、顶层定理一行）：本 DSL 的表达式子集与 exprc 同量级，step 关系是浅层归纳定义——**完全证明在单人/AI 辅助数周量级内可行**，不再是"高不可攀"。

## 二、证明空间的边界定义（工程前提，比选工具更关键）

- **表达式白名单**：字面量、四则/比较/布尔逻辑、变量引用、有限深度属性访问、白名单纯函数（如 `length/isEmpty/contains`）；禁止任意方法反射、模板循环、隐式类型转换。
- **对象调用契约化**：白名单对象（如 `context.user`）的每个方法给 `requires/ensures`；在 Lean/TLA+ 中建模为带前置条件的函数/关系，在 Dafny 中即原生契约。调用方契约不满足时定义拒绝执行（fail-fast），这是可证明的。
- **action 受限**：仅允许状态槽赋值 + 白名单调用；循环/递归要么禁止、要么要求终止度量（`decreases`）。
- **xdef 即语义源**：`state-machine.xdef` 本身就是结构语义的载体，可写 xdef→形式语法（Lean inductive / TLA+ / Dafny datatype）的转换器；表达式沿用 XLang parser 到 AST，证明面向 AST。**xdef→形式定义的翻译器是新增的关键工件**，需要自身正确性保障（契约测试 + 差分测试，不必形式化）。
- 明确"证明外"清单写入文档：资源耗尽、IO 时序、并发调度、翻译器 bug、白名单契约的真实性（它们约束的是模型内世界）。

## 三、各载体在独立证明空间目标下的重新排位

### L1: TLA+/PlusCal + TLC（业务知识快检，立即可用）

- 状态机天然匹配 TLA+ action 模型；把 yaml 的状态/转移/guard 翻译成 TLA+，TLC 全自动模型检查无死锁、不变式、终态可达、确定性。
- 表达式子集建模为 TLA+ operator，状态域有限时检查完全自动；数值无限域时需 bounded 或改用 Apalache 符号检查。
- 优点：数天可落地，最快验证"业务知识本身写对了"；AWS 工业先例。缺点：只到模型层，全称归纳性质要 TLAPS（半自动），无到执行的链路。
- **判定：第一道防线，推荐立即启动。**

### L2: Lean 4（正式语义定义 + 全称证明，AI 证明红利最厚）

- inductive 定义 AST 与 step/eval 关系，证元性质（确定性、求值终止、类型安全）与具体定义的全称性质（对所有输入的不变式）。
- AI 辅助生态当前最厚（Lean Copilot、AlphaProof/Athena 类均以 Lean 为载体）；Rattle 的 x86-model 本身是 Lean 写的，x86/Linux UserMachine 可直接复用——若未来想把执行器证到机器层，这条路已铺好半截。
- 可经 Lean 代码生成产出参考解释器。
- **判定：正式证明空间的推荐主载体。** Coq/Rocq、Isabelle 同类，方法论等价（CompCert/CakeML/seL4 先例），AI 动量弱于 Lean，作备选。

### L2': K Framework（可选，一 定义多产出）

- 同一份操作语义自动得到解释器、符号执行器、模型检查器；KEVM/K-Java 先例证明其"证明 DSL 语义"的定位完全对口。
- 缺点：接入成本最高的工具链（学习曲线 + 工程重量），对单一小型 DSL 属杀鸡用牛刀。
- **判定：仅当未来要同时维护多个 DSL 语义（rule/task/wf 都要）时再评估。**

### L3: （已取消）Dafny 解释器 → Java

- 原设想的"生成被证执行器供 nop 集成"在纯离线定位下无必要，整层取消。仅当未来要求执行器本体被证明时再启用。

### Rattle（重新评估：从"不可用"升为"可选实验路线"）

- 新目标下 Rattle 的硬伤（FFI 公理化、无 JVM 目标）不再命中：证明空间封闭，对象调用契约化后 exprc 模式**精确适用**——DSL 语义写成 Rattle 函数 + AnTT twin，状态机 step 证到 x86 字节。
- 真实成本参考 exprc：小 DSL 全栈证明约数千行 AnTT + 数百行 .rt，AI（Claude + 官方 skills）辅助下是一次可行的技术验证（spike）。
- 风险保持不变：research preview、不接收贡献、仅 x86-64 Linux、Bazel、AnTT kernel 新且 soundness-record 有历史 false-accept（已修）、证明即项的写作范式学习成本。
- **判定：作为"证明能力验证 spike"或未来原生执行器的实验路线可选；不作为生产载体。它的最大价值是 skills 化的 AI 证明工作流模板，可移植到 Lean/OpenJML 工作流。**

### MoonBit（排位不变，与目标无交集）

- 实验性 `moon prove`（Why3→z3/cvc5）是程序验证器，可证"MoonBit 写的解释器"，不证 DSL 语义本身；无依赖类型、无 Lean 式语义建模生态。仅当执行器考虑 wasm/边缘部署时再看。

### 退场的工具（新目标下理由更新）

- OpenJML/KeY/VerCors/JBMC：对象是 Java 程序，本目标 Java 不在证明范围。OpenJML 保留一个残值场景：给 Java 侧胶水/白名单对象实现做局部验证。
- Verus/Creusot/Prusti/Kani：Rust 专属，不适用（Prusti 已停维）。
- Harmonic Athena/AlphaProof：闭源/研究性，不可接入；作为"Lean 是 AI 证明主战场"的趋势佐证。

## 四、推荐架构：单一语义源，三层产出

> 2026-12-20 补充裁定：该工具为**纯离线使用，与业务代码运行时无关**。据此 L3 整层取消（不需要"被证执行器跑在生产里"），最终主力 = TLC + Lean 双工具：TLC 作为每个业务 yaml 的全自动性质快检（离线门禁第一层），Lean 承载正式形式语义与全称证明（离线门禁第二层）。MoonBit 明确排除出主力候选：`moon prove` 验证的是"MoonBit 程序满足契约"（解释器正确性），无法对 statemachine.yaml 这类**定义数据**陈述和检查业务性质（无死锁、不变式、可达性），能力定位错位；且 experimental、无依赖类型、不适合语义建模。

```
业务分析 → statemachine.yaml（xdef 约束）
              │
        xdef→formal 翻译器（契约测试保障）
              │
     ┌────────┼──────────────┐
  L1 TLA+/TLC   L2 Lean4 语义+证明   L3 Dafny 解释器→Java
  （性质快检）  （元性质+全称性质）  （被证执行器，nop 集成）
```

- L1 与 L2 可并行：L1 验证具体业务定义，L2 沉淀语义定义（一次投入，所有 yaml 复用）。
- L3 按需：只有当 nop 需要"被证执行器在 JVM 内跑"时启动；否则 Lean/K 生成参考解释器 + Java 实现的一致性契约测试（差分测试）兜底。
- 表达式子集的语义以文档形式写入 `ai-dev/design/`（SSOT），翻译器与各载体定义均从它派生。

## Conclusion

- 独立证明空间目标下，"完全证明"从远期愿景变为近期可执行：DSL 小到可以完整形式化，对标 exprc 量级。
- 选型（2026-12-20 离线定位裁定后）：**TLC（L1，每个 yaml 的全自动性质快检）+ Lean 4（L2，主力载体：形式语义 + 全称证明）**，双双作为 CI 离线门禁；L3 取消。K 留作多 DSL 时的再评估项；Rattle 可选作 AI 证明 spike；MoonBit 排除出主力候选（能力定位错位：验程序不验定义）。
- 被否决：OpenJML/KeY 作为主载体（Java 不在证明范围，降为局部工具）；为证明把业务知识搬进 Rattle/Dafny 之外的新语言生态（L3 已覆盖集成需求）。
- 后续工作：若立项，先写 `ai-dev/design/` 的"statemachine 可证明语义子集"设计（表达式白名单 + 对象契约清单 + xdef→formal 翻译器），再拆 L1/L2 plan。

## Open Questions

- [ ] 表达式子集白名单初版清单与 XLang AST 的对应关系（需读 `nop-kernel/nop-xlang` parser）。
- [ ] 对象调用的契约由谁维护：业务方还是平台（契约错误 = 独立空间内的假公理，需审计流程）。
- [ ] L1 翻译器目标：手写若干业务 yaml 的 TLA+ 版本先行验证，还是直接做 yaml→TLA+ 生成器。
- [ ] Lean 侧是否引入 Mathlib（表达式语义大概率不需要，保持依赖最小）。

## References

- `ai-dev/analysis/2026-12/2026-12-20a-rattle-proof-mechanism-nop-statemachine-verification.md`（被本文取代结论部分）
- `~/ai/rattle`：`rattle/examples/exprc/`（独立证明空间模式的完整范例）、`rattle/docs/THREAT_MODEL.md`、`skills/rattle/SKILL.md`
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`
- [TLA+](https://lamport.azurewebsites.net/tla/tla.html)、[Lean 4](https://lean-lang.org/)、[Lean Copilot](https://github.com/lean-dojo/LeanCopilot)、[K Framework](https://github.com/kframework/k)、[Dafny](https://dafny.org/)
- [MoonBit 验证文档](https://docs.moonbitlang.cn/language/verification.html)
