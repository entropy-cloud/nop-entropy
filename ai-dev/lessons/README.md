# Lessons Learned

经验教训索引。每条教训一个独立文件，顺序编号。

**写作规范**：结构（详述/简洁两种体例）、价值判据、反模式见 `00-lesson-note-writing-guide.md`。

**编号规则**：`NN-简短标识.md`，NN 从 01 递增。

**新增教训时**：
1. 查看当前最大编号，+1
2. 按 `00-lesson-note-writing-guide.md`（详述/简洁两体例）创建文件
3. 在本文件索引表中追加一行

## 索引

| # | 文件 | 标题 | 日期 |
|---|------|------|------|
| 01 | [01-batch-memory-accumulation.md](01-batch-memory-accumulation.md) | 分批处理≠流式处理：累积后再持久化仍会 OOM | 2026-05-10 |
| 02 | [02-metrics-design-convention.md](02-metrics-design-convention.md) | 禁止直接注入 MeterRegistry：Nop Metrics 三件套规范 | 2026-05-11 |
| 03 | [03-plan-guide-is-mandatory.md](03-plan-guide-is-mandatory.md) | Plan Guide 是强制程序，不是参考文档 | 2026-05-20 |
| 04 | [04-git-checkout-directory-destroys-unrelated-changes.md](04-git-checkout-directory-destroys-unrelated-changes.md) | git checkout 回退整个目录会丢失无关修改 | 2026-07-15 |
| 05 | [05-overclaimed-closure-fix-status-drift.md](05-overclaimed-closure-fix-status-drift.md) | Overclaimed Closure：fix-status 与 live repo 漂移 | 2026-07-31 |
| 06 | [06-credential-field-multi-layer-convergence.md](06-credential-field-multi-layer-convergence.md) | 凭证字段跨层暴露：收敛必须从 ORM 源模型开始 | 2026-07-31 |
| 07 | [07-zero-test-modules-invisible-in-ci.md](07-zero-test-modules-invisible-in-ci.md) | Zero-test 模块在 CI 中不可见：构建通过 ≠ 质量可接受 | 2026-07-31 |
| 08 | [08-tool-executor-security-boundary.md](08-tool-executor-security-boundary.md) | Tool Executor 层是安全缺陷集中区：SSRF/路径逃逸同源 P1 | 2026-07-31 |
| 09 | [09-ddl-unique-key-silent-absence.md](09-ddl-unique-key-silent-absence.md) | DDL 零 UK 发射：uniqueKey.constraint 属性门导致唯一约束静默缺失 | 2026-08-05 |
| 10 | [10-log-is-not-a-fix.md](10-log-is-not-a-fix.md) | 补日志 ≠ 修根因：静默吞异常处只加 LOG.warn 掩盖真实缺陷 | 2026-08-05 |
| 11 | [11-audit-count-calibration.md](11-audit-count-calibration.md) | 审计计数口径勘误：grep 统计把容器标签计入元素，69 ≠ 36 | 2026-08-05 |
| 12 | [12-xwf-listener-end-reason.md](12-xwf-listener-end-reason.md) | xwf listener 结束判定缺失：*end 不区分驳回/通过，驳回即通过 | 2026-08-05 |
| 13 | [13-hollow-assertion-test.md](13-hollow-assertion-test.md) | 空洞断言测试：只测"不抛异常"的回归测试无法捕获回归 | 2026-08-05 |
| 14 | [14-conditional-activation-bypass.md](14-conditional-activation-bypass.md) | 条件激活的旁路面："开关默认 false" 必须三方实证，不能想当然 | 2026-08-05 |
| 15 | [15-optional-dependency-compile-time-type-ref-crashes-startup.md](15-optional-dependency-compile-time-type-ref-crashes-startup.md) | optional 依赖 + 编译期类型引用 = 启动崩溃；SPI 多实现应经 ioc:collect-beans 自动发现 | 2026-08-13 |
| 16 | [16-xlang-dsl-call-sites-invisible-to-java-grep.md](16-xlang-dsl-call-sites-invisible-to-java-grep.md) | XLang DSL 调用点对 Java 向 grep 不可见：删"死代码"必须全资源搜方法名+跑下游模块 | 2026-08-28 |
| 17 | [17-full-regression-three-artifacts.md](17-full-regression-three-artifacts.md) | 全量回归三重假象：陈旧 ~/.m2 工件、fail-fast 截断与被硬配置压制的 ignore 开关 | 2026-10-10 |
| 18 | [18-governance-text-replace-silent-noop.md](18-governance-text-replace-silent-noop.md) | 治理文本的静默替换失配：python replace 无断言等于没做 | 2026-10-10 |
| 19 | [19-doc-ssot-and-evidence-first.md](19-doc-ssot-and-evidence-first.md) | 大任务先建证据底账，文档只写链接不写副本 | 2026-10-18 |
| 20 | [20-cra-campaign-process-discipline.md](20-cra-campaign-process-discipline.md) | CRA campaign 过程纪律——门禁复跑、独立审计边界与构建归因 | 2026-11-12 |
| 21 | [21-diagnostic-flags-not-passthrough.md](21-diagnostic-flags-not-passthrough.md) | 诊断开关三层不穿透：常驻服务/子 JVM/test-jar 各一道墙，用仓内可见的显式开关 | 2026-11-29 |
| 22 | [22-e3-cleanup-regression.md](22-e3-cleanup-regression.md) | E3 修复引入回归："两分支相同"的 dead conditional 可能是不动点循环的推进保证 | 2026-11-29 |
| 23 | [23-fix-of-fix-verification-standard.md](23-fix-of-fix-verification-standard.md) | fix-of-fix 验证标准：修复单测全绿 ≠ 缺陷族边缘闭合 | 2026-12-02 |
| 24 | [24-module-ioc-loading-constraints.md](24-module-ioc-loading-constraints.md) | 新模块 IoC 装载三硬约束：`_module` 标记、`app-*.beans.xml` 命名、collect-beans 前缀——缺一静默失效 | 2026-12-19 |
| 25 | [25-lock-root-follows-output-parent.md](25-lock-root-follows-output-parent.md) | 锁根跟随输出父目录：apply 类 API 的输出必须放调用私有目录，绝不落共享根 | 2026-12-25 |
| 26 | [26-shared-worktree-stash-discipline.md](26-shared-worktree-stash-discipline.md) | 共享 worktree 内禁止 pathspec push + 裸 pop 的分步 stash 配对；push 后校验栈顶条目、pop 按引用取、冲突出现在非自己工作面 = 误弹信号回退而非解冲突 | 2026-12-29 |
