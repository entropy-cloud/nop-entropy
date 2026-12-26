# 2590 XLang 类型检查 T1：全仓类型检查报错基线扫描

> Plan Status: completed
> Last Reviewed: 2026-11-24
> Source: `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md` T1 条目
> Related: `ai-dev/archived/plans/2026-09/348-xlang-type-inference-remaining-defects.md`（completed，测试基座）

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

Status: completed
Targets: `ai-dev/tools/type-inference-baseline/`

- Item Types: `Feature`

- [x] `run-scan.sh`：显式置 `-Dnop.xlang.type-inference.enabled=true -Dmaven.test.failure.ignore=true -Dsurefire.redirectTestOutputToFile=true`（扫描自身置开关；failure.ignore 保证全模块跑完不中断；redirectTestOutputToFile 落盘消除 -T 1C 行交错），跑 `./mvnw test -T 1C`（mvn stdout 落 `_tmp/type-inference-baseline/`，外层 `timeout` 防挂死），随后调用聚合脚本。**执行修订**：实测 root pom 显式 `<testFailureIgnore>false</testFailureIgnore>` 压制 CLI 属性（首轮 run 被 nop-retry-engine 已知时序敏感测试中断），改加 reactor 级 `-fae`
- [x] `collect-warns.sh`：**执行修订**：`redirectTestOutputToFile` 两种属性名实测均不落 `-output.txt`（surefire 3.2.2 + 本仓 pom），收集通道定案为 surefire XML `<system-out>`（自带类级归属、无行交错）；解析 `errorCode=` 与定位（不依赖 `desc`）；去重剥时间戳/seq；输出逐条 TSV + 模块 × 错误码聚合表（出现次数/去重双口径）
- [x] 脚本头部注释写明：调用方式、产物路径、软失败语义、扫描收集须在 target 清理前执行；含陈旧 surefire 报告预清理（实测踩坑：surefire 不删上次运行残留 XML）
- [x] 小样验证（顺序钉死）：① CLI `-D` 传播**证实生效**（探针 `SCRATCH_PROBE_TYPE_INFERENCE_FLAG=true`）；② 合成探针表达式触发真实 `assign-type-mismatch` WARN，端到端解析出模块/错误码/定位

Exit Criteria:

- [x] `ai-dev/tools/type-inference-baseline/` 下脚本可独立运行，`bash run-scan.sh` 在单模块上产出含逐条 WARN 记录与聚合表的结果文件
- [x] 解析出的记录含错误码、消息、模块、资源定位四要素；开关传播已验证为 true（或已记录等价机制）
- [x] No owner-doc update required（工具，不改行为）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 全仓扫描执行与一致性验证

Status: completed
Targets: `_tmp/type-inference-baseline/`

- Item Types: `Proof`

- [x] 代表模块计时外推：nop-xlang 全套 71s（wall），3 WARN；据此预估全仓小时级以内——实测 run1 17.8 min（462 模块，暖态）
- [x] 全仓扫描第一次运行：run1，commit `ae218f93`，09:23-09:40，exit=0，WARN 69/69
- [x] 同一 commit 第二次运行（不清 target，复用编译产物；惰性缓存不漏扫论证：每 fork JVM 进程级编译缓存随进程消亡，磁盘无跨进程模型缓存证据 + 两次计数一致即视为覆盖）
- [x] 两次运行逐条 diff：**归一化（时间戳/seq/junit UUID/lint 随机名）后零差异**；去重条目口径对账成立（69 = 聚合表之和 = 逐条行数）
- [x] 产物保护：run1 产物已落 `_tmp/type-inference-baseline/run1/` 后才启动 run2
- [x] 失败集：run1 无失败；run2 仅 `nop-stream-fraud-example` 竞态时序敏感测试失败（`racingExternalCancelDoesNotWashOutTheFailure`，负载性 flake，与类型推导无关——软失败语义保持，扫描未引入类型相关失败）

Exit Criteria:

- [x] 同一 commit 两次运行 WARN 总数一致，逐条清单可对账（总数 = 聚合表之和 = 逐条行数）
- [x] 扫描运行未引入新的测试失败（两次运行失败集除已知负载性 flake 外一致；软失败语义保持证据见 analysis 文档）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 清单落档与精度评估

Status: completed
Targets: `ai-dev/analysis/2026-11/`（文件名日期与实际落档日一致）

- Item Types: `Proof | Decision`

- [x] 清单落档：`ai-dev/analysis/2026-11/2026-11-24-xlang-type-inference-baseline.md`（69 条逐条 dedup TSV + 模块×错误码聚合 + 4 根因族分类；Status: open；标明 commit hash 与复跑命令）
- [x] 载体覆盖口径显式化：纳入=测试 JVM 内经编译管线的全部表达式载体；排除=skip 测试模块、Maven JVM 构建期编译、未被测试加载的静态 DSL，理由落档
- [x] ANY 掩盖效应量化：69/69 条均为具体类型，无 ANY/unknown 出现——现报错全部来自可静态判定表达式；ANY 掩盖面（scope 未桥接）无法从清单量化，已注明对 T3 重扫的含义
- [x] roadmap `ai-dev/backlog/xlang-type-inference-default-on-roadmap.md` T1 状态按其状态机更新（closure audit 通过后）

Exit Criteria:

- [x] 清单文档存在且满足上述四项内容要求，链接可解析（`check-doc-links.mjs --strict` 0 errors）
- [x] roadmap T1 状态与清单/日志一致
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 扫描工具可复跑且两次运行计数一致（Phase 2 Exit Criteria 全勾）
- [x] 基线清单落档且覆盖口径显式（Phase 3 Exit Criteria 全勾）
- [x] 无代码行为变更（`git status` 中无产品代码行为 diff；唯二 nop-* 路径 diff 为构建再生生成物，已 `git checkout` 还原）
- [x] 独立子 agent closure audit 已完成并记录证据（本 plan 关闭前置）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [x] 纯工具/文档计划：无 `mvnw test` 门禁要求（扫描本身即验证载体）；单模块小样验证替代

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- 若 CLI `-Dsurefire.redirectTestOutputToFile=true` 实测不生效（小样验证阶段证伪），回退 console 捕获 + 模块归属启发式，并在此登记实测结论。→ 已裁定：XML `<system-out>` 通道定案（collect-warns.sh 注释登记）。

## Closure

Status Note: T1 全部交付物落地：可复跑扫描工具（run-scan.sh/collect-warns.sh，含 audit 两条 Minor 修复）+ 全仓 462 模块两轮基线（69 出现/29 唯一/2 错误码/6 模块，两轮唯一条目集零差异）+ 清单落档 analysis/2026-11（4 根因族全部为引擎侧候选，符合纪律 8）。Roadmap T1 三项验收全部 PASS。
Completed: 2026-11-24

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（agent_fdb0d666-4b61-45b0-8526-43d8ca6ad6ce，fresh session，非实现 session）
- Audit Session: agent_fdb0d666-4b61-45b0-8526-43d8ca6ad6ce
- Evidence:
  - Roadmap T1 验收①（两次运行计数一致 + 惰性缓存论证）：PASS——同 commit `ae218f93` 两轮 69/69，归一化 diff=0（`2026-11-24-xlang-type-inference-baseline-run1-vs-run2.diff` 空文件）
  - 验收②（逐条带定位 + 总数可对账）：PASS——dedup.tsv 69 行（修复后 29 唯一）带 errorCode+定位；69=agg 求和=summary
  - 验收③（覆盖口径显式化）：PASS——analysis 文档纳入/排除 4 项盲区
  - 验收④（开启不改变编译结果）：PASS——run1 exit=0 零失败；run2 仅负载性 flake（TestReplayLifecycleGuardsR405，实证 surefire 报告 + Reactor Summary）
  - Closure Gates 各条：PASS（逐条见 audit 报告；plan 一致性、checklist 工具、日志、静默降级检查均过）
  - Anti-Hollow 检查：PASS——脚本链路端到端实证（探针触发真实 WARN→XML 捕获→解析出模块/错误码/定位）；audit 复核脚本内容与 plan 描述一致
  - Minor 项处置：两条工具缺陷（失败集提取 head-2 漏检、dedup 剥离 sed 未生效）当日修复并复验，analysis 文档数字同步更新
  - `node ai-dev/tools/check-plan-checklist.mjs` 退出码 0（关闭后复验）

Follow-up:

- 无 plan-owned 剩余工作；T2 分类 gate 为 roadmap 下一工作项（继承本清单）。
