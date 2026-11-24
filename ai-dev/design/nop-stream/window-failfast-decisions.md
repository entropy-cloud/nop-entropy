# window-failfast-decisions——窗口相关 fail-fast 属性的放行裁定（D9/D10/D11/D12）

> Status: active

## 1. D9 allowedLateness = 放行

| 项 | 内容 |
|---|---|
| 选项 | 放行 / 保持 fail-fast |
| 结论 | **放行** |
| 理由 | 终值语义（D1=(a)）：迟到数据触发窗口更新重发（fire-and-update），下游 last-value-wins 覆盖，无 retract 一致性问题。build 期双层 fail-fast——strategy 级 AdvancedTransforms.java:204-210 与 window 节点级 :228-233（均抛 ERR_STREAM_WINDOW_ATTR_UNSUPPORTED）。**运行时迟到管线已存在**：接口 WindowedStream 无该方法，但实现类 WindowedStreamImpl.java:52,:154-160 已有 allowedLateness(long) 并经 :238-292 四个算子构造点与 IWindowOperatorFactory.java:27,:46 接线到 WindowOperator（字段 :173）；迟到语义机制齐全（isWindowLate :1340-1342、cleanup timer :1358-1372、PaneInfo EARLY/ON_TIME/LATE :1147-1165、lateDataOutputTag :180、numLateRecordsDropped 指标 :192）。AdvancedTransforms.java:189-194 的「core WindowedStream cannot express」注释相对实现类已陈旧，实施时一并更正 |
| 实现义务 | 接口面补方法（或 impl 通路）+ buildWindow 消费 xdef 双层声明值（strategy 级与节点级合并语义需定义并测试）+ 迟到语义缺口收口 |
| **关键实现约束（D9×D10 交互）** | emitWindowContents 在 DISCARDING 下每次 fire 后清空窗口内容（WindowOperator.java:1101-1106）。放行 lateness 时**清空点必须从 fire 时推迟到 window end + lateness（cleanup 时点）**，否则迟到更新退化为迟到元素的部分聚合，经下游 last-value-wins 恰好破坏 D1=(a) 的终值承诺 |

## 2. D10 accumulationMode = 放行 ACCUMULATING 声明

| 项 | 内容 |
|---|---|
| 选项 | 放行 DISCARDING 以外 / 保持 fail-fast |
| 结论 | **放行 ACCUMULATING 声明**。声明值真实接线（configureBuilder 传递 accumulationMode）并有判别性测试；AdvancedTransforms build 期 strategy 级 accumulationMode 门（:241-248）已改判为仅拒 `ACCUMULATING_AND_RETRACTING` |
| 边界 | (i) `ACCUMULATING_AND_RETRACTING` 维持 spec-only fail-fast（WindowOperator.java:590-596 运行时门禁保持）；(ii) D9 的 skipPurgeForLateness 交互（WindowOperator.java:1388-1400，event-time + allowedLateness>0 时 DISCARDING 亦推迟清空）不因本裁定改变；(iii) ACCUMULATING 下 fire 后不清空窗口内容，迟到更新可继续重发，与 D9 fire-and-update 语义同向 |
| 被拒方案及理由 | 首版曾收敛为 DISCARDING-only：理由是 scope 最小化而非语义不相容（ACCUMULATING 运行时已支持——WindowOperator.java:492 缺省即 ACCUMULATING；:590-596 错误文案明示可用 DISCARDING 或 ACCUMULATING），故该否决不成立。实测另暴露两层缺省相反（core WindowingStrategy.java:52/:60 缺省 DISCARDING vs WindowOperator.java:492 缺省 ACCUMULATING），放行 + 接线使声明语义可验证。D1=(a) 输入约束 1 只消灭 retract 路线下的放行**必要性**，不禁止无 retract 诉求下的增量放行 |
| 接线契约 | 声明链路五环闭合：WindowingStrategyModel → AdvancedTransforms.buildWindow → WindowedStreamImpl.accumulationMode → IWindowOperatorFactory → WindowOperatorFactoryImpl.configureBuilder → WindowOperatorBuilder → WindowOperator 字段；build 门仅拒 A&R；判别性测试钉于三层（flow 声明消费 TestWindowAccumulationModeDeclaration 含缺省档、core 四 call-site 传输 TestWindowedStreamAccumulationModeWiring、runtime 四方法算子字段 TestWindowOperatorFactoryAccumulationModeWiring）；Java API 无声明路径保持算子缺省 ACCUMULATING 不变 |

## 3. D11 trigger = 放行 emit 两档（triggerId fail-fast 保留）

| 项 | 内容 |
|---|---|
| 选项 | 放行 / 保持 fail-fast |
| 结论 | **放行 emit 两档**：形态锁死 Kafka Streams EmitStrategy 的 ON_WINDOW_UPDATE / ON_WINDOW_CLOSE 两档，`<sql>` 面 emit 属性取值 `UPDATE\|CLOSE`（xdef 枚举字典校验按枚举常量名精确匹配，与 stream.xdef 既有枚举属性同一表面约定）。**trigger 注册表不引入**：两档是封闭枚举而非自由 trigger 体系。**triggerId fail-fast 保留**：不引入自由 trigger 声明面，`triggerId` 属性与既有双层门（AdvancedTransforms strategy 级 :233-238、window 节点级 :258-263）维持原样，未实现声明仍显式拒绝 |
| 挂点 | emit 挂 `<sql>` 顶层属性（编译产物落 windowingStrategy 声明，stream.xdef strategy 以 emit 属性承载），非窗口/聚合节点属性——`<sql>` 是模型级生成器唯一入口（sql-compiler-contract D8 已裁），声明面随查询整体下发 |
| 被拒方案及理由 | 曾设「trigger 注册表前置」：反对的是**开放式**自由 trigger 语义（任意 trigger 逻辑的部分发射未经引擎验证）。两档封闭枚举下该反对不成立：发射语义由引擎管线唯一定义并经判别性测试钉死（update 档=逐元素 FIRE + ACCUMULATING 不清空，close 档=fire-once 行为）。自定义 trigger 引入部分发射语义仍被拒绝：部分发射经 last-value-wins 会被后续终值覆盖，但部分值本身未经验证 |
| 语义契约 | emit 声明面（xdef 枚举 StreamEmitMode，缺省 CLOSE）、EmitUpdateTrigger（逐元素 FIRE + 窗口末 FIRE）、buildWindow 消费（UPDATE 强制 ACCUMULATING + 装配 trigger；join 引用 fail-fast）、编译器贯通（SPI 加参；UPDATE 仅窗口聚合路径写产物，plain-TUMBLE/连续聚合/join 三路径显式拒绝）；判别性 E2E：emit=UPDATE 逐记录+窗口末发射 vs close 档单次发射 |

## 4. D12 窗口级 parallelism = 保持 fail-fast

| 项 | 内容 |
|---|---|
| 选项 | 放行 / 保持 fail-fast |
| 结论 | **保持 fail-fast** |
| 理由 | `<window>` 是虚拟构建点，无自身执行顶点（AdvancedTransforms.java:159-173 注释与实现）：其 window 函数算子归属于后续 `<aggregate>/<reduce>/<process>` 元素，per-transform parallelism（productization per-transform parallelism / builder 强化交付）已由宿主元素承载并经 buildKeyBy/applyDeclaredParallelism 应用。窗口级声明 parallelism 无消费者，若强行应用会静默改写上游 keyBy 顶点——fail-fast 是正确行为而非缺口 |
| **不退化约束** | per-transform parallelism 通路（宿主元素声明 → 算子顶点）与 2PC sink 门禁在本裁定下**零改变**；D1=(a) 不触及该通路（输入约束 3）。既有锚点：nop-stream-flow 测试 TestPerTransformParallelismWiring 覆盖宿主元素 parallelism 装配。窗口参数化实施时不得改动 per-transform parallelism / builder 强化交付 通路与 2PC 门禁 |
