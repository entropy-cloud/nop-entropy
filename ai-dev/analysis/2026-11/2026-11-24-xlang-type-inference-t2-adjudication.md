# XLang 类型检查 T2 报错分类裁定（分类矩阵 + 修复条目回填）

> Status: closed（裁定已回填 roadmap；修复批次 T5-x 执行另立 plan）
> Closure Audit: 独立子 agent（agent_81459bdd）PASS——29 条逐条归类复核、语料故意错误核实、弱化禁令/纪律 8/引擎锚点核实、链接检查 0 errors；2 处回填一致性修正（Stages 表 T5-x 依赖去 T3、mermaid 删 T3→T5 边）与计数修正（F1=16/F2=10/F3=1）已同任务落地
> Date: 2026-11-24
> Inputs: `ai-dev/analysis/2026-11/2026-11-24-xlang-type-inference-baseline.md`（T1 清单：29 唯一条目 / 69 出现）
> Roadmap: `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md`
> 裁定纪律：roadmap 风险 2（禁止消灭信号）+ 纪律 8（能自动推导禁止显式标注）+ plan 348 Deferred 裁定先例

## 引擎证据锚点（裁定依据，live 定位）

- `TypeInferenceProcessor.isTypeCompatible`（`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/compile/TypeInferenceProcessor.java:1315`）：仅 null/ANY 短路后直接 `actualType.isAssignableTo(expectedType)`。
- `IGenericType.isAssignableTo(IGenericType)` 默认实现退化为 rawClass 比较（`nop-kernel/nop-core/src/main/java/io/nop/core/type/IGenericType.java:332`）。
- 因此 `void`（primitive rawClass=void）vs `java.lang.Void`、`NULL_TYPE`（rawClass=io.nop.commons.lang.Null，`PredefinedGenericTypes.java:319`）vs 引用类型、含 Null union vs primitive 均判不兼容——三族误报的结构性根因一致。

## 分类矩阵（100% 覆盖 T1 清单）

| 族 | params 模式 | 条目（唯一/出现） | 三分类 | 归属 | 裁定理由 |
|---|---|---|---|---|---|
| F1 | `actual=java.lang.Void, expected=void` | 16/31 | ① 误报 | T5-a | void/Void 语义等价（装箱归一），rawClass 比较不识别 → 引擎缺陷，修复后 WARN 清零 |
| F2 | `actual=Null\|Boolean`（含 `Boolean\|Null` 序）`, expected=boolean` | 10/32 | ① 误报 | T5-b | 含 Null union 赋 primitive 应解箱兼容（运行时 null 语义由既有执行行为承担，类型检查只要求「union 去除 Null 后可赋值」）；union 成员顺序敏感分列亦属归一化缺陷 |
| F3 | `actual=Null, expected=java.lang.Boolean` | 1/4 | ① 误报 | T5-a | null 字面量可赋任何引用类型（NULL 归一化缺失），与 F1 同为类型模型归一化根因 |
| F4a | function arity `expects 2 but got 1`（缺省值调用） | 1/1 | ① 误报 | T5-c | arity 检查未计入 default params（语料 `function-default-params.test.md` case 1：`f(2)` 合法调用被报） |
| F4b | function arity `expects 2 but got 3` | 1/1 | ③ 合法不可推导→**合法告警** | 豁免 | 语料 case 2 即**故意**的 too-many-args 错误用例（自带预期 `nop.err.xlang.exec.too-many-args`）；advisory WARN 对故意错误语料告警是正确行为。豁免形态：**保留 WARN**，不修引擎、不改语料 |

**残留未分类条目：0。**

## 回填（roadmap 状态机同步更新）

- **T5-a**（引擎误报修复批 1）：void/Void 装箱归一化 + NULL→引用类型可赋值。根因锚点 `TypeInferenceProcessor.isTypeCompatible:1315` 与 `IGenericType.isAssignableTo:332`（类型模型属 nop-core Protected Area，plan-first + 回归面含全部类型模型消费方）。验收：F1/F3 族重扫 WARN=0 + 正反回归测试（Void 可赋 void、Void 不可赋 int；null 可赋引用类型、null 兼容性不放宽 primitive 非空赋值）。
- **T5-b**（引擎误报修复批 2）：含 Null union → primitive 解箱兼容 + union 成员顺序归一。验收：F2 族重扫 WARN=0 + 回归测试（`Null|Boolean` 与 `Boolean|Null` 赋 boolean 均兼容；`Null|String` 赋 boolean 仍报）。
- **T5-c**（引擎误报修复批 3）：function arity 计入 default params。验收：F4a 重扫 WARN=0 + 回归测试（默认参数可缺省/可传满；超出定义个数仍报）。
- **T6-x**（真实类型错误修复批）：**裁定空批、不立项**——T1 清单中真实类型错误条目为 0（唯一疑似 F4b 经语料核实为故意错误用例）。理由记录于本矩阵；若 T3/T5 后续重扫暴露真实错误，按 roadmap 占位约束单列新批。
- **T3**（scope 桥接）：**改判推迟**，理由：① 清零目标的当前报错全部与 scope 无关（均为字面类型可判定的归一化误报），T5-a/b/c 修复即可达成当前口径清零；② T3 会激活大面积兼容性检查，报错量级跳变不可预估（roadmap 风险 3），在已知缺陷未收敛前桥接会混淆归因；③ T3 立项与否改为**T5 重扫后决策点**：若重扫清零达成，T3 作为精度增强（非清零必要路径）单列后续 roadmap，不阻塞 T7。桥接正反测试要求（roadmap 原文）保留为 T3 未来立项时的验收基线。
- **T4**（varargs 类型模型）：**维持 watch-only**——T1 显示 varargs 类误报 0 条（F4 为 default params 而非 varargs 元数据缺失），不满足转 planned 的「占比显著」条件；约束（nop-core 公共 API plan-first + SPI 回归面）保留。
- **M2 口径裁定**：M2（报错清零）= T5-a/b/c 全 done + 重扫 WARN=0（豁免条目 F4b 除外，逐条保留并登记）；T3 推迟不阻塞 M2（本裁定回链 roadmap）。

## 豁免裁定登记（处理形态：保留 WARN）

| 条目 | 理由 | 处理形态 |
|---|---|---|
| F4b（`function-default-params.test.md` case 2，f(1,2,3) 超参调用） | 语料为验证运行时 too-many-args 的**故意错误用例**；静态类型检查对其告警正确 | 保留 WARN（advisory），不修引擎、不改语料、不静默忽略；T8 清零口径按「豁免条目除外」计 |

## 风险纪律复核

- 无「删除检查/放宽 ANY/扫描口排除」类弱化手段：F1-F3 均为**收紧归一化规则**（增加兼容性而非放宽检查对象），F4a 为修正 arity 计算误差，均属引擎精度修复。
- 修复只动类型推导判定，不改变运行时语义；T5 各批回归含 `TestTypeInferenceProcessor`/`TestGenericTypeInferencer`/`TestFullCompareSuite` 三后端对拍。
