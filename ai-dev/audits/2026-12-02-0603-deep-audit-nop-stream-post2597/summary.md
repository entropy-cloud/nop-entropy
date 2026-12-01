# 深度审核汇总报告：nop-stream（post-2597 轮）

## 基本信息

- **审核模块**: nop-stream（13 个子模块）
- **审核日期**: 2026-12-02
- **审计定位**: plan 2597（2026-12-01 审计修复）Phase 1~4 落地后的新一轮深度审计 + 开放式对抗审查。重点：(1) 修复批次自身回归（维度 00 fix-of-fix）；(2) 上轮自评盲区（WindowOperator 合并窗口、CEP NFA/SharedBuffer、FileTwoPhaseCommitSink、SupervisionLoop、format-avro）；(3) flow 双构建路径语义漂移；(4) 项目级开放式审查。
- **执行单元**: 4 个独立子代理并行初审——维度00（REG，允许读 plan 2597 与上轮 summary）、盲区深挖（BS，盲审）、flow 双路径（FDP，盲审）、开放式对抗审查（AR，可扫历史标题去重）。
- **复核状态**: 所有条目「未复核」（timebox 下 1 轮初审 + 主 agent 合并裁定，未派发独立复核轮）。修复执行前对每条 P1 必须先单条独立复核。

## 执行统计

| 报告 | 初审发现数 | P0 | P1 | P2 | P3 |
|---|---|---|---|---|---|
| 00-fix-of-fix-regression.md | 10 | 0 | 2 | 4 | 4 |
| 30-blindspot-window-cep-runtime.md | 6 | 0 | 1 | 3 | 2 |
| 31-flow-dual-path-drift.md | 15 | 0 | 6 | 8 | 1 |
| 40-open-findings.md | 8 | 0 | 1 | 4 | 3 |
| **合计（初审）** | **39** | 0 | 10 | 19 | 10 |

## 跨报告合并裁定（根因 + 失效层口径）

| 判定 | 条目 | 说明 |
|---|---|---|
| **同一缺陷**（合并 EPOCH-ATTACH-C） | AR-3 × REG-5 | `resolveEpochForAttach` 兜底分支 `mostRecentInFlight()` 把切点挂到更晚 epoch，违反 javadoc 自述不变量。两报告独立定位同一处，取一条目 |
| **同一缺陷**（合并 DESER-FILTER-C） | AR-4 × REG-3 | AR-5(a1) 反序列化信任边界收口单层化：尾部 `*` 放行 + resolveProxyClass 绕过 + `io.nop.` 全前缀放行。两报告独立发现，取一条目 |
| **同族相邻**（同一修复批次 AR-7(i) 的三个不同失效面，不合并条目但同一修复阶段） | AR-1（SKIP_GAP CCE）、AR-2（progressMarker 只写）、REG-8（null-output reader 静默跳过）、REG-6 部分（AR-7(i) 零配套测试） | 同一 commit 引入/暴露的不同缺陷 + 虚假闭合 + 保护力缺口。逐条立案，修复计划同 phase |
| **同族相邻**（AR-4 SQL 修复的两个不同残留，同一修复阶段） | REG-1（GROUP BY key 装配点漏改）、AR-5（SQL 双执行通道短路语义分叉） | 同一 commit 的不同文件不同根因，各自立案 |
| **不同** | 其余全部 | 各自立案 |

## 合并后计数：37 条（P0×0、P1×10、P2×17、P3×10）

### P1（10 条，均须先单条复核再修复）

| 编号 | 一句话 | 位置 |
|---|---|---|
| AR-1 | AR-7(i) 修复自身引入裸 ClassCastException：SKIP_GAP 校验把 `SourceReaderOperator` 强转 `StreamSourceOperator`，FLIP-27 源 + SKIP_GAP 作业 suspend 必崩 | `GraphModelCheckpointExecutor.java:999` |
| REG-1 | AR-4(c) let 绑定改造漏改 GROUP BY key 装配点——计算型 GROUP BY 键从可编译变为编译失败（修复自身回归） | `StreamSqlCompiler.java:1069` |
| REG-2 | AR-10 reportCommitFailure 每次失败永久 addParticipant（无去重）——重复故障线性放大 checkpoint 通知扇出并泄漏 | runtime 2PC 回传路径 |
| BS-1 | 会话窗口 `merging-window-set` 状态用非 DataBean `Tuple2` 作 ListState 元素——默认 JSON serialize-only 门下含在途 session 的 checkpoint snapshotState 即 typed 失败；关门则恢复侧 CCE/静默丢窗口 | `WindowOperator.java:751-761` + SerDe 链 |
| FDP-1 | source `tableId` 声明 IR 路径 param key 不一致被静默丢弃 | flow 双路径 |
| FDP-2 | source rate-limit 声明仅路径 A 消费，IR 路径静默不限速 | flow 双路径 |
| FDP-3 | sideInputs 快照仅路径 A 物化注入 + 校验全缺 | flow 双路径 |
| FDP-4 | 窗口声明面（trigger/evictor/earlyResults/lateData/emit）仅路径 A 消费，IR 路径固定 EventTimeTrigger | flow 双路径 |
| FDP-5 | join 声明校验漂移：IR 路径对非法/缺省 join 静默取默认语义 | flow 双路径 |
| FDP-6 | 边 flow-control 四属性：路径 A typed reject，IR 路径静默接受且永不消费 | flow 双路径 |

### P2（17 条）

AR-2（progressMarker 只写、虚假闭合）、DESER-FILTER-C（反序列化过滤单层化）、EPOCH-ATTACH-C（epoch attach 兜底违不变量）、AR-5（SQL 双通道短路分叉）、REG-4（updateFencingTokenForJob null jobId NPE）、REG-6（AR-5/AR-10/AR-7(i) 修复零配套测试，plan Phase 3 Exit Criteria 未闭合）、BS-2（canMerge=false CountTrigger 可配会话窗口，onMerge 空体清零计数）、BS-4（SupervisionLoop 重建 InputGate 硬编码 AT_LEAST_ONCE/null EdgeConfig，一致性切面与背压包络降级）、BS-5（Avro schema 永久缓存无失效）、FDP-7~14（IR 路径 8 处守卫缺失/误杀/launcher 声明无消费）。

### P3（10 条）

AR-6（第 5 处源头边界未统一）、AR-7（elector 播种吞 DB 故障）、AR-8（jobFencingEpochs 永不回收）、REG-7（遗留全局 epoch 上报）、REG-8（null-output reader 静默跳过）、REG-9（slot0 裸 dbPath 撞锁残留 + inst-N 无清理）、REG-10（counter 播种吞 INSERT 异常）、BS-3（File 2PC 无原子 rename 预检）、BS-6（avro 次要面）、FDP-15（cep pattern 唯一性校验单侧）。

## 与上轮（2026-12-01）的关系

- **上轮 8 条 P0 中经复核成立的修复（AR-1/2/3/4 + AR-5a1/7ii/8b）本轮经逐 hunk 审查语义基本站得住**：AR-1 非破坏快照恢复语义、AR-2 epoch 命名空间与 CAS 单调、AR-9/AR-12 状态机设计均正确；治理提交 9650b68844 行为保持声明抽查通过。
- **但修复批次自身贡献了本轮 P1 的 3/10（AR-1、REG-1、REG-2）+ 大量 P2/P3**——「修复宽度 ≈ 测试走过的路径宽度」教训再次成立：AR-5/AR-10/AR-7(i) 三个修复完全无配套测试（回退任一处 CI 全绿）。
- **plan 2597 尚未关闭**：Phase 3 仍 `in progress`（AR-5b/c 未做、多项 Exit Criteria 未勾），REG-6 即其证据。上轮遗留项归 plan 2597 收口，不迁入新计划。
- **上轮自评盲区中，CEP NFA + SharedBuffer 零新发现**（逐分支对齐 Flink 上游 + 本仓裁定修复，质量最高）；其余盲区均产出新发现，BS-1 为本轮最高单点风险。

## 总评

本轮最重要的信号是**修复批次自身回归**：2597 的 11 笔修复 48 小时内密集落地，验证全部依赖模块单测绿，而本轮 P1 中 3 条 + 多条 P2/P3 就在修复自己新写的路径上（强转 CCE、漏改第四装配点、无去重 participant 注册、只写 progressMarker），全是「组件绿、组合崩」模式。系统性教训与上轮同构但换了层面：上轮是「组件单测全绿、真实拓扑断链」，本轮是「修复单测全绿、缺陷族边缘断链」——修复工单的验证标准需要加上「缺陷族全部入口枚举 + 消费端行为断言 + 回退必红」，仅 AR-5/AR-10/AR-7(i) 三项就欠 6 个回归钉。

第二信号是 **flow 双路径的声明消费闭环**：IR 路径（绞杀式接入面）当前无生产流量，风险被流量掩盖，但 15 处失配意味着任何路径切换动作都会批量引爆 P1。design 不变量「声明消费或显式失败」需要在 IR 装配面系统性落地，而非逐点打补丁。

第三信号是 **窗口合并状态持久化面**（BS-1）：与已修复的 timer-key/active-window-key rematerialize 家族同构但未被覆盖，是唯一可能让作业无法跨过任何 checkpoint 的单点。CEP NFA 面零新发现证明「逐行对齐上游 + 裁定修复 + 回归钉」的路径是有效的，可作为窗口状态面修复的参照。

## 优先修复建议（详见修复计划）

1. Phase 0：P1×10 单条独立复核（确认/驳回/降级）——修复前提。
2. Phase 1：2597 修复批次自身的回归（AR-1、REG-1、REG-2）+ 欠账回归钉（REG-6，或归 plan 2597 Phase 3 收口）。
3. Phase 2：BS-1 会话窗口状态持久化 + BS-2 守卫 + BS-4 重启配置保真 + 回归钉。
4. Phase 3：flow IR 路径声明消费闭环（FDP-1~6 按 FDP-1→4→6→5 顺序）。
5. Phase 4：P2 批次（DESER-FILTER-C、EPOCH-ATTACH-C、AR-5、REG-4、BS-5 等）。
6. Phase 5：P3 批次与治理项。

## 本次审核盲区自评

- 纯静态分析，未运行任何测试或动态压测；BS-1/BS-4 为推演结论，需回归测试验证；
- 维度 00 未覆盖 plan 2597 Phase 5 未执行项与 Deferred 项的现状核对；
- flow 双路径未做运行时等价性验证（同一 model 双路径执行结果 diff）；FDP 计数口径：P1×6/P2×8/P3×1（子代理回复中「P1 7 条」为笔误，以文件为准）；
- 维度 16/21（测试覆盖/有效性）本轮未单列执行；XDSL 语义、文档-代码一致性未覆盖；
- sql 模块本轮仅覆盖 AR-4 修复残留面，EQL 全语法面未重审；
- 所有条目未复核，P1 修复前必须单条独立复核。
