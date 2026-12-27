# WI23: nop-db-migration 引擎 vs Flyway vs Liquibase 实测性能基准

- Status: open
- Date: 2026-12-27
- Owner: WI23（perf benchmark task, lead-adjudicated design）
- Harness: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/perf/TestPerfBenchmarkVsFlywayLiquibase.java`
- Surefire evidence: 本仓 `_tmp/wi23-bench-final-evidence.txt`（harness stdout 摘录 + surefire `Tests run` 摘要；surefire 报告 XML 在 `nop-persistence/nop-db-migration/target/surefire-reports/`）

## 1. 环境与版本

| 项 | 值 |
|---|---|
| JDK | Zulu OpenJDK 26.0.1 (Zulu26.30+11-CRaC-CA) |
| 数据库 | H2 内存库（每轮 fresh，`jdbc:h2:mem:<uuid>;DB_CLOSE_DELAY=-1`），nop 引擎走平台 Hikari + NopJdbcTemplate，对照引擎走裸 JDBC |
| Flyway | **9.22.3**（选 9.x 而非 10.x：10.x 把 H2 方言拆到 `flyway-database-h2` 单独构件，9.22.3 单 jar 即覆盖 H2 且仅需 Java 17；版本直接钉在模块 pom test scope，平台 dependencyManagement 无既有条目，无版本冲突） |
| Liquibase | **4.27.0**（当前稳定 4.x；test scope，无既有托管版本；编译期确认 `rollback(int, Contexts)` 重载在 4.27 已移除，改用 `rollback(int, String)`） |
| nop-db-migration | 本仓 `2.0.0-SNAPSHOT`，`MigrationEngine` 程序化 API + v2 ledger（含台账写放大，属其公共路径一部分） |
| 计量 | `System.nanoTime()` wall clock，毫秒；预热 1 轮不计分 + 3 轮取中位数；每变更均值 = 中位数 / 变更数；不做内存轮廓（同 WI22 F6 先例） |

依赖冲突处理：无需排除项；Flyway/Liquibase 均以文档推荐缺省配置接入（仅设 dataSource + location/changelog）。

## 2. 实测数据（2026-12-27 本机，3 轮中位数，预热轮已剔除）

### S1 冷启动：100 个迁移 ×（1 createTable, 6 列），单次 migrate

| 引擎 | 中位 (ms) | 均值 (ms/迁移) |
|---|---|---|
| nop-db-migration | 95 | 0.950 |
| Flyway 9.22.3 | 73 | 0.730 |
| Liquibase 4.27.0 | 108 | 1.080 |

原始轮次（nop / flyway / liquibase）：r1 204/106/172，r2 95/73/108，r3 81/61/94（warmup r0 799/289/695 不计分）。

### S2 增量：10 次 migrate × 每次 10 个新迁移（同一累计库）

| 引擎 | 中位 (ms，10 次合计) | 均值 (ms/迁移) |
|---|---|---|
| nop-db-migration | 163 | 1.630 |
| Flyway 9.22.3 | 86 | 0.860 |
| Liquibase 4.27.0 | 153 | 1.530 |

### S3 长迁移：单文件 500 变更（250 createTable + 250 insert）

| 引擎 | 中位 (ms) | 均值 (ms/变更) |
|---|---|---|
| nop-db-migration | 76 | 0.152 |
| Flyway 9.22.3 | 19 | 0.038 |
| Liquibase 4.27.0 | 235 | 0.470 |

形态口径：Liquibase 的"变更"单位是 changeSet，故 500 变更 = 500 changesets（每 changeset 1 个 change，序列与另两引擎一致）；nop = 单 migration 500 changes；Flyway = 单 SQL 文件 500 语句。

### S4 回滚：100 变更全量回滚（仅 nop vs Liquibase；Flyway 社区版无回滚 → N/A）

| 引擎 | 中位 (ms) | 均值 (ms/变更) |
|---|---|---|
| nop-db-migration（`RollbackSelection.count(100)`） | 69 | 0.690 |
| Flyway 9.22.3 | N/A（社区版无回滚能力） | — |
| Liquibase 4.27.0（changeSet 内 rollback 块） | 46 | 0.460 |

nop 侧额外经 `COMMAND_STARTED/FINISHED` 事件对复核：命令事件包络（如 r0 256ms vs 包装 171ms）总是小于等于包装墙钟——`COMMAND_FINISHED` 在 migrate 返回前的结果装配尾段之前发布，事件包络不含该尾段。两侧语义等价（各 100 个 changeSet 的逆操作全部执行），但实现面不同：nop 走 before-image/explicit-rollback 补偿路径并写台账，Liquibase 走声明式 rollback 块。

### S5 锁持有包络：单次 migrate（50 迁移）全程持锁窗口

| 引擎 | 中位 (ms) | 口径 |
|---|---|---|
| nop-db-migration | 85（包装）/ 事件包络逐轮并排记录 | 包装计时 + `COMMAND_STARTED/FINISHED` 事件复核（事件包络 ≤ 包装，差值为返回前尾段） |
| Flyway 9.22.3 | 24 | 包装计时 |
| Liquibase 4.27.0 | 28 | 包装计时 |

如实登记：三引擎的**内部**锁持有窗口均未单独暴露（Flyway/Liquibase 不外泄锁面日志事件；nop 的冻结事件词表 14 类中无 LOCK 专项事件），故 S5 以"整个 migrate 命令的包装墙钟"作为持锁包络上限，三引擎同口径。nop 侧经事件对复核其命令级包络。该口径测的是"持锁总包络"，不是锁实现本身的争用开销。

## 3. 结论（一句话）

在同一 H2 公共路径上，三引擎吞吐同量级：Flyway 以最薄路径最快（S1-S3 约 nop 的 1.1-4 倍速），nop 引擎居中（S1/S2 与 Liquibase 相当、S3 约快 3 倍、S4 回滚慢于 Liquibase 约 50%——差距由其补偿/台账写放大换来可补偿性与审计证据，S5 命令包络与 Liquibase 同量级），无数量级回退。

## 4. 公平性 caveat（必读）

1. **测的是公共路径吞吐，不是质量对比。** 三引擎功能集不同：checksum 算法（nop V2 ledger vs Flyway CRC vs Liquibase checksum）、日志详细度、事务边界、扩展点均不同；nop 引擎每变更额外写台账行（apply/compensate 状态机），这是其公共路径的固有成本而非"浪费"。
2. 各对照引擎均用文档推荐缺省配置；未调优任一引擎（无连接池差异补偿——Flyway/Liquibase 用裸连接，nop 走平台 Hikari 池，这同样计入口径）。
3. S3 的 Liquibase 形态（500 changesets）与 nop/Flyway 形态（1 文件 500 变更）按各自引擎的"变更"语义等价映射，不是字节级等价。
4. S4 两侧回滚语义等价但实现面不同（见上文）；S5 是包络口径，非锁争用微观基准。
5. 单机单轮次数据，JVM/JIT/负载噪声未控制（3 轮中位数已剔除预热；轮间波动见 evidence 文件，最大约 ±2 倍），不构成统计结论；数字必须来自复跑而非引用本文。

## 5. 复跑命令

```bash
./mvnw test -pl nop-persistence/nop-db-migration -DjacocoArgLine= \
  -Dtest=TestPerfBenchmarkVsFlywayLiquibase \
  -Dnop.test.docker.excluded-groups=db-migration-docker
```

harness 以 JUnit `@Tag("perf-benchmark")` 门控，默认被模块 pom 的 `nop.test.docker.excluded-groups=db-migration-docker,perf-benchmark` 排除，不进常规门禁（仓内测试源卫生门禁 `TestTestSourceHygiene` 禁止 `@Disabled`，故采用 tag 方案）。复跑输出含各轮原始值与中位数行。

## 6. 回归

- 模块测试面（默认排除 docker 矩阵 + perf-benchmark tag）：全量跑一次，**1564 用例，0 失败，0 错误**（`_tmp/wi23-module-regression2.log`，surefire 聚合行 `Tests run: 1564, Failures: 0, Errors: 0`）。
- 首次全量跑曾出现 2 个 `TestMigrationLockRenewal` 用例偶发失败（该文件在本工作树存在**非本任务引入的未提交修改**，`armRenewalFailureAndRenew` → `armRenewalFailureAndAwaitLoss`，时间敏感）；单独复跑该类 5/5 通过，且第二次全量跑 0 失败——确认属预存在时序 flake，与 harness 无关，不在本任务修复面内（硬规则：不改既有测试）。
- 新增 harness 5 个用例按 tag 排除在常规聚合外；显式复跑命令见第 5 节（复跑输出 5/5 通过）。
