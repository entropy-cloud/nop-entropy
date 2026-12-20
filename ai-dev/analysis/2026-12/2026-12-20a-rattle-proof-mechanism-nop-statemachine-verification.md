# Rattle 证明机制调研：能否证明 nop 状态机 + XLang 表达式的完全正确性

> Status: superseded
> Date: 2026-12-20
> Superseded By: `ai-dev/analysis/2026-12/2026-12-20b-independent-proof-space-statemachine-xlang-subset.md`
> Scope: anthropics/rattle（~/ai/rattle）、nop-kernel/nop-xdefs state-machine.xdef、nop-fsm、XLang 解释器；外部工具生态（OpenJML/KeY/Dafny/K/Lean/TLA+/MoonBit 等）
> Conclusion: Rattle 的证明能力真实且已内置"表达式解释器 + 编译器"全正确性范例，但其保证只覆盖 Rattle 编译出的 x86 原生程序，无法作用于现有 Java 解释器；把 XLang 表达式/状态机语义纳入完全证明在技术上可行，工程上必须以"语义形式化 + 分层工具链"实现，而非用 Java 重写。

## Context

- 用户目标：为 nop 平台内置状态机（`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`，104 行）定义一种可证明的状态机格式，把解析表达式、执行 action（`xpl-fn:(action)=>any`）乃至 XLang 脚本解释全部纳入证明范围。
- 决策点：(1) Rattle 能否直接利用；(2) 是否需要用别的语言重写解释器；(3) 有哪些已有证明工具可复用；(4) MoonBit 是否内置证明器。
- 本分析由三个并行子调研支撑：rattle 仓库深读（~/ai/rattle）、MoonBit 网络调研、验证工具生态调研。

## 一、Rattle 证明机制（实测仓库 ~/ai/rattle，commit 3237c1496）

### 1.1 架构与证明链路

- Rattle = 类 Rust 表面语法 + **MIR 形式语义 + 程序逻辑（Iris/RustBelt 系）** + **AnTT 证明助手** + **被证明的 x86 backend**。终点是 `x86-model/` 的 x86 处理器 + Linux 进程形式模型（tested, not proved against real hardware）。
- 链路：`requires/ensures` 契约（AnTT 语法）→ 编译器 lift 成 proof obligations → 对 MIR 程序逻辑证明 → backend 的 refinement 定理把语义保持到 x86 字节。
- **TCB（可信基）明确列出**（rattle/docs/THREAT_MODEL.md "What is trusted"）：AnTT kernel+elaborator+cache、前端 lowering、语义/程序逻辑定义、机器模型、driver、可执行文件本身与 bootstrap、Bazel。**borrow checker 和 proof generator 不被信任**——AnTT 检查它们的输出。
- backend 是 CompCert 式被验证的；编译器经 AnTT 自举（bootstrap 多轮字节一致）。

### 1.2 AnTT：自研 cubical 类型论证明助手（非 Lean、非 SMT）

- 独立 DSL，Agda 式语法，predicative Cartesian cubical type theory；打包为 Rust 库可被宿主扩展（antt/README.md）。
- **证明即项，无 tactic 脚本**：`rw/simp/omega/grind` 是可放进证明位置的项。内置 tactic：`omega`（线性算术）、`grind`（组合搜索，步数上限 4e6）等；**无 SMT 求解器集成**。
- 交互式 hole 工作流（`antt check --allow-holes`、`antt info`），无归纳自动化（induction 需手写小引理）。
- kernel 双实现：生产快速 kernel（信任）+ `kernels/proved` 慢 kernel（翻到 Lean 并证明无 ⊥），后者证明未公开、有未覆盖项；soundness-record.md 是持续 AI 红队台账，历史上确有 false-accepted 并已修复。

### 1.3 "AI 自动证明"的真实含义

1. **编译器自动 discharge 例行义务**：borrow checker 产出 derivation，proof-term 生成器转成证明项，默认 tactic `auto` 兜底；Rust dialect 下纯内存安全证明常零手写。
2. **AI（Claude 等）辅助写剩余证明**：仓库自带两个 Agent Skills（`skills/rattle/SKILL.md`、`skills/antt/SKILL.md`），工作流是 dev loop → 贴 goals → 先写循环不变式 → tactic 剩下的手写小引理；SKILL 明确禁止弱化契约/加 axiom 混过。无 AI 驱动的编译器组件。
- 即：AI 是"写证明的助手"，验证权在 AnTT kernel；不是全自动黑盒。

### 1.4 解释器证明的现成范例：exprc

- `rattle/examples/exprc`：完整证明了"小表达式语言 → x86 可执行文件"的编译器，顶层定理一行：`ensures { Prints result (twin.interpret expr) }`，crate `#![total]` 附带终止 + 不 panic。
- 语义以**解释器**定义：`eval`/`interpret` 是普通 Rattle 函数；AnTT 侧维护 twin 副本（`specs/Twins.antt`），twin 不需信任——不一致时第一个契约就证不出来。
- 证明成本量级：exprc 实现 712 行 .rt，spec+proof 约 1,400 行（≈2:1）；库 crate 更高（Vec：125 行实现 vs 1,930 行证明）；最小 IO 程序 cat 50 行 vs 351 行（≈7:1）。

### 1.5 对 Java/XLang 的硬边界

- **FFI 契约即公理**：调用 JVM 代码意味着接受手写公理 + 信任 linker/libc/后端处理，"one false axiom voids every guarantee"。官方 Open Questions 明确把跨语言定理组合（FFI proving）和"从 JVM/JS/.NET 渐进采用"列为**未解决问题**。
- 目标平台仅 x86-64 Linux（musl 静态）；无 JVM 后端。其他限制：`dyn` 动态分发支持差、unsafe 需手写分离逻辑证明（"much more work"）、大函数撞 AnTT step limit、资源耗尽不在契约范围、前端 trusted 且已知有 silent miscompile。

## 二、能否用它证明 nop 状态机 + XLang？

### 2.1 证明对象的两个层次

1. **程序层**：Java 解释器 I 对状态机定义 M 的执行结果符合 M 的语义（parse → guard 求值 → action 执行 → 转移）。
2. **元层**：DSL 语义本身的元性质（转移确定性、guard 完备性/互斥、无死锁、终态可达、action 语义类型安全）。

Rattle 只能证明"Rattle 写的 Rattle-编译的程序"。对 nop 而言：

- 程序层：**现有 Java 解释器（nop-fsm / NopStateMachine + ExpressionLanguage）无法被 Rattle 证明**——FFI 公理化后端到端保证归零，且 Rattle 无 JVM 目标。
- 若把状态机执行器 + 表达式求值器**用 Rattle 重写**，则 exprc 模式直接适用：XLang 表达式语义 → AnTT inductive 定义，状态机 step → Rattle 函数 + 契约，可证到 x86 字节级。但代价是整套执行器脱离 Java 生态，且 XLang（XPL 模板语法、反射式 bean 访问、IOC 集成）语义面巨大，形式化工作量远超 exprc 的玩具语言一到两个数量级。
- 元层：Rattle 也不是最优载体（它证明对象是程序；DSL 语义元性质用 Lean/K/TLA+ 更直接）。

### 2.2 XLang 纳入证明范围的现实评估

- 完全证明 XLang 全语言（模板、循环、字节码级 bean 反射）不现实也无必要。
- 可行的切法：定义**语义子集**（表达式 + 简单语句），先证子集解释器（形式化语义 + 参考实现一致），超出子集的脚本标记为"证明外"（运行时 RAC 兜底）。这与 Rattle 自己的做法同构：surface language 语义未定义、前端 trusted，证明只到 MIR——**先定义语义、再谈证明**是必要前提。当前 XLang 没有机器可读的形式语义，这是第一块缺口。

### 2.3 结论：Rattle 的定位

- **可利用的部分**：方法论（契约→obligation→kernel 检查、twin 不需信任、AI-assisted proof workflow、skills 即 AI 工作流模板）和 x86-model 的 x86/Linux 形式模型（Lean+AnTT 双实现，可能比自建语义省力）。
- **不可直接利用的部分**：不能验证 nop 的任何 Java 代码；research preview，"not maintained and not accepting contributions"，license Apache-2.0 但生态/工具链（Bazel、x86-64 Linux only）与 Java 全平台目标冲突。
- 判定：**不采用 Rattle 作为证明载体**；它是这一代"AI 可写证明"范式的最佳参照物，不是本项目可复用的基础设施。

## 三、Java 重写 vs 已有证明工具：方案对比

### Option A: 用 Java 重写解释器 + OpenJML/KeY 验证（留在 JVM）

- OpenJML：JML 契约 + Z3，挂在 javac 前端，原生 Java，接入成本最低；能证"step/fire 与 JML 编码的语义一致"，但把 DSL 语义形式化为 JML 谓词 = 语义写两遍，且证不了元层。GPLv2+Classpath。成熟度：活跃（openjml.org）。
- KeY 3.0：动态逻辑交互式证明，表达力最强，能产出机器可检查证明对象；先例 TimSort、Java Card 案例；成本中–高（难目标数十上百次交互）。GPLv2。
- 优点：保留 nop 全部 Java 资产，验证与实现同语言。
- 缺点：JML/KeY 无 AI 自动证明生态（LLM 只能外挂写注解，由 SMT 兜底校验——安全但费力）；"完全"证明受限于人写契约的完备性。

### Option B: Dafny 重写解释器核心 → 编译到 Java

- 全自动 SMT 验证（Boogie+Z3），官方 Java 后端；验证解释器/VM 先例充足。MIT。
- 优点：全自动程度最高的"完全证明"路线，产物仍是 Java 可集成。
- 缺点：验证的是 Dafny 源而非现有 Java；生成代码可读性差、与 nop IoC/XLang 框架集成成本高；复杂语义（动态反射访问）超出 Dafny 舒适区。

### Option C: Lean 4 / Coq / K Framework 形式化 DSL 语义（元层优先）

- Lean 4：写 DSL 语法定义 + inductive 操作语义 + 证元性质（确定性/类型保持/终止），可生成参考实现；AI 证明生态最厚（Lean Copilot、AlphaProof、Harmonic Athena 全押 Lean）。Apache-2.0。Rattle 的 x86-model 本身就是 Lean 先例。
- K Framework：语言定义即语义，自动得到解释器/符号执行器/模型检查器；KEVM、K-Java 先例；可从同一语义生成解释器，Java 实现退化为生成物。接入成本最高。
- 优点：唯一能证明"语义元性质"的路线；一次形式化，多层复用。
- 缺点：与 Java 实现之间有桥接鸿沟（一致性测试或 JML 局部验证补齐）；学习曲线陡。

### Option D: 轻量自动化组合（性价比最高，可立即启动）

- TLA+/PlusCal 建模状态机语义 + TLC 模型检查（确定性、无死锁、不变式）——与"状态机"心智最贴合，接入成本最低，AWS 工业级先例。MIT。
- JBMC：Java 字节码 bounded model checking，全自动验证"任意小输入下解释器无 panic/断言失败"。
- Z3/cvc5 直接编码：转移表互斥、guard 完备性等可判定片段全自动。
- Alloy：设计期反例发现（bounded SAT）。
- 局限：bounded/模型层，非完全正确性。

### Comparison

| 维度 | A: OpenJML/KeY | B: Dafny→Java | C: Lean/K | D: TLA+/JBMC 组合 | Rattle 重写 |
|---|---|---|---|---|---|
| 证明对象 | Java 解释器 | Dafny 解释器 | DSL 语义 | 模型/界内 Java | Rattle 解释器 |
| 程序层完全证明 | △（契约=人写） | √ | 需桥接 | × | √（到 x86 字节） |
| 元层性质 | × | × | √ | √（模型层） | △ |
| 保留 Java 资产 | √ | △ | △ | √ | × |
| AI 自动证明支持 | × | × | √（生态最厚） | × | √（原生 skills） |
| 接入成本 | 低–中 | 中 | 高 | **最低** | 极高 |
| 成熟度 | 高 | 高 | 高 | 高 | research preview |

**推荐组合（分层，不是单选）**：
1. 先 Option D：TLA+ 证语义设计 + JBMC/Z3 界内验证 Java 解释器——数周内拿到真实证据。
2. 再 Option A：对状态机执行核心（step/guard/action 调度）写 JML 契约 + OpenJML 演绎验证；保留 RAC 作运行时兜底。
3. 元层与"完全"目标走 Option C 的 Lean 4（XLang 表达式子集形式语义 + 参考解释器），用 Lean Copilot 类 AI 辅助；Java 侧用一致性测试 + JML 局部验证桥接。
4. **否决**：用 Rattle 重写（无 JVM 目标、FFI 公理化毁掉端到端保证、仓库明确不接受贡献）；Prusti（已停维）；Verus/Creusot（Rust only）；Harmonic Athena 等（闭源不可接）。
5. **否决**："为证明而用 Java 从零重写整套 XLang 解释器"——重写不带来证明力（Java 无验证基础设施原生支持），正确路径是重写**语义**（形式化），实现尽量保留。

## 四、MoonBit：有内置证明器

- **有**：官方提供实验性 `moon prove`（文档 docs.moonbitlang.cn/language/verification.html，v1.0.0-rc2，2026-12 更新）。契约语法 `where { proof_require: ..., proof_ensure: ... }` + 循环不变式 `proof_invariant`、终止度量 `proof_decrease`，逻辑侧 `.mbtp` 文件与程序侧 `.mbt` 分离，可 `#proof_import` 复用 Why3 理论。
- 实现路线：降级到 **Why3 → z3/cvc5/alt-ergo**（Why3 需自装），即 Dafny 一派的 SMT 演绎验证，**不是** Lean/Rattle 式独立证明助手，无依赖类型。
- 限定：官方标注 experimental；证明基于无界数学整数、不建模运行时溢出；`proof_axiomatized`/`#proof_external` 属受信假设。
- 语言概况：5 后端（Wasm/Wasm GC/JS/C/LLVM），AI 原生定位；社区验证示例库 moonbit-community/verified。
- 对本项目意义：若未来状态机执行器考虑脱离 JVM（wasm/边缘部署），MoonBit 是"带验证的类 Java 语法"候选；但它证明不了现有 Java 代码，且实验期语法不稳定。

## 五、与 nop 平台的关系

### 可借鉴

- **"语义先行"**：Rattle 的证明起点是 MIR 形式语义。给 state-machine.xdef + XPL 表达式子集补一份机器可读的形式语义（哪怕先 TLA+/Lean inductive 定义），是所有路线的共同前置，且与 nop 的 xdef 驱动模型天然契合（xdef 本身就是 schema 即语义的载体）。
- **契约即证明义务的自动生成**：借鉴 requires/ensures 落到 OpenJML/JML 注解的设计。
- **AI 写证明、kernel 验证**的分工模式：Rattle 的 `skills/` 是现成的 AI 工作流模板，可改造成"OpenJML 契约编写 skill"或"Lean 形式化 skill"。
- x86-model（Lean+AnTT）若未来要证执行器到机器层，可作为机器模型参考。

### 不可借鉴

- Rattle 工具链本体（Bazel-only、x86-64 Linux、无 JVM、不接受贡献）。
- 期望"一个工具打通程序层+元层+Java"——不存在这样的工具；必须分层组合。

## Conclusion

- Rattle 证明机制真实可用但边界清晰：证明对象是 Rattle/MIR 程序到 x86 字节；AI 的角色是辅助写证明，验证权在 AnTT kernel。**不能**用于证明 nop 现有 Java 状态机解释器。
- "完全证明 nop 状态机 + XLang"在技术上可行，路径是**语义形式化（先定义语义子集）+ 分层工具链**：TLA+/JBMC/Z3 低成本起步 → OpenJML 演绎验证 Java 核心 → Lean 4 形式化元性质并桥接。**否决**用 Java/Rust/Rattle 重写解释器换取证明的方案。
- MoonBit 有内置实验性证明器（Why3+SMT 路线），可作为 JVM 之外的未来选项，与本次目标无直接交集。
- 后续工作：如需推进，先建 `ai-dev/design/` 下的"状态机可证明语义子集"设计（形式语义定义 + 工具选型），再拆 plan。

## Open Questions

- [ ] XPL 表达式语义子集的边界划在哪（是否含模板循环、bean 反射访问）？
- [ ] OpenJML 对 nop 使用的 Java 21 特性（record、switch pattern）支持程度需实测。
- [ ] Lean 4 侧是否直接复用 rattle 的 x86-model Lean 部分（若未来走到机器层）。
- [ ] MoonBit `moon prove` 的 SMT 建模溢出的计划（影响其作为长期替代的评估）。

## References

- `~/ai/rattle`（本地克隆，commit 3237c1496）：`rattle/docs/THREAT_MODEL.md`、`rattle/docs/GUIDE.md`、`rattle/examples/exprc/README.md`、`skills/rattle/SKILL.md`、`skills/antt/SKILL.md`、`antt/README.md`、`antt/docs/kernel/proved.md`
- [anthropics/rattle](https://github.com/anthropics/rattle)
- [MoonBit 验证文档](https://docs.moonbitlang.cn/language/verification.html)、[moonbit-community/verified](https://github.com/moonbit-community/verified)
- [OpenJML](https://www.openjml.org/)、[KeY 3.0](https://www.key-project.org/2026/07/23/key-3-0/)、[Dafny](https://dafny.org/)、[VerCors](https://vercors.ewi.utwente.nl/)
- [K Framework](https://github.com/kframework/k)、[Lean Copilot](https://github.com/lean-dojo/LeanCopilot)、[TLA+](https://lamport.azurewebsites.net/tla/tla.html)、[Alloy](https://alloytools.org)、[JBMC/CBMC](https://github.com/diffblue/cbmc)
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`
- `docs-for-ai/02-core-guides/xlang-and-xpl-basics.md`
