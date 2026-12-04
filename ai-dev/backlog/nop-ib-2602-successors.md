# nop-ib plan 2602 successor 候选登记（2026-12-04）

来源：`ai-dev/plans/2602-nop-ib-audit-remediation-perf.md` Deferred But Adjudicated 区（closure audit Minor-1 簿记补登）。

## S1 单 fork / worker 双路径统一执行器
- Classification: out-of-scope improvement
- Why deferred: IB-A-002/003 已以最小 diff 关闭假绿通道；统一重构风险/收益比不支持当时内做
- Trigger: worker 结果协议（missing/excluded 三分类）需要再次演进时一并评估

## S2 UnitIndexer 增量扫描（(path,size,mtime) 跳过未变 class 文件）
- Classification: optimization candidate
- Why deferred: 全量索引 ~4s 且 refresh 频率低；收益需独立实测

## S3 nop-commons SegmentGlobPathMatcher 语义审计
- Classification: out-of-scope improvement
- Why deferred: plan 2602 已修中段 `**/` 段对齐并保尾段既有语义；共享类全局语义变更需独立评估全部调用方（当前生产调用方仅 nop-ib GlobMatcher）
