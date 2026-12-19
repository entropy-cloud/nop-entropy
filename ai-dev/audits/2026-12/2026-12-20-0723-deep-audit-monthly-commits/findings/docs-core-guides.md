# docs-core-guides 审查结果

## 范围与覆盖
- 读取的 patch 文件（全部完整读完，含分块）：
  - `html/modules/docs-for-ai.patch`（102 行，全读）
  - `html/modules/docs-for-ai_00-start-here.patch`（44 行，全读）
  - `html/modules/docs-for-ai_01-repo-map.patch`（150 行，全读）
  - `html/modules/docs-for-ai_02-core-guides.patch`（1873 行，分 5 块全读）
  - `html/modules/docs-for-ai_03-runbooks.patch`（161 行，全读）
  - `html/modules/docs-for-ai_05-examples.patch`（25 行，全读）
  - `html/modules/docs-for-ai_06-extensibility.patch`（25 行，全读）
- 未覆盖/跳过：`docs-for-ai.patch` 中触及的 `03-modules/*` 链接目标、`04-reference/source-anchors.md`（按指示跳过）；`docs-for-ai_03-modules.patch`、`docs-for-ai_04-reference.patch` 不属本批。

## Findings

### [Major] F-docs-core-guides-01 规范性文档残留时间演化叙述（本轮清理不彻底）
- 位置：`docs-for-ai/02-core-guides/incremental-build.md:22,39,41`；`02-core-guides/e2e-testing.md:70`；`02-core-guides/e2e-testing-troubleshooting.md:171-172`；`02-core-guides/model-first-development.md:612,661`；`00-start-here/project-context.md:12`
- 证据：
  ```
  incremental-build.md:39  **作业诊断契约（2026-11-21 收敛）**：
  incremental-build.md:41  ……必须独立成次调用（2026-11-21 实测裁定）。
  incremental-build.md:22  ……已于 2026-11-21 从使用面收敛移除。
  e2e-testing.md:70        ……（去重排序，2026-12-18 起 flux-test-server 支持，见 nop-chaos-flux
                           `docs/plans/flux-test-cli-multispec-cache-endpoints-plan.md`）……
  e2e-testing-troubleshooting.md:171-172  2026-12-18 前的 collectSpecFiles 只认第一个 --spec ……
                                          修复：2026-12-18 起 CLI 支持可重复 --spec ……
  model-first-development.md:612  **EQL 运算符优先级（2026-08-23 已修复）**……
  model-first-development.md:661  ……fail-fast（2553 裁定 H 不变式）。
  project-context.md:12  ……2026-11-21 用户裁定由 25 降 21……
  ```
- 问题：违反 H2（规范性文档无时间演化、不写创建/更新日期/plan 编号/裁定轮次）。本轮 patch 已批量删除大量同类 token（eql-and-database-compatibility、service-layer 等节标题均已去日期化），但上述行仍保留「日期 + 收敛/裁定/修复」叙事，属清理遗漏；`truth-and-precedence.md` 自身的硬规则 1 亦被违反。
- 建议：把上述行改写为无时间叙事的当前结论（如「CLI 已收敛为仅服务形态」「`--spec` 可重复传参」），删去 `2026-11-21/2026-12-18/2026-08-23`、「用户裁定」「2553 裁定 H」字样；演进证据留给 git/时效性文档。

### [Major] F-docs-core-guides-02 审计工单/修复批编号残留于规范性正文与标题
- 位置：`docs-for-ai/02-core-guides/service-layer.md:372,388`；`02-core-guides/model-first-development.md:724,753`；`02-core-guides/auth-and-permissions.md:71（P1-2.6 修复族）`；`02-core-guides/testing.md:575（P1-4.2-001/002 等）`；`02-core-guides/ioc-and-config.md:310,328,340 附近（plan 2547/2548/2549 标题已删但正文仍有 P/R 编号语境）`；`03-runbooks/transaction-boundaries.md:71,83`；`02-core-guides/workflow-configuration.md:429（P1-3.1-001）`
- 证据：
  ```
  service-layer.md:372  ## 共享可变状态原子化与断连传播契约（nop-service-framework，2.3-C1/C2/C3 束，plan 2550 已删）→ 正文仍写（R4-16）
  service-layer.md:388  ……（2.3-C4/C8/C9 束 b）…… 修复面按唯一形态收敛：……（R4-17）
  model-first-development.md:753  ## 跨节点时钟口径（2.5-C7-013）
  transaction-boundaries.md:83  ## 锁租约/超时对象的时间语义（R4-32）
  ```
- 问题：R4-xx / 2.x-Cx-xxx / P1-x.x-xxx 是并发审计与修复批的工单编号，属 H2 明令禁止的「审计轮次/Stage」类 token；patch 删除了 plan 编号却保留了同族的 R-/C-/P- 编号，清理不彻底。
- 建议：标题与正文去掉编号括注（保留「nop-service-framework」「并发审计落定的契约」这类定位描述即可），编号证据留在 source-anchors 或时效性文档。批量 grep `（R4-|（2\.[0-9]-C[0-9]|P[12]-[0-9]` 逐处收敛。

### [Major] F-docs-core-guides-03 JDK 基线口径矛盾（文档写 25，AGENTS/根 pom 为 21）
- 位置：`docs-for-ai/03-runbooks/invariant-guards.md` 所在 `02-core-guides/invariant-guards.md:73`；`03-runbooks/bootstrap-new-application.md:15`
- 证据：
  ```
  invariant-guards.md:73  limit 测试依赖 JDK 25（CI 与本仓编译基线一致）
  bootstrap-new-application.md:15  | JDK | 25+（与 CI 一致） |
  根 pom.xml:32  <maven.compiler.release>21</maven.compiler.release>
  AGENTS.md  Java 21（运行基线；2026-11-21 起全仓 maven.compiler.release=21，例外 nop-rg/nop-find=22 FFM）
  ```
- 问题：`.github/workflows/maven.yml` 确实 setup JDK 25（`:36,:83,:113`），但编译基线（release）已是 21——「CI 与本仓编译基线一致」表述已失真；对外部应用要求「JDK 25+」与 AGENTS 的 21 基线矛盾，会误导开发者以为必须 JDK 25。
- 建议：改为「构建需 JDK 21+（release=21；nop-rg/nop-find 子模块需 22+）；CI 工具链当前为 JDK 25」；`bootstrap-new-application.md` 的前置表改为 21+。
- 待确认：如 limit 测试确有 JDK 25 硬依赖，请在该行写明具体依赖点而非「基线一致」。

### [Minor] F-docs-core-guides-04 规范文档引导读者去外部仓 plan 文件查权威信息
- 位置：`docs-for-ai/02-core-guides/e2e-testing.md:70`
- 证据：
  ```
  ……（去重排序，2026-12-18 起 flux-test-server 支持，见 nop-chaos-flux
  `docs/plans/flux-test-cli-multispec-cache-endpoints-plan.md`）……
  ```
- 问题：虽是外部仓（nop-chaos-flux），但把 `docs/plans/*plan.md`（过程性计划）当作权威出处写进规范性文档，与本仓「plans 是过程记录、规范结论原地更新」的规则精神冲突；且日期/plan 双重时效 token（与 F-01 同行）。
- 建议：正文直接写当前契约（`--spec` 可重复、`--dir` 为目录入口），出处删去或改为「上游 flux-test CLI 文档」。

### [Minor] F-docs-core-guides-05 module-groups 新增 nop-actuator 行缺 owner doc 登记
- 位置：`docs-for-ai/01-repo-map/module-groups.md`（actuator 行，HEAD 约 :57）
- 证据：
  ```
  | 运行时内省（actuator） | `nop-dev-tools/nop-actuator` | opt-in 运行时内省端点库模块：三层门控……全部端点默认关闭，不新增公开路径 |
  ```
- 问题：同批对 nop-host/nop-cluster/nop-format 等「无 owner doc」情形均显式标注「无 03-modules owner doc」，nop-actuator 行既无该标注也无 `03-modules/nop-actuator.md`（已 `ls` 确认不存在），INDEX.md 亦无路由条目（grep 零命中）——与同页登记纪律不一致，读者无从深入。
- 建议：补「无 03-modules owner doc（缺口登记）」标注，或在 INDEX/03-modules 建页并互链。

### [Minor] F-docs-core-guides-06 incremental-build 命令白名单与 AGENTS.md 不一致
- 位置：`docs-for-ai/02-core-guides/incremental-build.md:64`
- 证据：
  ```
  服务 `cmd` 白名单：`status|plan|explain|compile|test|check|model|clean|mvn|classpath`。
  AGENTS.md Commands 节：`cmd` 白名单 `status|plan|compile|test|check|model|clean`
  ```
- 问题：两处规范性文档对同一事实给出不同白名单（本页多 `explain|mvn|classpath`）。AGENTS.md 亦未提 `ib-run`/`ib-run-dev`。导航读者以 AGENTS 为入口时会误判可用命令。
- 建议：确认代码实际白名单后统一（AGENTS.md 为 owner 之一，需同步；不在本批 patch 内，登记为跨批 follow-up）。

### [Minor] F-docs-core-guides-07 incremental-build「实测基线」保留时效性性能快照
- 位置：`docs-for-ai/02-core-guides/incremental-build.md:130-132`
- 证据：
  ```
  ## 实测基线（本机,勿外推）
  - **`test` 对 `mvn test`（2026-11-14）**: 4 模块切片中位数 **9.2s vs `mvn test -T 1C` 11.9s**……
  ```
- 问题：规范性文档中保留带日期的本机性能快照，属时效性内容（可过时、随硬件漂移）；虽自带「勿外推」免责，仍与「无时间演化」规则相抵。
- 建议：改为定性描述（数量级对比）或注明数据测量口径与复测命令，去掉具体日期。

## 已核对无问题项
- 代码锚点抽查全部一致：`GraphQLNameHelper.getInputTypeName(String)`（nop-graphql-core `EntityGraphQLInputTypeBuilder` 消费）；`ChartExporter.MAX_CANVAS_PIXELS=16_000_000` + `ERR_INVALID_DIMENSIONS`；`EChartsRenderer.renderPng/renderSvg(…, timeoutMs)` 且全仓无 `configureTimeout`（确认已移除）；`IVirtualFileSystem.getDeltaLayerIds()`（nop-core `IVirtualFileSystem.java:55`）；`_NopWfCoreConstants` 状态码 0/10/20/30/35/40/50/60/70/80/90/100/110/120 与 workflow-configuration.md 新图及 SUSPENDED/EXECUTED 注记一致；`AbstractTransaction` 用 `ERR_TXN_ALREADY_FINISHED` + `state` param；`LoginServiceImpl` `nop.auth.login.allow-multiple-sessions-same-user|false`；`XLangConfigs.CFG_XLANG_TYPE_INFERENCE_ENABLED` + `TypeInferenceProcessor` 装配于 `DefaultExecutableExprCompiler`；`compliance.yml` `duplicate-error-codes` job 存在。
- module-groups 新增行与磁盘一致：`nop-ai-code-analyzer`、`nop-tools/nop-git`、`nop-devtools-recorder`、`nop-actuator`、`nop-code-cli` 均存在；nop-ai `<modules>` 与新「分层速查」表对齐（`nop-ai-maven` 已不在 modules，`nop-spring-mcp-server` 在列）。
- nop-cli 子命令数：`MainCommand.java` subcommands 恰 23 个（含新注册 `CliDiffCommand`）；`CliDiffCommand` 已修为 `loadModel(oldModelPath)`/`loadModel(newModelPath)` 各自加载。
- INDEX.md 路由互认：`03-modules/nop-git.md`、`nop-devtools-recorder.md`、`nop-stream.md`、`nop-stream-connectors.md`、`nop-code.md` 均存在且 INDEX 有对应条目；e2e 路由（00-required-reading → e2e-testing → troubleshooting）三处口径一致（flux-test 运行器）。
- e2e 事实：`nop-entropy-e2e/tests/e2e/flux/_shared.ts` 有 `settle/safeEvaluate/retryEvalTrue`；`_crud.ts`、11 个 `*.flux-spec.ts`、`scripts/e2e-server.sh`、`scripts/run-flux-test.sh`、`~/nop-ib/bin/ib-run-dev` 均存在。
- `check-doc-links.mjs --strict` 退出码 0（4 条 BROKEN_LINK 为 warning 且全在 `ai-dev/plans/`，不属本批）。
- SSOT 改进面确认：INDEX/03-runbooks README/05-examples/06-extensibility 均补「派生视图，以 X 为准」标注；05-examples 删除整段「核心速记」规则复制改为 owner 链接；eql-and-database-compatibility 大规模去 WI/plan/日期化质量良好；api-model-and-codegen、error-handling、auth-and-permissions 的 plan 引用已改中性表述。

## 统计
- Blocker: 0, Major: 3, Minor: 4, Nit: 0
