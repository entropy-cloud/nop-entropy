# 25. 锁根跟随输出父目录：apply 类 API 的输出必须放私有目录

> Created: 2026-12-25
> Status: active
> Source: plan 2669 Phase 6/7（nop-jar-patch `PatchMerger` → `PatchApplier.applySet` 锁根缺陷，2026-12-25）

## 现象

`Wave9RecursiveMergeTest.strategyConfigReappliedToFinalRediff` 间歇性报 `destination is locked by another apply`（`NJP-DEST-LOCKED`），单跑必绿、全量偶发，与代码改动无关，一度被误判为「并发 mvn 撞车」。

## 根因

`PatchApplier.applySet` 的目的地锁根取自**输出的父目录**（`outputOrDir.getParent()`，单 artifact output 模式）。`PatchMerger.applyArchivePatch` 把工作区输出临时文件用 `Files.createTempFile`（无目录参数）落在**系统临时根**，于是每次 merge 都锁住共享的 `%TEMP%/.nop-jar-patch/apply.lock`——任何并发 apply（其他进程、其他测试、泄漏的 channel）都会误冲突。

## 规则（durable）

- **凡调用按「输出父目录」派生锁/控制面/日志位置的 API，调用方必须保证输出位于调用私有的目录**（per-session temp dir、`@TempDir`、任务工作区），绝不落共享根（系统临时根、仓库根、用户主目录）。
- 设计锁协议时，优先让锁根显式传入而不是从输出路径隐式推导；无法显式传入时，必须在 API javadoc 标注「输出父目录即锁根」的契约。
- 间歇性 `DEST-LOCKED` 类失败先查锁文件实际路径是否共享，再怀疑并发；排查命令：看异常 `param("path")` 指向的 lock 文件是否在共享根下。

## 关联

- 修复：`PatchMerger.applyArchivePatch` 输出改落 per-session 临时目录（`Files.createTempFile(session, ...)`）。
- 同族风险面：任何复用 `applySet` 的新命令/嵌入调用（dir apply、recover、未来 nop-cli 集成）。
