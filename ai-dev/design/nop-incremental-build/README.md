# nop-incremental-build — 增量编译与测试反馈服务

> 状态：草案。**实测结论**：ROI **高**——适用面 **63.4%** 的真实编辑，单次省下的是构建骨架成本（实测 2.2s 空闲 / 4.7s 四路并发 / 7.8s 八路并发，均为顶配机器下限）。**推荐立项**；已预设收缩退路（只做测试选择）。是否立项属人工决策（见 Vision G1）

## 定位

面向 AI 编辑流程的变更反馈服务：判定受影响测试、委托既有构建工具执行、把结果结构化回传给调用方。

**核心立场**：速度是目的，可信是前提。本轮实测得出三条结论，直接决定了本设计的形态：

1. **瓶颈是构建骨架，不是编译**。骨架成本（本机空闲 2.2s）与模块大小几乎无关——3 文件模块与 59 文件模块耗时落在同一区间，javac 的边际成本接近于零。
2. **骨架成本随负载近似线性放大**（四路并发 4.7s、八路并发 7.8s），而 javac 边际成本不变。因此收益随机器变慢、负载升高而**放大**。
3. **跨模块阻断必须带签名谓词**。只改方法体是二进制兼容的，实测 64.3% 的编辑不触及签名；带上谓词后适用面从 3.8% 升到 **63.4%**（提升 16.8 倍），编译最耗时的模块全部进入快路径。

**成本必须按机器与负载参数化**：本仓数字来自 M4 Max / 16 核 / 128 GB，是乐观下限。目标机器的基线测量是部署前置步骤（Phase 0）。

## 阅读顺序

| 顺序 | 文档 | 层级 | 回答什么 |
|------|------|------|---------|
| 1 | [00-vision.md](00-vision.md) | Vision | 做什么 / 不做什么 / 凭什么判断成功（含量化 oracle）/ 哪些决策必须由人做出 / **实测基线与 ROI 漏斗** |
| 2 | [01-architecture-baseline.md](01-architecture-baseline.md) | Architecture Baseline | 分层 / 核心对象 / 模块归属与依赖方向 / 模块能力分级 / 变更路由 / 编译作用域算法 / **六条正确性不变量** / 反馈契约 / 回退矩阵 |
| 3 | [02-test-execution.md](02-test-execution.md) | Baseline 展开 | 每模块 fork 隔离 / cwd 硬约束 / classpath 定序与禁止跨模块合并 / 快照录制硬禁用 / 测试发现机制 / 三层超时 / 反馈契约 |
| 4 | [03-alternatives-and-roi.md](03-alternatives-and-roi.md) | 决策依据 | 成本构成与负载敏感性实测 / 适用面与签名变更率 / 实现成本与收缩退路 / **替代方案逐项量化评估** / 可证伪的重启与收缩条件 |
| 5 | [04-gradle-incremental-compilation-analysis.md](04-gradle-incremental-compilation-analysis.md) | 外部框架知识参考层（不承载决策） | Gradle 增量编译的分层实现：任务级 up-to-date / 输入归一化与 ABI hash / 构建缓存 / Java 选择性重编译（ASM 依赖分析、受影响闭包、事务化输出、分析数据持久化）/ VFS+文件监听+daemon；含正确性回退清单与 12 条可迁移要点（仅事实，不作裁定） |
| 6 | [05-nop-ib-engine-design.md](05-nop-ib-engine-design.md) | Architecture Baseline（nop-ib 落地细化） | 引擎形态（一次性 CLI + `serve`，非 Maven 扩展）/ 构建事实只由 Maven 导出（`model.json`）/ 两级依赖分析（reactor 图粗筛 + 字节码类图细选）/ 编译与测试的传播判据差异 / `nop-javac` + `nop-bytecode` 复用 / classpath 目录物化与 `.mvn/build.lock` / 状态与对拍 / 命令面与 JSON 契约 / 正确性门与待裁决策（IB-G1..G6）；实施分期见 `ai-dev/backlog/nop-ib-roadmap.md` |
| 7 | [06-junit-worker-reuse-and-generalization-design.md](06-junit-worker-reuse-and-generalization-design.md) | Architecture Baseline（nop-ib JUnit worker 复用与执行模型通用化（复用层设计，含 TestEnvironmentResetter SPI）） | 引擎形态（一次性 CLI + `serve`，非 Maven 扩展）/ 构建事实只由 Maven 导出（`model.json`）/ 两级依赖分析（reactor 图粗筛 + 字节码类图细选）/ 编译与测试的传播判据差异 / `nop-javac` + `nop-bytecode` 复用 / classpath 目录物化与 `.mvn/build.lock` / 状态与对拍 / 命令面与 JSON 契约 / 正确性门与待裁决策（IB-G1..G6）；实施分期见 `ai-dev/backlog/nop-ib-roadmap.md` |
| 8 | [07-service-mode-design.md](07-service-mode-design.md) | Architecture Baseline（nop-ib 服务化模式） | 无状态常驻构建服务：多项目 HTTP 接入（loopback）/ 同项目串行排队 / 跨项目全局 worker 预算（cores/2）/ 异步 job 模型；不改变 05 的正确性门与锁纪律 |
| 9 | [08-codegen-task-hooks-design.md](08-codegen-task-hooks-design.md) | Architecture Baseline（声明式代码生成任务钩子） | 项目自声明 `nop-ib.tasks.json`（根/模块分层可选）/ classpathScope 对齐 exec-maven-plugin / java+xscript 执行体（ib 不内嵌 XLang）/ before/after-compile 触发与输入输出指纹增量 / 临时文件落 target/ |
| 10 | [09-async-job-api-design.md](09-async-job-api-design.md) | Architecture Baseline（异步 Job API） | 幂等 submit（clientRequestId）/ 长轮询与排队可见性字段 / 任务日志 / 运行中取消 / 进度上报；排队语义字段以 10 为准 |
| 11 | [10-multi-agent-coordination-design.md](10-multi-agent-coordination-design.md) | Architecture Baseline（多 agent 协调与缓存利用） | 单项目串行 lane + 跨项目预算并行的裁定 / 排队者可见性契约（queueAheadIds/runningJobId/queueWaitMs；排队态绝不携带 progress·logTail）/ agent 行为规范（etiquette）/ 缓存三级成本阶梯与「pom 变更先 refresh」规范 / 拒绝的替代方案 |
| 12 | [11-dev-launcher-design.md](11-dev-launcher-design.md) | Architecture Baseline（`ib dev` 免打包应用启动） | Spring 直接 classpath（模块 classes 输出目录 + 依赖，零应用 jar）/ Quarkus 仅保留既有 augmentation 产物 / 干净 cwd 规则 / Windows argfile 解决命令行长度 / 结构变更回落 augmentation / 薄脚本 PID 生命周期与拒绝的替代方案 |

**只想看结论**：ROI 高 + 适用面 63.4% + 代价约 5,000 行与 6 条不变量 + 预设收缩退路 → 直接读 [03 §一 与 §八](03-alternatives-and-roi.md)。

**按需深入**：只想了解正确性底线 → [01 §十四](01-architecture-baseline.md#十四tier-2-前置条件不作为开工范围)（Tier 2 的六条不变量）；只想落委托执行 → 02；扩展方向（新增语言、新增模块时的回退扩展点）→ [01 §六](01-architecture-baseline.md#六模块能力分级替代一刀切回退) 与 [01 §十五](01-architecture-baseline.md#十五拒绝了什么)。

## 本目录的声明

本目录按 **AGE（Attractor-Guided Engineering）owner-doc 模式**组织。

成本基线在 [Vision §二](00-vision.md#二成本基线实测)，**测量条件（机器规格与负载）必须与数字一起读**——本仓数字来自顶配机器且非空闲，是乐观下限。项目特征基线在 [Vision §三](00-vision.md#三适用面实测)。**实现前若与实测不符，以实测为准并修订本设计。**

## 与现有子系统的关系

完整表述见 [01 §十六](01-architecture-baseline.md#十六与已有设计的关系)。要点：

- **复用** `nop-code` 的**零 DB 层**（`nop-code-core` + `nop-code-lang-java`，7 依赖、零 ORM）；**不引入**其服务层（26 依赖 + IoC + DB）
- **互补** `nop-lint`：它已有常驻 LSP 与快速档（单文件数十毫秒），本服务补上它唯一缺的**类型检查 + 增量编译**
- **参考实现** `nop-bytecode`：其测试夹具是"文件式编译 + release + 输出目录"的现成参考（G10 的 (c) 路径）；漏测率 oracle 用它算可达性闭包
- **不被依赖**：任何发布型模块不得反向依赖本服务

## 开工前置

本设计**尚不具备开工条件**。需先关闭：

1. **目标机器成本基线测量**（Phase 0，见 [Vision §2.3](00-vision.md#23-成本模型的正确表述裁定)）——本仓数字是顶配机器下限，必须在真实部署机器重测。这是收益预期的前置条件
2. 裁定 [Vision §八](00-vision.md#八必须由人决策的决策点) 的 12 个决策点，其中 **G1 是否立项** 与 **G10 编译能力来源** 是前置阻塞项
3. 按 `AGENTS.md` 的 plan-first 流程落 `ai-dev/plans/` 计划——本设计触及 `nop-code` 内部复用与构建产物写入，超出 `implement` autonomy
4. 建立 roadmap（按 `AGENTS.md`，roadmap 归 `ai-dev/backlog/`）——本仓每个在建子系统都有 roadmap，本设计目前是唯一有 design 无 roadmap 的
5. 若采纳模块归属，需同步 `docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/INDEX.md`、`docs-for-ai/04-reference/source-anchors.md`
6. 把 [03 §二](03-alternatives-and-roi.md#二成本侧可省下的是什么实测) 的成本构成与负载敏感性写入构建/测试 owner 文档，作为共享基线
