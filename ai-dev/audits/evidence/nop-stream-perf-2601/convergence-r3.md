# nop-stream-perf-2601 收敛裁定书（R3）

> Date: 2026-12-03
> 停止判据（延续 360/2279）：所有候选经实测/归因后无任何 ≥2% 低风险可收割项
> 口径：机械性修复以确定性论证 + focused 测试；测量项以 JMH 实测（JMH 1.33，方差协议沿用）

## 一、最终成绩（本计划保留项）

| 候选 | 修复 | 收益证据 |
|---|---|---|
| PF-04 trigger accumulator 清理 | pane 反向索引（每记录路径零变更） | **-97%**（W=1k：4225→116ns）、**-99.4%**（W=10k：48108→281ns），O(W) 形态消除（bench-pf04-raw.txt） |
| PF-02 sortedTimestamps 冗余 sort | 删除（TreeMap 迭代序即 comparator 序，JDK 契约） | 确定性浪费消除（每记录 O(n log n) 比较链 + 全量复制）+ EquiJoin 逐条 O(log n) valueAt 回查消除（sortedEntries） |
| PF-03 trim 变体全扫逐删 | headMap 收集+clear / 前缀迭代 | O(n) 全扫+逐删 → O(d)；trimToCount 冗余 sort 消除（确定性） |
| C9-001 反射拷贝 | Constructor+Field[] 一次性缓存 | 每记录 1–3µs 反射重解析消除（C9 审计量化口径；10 字段 bean） |
| C9-003 lookup 驱逐 | **量化关闭（audit 修正裁定，已 revert）** | over==1 不变量：putEntry 每次仅超限 1 项，原实现每 miss 单次 O(n) min-scan 已最优；批量改写为 k=1 稳态回归 + 并发 TOCTOU |
| C9-004 源循环 yield | parkNanos(10ms) | 空闲 SOURCE 子任务 1 核/个烧核消除（C9 审计量化：占空比 100% → ≈0） |
| C9-008 解码校验 | 校验入缓存 miss 路径 | 每记录 25×startsWith 消除（确定性；缓存语义自证 once-pass-always-pass） |
| C9-009 paneKey | 单槽 memo（值比较） | 每记录 0.12–0.24µs 复合键重建+探针分配消除（C9 审计量化口径） |
| nop-ib exit-2 重试 | partial retry（指纹对拍门） | Wave7 实测杠杆场景（spring-batch 549s/818s wall）中缺失类子集 vs 全模块重执行；本地无 organic exit-2 语料，严格更省由门控构造保证 |

## 二、留舍台账（Phase 1–4 全量；含 closure audit 修正轮）

| 轮 | 候选 | 裁定 | 证据 |
|---|---|---|---|
| P1 | C9-004 / C9-008 / C9-001 / PF-02 / PF-03 | 实施 | 行为等价 focused 测试（9+3 条）+ core 2079/0 |
| P2 | C9-009 / C9-003 | 实施 | TestWindowPaneKeyMemo / TestBatchEvictionEquivalence + core 2082/0 |
| P3 | PF-04 | 实施 | A/B 基准 -97%/-99.4% + 既有 cleanup/checkpoint 回归全绿 |
| P3 | PF-05 | **Deferred** | 形式化非等价论证（NFA.advanceTime 中间 ts timeout 释放 SharedBuffer 节点 = 匹配语义本体；与 2279 序列钉冲突）——adjudications.md §PF-05 |
| P3 | C9-007 | **Deferred** | 无锁 replay = epoch 分段契约重设计（声明边界维持）——adjudications.md §C9-007 |
| P4 | nop-ib exit-2 partial retry | 实施 | 钉 7/7 + 310/0 + 重打包门；e2e 场景裁定见 adjudications.md §Phase 4 |

## 三、剩余候选与归属（停止判据复核）

| 候选 | 归属 | 不继续原因 |
|---|---|---|
| PF-05 advanceTime 上提 | Deferred（successor：NFA/SharedBuffer 清理协议专项） | 等价实现不存在（形式化论证） |
| C9-007 replay 无锁化 | Deferred（随生产级物化 successor） | 并发契约重设计 |
| PF-06 双重 JSON 序列化 | Deferred（360/2279 既有登记） | wire 格式演进（Stage 40 Non-Goal） |
| PF-01 BufferPool 批量许可 | Deferred（2279 量化关闭） | 许可守恒/公平 FIFO 契约重设计 |
| LocalCache 替换 / 格式 v2 / RocksDB merge operator | Deferred（360 家族） | 驱逐语义/格式版本协商重设计 |
| F5 时钟读降频 / InputGate 空闲延迟 | watch-only（2279 登记） | liveness 语义耦合 / 契约约束 |

**停止判据成立**：R6/C9 两轮审计复核保留的全部候选已收割（7 项实施 + 1 项量化关闭，全部行为等价 + focused 测试）或显式 Deferred（3 项，均有量化或形式化论证）；剩余候选空间 = Deferred 家族（格式/契约重设计）+ watch-only（语义耦合）。无单点 ≥2% 低风险可收割项。

## 四、回归面验证汇总

- core：2082/0/0/1 skipped（新增 16 条 focused：TestPerfR3HotPathEquivalence 9 + TestFieldAggregationReducerCopySemantics 3 + TestWindowPaneKeyMemo 1 + TestBatchEvictionEquivalence 3）
- nop-ib：313/0/0（修复轮复跑；新增 TestMissingClassPartialRetry 10 钉：gate 8 + merge 2）；重打包门 + 服务重启后 TestNopIbEndToEnd 全链路绿
- lint 门：三次提交 nop-cli lint 全过（0 gate diagnostics）
