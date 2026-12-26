# 2026-12-26 nop-code CLI 文件库 H2 连接参数 AUTO_COMPACT 被拒

## Problem

- `nop-code` CLI（2026-12-26 15:06 构建的 fat jar）任何带文件库的调用（默认 `--data-dir` 或 `--db <file>`）在数据源创建时失败：`Unsupported connection setting "AUTO_COMPACT" [90113-240]`。
- 内存库（`--db mem`）不受影响；12-23 用旧构建建成的 erp 索引也无法再打开（同一连接路径）。

## Diagnostic Method

- 首个现象是 KMS 侧导出 erp 索引失败，hikari 连接栈直指 H2 `ConnectionInfo.readSettingsFromURL`。
- 查 `BootstrapOptions.h2FileUrl`：无条件追加 `;AUTO_COMPACT=20000`，注释说明用途（回收失败批次留下的 MVStore 页）。
- 对照 H2 版本：类路径为 2.4.240（`[90113-240]`），AUTO_COMPACT 是 1.x 连接属性，2.x 在 `readSettingsFromURL` 直接拒绝。
- 排除"用户 URL 注入"：`--db jdbc:h2:file:...` 直连同样被拼上该参数（`h2FileUrl` 对 `--db` 文件形态同样生效），故任何文件库形态都不可用。

## Root Cause

- `BootstrapOptions.h2FileUrl` 硬编码 1.x 专属连接参数，未随 H2 2.x 升级门控。

## Fix

- URL 构造改为按驱动主版本门控：`org.h2.engine.Constants.VERSION_MAJOR == 1` 时才追加 `AUTO_COMPACT=20000`；2.x 或驱动不可探测时不追加（1.x 用户可显式传 `--db` URL）。
- 版本探测失败（驱动缺类/异常形态）不猜测，宁可少一个可选参数，不让连接失败。

## Tests

- `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliDbSpec.java` — 既有 3 处断言改为无 AUTO_COMPACT 形态；新增 `h2FileUrlAppendsAutoCompactOnlyForH1`（major=1 追加、major=2/0 不追加，确定性、不连库）。

## Affected Files

- `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/BootstrapOptions.java`
- `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliDbSpec.java`

## Notes For Future Refactors

- 引 H2 3.x 或改连接池配置时重新评估 AUTO_COMPACT 的替代（2.x 的 MVStore 自动压缩行为已不同）；该参数当初为防索引库无限膨胀，去掉后需留意长寿命索引库的体积。
- 任何拼 JDBC URL 的代码都不得假设驱动版本——用 `Constants.VERSION_MAJOR` 这类显式探测门控。
