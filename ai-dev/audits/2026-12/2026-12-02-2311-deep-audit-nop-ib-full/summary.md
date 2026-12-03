# nop-ib 深度审计与开放式对抗审查汇总报告

- **审核模块**: `nop-tools/nop-ib`（增量编译与测试引擎，main 56 文件 14,925 LOC + bin 脚本 496 LOC + 测试 68 类 273 用例）
- **审核日期**: 2026-12-02 → 2026-12-03
- **方法**: 6 个并行独立子代理（5 个维度深度审计盲审 + 1 个开放式对抗审查），另派独立子代理完成逐条 live-code 复核与跨报告合并裁定
- **分项报告**: 本目录 `01`–`05` 号文件 + `../2026-12-02-2311-adversarial-review-nop-ib/01-open-findings.md`
- **测试基线**: 本地 `test -pl :nop-ib` 272 测试中 **8 个红测试**（既有正确性缺陷复现钉子，根因已全部定位并入缺陷族）

## 执行统计

| 报告 | 发现数 | 升级 | 降级 | 驳回 |
|---|---:|---:|---:|---:|
| 01 架构/边界/错误处理 | 12 | ARCH-11 P2→P1 | — | 0 |
| 02 增量引擎正确性 | 16 | CORE-01/06 P1→P0/P1 | — | 0 |
| 03 并发/异步/资源 | 22 | — | CONC-07 P2→P3 | 0 |
| 04 安全/脚本/文档 | 13 | DOC-01 P1→P0 | — | 0 |
| 05 测试有效性 | 16 | — | TEST-02 P0→P1 | 0 |
| AR 开放对抗审查 | 14 | AR-02 并入 P0 族 | AR-03 P1→P2 | 0 |
| **合计** | **93** | 4 | 3 | **0** |

复核阶段另增补 3 处实证（bash 3.2 空数组、另 2 处 `:` 分隔符硬编码、`JUnitWorkerPool` warnings/cmdPrefix 数据竞态），并入对应缺陷族。

## 规范缺陷族（DF-01..DF-18）

### P0（4 个）— 假绿与阻断
| 族 | 标题 | 合并条目 | 关键文件 |
|---|---|---|---|
| **DF-01** | 测试缓存指纹数据模型缺陷（选择集投毒/上游方法体+资源漏失效/缺索引仍命中/O(E×M) 性能） | AR-01/02/03 + CORE-01 + 红测#1–4 | `TestCacheStore.java`, `TestCommand.java:784-813`, `IbModel.java` |
| **DF-02** | 跨模块测试影响分析失真（传递链单模块截断 + 动态依赖误剪枝） | 红测#7–8 | `ScopePlanner.java:234-351` |
| **DF-03** | `--no-cache` 空分支逃生门静默失效 + 弱断言掩盖 | DOC-01(升) + TEST-01 | `NopIbMain.java:161-163`, `TestCacheDefaultOn.java` |
| **DF-04** | 分发脚本 `ib-run --json` 输出临时路径而非 JSON（瘫痪 `ib-run-dev`）+ 参数拆分/路径安全 | SEC-01/04/07 + TEST-14 | `package-ib.sh:168-183,301-312,369-390` |

### P1（9 个）— 正确性/安全/架构
| 族 | 标题 | 合并条目 |
|---|---|---|
| **DF-05** | `SourceSnapshot` 变更检测闭环缺失（周期内容复核未实现/单模块删源/资源盲区） | 红测#5–6 + CORE-05/06(升) |
| **DF-06** | RUNNING 取消链路不闭合（僵尸模块任务/`JobBudget` 许可泄漏/孤儿进程树/路径键失配/终态洗白） | CONC-01/02/04/05/10/14/16/20 |
| **DF-07** | `TaskRunner` 看门狗死锁、取消脱管、exec 合并失效、跨平台 `:` 硬编码（3 处） | CONC-03 + SEC-05 + CONC-09 + CORE-03/04/12 + TEST-07 |
| **DF-08** | HTTP/CLI 命令安全边界（任意路径写/argfile 注入/`mvn` 白名单绕过/越界删树） | SEC-02/03/06 |
| **DF-09** | 并发预算与全局状态矛盾（跨 job `System.setProperty` 污染/预算地板超配/共享池） | AR-05/06 + CONC-06 |
| **DF-10** | `TestCommand` 上帝类 + Surefire XML 解析 Bug（破坏 `--rerun-failed`）+ 6 处配置重复读盘 + 路径分叉 | ARCH-03/04/11(升) + AR-04/07/12/14 |
| **DF-11** | `IncrementalCompileExecutor` O(全仓) IO 退化 + pom 嗅探 + build-helper 孤儿误删 + 诊断覆盖 + 回退后索引陈旧 | AR-08/09 + ARCH-08 + CORE-02/10 |
| **DF-12** | 包级循环依赖（`ProgressRegistry`/`ProcessTracker` 错层 + `ServiceCore` 双向耦合，3 个包环） | ARCH-02 |
| **DF-13** | 假保护测试（6 处 P1）与核心组件测试真空（`JUnitWorkerPool`/`ResourceSync`/E2E 闭环等） | TEST-02..16 |

### P2（5 个）
| 族 | 标题 |
|---|---|
| **DF-14** | 长驻 HTTP 服务稳定性（`wait=true` 饿死读端点/无界缓冲/LRU 卡死/`projectDir=` 双端缺口/墙钟回拨） |
| **DF-15** | `JUnitWorkerPool` 线程安全、单类连坐中止整模块、协议无配对 |
| **DF-16** | Maven 事实采集与 ABI 完备性（泛型 signature/sealed 漏采、compilerArguments map 绕过、surefire per-execution、资源 filtering） |
| **DF-17** | 错误处理契约统一（usage 异常双轨/`sha256` 名实不符/args 强转）+ 打包卫生（dependency-reduced-pom） |
| **DF-18** | 文档与 `/v1/help` 契约同步（`bin/README.md` 4 处漂移、design README 过时、`ib-run` 描述） |

## 关键根因判断（对抗审查核心结论）

1. **文档所谓"缓存失效盲区"实为可彻底关闭的数据模型缺陷**（DF-01/02/05），不是增量分析的根本困难——指纹键补选择集/上游 contentHash+资源/缺索引 fail-safe 后全部闭环。
2. **取消语义的传播面是最大系统性薄弱点**（DF-06/07/09）：cancel 只覆盖"已登记进程 + lane 线程"，共享 `moduleTestPool`、`JobBudget` 中断窗口、中断路径进程树全部脱管。
3. **两次"已修复缺陷模式"复发**（静态 override→系统属性、run=0→正则补丁叠补丁），提示需要全局状态与文本协议的 invariant 门禁而非逐案补丁。
4. 测试有效率 87.5%，但 `JUnitWorkerPool`(688L)、`ResourceSync`(192L)、`javac`(0% 实际执行)、`bin/` 脚本与端到端闭环是结构性真空带。

## 总评

nop-ib 设计文档层（05/06/07/08/12）质量显著高于实现层：回退矩阵、零假绿门、显式性契约定义良好；缺陷集中在（a）指纹数据模型坍缩了编译/测试两种判据；（b）并发治理三套机制各自为政且取消不传播；（c）`TestCommand`/`IncrementalCompileExecutor` 两个上帝类持续放大回归面。**无 P0 需要停服处理，但 DF-01/02/03 的假绿通道必须在下一次 `check`/`test` 日常使用前关闭。**

## 优先修复建议

- **Wave A（P0 假绿清零，8 红测试全绿）**: DF-01、DF-02、DF-03、DF-04、DF-05
- **Wave B（P1 安全/取消/并发）**: DF-06、DF-07、DF-08、DF-09
- **Wave C（P1 架构重构）**: DF-12 → DF-10 → DF-11
- **Wave D（P1 测试治理 + P2 收口）**: DF-13、DF-14、DF-15、DF-16、DF-17、DF-18

## 本次审核盲区自评

- 全部为静态审计 + 既有测试基线，未做压力/长时运行动态复现（AR-01/05/06 竞态为代码面可构造时序）
- `ModelRefresher` 分块 dependency:list 与 `EffectivePomParser` Maven 4 flavor pin 的深层兼容面未逐行审计
- 性能判断（AR-03/08）为结构推断，未做基准测量
- Windows 平台路径分隔符处理的 coverage 未全量验证（仅 3 处硬编码实证）
