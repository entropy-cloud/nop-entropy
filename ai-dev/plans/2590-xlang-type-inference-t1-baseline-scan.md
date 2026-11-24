# 2590 XLang 类型检查 T1：全仓类型检查报错基线扫描

> Plan Status: active
> Last Reviewed: 2026-11-24
> Source: `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md` T1 条目
> Related: `ai-dev/plans/348-xlang-type-inference-remaining-defects.md`（completed，测试基座）

## Purpose

为 roadmap「XLang 类型检查缺省开启」的目标 3（报错清零）建立可复跑的基线：以可重复执行的扫描入口，在显式开启 `nop.xlang.type-inference.enabled=true` 的状态下收集全仓 `nop_xlang_type_inference_error` WARN，逐条记录（错误码、消息、资源路径、源位置），按模块 × 错误码 × 资源聚合落档，供 T2 分类 gate 消费。

## Current Baseline

- 开关 `CFG_XLANG_TYPE_INFERENCE_ENABLED`（`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/XLangConfigs.java:44`）默认 `false`；经 AppConfig varRef，System property `-Dnop.xlang.type-inference.enabled=true` 可覆盖（`SysPropertyConfigSourceLoader` 读 `System.getProperties()`）。
- 唯一消费点 `DefaultExecutableExprCompiler.buildExecutable`（compile 包）：开启时跑 `TypeInferenceProcessor`，错误逐条 `LOG.warn("nop_xlang_type_inference_error: {}", typeError)`，不中断编译（软失败）。
- `TypeErrorCollector.TypeError` 携带 `SourceLocation` + `NopException`（错误码含 `ERR_TYPE_INFER_*` 7 个 + params），WARN 消息中含定位与类型信息，可从日志行直接解析聚合。
- 测试日志输出：测试 JVM log4j2 console appender（root TRACE → SYSTEM_OUT）；本仓无任何 pom 配置 `redirectTestOutputToFile`，可经 CLI `-Dsurefire.redirectTestOutputToFile=true`（surefire 3.2.2 user property，无需改 pom）使每模块 `target/surefire-reports/*-output.txt` 承载测试 JVM stdout，消除 `-T 1C` 多 fork 行交错。
- WARN 行实锚格式（`DefaultExecutableExprCompiler.java:43` + `TypeErrorCollector.java:102-112` + `NopException.getMessage()`）：`[SourceLocation]: NopException[seq=N,status=…,errorCode=nop.err.xlang.type-infer.*,params={...},desc=<模板渲染>]`。`SourceLocation` 可为 null；`desc` 为 i18n 模板渲染，解析只依赖 `errorCode=` 与定位（`src=`/行首），不依赖 `desc` 内容。
- root pom surefire `testFailureIgnore=false`（`pom.xml:188`）会令第一个失败模块中断构建；全仓扫描必须加 `-Dmaven.test.failure.ignore=true` 并从 surefire-reports 单独收集失败集。
- 部分 module 测试被 skip（nop-demo、nop-quarkus、nop-stream-rocksdb/runtime/fraud-example、nop-runner/nop-cli 等 skipTests 配置）——这些模块的 DSL 资源不会经测试 JVM 编译，属覆盖盲区，Phase 3 显式登记。
- 构建期（Maven JVM）发生的 DSL 编译（xgen precompile 等）日志进 mvn stdout 而非 surefire-reports，本基线口径声明为「仅测试 JVM 编译载体」。
- nop-ib 服务测试通道只保留 4KB stdout 尾部（`JUnitForkExecutor` outTail 截断），不能承载全量 WARN 收集——基线扫描不走 nop-ib test 快路径，走 Maven surefire（本 roadmap 属全量回归/基线任务，T8 亦用 `./mvnw`，符合「mvn 只用于最终打包/全量冷构建」的例外口径）。
- 耗时风险：root pom 注释自证曾有单 fork 挂 1h20m（`forkedProcessTimeoutInSeconds=3600` 按小时设防），全仓测试为小时级；扫描脚本带外层超时，Phase 2 先 2-3 个代表模块计时外推再全量。
- 全仓 DSL 资源量级（`_gen`/`_` 前缀生成物除外）：xpl 160、xlib 305、xbiz 879、orm.xml 199、beans.xml 687、xdef 743、xpt 10。报错总量未知，无既有基线清单。
- plan 348 已建 `TestTypeInferenceProcessor`（117 用例）等测试基座；端到端测试用 `AppConfig.getConfigProvider().updateConfigValue` 临时翻转开关。

## Goals

- 可重复执行的扫描入口落库（`ai-dev/tools/`），显式自置开关，不依赖环境配置。
- 同一 commit 两次运行 WARN 计数一致（含惰性缓存不漏扫证据）。
- WARN 清单逐条带资源定位、按模块 × 错误码 × 资源聚合，落档 `ai-dev/analysis/2026-11/`（Status: open）。
- 载体覆盖口径显式化；ANY 掩盖效应给出可复核的量化估计。

## Non-Goals

- 不修复任何报错（归 T5-x/T6-x）。
- 不反转默认值（T7）。
- 不桥接编译 scope（T3）。
- 不改变编译行为或运行时语义；扫描不得使任何测试失败状态发生变化。

## Scope

### In Scope

- 扫描脚本（shell + 聚合脚本）落 `ai-dev/tools/type-inference-baseline/`。
- 全仓测试 WARN 收集：`./mvnw test`（显式 `-Dnop.xlang.type-inference.enabled=true`）输出落 `_tmp/`，grep `nop_xlang_type_inference_error` 聚合。
- 补充载体：直接遍历 `_vfs` 源目录中可独立编译的资源（裁定时按 feasibility 记录纳入/排除清单与理由）。
- 基线清单文档（含聚合表、覆盖口径、精度评估）落 `ai-dev/analysis/2026-11/`（文件名日期与实际落档日一致）。

### Out Of Scope

- `docs/`、`docs-for-ai/` 行为文档变更（T7 处理）。
- 任何 `TypeInferenceProcessor` 代码改动。

## Execution Plan

### Phase 1 - 扫描工具落地

Status: planned
Targets: `ai-dev/tools/type-inference-baseline/`

- Item Types: `Feature`

- [ ] `run-scan.sh`：显式置 `-Dnop.xlang.type-inference.enabled=true -Dmaven.test.failure.ignore=true -Dsurefire.redirectTestOutputToFile=true`（扫描自身置开关；failure.ignore 保证全模块跑完不中断；redirectTestOutputToFile 落盘消除 -T 1C 行交错），跑 `./mvnw test -T 1C`（mvn stdout 落 `_tmp/type-inference-baseline/`，外层 `timeout` 防挂死），随后调用聚合脚本
- [ ] `collect-warns.sh`：扫描各模块 `target/surefire-reports/*-output.txt`（构建后 target 未清理前收集），grep WARN 行，按实锚格式解析 `errorCode=` 与 `src=`/行首定位（不依赖 `desc` 渲染内容），模块归属来自报告文件路径；输出逐条 CSV/JSON + 按模块 × 错误码 × 资源的聚合表（同时保留「出现次数」与「去重条目数」两个口径）
- [ ] 脚本头部注释写明：调用方式、产物路径、软失败语义、扫描收集须在 target 清理前执行
- [ ] 小样验证（顺序钉死）：① 先证伪/证实 CLI `-D` 传播到 forked test JVM——在 nop-xlang 单模块跑一个显式断言 `CFG_XLANG_TYPE_INFERENCE_ENABLED.get()==true` 的验证（如用 `testConfigEnabled` 形态或临时打印），若传播不成立则回退机制用 `JAVA_TOOL_OPTIONS="-Dnop.xlang.type-inference.enabled=true"`（作用于包括 fork 在内的全部 JVM；`updateConfigValue` 只在测试代码内部生效，不能覆盖全仓各模块 forked JVM，不可作全仓回退）；仍不可行则 T1 blocked 升级裁定；② 再验证 WARN 捕获链路与解析正确性（在既有测试日志中确认样例行）

Exit Criteria:

- [ ] `ai-dev/tools/type-inference-baseline/` 下脚本可独立运行，`bash run-scan.sh` 在单模块上产出含逐条 WARN 记录与聚合表的结果文件
- [ ] 解析出的记录含错误码、消息、模块、资源定位四要素；开关传播已验证为 true（或已记录等价机制）
- [ ] No owner-doc update required（工具，不改行为）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 全仓扫描执行与一致性验证

Status: planned
Targets: `_tmp/type-inference-baseline/`

- Item Types: `Proof`

- [ ] 代表模块计时外推：先在 2-3 个代表模块（nop-xlang + 一个业务模块）跑扫描，记录耗时并外推全仓预估，写入日志后再启动全仓
- [ ] 全仓扫描第一次运行（记录 commit hash、耗时、WARN 总数）
- [ ] 同一 commit 第二次运行（不清 target，复用编译产物；惰性缓存不漏扫论证：每 fork JVM 进程级编译缓存随进程消亡，磁盘无跨进程模型缓存证据 + 两次计数一致即视为覆盖）
- [ ] 两次运行逐条 diff：计数一致（对账等式以去重条目口径为准，出现次数口径并列核对）；如有差异逐条归因（日志交错截断等）并修正扫描器后重验
- [ ] 产物保护：run2 启动前确认 run1 的 surefire-reports 收集产物已落 `_tmp/type-inference-baseline/`（run2 会覆写同名报告文件）
- [ ] 全量测试失败集单独收集（`-Dmaven.test.failure.ignore=true` 下从 surefire-reports 提取）且两次运行失败集一致；与未开启状态的常规基线对齐（扫描不引入新增测试失败；软失败语义保持证据）

Exit Criteria:

- [ ] 同一 commit 两次运行 WARN 总数一致，逐条清单可对账（总数 = 聚合表之和 = 逐条行数）
- [ ] 扫描运行未引入新的测试失败（对比两次运行失败集一致；与已知时序敏感基线不冲突）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 清单落档与精度评估

Status: planned
Targets: `ai-dev/analysis/2026-11/`（文件名日期与实际落档日一致）

- Item Types: `Proof | Decision`

- [ ] 清单落档：逐条记录（模块、错误码、消息、资源路径、源位置；按去重条目为主口径，出现次数并列）+ 聚合表（模块 × 错误码）+ 总数；Status: open；标明 commit hash 与复跑命令
- [ ] 载体覆盖口径显式化：纳入/排除的资源类型清单（以「全量测试期间实际编译的表达式载体」为准），排除项写明理由；skip 测试模块（nop-demo、nop-quarkus、nop-stream-rocksdb/runtime/fraud-example、nop-runner/nop-cli 等）与构建期（Maven JVM）编译载体单列为已知盲区
- [ ] ANY 掩盖效应量化：基于 WARN 消息中的类型名（ANY/unknown 出现占比）给出估计，并说明其作为 T2/T3 裁定输入的局限
- [ ] roadmap `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md` T1 状态按其状态机更新（closure audit 通过后）

Exit Criteria:

- [ ] 清单文档存在且满足上述四项内容要求，链接可解析（`check-doc-links.mjs --strict` 0 errors）
- [ ] roadmap T1 状态与清单/日志一致
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [ ] 扫描工具可复跑且两次运行计数一致（Phase 2 Exit Criteria 全勾）
- [ ] 基线清单落档且覆盖口径显式（Phase 3 Exit Criteria 全勾）
- [ ] 无代码行为变更（`git status` 中无产品代码 diff，仅新增 `ai-dev/` 工具与文档）
- [ ] 独立子 agent closure audit 已完成并记录证据（本 plan 关闭前置）
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [ ] 纯工具/文档计划：无 `mvnw test` 门禁要求（扫描本身即验证载体）；单模块小样验证替代

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- 若 CLI `-Dsurefire.redirectTestOutputToFile=true` 实测不生效（小样验证阶段证伪），回退 console 捕获 + 模块归属启发式，并在此登记实测结论。

## Closure

Status Note: （收口时填写）
Completed:
Closure Audit Evidence:
- Reviewer / Agent:
- Evidence:
