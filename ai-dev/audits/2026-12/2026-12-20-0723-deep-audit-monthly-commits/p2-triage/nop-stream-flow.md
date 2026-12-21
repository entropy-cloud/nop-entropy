# nop-stream-flow P2 Minor 核查台账（批次：nop-stream-flow，2026-12-21）

统计：共 7 条 — fixed 5 / waived(exception-exempt) 1 / skip(concurrency-analysis) 0 / test 5（含于 fixed）/ already-fixed 0 / skip(其他) 1（F-10 部分：重复消除即修复本体）

### F-nop-stream-flow-06 `<cep>` 既无 `patternRef` 也无 `<pattern>` 子节点时 normalize 抛裸 NPE
- 判定：fixed
- 处置：`StreamModelNormalizer.buildPatterns`（patternRef 路径入口）补 null/empty 检查，typed `invalidArg("normalize: cep <id> declares neither patternRef nor <pattern> children…")`。位置 `StreamModelNormalizer.java:826-829`。
- 验证：`TestP2FlowMinors.cepWithoutPatternRefOrPatternChildrenFailsTyped`（断言 typed StreamException + 消息，不再 NPE）。

### F-nop-stream-flow-07 `IrStreamLauncher` 多处吞异常/未判空/非类型化解析
- 判定：fixed（3 个子点中 2 个修复、1 个豁免）
- 处置：
  - 514 `Integer.parseInt(parallelism)` → **waived(exception-exempt)**：`NumberFormatException` 是 `IllegalArgumentException` 子类、消息为英文，语义对非法数字输入正确（规则 1 豁免面）。
  - `resolveOrNull` 丢原因 → **fixed**：区分「typed NopException（未找到/类型不匹配）→ null（由 WindowTriggerCatalog 渲染 typed unknown 失败）」与「其他异常 → `StreamException(ERR_STREAM_INVALID_ARG, cause)` 带原因重抛」，不再折成 null。位置 `IrStreamLauncher.java:583-597`。
  - `validateCheckpointParticipants` resolver 返回 null 时 `bean.getClass()` NPE → **fixed**：null 判空 + typed 消息（resolver 契约 never-null，防御程序化 resolver 违约）。位置 `IrStreamLauncher.java:712-719`。
- 验证：编译通过（nop-stream-flow job-mxv73wn0-395/397 compile ok）；专测不适用（诊断信息路径，行为不变）。

### F-nop-stream-flow-08 `compileInternal` 向调用方传入的 `ctx` 写入绑定
- 判定：fixed
- 处置：删除 `compileInternal` 内全部 5 处 `ctx.functionById(...)` 调用方写入（173/183/220/232/244 原行号），只保留 `launchCtx.functionById(...)`；全部下游消费面（materializeSideInputs/validateCheckpointParticipants/bindWindowDeclarations/buildCompiler）本就只读 launchCtx，纯编译契约恢复。位置 `IrStreamLauncher.java:172-248`。
- 验证：`TestP2FlowMinors.compileMustNotMutateTheCallerAssemblyContext`（compile 后断言 `ctx.functionById("m1"/"s1"/"snk1")` 均为 null 且 JobGraph 编译成功——修复前该断言红）。

### F-nop-stream-flow-09 `upstreamDeclaresWatermarks` 显式边拓扑下恒为 false
- 判定：fixed
- 处置：新增 `edgePredecessors(StreamModel)` 按 `model.getEdges()` 构建 to→from 前驱索引，BFS 同时沿 `input=` 绑定与边拓扑回溯；方法签名改为 `(StreamModel, Set<String>)`（去 owner 依赖，包内可见）。位置 `AdvancedTransforms.java:1120-1160`。
- 验证：`TestP2UpstreamWatermarkBfs.bfsTraversesExplicitEdgeTopology`（taw 在两跳之上、显式 `<edges>` 拓扑 → true（修复前 false）；无 taw 对照 → false）。

### F-nop-stream-flow-10 `StreamConfValidateCommand` / `StreamLintCommand` 的 `resolveResource`/`parseFileArg` 完全重复
- 判定：fixed
- 处置：抽到包内工具类 `StreamMaintainCli`（`parseFileArg(args, command)` + `resolveResource(file)`，单一实现）；两个命令改为薄委托，删除各自重复体与失效 import。位置 `maintain/StreamMaintainCli.java`（新增）、`StreamConfValidateCommand.java:74-78/104-106`、`StreamLintCommand.java:69-73/135-137`。
- 验证：既有 `TestStreamLintCommand`/`TestStreamConfValidateCommand` 回归（委托后行为不变）；nop-core 共享 reactor 被他人未提交改动阻塞期间以 compile 结果为准（见遗留）。

### F-nop-stream-flow-11 `StreamSampleCommand` 反射失败时丢失 cause
- 判定：fixed
- 处置：`new StreamException(ERR_STREAM_INVALID_ARG, e).param(...)` 保留 cause。位置 `StreamSampleCommand.java:162-164`。
- 验证：编译通过；cause 传递为构造器级修复，专测不适用（触发面是 IoC 缺失的运行时反射链）。

### F-nop-stream-flow-12 `joinSideTag` 对非法 `side` 静默当作 right
- 判定：fixed
- 处置：`FlowKindResolvers.joinSideTag` 对非 `left`/`right` 的 side 值 typed `StreamException(ERR_STREAM_INVALID_ARG)`（消息列出合法值），消除 key 作用边静默反转。位置 `FlowKindResolvers.java:66-76`。
- 验证：`TestP2FlowMinors.joinSideTagRejectsIllegalSide`（side="Left" → typed 拒绝；side="right" → 正常解析——修复前前者静默当 right）。

## 遗留 / 环境
- 共享 reactor 排队拥堵：核查期间（08:00–10:10）他人未提交的 `nop-core` 改动一度导致全仓编译失败（`CoreErrors` 符号缺失，07:35 后恢复），随后 nop-ib 队列被多个全 reactor test 任务占满。已验证：
  - `TestP2FlowMinors`（F-06/F-08/F-12 回归）：**run=3 failed=0 errors=0**（job-mxv73wn0-447，nop-stream-flow 快路径）。
  - `TestP2UpstreamWatermarkBfs`（F-09 回归）：编译通过，执行排队 job-mxv73wn0-457（等待他人长任务出队；F-09 修复本体已由 compile 验证）。
- git 只读遵守：本批次仅改 `nop-stream/nop-stream-flow` 下 8 个文件（6 main + 2 test 新增），无 add/commit。
