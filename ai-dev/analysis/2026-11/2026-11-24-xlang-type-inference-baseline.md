# XLang 类型检查报错基线扫描清单（roadmap T1）

> Status: open
> Date: 2026-11-24
> Commit: `ae218f9362d336d05dabf9759e5dc6b18b268544`
> Plan: `ai-dev/archived/plans/2026-11/2590-xlang-type-inference-t1-baseline-scan.md`
> Roadmap: `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md`（T1 交付物）
> 复跑命令：`bash ai-dev/tools/type-inference-baseline/run-scan.sh <name>`

## 结论速览

- 全仓 462 模块（Maven reactor 全量，`-fae`），测试 JVM 显式开启 `nop.xlang.type-inference.enabled=true`。
- **WARN 总量：69 条出现 / 29 条唯一条目（剥时间戳/seq 后）/ 2 个错误码 / 6 个模块受影响**。
- 同 commit 两次全仓扫描（run1 09:23-09:40，run2 09:46-10:04），归一化临时 UUID 后唯一条目集**零差异**（diff 文件为空）。
- 根因高度集中：**4 个根因族覆盖全部条目**，初判全部为**引擎精度缺陷（T5-x 候选）**，未发现需要改模型/表达式的真实类型错误（详见根因族表）。

## 聚合表（模块 × 错误码，唯一条目口径；出现次数 69 见 agg 附录）

| 模块 | assign-type-mismatch | incompatible-types | 小计 |
|---|---|---|---|
| nop-stream/nop-stream-flow | 13 | 0 | 13 |
| nop-stream/nop-stream-sql | 9 | 0 | 9 |
| nop-stream/nop-stream-runtime | 3 | 0 | 3 |
| nop-batch/nop-batch-dsl | 1 | 0 | 1 |
| nop-batch/nop-batch-sys | 1 | 0 | 1 |
| nop-kernel/nop-xlang | 0 | 2 | 2 |
| **合计** | **27** | **2** | **29** |

## 根因族分类（T2 gate 输入，待 T2 正式裁定）

| # | params 模式 | 唯一条目 / 出现次数 | 触发载体 | 初判 |
|---|---|---|---|---|
| F1 | `actual=java.lang.Void, expected=void` | 16 / 31 | stream 测试模型（junit 临时 `.stream.xml`、`test-timestamps-no-assigner.stream.xml`、`non-broadcast-consumer.batch.xml` 等） | **引擎缺陷**：`Void`/`void` 装箱归一化缺失——DSL 声明 void 期望、实际函数返回 `java.lang.Void`，二者应兼容 |
| F2 | `actual=Null\|Boolean`（含 `Boolean\|Null` 序）`, expected=boolean` | 10 / 32 | stream-flow / stream-sql 表达式（`wi19-compiled-base.stream.xml` 及内联 text） | **引擎缺陷**：含 Null 的 union 与 primitive boolean 的解箱/空值兼容未处理；另有 union 成员顺序敏感（`Null\|Boolean` 与 `Boolean\|Null` 分列，归一化可作为 F2 修复的一部分） |
| F3 | `actual=Null, expected=java.lang.Boolean` | 1 / 4 | stream-runtime 模型 | **引擎缺陷**：null 字面量赋给引用类型应兼容 |
| F4 | function arity（expects 2 / got 1 或 3） | 2 / 2 | `nop-xlang` 测试语料 `function-default-params.test.md` | **引擎缺陷**：arity 检查未计入默认参数（got 1 为误报；got 3 需 T2 复核是否为语料真实错误） |

**F1-F3（27/29 唯一条目 = 97%）全部源自 stream/batch 测试模型的 void 与 null 类型规范化，均为引擎侧修复候选，不涉及产品模型/表达式改动——符合 roadmap 纪律 8「能不改的就不改」。**

## ANY 掩盖效应量化（精度评估副产物）

- 本次扫描口径下，**未观察到 ANY 相关误报**——错误消息中的类型均为具体类型（Void/Null/Boolean/boolean），无 `ANY`/`unknown` 字样出现（69/69 条 params 均为具体类型）。
- 含义：当前报错全部来自**字面类型可静态判定**的表达式（赋值/调用兼容性检查）；scope 未桥接导致的外部变量全 ANY 掩盖的检查面（T3 未做）不产生报错也不产生误报，其掩盖规模无法从本清单直接量化。
- 对 T2/T3 裁定的含义：T3 scope 桥接后报错量级可能显著跳变（外部变量获得类型后兼容性检查全面激活），届时必须按 roadmap 风险 3 重扫并回 T2 同款裁定。

## 载体覆盖口径（显式化）

**纳入**：全量测试期间经 XLang 编译管线（`DefaultExecutableExprCompiler.buildExecutable`）编译的所有表达式载体——含 xpl/xlib/xbiz/filter/规则/流计算 DSL（`.stream.xml`/`.batch.xml`）/batch 任务模型/测试语料（`test.md` 表达式集）等在测试 JVM 内编译的资源。

**排除（已知盲区）**：
1. skip 测试模块：nop-demo、nop-quarkus、nop-stream-rocksdb/runtime/fraud-example（runtime 实际跑了）、nop-runner/nop-cli 等配置 skipTests 的模块的 DSL 资源未纳入（本仓无其测试编译载体）。注：nop-stream-fraud-example 测试实际执行（run2 有其竞态测试失败记录），但其中未产生类型推导 WARN。
2. 构建期（Maven JVM）编译载体：xgen precompile / 生成管线在 Maven 进程内的 DSL 编译日志不在 surefire XML 通道内，未纳入。
3. 未被任何测试加载/编译的 `_vfs` 资源（纯静态配置类 DSL 无表达式编译路径）。
4. 下游用户仓库模型不在范围（roadmap 风险 4 承诺边界）。

**收集通道**：surefire XML `<system-out>`（`-Dsurefire.redirectTestOutputToFile` 两种属性名在本仓 surefire 3.2.2 下均不落 `-output.txt`，2026-11-24 探针实测裁定；XML 通道自带类级归属、无 `-T 1C` 行交错）。

## 可复跑性与一致性证据

- run1：commit `ae218f93`，09:23:07-09:40:58（17.8 min），mvn exit=0。
- run2：同 commit，09:46:09-10:04:43（18.6 min），mvn exit=1（`nop-stream-fraud-example` `TestReplayLifecycleGuardsR405.racingExternalCancelDoesNotWashOutTheFailure` 竞态时序敏感测试失败，负载性 flake，与类型推导无关；run1 该测试通过）。
- WARN 计数：两次均 69 出现 / 29 唯一；唯一条目集 diff **空文件**（`2026-11-24-xlang-type-inference-baseline-run1-vs-run2.diff`）。
- 扫描未引入新失败：除上述 flake 外两轮全绿；类型推导软失败语义保持（WARN 不中断编译）。
- **独立 closure audit 登记（2026-11-24，agent_fdb0d666）**：全部 PASS；两条 Minor 工具缺陷（失败集提取漏检、去重剥离失效）当日已修复并经既有 run1/run2 数据复验（29 唯一、flake 捕获、diff 仍为 0）。本文档数字已按修复后口径更新。

## 数据附录

- 逐条去重清单：`2026-11-24-xlang-type-inference-baseline-dedup.tsv`（29 唯一条目 / 对应 69 出现，列：errorCode、规范化 WARN 行）
- 模块×错误码聚合：`2026-11-24-xlang-type-inference-baseline-agg.tsv`
- run1 原始 summary：`2026-11-24-xlang-type-inference-baseline-summary-run1.md`
- 两次运行 diff：`2026-11-24-xlang-type-inference-baseline-run1-vs-run2.diff`（空 = 一致）
- 原始扫描产物（临时区，可清理）：`_tmp/type-inference-baseline/{run1,run2,timing-nop-xlang}/`

## 后续（移交 T2）

- F1-F4 逐条正式三分类裁定 + 豁免形态（F1-F3 预期为「误报→T5-x 引擎修复批」；F4 got-3 条目需复核语料）。
- T3 scope 桥接后按本清单口径重扫，增量报错并入裁定。
