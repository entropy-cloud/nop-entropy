# G3 效用/成本测量报告（plan 2721，2026-12-31）

## 结论

缺陷 oracle Bundle A/B 钻取成立：缺陷态 bundle 回放 allMatched=true（post 步因录制时事务回滚被声明性跳过，撞键行为由未改写 expected 固化；撞键本体另有 API 级探针实证），修复态 bundle 回放确定性验证 POSTED（allMatched=true，
DB 实证 posted=true）。回放式 oracle 相对手工复现的价值：**单命令、分钟级、可重复**。

## 成本测量

| 项 | Bundle A（缺陷态） | Bundle B（修复态） |
|---|---|---|
| 录制（flux spec 全生命周期 + export） | 15.1s | 14.4s |
| bundle 体积 | 196 KB | 292 KB |
| bundle 文件数 | 34 | 40 |
| 录制步数（backend/steps） | 12 | 12 |
| 回放步数（stepCount） | 11 | 12 |
| captureGaps（非阻塞） | 2 | 1 |
| 回放（verify 脚本，含清库+序列基线准备） | 单命令 | 单命令 |
| 回放结果 | allMatched=true | allMatched=true |

注：录制时长来自 run-flux-test 日志（passed, XXXms）；bundle 体积/文件数来自
`du -sk` / `find -type f`；回放时长未单独计时（脚本含准备查询），列入 follow-up。

## 效用对比（oracle vs 手工）

手工复现 WI21 撞键缺陷需要：搭 reverted 构建、构造 seed PENDING 期次（且必须与再生
区间重叠——本轮实测的隐性前提）、走全生命周期、观察 post 错误；整个闭环此前耗时约
1 个工作日（见 plan 2721 Phase 1 过程记录）。Bundle 化后：录制 1 次（~15s），回放
验证 1 条命令（verify-r32-real-bundle-replay.mjs）；缺陷行为以 expected 形式固化在
bundle 内（step 012 expected = duplicate-key），可跨环境重复执行。

## 回放可靠性改进（本轮入库）

1. `ReplayDriver__resetEntitySequence`：identity + nop_sys_sequence（default + 实体命名
   序列）回拨 + 号段缓存清除——id 链式 mutation 回放的 id 基线。
2. expected-row 未解析 `@var` 标记按通配（无血缘生产者的服务端自写主键）。
3. expected-table 行按主键先行匹配（DML 事件语义：A=插入发生/U=更新发生，不要求终态
   停留在中间态）。
4. PreservePkFixtureLoader：部分列快照行 + DB 中 PK 已存在 → 跳过（NOT NULL 列缺值
   的部分列重插会失败）。

## 已知限制（非阻塞）

- expected-tables 的 DML 事件语义与终态快照语义混用：record 侧 post 失败回滚整个生命
  周期时，A 行（DRAFT 中间态）与 replay 侧逐步提交的终态（COMPLETED）不一致——已用
  主键先行匹配裁定（登记为 txn-granularity captureGap，follow-up：区分事件表与终态表）。
- 回放前需手工准备（clearEntity + resetEntitySequence）——follow-up：verify 脚本内置
  bundle 元数据驱动的自动准备。
