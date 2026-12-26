# M9 Phase 0 索引构建存档（plan 41 / N9.3–N9.7 前置）

- Date: 2026-12-23
- Index id: `n9-m9`（H2 文件库 `~/.nop-code/db`）
- Command: `java -jar nop-code/nop-code-cli/target/nop-code.jar index --project <repo根> --index-id n9-m9 --file-pattern "*.java"`
- Result: **fileCount=25,035，symbolCount=459,796**，metrics materialized（BETWEENNESS 因 node-count 123,935 > max 10,000 按 cap 跳过，其余物化）
- symbolCounts: METHOD 230,368 / FIELD 134,928 / PROPERTY 46,467 / CLASS 28,593 / CONSTRUCTOR 11,303 / CONSTANT 4,570 / INTERFACE 2,653 / ENUM 792 / ROUTE 23 / ANNOTATION_TYPE 99
- Smoke: `symbol find --index-id n9-m9 --query CodeIndexService` 返回 511 hits，含 N10.1 PROPERTY 符号（跨里程碑生产验证）
- 尝试记录：
  1. 全量无 pattern → 2h 后 `NOP_CODE_DEPENDENCY` 完整性冲突失败（`_tmp/cg-bench`、`nop-entropy-e2e/node_modules` 垃圾树深路径/超宽列）——已回退
  2. `--file-pattern "**/src/**"` → fileCount=0（CLI pattern 语义为扩展名后缀过滤，非路径 glob——`matchesIndexScanFilter` 只取末段扩展名）
  3. `--file-pattern "*.java"` → 成功（Java-only 覆盖验收场景面；ts/rs/xml 垃圾排除）
- 判定：`*.java` 口径满足场景 A/B（平台知识 + Java 开发任务）；XML/前端资产不在索引面（如实记录）
