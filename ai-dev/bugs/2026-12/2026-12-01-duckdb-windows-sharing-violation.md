# 2026-12-01 DuckDB Windows 共享锁错误分类

## Problem

- Windows 跨进程打开同一 DuckDB 文件时，锁冲突被报告为可重试的 `connect-failed`，而非不可重试的 `file-locked`。

## Diagnostic Method

- 全 reactor 测试中的两个跨进程锁用例失败，实际错误码为 `connect-failed`。
- 在单个真实跨进程用例中输出底层 SQLException：DuckDB 返回 `IO Error: Cannot open file`，系统原因是“另一个程序正在使用此文件”。
- 原来的识别条件仅覆盖 DuckDB 的 `Could not set lock on file`；文件确实由子进程持有，不能把该失败当作普通连接失败。

## Root Cause

- Windows 文件共享冲突经 DuckDB 包装后使用系统本地化消息，未命中原有锁消息标记。

## Fix

- 在 `DuckDbEngine` 保留现有锁标记，并仅对 DuckDB `Cannot open file` 下的英文或简体中文共享冲突消息归类为 `file-locked`。
- 未识别的语言或其他打开错误仍按 `connect-failed` 处理，不把普通权限拒绝误判为锁冲突。

## Tests

- `TestDuckDbWindowsLockTranslation` 检查两种共享冲突消息及权限拒绝的反例。
- `TestDuckDbSingleWriter` 和 `TestDuckDbE2EPipeline` 覆盖真实跨进程锁；含上述回归的 reactor 复验 9/9 通过（`_tmp/duckdb-windows-lock-fix.log`）。

## Affected Files

- `nop-duckdb/src/main/java/io/nop/duckdb/DuckDbEngine.java`
- `nop-duckdb/src/test/java/io/nop/duckdb/TestDuckDbWindowsLockTranslation.java`

## Notes For Future Refactors

- 原生消息按平台与系统语言变化；新增语言时需有真实证据及非锁错误反例，不能把所有打开失败都设为 bizFatal。
