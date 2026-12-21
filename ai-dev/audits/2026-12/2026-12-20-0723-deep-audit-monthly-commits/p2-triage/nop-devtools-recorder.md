# P2 Minor 核查台账 — nop-devtools-recorder（批次：nop-devtools-recorder）

统计：共 7 条 — fixed 5 | already-fixed(部分) 1（并入 F-09）| concurrency-analysis(部分，并入 F-07) 1 | waived 1（F-12）

验证状态（2026-12-21 12:45）：nop-devtools-recorder 模块编译绿（nop-ib job-mxv73wn0-503…508 compile compiledModules 含 nop-devtools-recorder，模块内 0 error）；新增 6 个测试类已就位但**测试执行被共享 reactor 环境性失败阻塞**——上游无关模块在他人会话中处于编译失败中间态：nop-observability TraceBizActionDecorator、nop-graphql-core TestGraphQLWebServiceTraceScope、nop-git-core GitPolicyTriageTest（均非本批次文件）。focused test（job-mxv73wn0-505/506/507/508/533）全部在 test 编译期失败于上述无关模块，本模块测试未获执行；待这些模块恢复后可直接复跑。

### F-nop-devtools-recorder-06 内存预算按「累计写入量」计而非「当前占用」
- 判定：fixed
- 处置：`LiveRecordingSession` 缓冲改 `ArrayDeque<BufferEntry{map,sizeBytes}>`（丢弃 `removeFirst()` O(1)，同时 `estimatedBytes` 回减被逐条目字节数，预算改为「当前占用」语义）；新增 `estimatedBytes()` 访问器。位置 `LiveRecordingSession.java:44-50,106-109,131-145`。
- 验证：TestLiveRecordingSessionBudget（3 用例：驱逐回减不误封存、真实超限仍封存、有界窗口快照）

### F-nop-devtools-recorder-07 `TouchLedger.Entry.sourceSessions` 非线程安全 LinkedHashSet 并发写
- 判定：fixed
- 处置：`sourceSessions` 改 `ConcurrentSkipListSet`（线程安全 + 迭代序确定，保证 blob 内容寻址 ledgerId 稳定；比 newKeySet 更符合去重并集序列化语义）。位置 `TouchLedger.java:31-34`。另 `TouchLedgerStore.removeSession` 的 check-then-act 不对称：判定 skip(concurrency-analysis)——ledgerFor 未命中→register 的窗口内 uninstall 后账本最多延迟到下次 ledgerFor 重建，不丢数据、listener 可恢复，代价与收益不成比，保持现状。
- 验证：TestTouchLedgerBatchAndPathGuard.testConcurrentRecordKeepsStructureConsistent（8 线程 × 2000 次 record 同键，count 总和精确断言）

### F-nop-devtools-recorder-08 merge 按 count 逐次循环 record，O(总触达次数)；且只保留 sourceSessions[0]
- 判定：fixed
- 处置：新增 `TouchLedger.recordBatch(kind, touchKey, Collection<String> sessionIds, count)` 与 `Entry.accumulateBatch`（O(sessions) 而非 O(count)）；`mergeInto` 与 `TouchLedgerBlobWriter.merge` 均改批量并入完整来源会话集（顺带修复「并集只留 [0]」与 Javadoc 不符）。位置 `TouchLedger.java:113-141,163-169`；`TouchLedgerBlobWriter.java:94-98`。
- 验证：TestTouchLedgerBatchAndPathGuard.testRecordBatchAccumulatesCountAndUnionSessions / testMergeIntoKeepsFullSourceSessionUnion

### F-nop-devtools-recorder-09 export 先写文件再转 EXPORTED、zip 预算后置、EXPORTED 不回收
- 判定：fixed（其中 EXPORTED 回收部分 already-fixed）
- 处置：EXPORTED 纳入 reaper 回收 + export 后 discard 已由 plan 2646 T-4d 落地（`RecordingSessionManager.reapSweep` 含 EXPORTED；`RecordingGatewaySpi.export:150` 已 discard）——already-fixed。本轮修复剩余两点：(1) `RecordingGatewaySpi.export` 失败时 `cleanupPartialBundle` 递归删除残留目录（`RecordingGatewaySpi.java:147-156,283-300`）；(2) `exportZipBase64` 先流式统计 zip 体积（nullOutputStream 计数）做预算预检，超限不在内存构建完整 byte[]（`RecordingBundleExporter.java:151-166,190-231`）。
- 验证：TestRecordingGatewaySpiExport.testExportFailureCleansPartialBundleDir（新增）；testZipBase64ExplicitlyUnsupported 覆盖新计数路径

### F-nop-devtools-recorder-10 ledgerId 直接拼接文件路径未转义
- 判定：fixed
- 处置：新增错误码 `ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_INVALID_ID` 与 `TouchLedgerBlobWriter.requireValidLedgerId`（`^[a-f0-9]{64}$` 白名单，内容寻址 id 恒为 sha256 hex，比 escapeKey 更严格）；`readBlob`（QueryBizModel）与 `merge`（BlobWriter）读路径均校验。位置 `NopRecorderErrors.java:76-78`；`TouchLedgerBlobWriter.java:82,146-152`；`TouchLedgerQueryBizModel.java:110-114`。
- 验证：TestTouchLedgerBatchAndPathGuard.testInvalidLedgerIdRejected（`../../other` 显式 INVALID_ID）

### F-nop-devtools-recorder-11 回放器污染全局 TestClock 锚点；actualRows null NPE；未解析 @var 静默
- 判定：fixed
- 处置：`replay()` 对 bindClock 加 try/finally `TestClock.clearAnchor()`（`RecordingBundlePlayer.java:83-101,143-156`）；`readRows` 返回 null 抛 `REPLAY_ENV_MISSING`（附 entity）；未解析 `@var:` 显式抛新错误码 `ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED`（Map/List 两分支）。
- 验证：TestRecordingBundlePlayerGuardRails（3 用例：锚点复位、null 行集显式报错、未解析变量显式报错）

### F-nop-devtools-recorder-12 用 IllegalStateException 而非 NopException/模块异常类
- 判定：waived(exception-exempt)
- 处置：4 处 ISE（H2ReplaySequenceManager advance identity/sequence、RecordingBundleExporter 与 TouchLedgerBlobWriter 的 SHA-256 unavailable）消息均为英文，语义为内部不变量失败/SQLException 包装，符合用户裁定豁免；不修。
- 验证：不适用
