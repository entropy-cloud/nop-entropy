# docs-modules-reference 审查结果

## 范围与覆盖
- 读取的 patch 文件（均完整读完）：
  - `parts/docs-for-ai_03-modules.part1.patch`（1654 行，分 5 块读完）
  - `parts/docs-for-ai_03-modules.part2.patch`（1362 行，分 4 块读完）
  - 分派单所写 `parts/docs-for-ai_04-reference.part1.patch` **不存在**；实际文件为 `html/modules/docs-for-ai_04-reference.patch`（305 行，2 块读完，即 `04-reference/source-anchors.md` 的净差异）
- 未覆盖/跳过：无（三个文件全部读完；本批次只含 docs-for-ai 的 03-modules/04-reference，无 Java diff）

## Findings

### [Major] F-docs-modules-reference-01 source-anchors.md 出现重复锚点 ID `CODEINDEX-RT-003`
- 位置：`docs-for-ai/04-reference/source-anchors.md:136-137`（HEAD）
- 证据：
  ```
  | `CODEINDEX-RT-003` | `.../ResourceDependencyIndexService.java`（遍历 `collectModelResources` …） | WI1 资源依赖边生命周期契约…
  | `CODEINDEX-RT-003` | `.../graph/SymbolTable.java`（`byQualifiedName`/`byId` ConcurrentHashMap …） | W-11 SymbolTable 并发契约…
  ```
- 问题：本批在既有 `CODEINDEX-RT-003`（SymbolTable）之前新增了一行同 ID 锚点（ResourceDependencyIndexService），锚点索引内 ID 不再唯一。其他文档按 ID 引用（如 `nop-code.md`「实现锚点见 …CODEINDEX-RT-003」）指向对象二义，破坏该索引作为实现锚点唯一索引的定位功能。
- 建议：将新增行改名为独立 ID（如 `CODEINDEX-RT-004`），或把资源依赖边行并入既有行；全仓 grep `CODEINDEX-RT-003` 引用面同步。

### [Major] F-docs-modules-reference-02 STRM-002 声明的指纹版本 `ir-fp-2` 与代码 `ir-fp-4` 不一致
- 位置：`docs-for-ai/04-reference/source-anchors.md:418`（HEAD）；代码 `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph/GraphIRFingerprint.java:56`
- 证据：
  ```
  docs: | `STRM-002` | `.../graph/GraphIRFingerprint.java` | SHA-256(canonicalJson(hashFace))；当前 `ir-fp-2`，…
  code: public static final String HASH_FACE_VERSION = "ir-fp-4";
  ```
- 问题：锚点索引对实现事实的声明滞后两代（ir-fp-3/ir-fp-4 均已在类 javadoc 中声明且不兼容旧版）；`nop-stream.md`「恢复指纹面（已落地，`ir-fp-4`）」已写 ir-fp-4，两份规范性文档自相矛盾，按旧指纹校验恢复语义会误导开发者。
- 建议：把 STRM-002 行更新为 `ir-fp-4`（或去掉版本字面量、指向 `HASH_FACE_VERSION` 常量）。

### [Major] F-docs-modules-reference-03 nop-auth.md 清理残留：括号断裂 + 保留日期与 ask-first 授权引用
- 位置：`docs-for-ai/03-modules/nop-auth.md:108`（HEAD）
- 证据：
  ```
  - **trusted-device 过期行清扫（第七族）**：…（max-count 口径不受影响）。摘除裁定（successor 随 2026-11-13 ask-first 授权兑现。
  ```
- 问题：机械删除「plan 2502 R1 摘除（Deferred/R3-01 …）」时把括号内容删破——留下未闭合的「（successor」，句子语法损坏；同时规范性文档保留具体日期「2026-11-13」与「ask-first 授权」审计语义，违反 H2（规范性文档无时间演化、不写审计/授权轮次）。
- 建议：整句改为「摘除裁定随授权兑现（见状态块/roadmap）」之类无日期表述，或直接删除该句；修复括号配对。

### [Major] F-docs-modules-reference-04 nop-stream-user-guide.md 对 `<sqlTransform>` IR 通路的表述已过时，与 owner doc 和代码矛盾
- 位置：`docs-for-ai/03-modules/nop-stream-user-guide.md`（心智模型节「`<sqlTransform>` 的 IR 展开仍有一处发现路径缺口，当前只可用于 legacy builder 路径」及「SQL 声明面（GraphIR 通路）」节「展开器当前只扫描 `<stream>` 直接子节点 … IR launch 仍会 typed fail」）（HEAD）
- 证据：
  ```
  guide: `<sqlTransform>` 的 IR 展开仍有一处发现路径缺口，当前只可用于 legacy builder 路径。
  code (SqlIrExpander.java:44-51): // the direct-children-only scan missed them and … else if ("transforms".equals(c.getTagName()) …
  tests: nop-stream-sql/src/test/.../TestSqlTransformIrLaunchE2E.java、TestSqlIrLaunchE2E.java（存在）
  nop-stream.md: `<sqlTransform>` 展开器扫描 `<transforms>` 内声明（BLK-03 修复后不再遗漏非直接子节点），IR launch 端到端 = `TestSqlTransformIrLaunchE2E`
  ```
- 问题：代码已修复（SqlIrExpander 双面扫描 `<transforms>` 段）且有端到端测试与 owner doc（nop-stream.md）+ `nop-stream-sql.md`（「IR 通路均已收口」）佐证；user-guide 的两处表述是修复前的旧状态，读者会错误绕开 IR 路径，规范性文档互相矛盾。
- 建议：删除 user-guide 中的「发现路径缺口 / 只可用于 legacy builder」两处旧声明，改为与 nop-stream.md 一致的「已收口，锚点 TestSqlTransformIrLaunchE2E」；user-guide 支持矩阵中「canonical 目标 …（GraphIR 未完成）」行同步更新。

### [Minor] F-docs-modules-reference-05 新增 nop-git.md 含时间演化/变更历史表述（H2）
- 位置：`docs-for-ai/03-modules/nop-git.md:62、:74`（HEAD，新文件）
- 证据：
  ```
  :62 …2026-11-21 全仓基线降 21 后，本模块与其余模块同为 21。
  :74 legacy nop-utils 下的 nop-git 模块…已于 2026-11-21 删除（用户裁定；…）
  ```
- 问题：规范性 owner doc 写入具体日期与「删除/降级」演化史（应由 git 与 ai-dev 时效性文档承担）；同文件 §二 还引用「裁定过程见 AI 开发分析区 2026-11 的 …（时效性文档）」，表述可接受，但日期句应去时间化。
- 建议：改为「JDK 21 基线」「legacy nop-utils/nop-git 已删除，GAV 已释放」等无日期结论。

### [Minor] F-docs-modules-reference-06 WI/plan 编号清理不彻底：多处残留具体日期与审计措辞（H2）
- 位置（HEAD）：`nop-stream-connectors.md:37/39/61/72/87`（「（2026-10-07）」「（2026-10-08 完成）」「（2026-10-02 例外 → 2026-10-08 撤销）」等 6+ 处）、`nop-stream.md:201`（「MAINT-CLI-C，2026-12-01 审计」）、`nop-stream-sql.md:31`（「2026-11-29 实测复核」）、`nop-treesitter.md`（「（2026-09-20）」）、`nop-stream-user-guide.md` 多处「2026-10-08/09」
- 问题：本批大面积移除了 plan/WI 编号（方向正确），但同句保留了日期与「审计/实测复核」等时效措辞；按 H2 与基线棘轮，这些是剩余可清理项（非新增违规）。
- 建议：后续统一把「（YYYY-MM-DD …）」改为结论化表述（如「已落地」「已收口」），一次性收敛。

### [Minor] F-docs-modules-reference-07 nop-retry.md 删除编号后的标记残渣 `**：**：`
- 位置：`docs-for-ai/03-modules/nop-retry.md:34`（HEAD）
- 证据：
  ```
  - **OVERWRITE 输家分流**：**：原子替换失败后按「异常类型 × 重读行身份」四分支处置…
  ```
- 问题：删除「（plan 2543 W-01）」时残留了旧加粗语法的尾部 `**：`，渲染出多余强调符。
- 建议：改为 `- **OVERWRITE 输家分流**：原子替换失败后…`。

## 已核对无问题项
- **锚点存在性抽查（≥15，实际 40+ 全命中）**：nop-biz `BizObjectManager`、nop-ai-agent 15 个引擎/store/锁/消息类、nop-ai-rag 5 类、nop-cluster 3 类、nop-network（FeishuClient/SftpClient/MqttSessionManager/SimpleRpcClientFactory——文档用 `.../` 省略形，实际路径 `io/nop/rpc/simple/` 存在）、nop-batch 3 类、nop-code（ResourceDependencyIndexService/CodeIndexExporter/TestResourceDependencyIndex）、nop-stream 20 个 GraphIR/assembly/maintain 新锚点全部存在。
- **配置键/类名抽查**：`nop.graphql.dump-schema-enabled`（默认 false ✓，`GraphQLConfigs.java:60-61`）；`nop.code.resource-index.query-limit|1000`、`max-trace-k|10`、`max-trace-hops|12`、`max-edges`（`NopCodeResourceGraphBizModel.java:43-51`、`ResourceDependencyIndexService.java:75` ✓）；错误码 `nop.err.code.query-limit-exceeded` ✓。
- **新文档路由登记**：`nop-devtools-recorder.md` 与 `nop-git.md` 均在 `docs-for-ai/INDEX.md`（:138/:202-206）登记，且文件实体存在于 03-modules/；nop-git.md §七 所列测试类/脚本路径（package-git.sh、JGitRepositoryService、WorktreeSupport、GitCompatCli）存在（DefaultGitPolicyEngine 实际在 `io/nop/git/policy/`，文档未写全路径，无冲突）。
- **nop-stream.md 新增 GraphIR 节**：「13 个子模块与 pom `<modules>` 一一对应」核实 = 13 ✓；模块清单加了「派生视图：canonical owner 为 01-repo-map/module-groups.md」标注（符合派生视图须标注规则）✓。
- **user-guide 代码示例 API**：`parseNodeFromResource(resource,false)`（AbstractDslParser:264）、`parseFromNode`（:228）、`IrStreamLauncher.compile(jobName, node, model, ctx)`（:67/:81）、`env.executeCompiledJobGraph`（StreamExecutionEnvironment:536）均存在 ✓。
- **SSOT/Link-don't-copy 方向性**：本批以删 plan/WI 编号、补「派生视图」标注、把状态类表述收敛为「见 roadmap/状态块」（如 nop-report.md「当前状态见 nop-report roadmap」）为主，未见新增完整能力表/配置表复制；nop-ai.md 对已废弃 RAG 面的「产品面已废弃 + SPI 保留」重写与 `nop-credential.md` 新增「KMS 命名澄清」消除了 `nop-app-kms` 歧义，逻辑自洽。
- 大量机械清理（去 plan NNNN/plan 日期/WIxx 前缀）逐一比对删除后语义完整（除 F-03/F-07 两处残渣外未见断句）。

## 统计
- Blocker: 0, Major: 4, Minor: 3, Nit: 0
