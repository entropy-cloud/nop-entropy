# nop-entropy 全模块实现代码检查 Roadmap（check2 系列）

> **定位**: 对仓库内所有模块的实现代码做第二轮系统性全量检查（check2 系列）。只检查、记录问题，**不修改任何产品代码**。
> **启动日期**: 2026-08-23
> **基线**: worktree `nop-entropy-fix-ai-check` @ branch `fix-ai-check`（commit `47cf66b865`，与 master 同步）
> **执行方式**: 每个检查单元派发一个独立子代理，输出报告到本目录（`ai-dev/archived/audits/2026-09/check2{unit}.md`），roadmap 实时勾选进度。
> **方法论基础**: `ai-dev/skills/deep-audit-prompts.md` 的轻量化全量版（单轮多维度扫描 + 逐条验证，不做多轮深挖/独立复核）；与 check 系列同构，独立于其结论。
> **与第一轮（`../check/`）的关系**: check2 是**独立复审**，不是增量 diff 审计。子代理禁止读取 check 系列报告（含其 P0 修复标注），必须以 fresh eyes 审 live code。两个用途：
> 1. 复验修复后的代码基线（第一轮 36 条 P0 已在 fix-ai-check 分支处置，修复本身可能引入新问题）
> 2. 提升第一轮覆盖薄弱单元的检查深度（复检建议见 Phase 7）

## 硬性约束

1. **不修改任何产品代码**。子代理只允许写自己的报告文件（`ai-dev/archived/audits/2026-09/check2{unit}.md`）。
2. 检查以 **live code** 为准，禁止读取 `ai-dev/audits/`、`ai-dev/plans/`、`ai-dev/bugs/`、`ai-dev/lessons/` 下的历史记录来"继承"结论（含第一轮 check 系列报告）。
3. 每条发现必须包含：文件路径 + 行号 + 证据代码片段（3-10 行）+ 严重程度 + 现状 + 风险 + 建议 + 误报排除说明。禁止无证据的推测性条目。
4. 报告必须声明**覆盖范围**（哪些文件深读、哪些仅模式扫描），供复检安排。
5. 修复痕迹（注释/测试中的 fix 标注）不构成"此处已正确"的证据——一切以当前代码逻辑为准。

## 检查维度（每个单元统一执行）

| # | 维度 | 关注点 |
|---|------|--------|
| D1 | 正确性 | NPE 风险、边界条件、逻辑错误、错误的空/默认值处理、复制粘贴错误 |
| D2 | 资源管理 | 流/连接/通道泄漏、close 顺序、try-with-resources 缺失、finally 缺失 |
| D3 | 并发与线程安全 | 共享可变状态、非线程安全类误用（SimpleDateFormat 等）、锁粒度/死锁、volatile 缺失、并发集合误用 |
| D4 | 错误处理 | 异常吞噬（catch 后不处理不抛）、bare RuntimeException、错误码两档策略违背、异常信息丢失（只留 message 丢 cause） |
| D5 | 安全 | 注入（SQL/命令/路径）、路径遍历、敏感信息日志泄漏、不安全的反序列化、随机数误用 |
| D6 | 性能隐患 | 循环内重计算/IO、O(n²) 拼接、不必要的全量复制、热路径上重复编译/反射 |
| D7 | 平台规范 | Nop IoC `@Inject` private 字段、Spring `@Value`（应为 `@InjectValue`）、手改 `_` 前缀生成文件迹象、bean 未在 beans.xml 注册却预期注入 |
| D8 | API/契约一致性 | 公开接口与实现不匹配、返回值与声明不符、跨模块类型契约漂移 |

说明：测试代码本身的有效性不在本系列范围，仅当 main 代码问题波及测试时顺带记录。

## 严重程度定义

- **P0**: 明确 bug，会造成数据错误、安全漏洞、崩溃或资源耗尽，且触发路径现实存在
- **P1**: 特定条件（并发、异常路径、边界输入、特定配置）下触发的正确性/资源/并发问题
- **P2**: 错误处理不当、规范违背、契约漂移、可维护性风险（当前无直接运行时危害）
- **P3**: 轻微问题、风格问题、低价值改进建议

## 检查单元与进度

状态: `pending` / `in-progress` / `done`。文件数为 `src/main/java` 下 `.java` 数（2026-08-23 统计，不含 target/test）。

### Phase 1 — 框架主干（其余一切模块的地基，优先级最高）

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| nop-commons | `nop-kernel/nop-commons` | 403 | [nop-commons.md](nop-commons.md) | done |
| nop-core | `nop-kernel/nop-core` | 757 | [nop-core.md](nop-core.md) | done |
| nop-xlang | `nop-kernel/nop-xlang` | 885 | [nop-xlang.md](nop-xlang.md) | done |
| xlang-java-truffle | `nop-kernel/nop-xlang-java` + `nop-xlang-truffle` + `nop-xlang-java-e2e` | 187 | [xlang-java-truffle.md](xlang-java-truffle.md) | done |
| nop-api-core | `nop-kernel/nop-api-core` | 322 | [nop-api-core.md](nop-api-core.md) | done |
| kernel-small | `nop-kernel` 下 codegen/javac/dataset/antlr4/markdown/record-mapping/kernel-cli（`nop-xdefs` 无 Java 源不单列） | 196 | [kernel-small.md](kernel-small.md) | done |
| nop-core-framework | `nop-core-framework`（boot/config/ioc/log/plugin/security） | 230 | [nop-core-framework.md](nop-core-framework.md) | done |
| nop-orm | `nop-persistence/nop-orm` | 152 | [nop-orm.md](nop-orm.md) | done |
| nop-orm-eql | `nop-persistence/nop-orm-eql` | 221 | [nop-orm-eql.md](nop-orm-eql.md) | done |
| orm-periph | `nop-persistence` 下 orm-model/orm-drivers/orm-pdm/orm-rpc/orm-data/orm-geo | 120 | [orm-periph.md](orm-periph.md) | done |
| nop-dao | `nop-persistence/nop-dao` | 116 | [nop-dao.md](nop-dao.md) | done |
| db-migration | `nop-persistence/nop-db-migration` + `nop-dbtool` | 109 | [db-migration.md](db-migration.md) | done |
| nosql-cdc | `nop-persistence/nop-nosql` + `nop-cdc` | 38 | [nosql-cdc.md](nosql-cdc.md) | done |
| nop-biz | `nop-service-framework/nop-biz` | 101 | [nop-biz.md](nop-biz.md) | done |
| nop-graphql | `nop-service-framework/nop-graphql` | 239 | [nop-graphql.md](nop-graphql.md) | done |
| gateway-bizauth | `nop-service-framework` 下 nop-gateway + biz-auth-api/core + biz-file-core | 161 | [gateway-bizauth.md](gateway-bizauth.md) | done |

### Phase 2 — 业务骨架模块

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| nop-auth | `nop-auth`（api/dao/service/sso/oauth） | 287 | [nop-auth.md](nop-auth.md) | done |
| nop-sys | `nop-sys` | 165 | [nop-sys.md](nop-sys.md) | done |
| nop-job | `nop-job` | 169 | [nop-job.md](nop-job.md) | done |
| nop-task | `nop-task`（core 为主） | 220 | [nop-task.md](nop-task.md) | done |
| nop-wf | `nop-wf`（core/api 为主） | 257 | [nop-wf.md](nop-wf.md) | done |

### Phase 3 — 可复用业务模块

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| nop-report | `nop-report` | 153 | [nop-report.md](nop-report.md) | done |
| nop-rule | `nop-rule` | 88 | [nop-rule.md](nop-rule.md) | done |
| nop-batch | `nop-batch`（core/dsl 为主） | 250 | [nop-batch.md](nop-batch.md) | done |
| nop-dyn | `nop-dyn` | 122 | [nop-dyn.md](nop-dyn.md) | done |
| file-retry-tcc | `nop-file` + `nop-retry` + `nop-tcc` | 105 | [file-retry-tcc.md](file-retry-tcc.md) | in-progress |
| nop-metadata | `nop-metadata`（service/dao 为主，第一轮覆盖薄弱，本轮要求 core 包全量深读） | 282 | [nop-metadata.md](nop-metadata.md) | done |
| nop-excel | `nop-format/nop-excel` | 332 | [nop-excel.md](nop-excel.md) | in-progress |
| format-record | `nop-format` 下 nop-record + nop-record-netty + nop-tablesaw | 154 | [format-record.md](format-record.md) | in-progress |
| format-pdf-svg | `nop-format` 下 nop-pdf + nop-svg + nop-chart-export | 148 | [format-pdf-svg.md](format-pdf-svg.md) | pending |
| format-office | `nop-format` 下 nop-ooxml + nop-office-model + nop-office-doc-model | 182 | [format-office.md](format-office.md) | pending |
| format-misc | `nop-format` 下 nop-converter + nop-mermaid + nop-markdown-ext + nop-chart-echarts | 101 | [format-misc.md](format-misc.md) | pending |

### Phase 4 — 大型子系统

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| nop-ai-agent | `nop-ai/nop-ai-agent`（第一轮覆盖薄弱，本轮要求 core 包全量深读） | 536 | [nop-ai-agent.md](nop-ai-agent.md) | pending |
| ai-core-api | `nop-ai/nop-ai-core` + `nop-ai/nop-ai-api` | 270 | [ai-core-api.md](ai-core-api.md) | pending |
| ai-toolkit-skills | `nop-ai` 下 nop-ai-toolkit + nop-ai-skills + nop-ai-tools | 126 | [ai-toolkit-skills.md](ai-toolkit-skills.md) | pending |
| ai-rest | `nop-ai` 其余子模块（gateway/service/dao/coder/shell/maven/mcp-server/spring-mcp/rag/app/web 等） | 200 | [ai-rest.md](ai-rest.md) | pending |
| stream-core | `nop-stream/nop-stream-core`（含 Flink 兼容层） | 364 | [stream-core.md](stream-core.md) | pending |
| stream-runtime | `nop-stream/nop-stream-runtime` + `nop-stream-rocksdb` | 82 | [stream-runtime.md](stream-runtime.md) | pending |
| stream-cep | `nop-stream/nop-stream-cep` | 77 | [stream-cep.md](stream-cep.md) | pending |
| stream-flow-conn | `nop-stream` 下 flow + connector 系（含 debezium/jdbc/batch）+ fraud-example | ~138 | [stream-flow-conn.md](stream-flow-conn.md) | pending |
| nop-code | `nop-code`（core/service/api/lang 为主） | 201 | [nop-code.md](nop-code.md) | pending |
| nop-graph | `nop-graph` | 27 | [nop-graph.md](nop-graph.md) | pending |
| nop-datav | `nop-datav`（service/dao，第一轮覆盖薄弱，本轮要求全量深读） | 149 | [nop-datav.md](nop-datav.md) | pending |
| nop-search | `nop-search`（第一轮覆盖薄弱，本轮要求全量深读） | 17 | [nop-search.md](nop-search.md) | pending |

### Phase 5 — 集成与运行时外围

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| net-http-rpc | `nop-network` 下 http + rpc | 146 | [net-http-rpc.md](net-http-rpc.md) | pending |
| net-misc | `nop-network` 下 netty + codec + socket + vertx | 62 | [net-misc.md](net-misc.md) | pending |
| nop-integration | `nop-integration` | 61 | [nop-integration.md](nop-integration.md) | pending |
| msg-cluster-cred | `nop-message` + `nop-cluster` + `nop-credential` | 150 | [msg-cluster-cred.md](msg-cluster-cred.md) | pending |
| runner-cli | `nop-runner` | 37 | [runner-cli.md](runner-cli.md) | pending |
| spring-quarkus | `nop-spring` + `nop-quarkus` | 50 | [spring-quarkus.md](spring-quarkus.md) | pending |

### Phase 6 — 工具、测试基建与示例

| 单元 | 路径 | 文件数 | 报告 | 状态 |
|------|------|--------|------|------|
| nop-autotest | `nop-autotest` | 41 | [nop-autotest.md](nop-autotest.md) | pending |
| nop-utils | `nop-utils` | 119 | [nop-utils.md](nop-utils.md) | pending |
| dev-tools | `nop-dev-tools`（idea-plugin 为主） | 155 | [dev-tools.md](dev-tools.md) | pending |
| frontend-benchmark | `nop-frontend-support` + `nop-benchmark` | 174 | [frontend-benchmark.md](frontend-benchmark.md) | pending |
| demo-migration | `nop-demo` + `nop-migration`（第一轮覆盖薄弱，本轮要求 demo 全量深读） | 105 | [demo-migration.md](demo-migration.md) | pending |

### Phase 7 — 汇总、复检与修复回归

| 单元 | 内容 | 产出 | 状态 |
|------|------|------|------|
| SUMMARY | 汇总全部单元的 P0/P1 发现，按模块与主题聚类，与第一轮做发现数对照（不合并结论） | [SUMMARY.md](SUMMARY.md) | pending |
| fix-regression | 对 fix-ai-check 分支历次修复 commit 做回归性 diff 复审（唯一允许读 git 历史的单元），检查修复是否引入新缺陷、修复测试是否真的能红 | [fix-regression.md](fix-regression.md) | pending |
| 复检批次 | 对 P0 密集、覆盖率声明不足（<60% 深读）或发现异常少的单元二次检查 | 各单元报告追加章节 | pending |

## 执行规则

1. **顺序**: 严格按 Phase 1 → 6 推进；同 Phase 内按表序。框架主干的问题会放大到所有下游模块，先查地基再查上层。
2. **并行**: 每批同时派发 3-4 个子代理，每个子代理只负责一个单元、只写自己的报告文件。
3. **进度维护**: 单元派发时把状态改为 `in-progress`，报告落盘后改 `done`。禁止事后批量补状态。
4. **报告模板**: 统一使用下述结构（子代理 prompt 中内嵌）：

```markdown
# {unit} 实现代码检查报告（check2）

- 检查日期: YYYY-MM-DD
- 模块路径: ...
- 文件数: ...（src/main/java）
- 覆盖范围声明: 深读 X 个文件（列举关键类），模式扫描覆盖 Y%；未覆盖区域: ...

## 发现统计

| 严重程度 | 数量 |
|---------|------|
| P0 | n |
| P1 | n |
| P2 | n |
| P3 | n |

## 发现列表

### [{severity}] {title}

- **文件**: `path/File.java:{line}`
- **维度**: D1~D8
- **证据**:
```java
// 3-10 行代码片段
```
- **现状**: ...
- **风险**: ...
- **建议**: ...
- **误报排除**: 为何确认这不是误报（读过了哪些上下文）
```

5. **子代理纪律**（写入每个子代理 prompt）:
   - 不修改任何文件，只写自己的报告文件
   - 不读 `ai-dev/` 下任何历史记录（audits/plans/bugs/lessons/skills），结论只来自 live code
   - 每条发现先读上下文验证再写入；grep 命中不等于发现
   - 大模块（>400 文件）允许按风险优先级取舍，但必须在覆盖范围声明中如实说明
   - 报告落盘后只返回简短摘要（统计数字 + P0 标题清单），不返回报告全文
6. **发现修复衔接**: 本系列只记录不修复。P0/P1 修复需另建 plan（`ai-dev/plans/`），引用对应 check2 报告作为 baseline。
7. **提交节奏**: roadmap 创建即提交；每完成一个 Phase（或批次）提交一次，避免丢失进度。

## 与既有审计体系的关系

- `ai-dev/archived/audits/2026-08/check`（第一轮，2026-08-19~21）与本系列相互独立：check2 不读取、不引用其发现；历史未修复的 P1/P2/P3 应在 check2 中再次独立出现，两轮交集可提高置信度。
- `ai-dev/audits/` 下 nop-stream / nop-code / nop-job / nop-metadata / nop-ai-agent 等模块的多轮 deep-audit 记录同样不在子代理阅读范围。
- check2 的单轮扫描不替代 deep-audit 的多轮深挖 + 独立复核。

## 进度日志

- 2026-08-23: roadmap 创建，单元划分沿用第一轮 54 单元并细化（nop-xlang 拆出 xlang-java-truffle、ai-rest 覆盖面显式化为全部剩余 nop-ai 子模块、第一轮覆盖薄弱单元加注深读要求），共 56 个检查单元。启动 Phase 1。
- 2026-08-23: Phase 1 批次 1A 完成（4 单元，合计 80 条: P0=2 / P1=11 / P2=25 / P3=41）。P0:
  - nop-commons: `StringHelper.parseQuery` 重复参数名多值收集失效（put(key,value) 应为 put(key,list)）
  - nop-xlang: AND/OR 全局宏 `subList(1, size-1)` 差一 → AND(a,b) 恒为 false，全局注册影响所有 XLang 表达式
- 2026-08-23: Phase 1 批次 1B 完成（4 单元，合计 66 条: P0=0 / P1=10 / P2=27 / P3=29）。P1 要点: nop-core-framework 的 ConfigExpressionProcessor 共享累积 configVars（多占位符表达式解析错误值）、ConfigStarter.getProfiles 变量名/值误用（nop.profile 被忽略）、ioc:proxy+bean-method 必抛 ClassCastException、BeanParentResolver 循环检测死代码；nop-orm 游标分页忽略 orderBy 排序字段、复合主键 getIdText 生成非法 SQL; kernel-small DataParameterBinders.FLOAT 声明 DOUBLE 实取 Float；truffle 帧未初始化读取语义漂移、翻译失败事件并发误配。
- 2026-08-23: Phase 1 批次 1C 完成（4 单元，合计 58 条: P0=3 / P1=8 / P2=21 / P3=26）。P0:
  - nop-orm-eql: 集合属性表源转换在外层查询生成多余 join（行数放大/非法 SQL），`_some`/`_all` 同样受影响（jshell 实测复现）
  - db-migration: xdef 声明的 17 种变更中 9 种解析即 ClassCastException（执行器不可达）; insert/update/delete 的 `<column>` 解析为 DynamicObject（XML 路径数据变更全部不可用）——与第一轮收尾时"超出审计的新发现"记录独立吻合（该批问题当时未修）
- 2026-08-23: Phase 1 批次 1D 完成（4 单元，合计 70 条: P0=3 / P1=11 / P2=24 / P3=32），**Phase 1 全部 16 单元完成，合计 273 条（P0=8 / P1=40 / P2=97 / P3=128）**。1D P0:
  - nosql-cdc: LettuceRateLimiter.tryAcquire 在 RESP3（Redis 6+ 默认）下必抛 UnsupportedOperationException（Lua boolean × MULTI 输出不兼容，lettuce 6.6.0 字节码验证）
  - gateway-bizauth: AiAuthGatewayInterceptor 以混合大小写读 Authorization 头 → 启用即全量 401; AiRateLimitGatewayInterceptor 同根因 → 限流 key 全部塌缩为 default（Vertx/Servlet 实现均小写化 header key）
  - 启动 Phase 2（业务骨架模块）。
- 2026-08-24: nop-metadata 单元报告补档入库（报告完成于 08-23 会话、当时未提交；13 条: P0=0 / P1=2 / P2=6 / P3=5）。Phase 3 报告进度: 5/12 单元完成，file-retry-tcc/nop-excel/format-record 仍 in-progress。
- 2026-08-23: **Phase 2 全部 5 单元完成**。合计 80 条（P0=3 / P1=15 / P2=24 / P3=38）。P0:
  - nop-job: Once 语义在 planner 路径失效——once 型 schedule 首次触发后被无限重复执行
  - nop-task: suspend 步骤默认配置（recordMetrics=false）下 metrics.endStep(null) NPE → 挂起变任务失败; 任务挂起被当作成功完成持久化为 COMPLETED，挂起恢复语义端到端断裂
  - 启动 Phase 3（可复用业务模块）。
- 2026-08-25: check2 处置战役（plan346）**Phase 1 收口**——剩余 4 单元完成：nop-job（08-24 commit 35623e49cf 主体 + 08-25 补标注与 4 条残留修复，17 修+1 暂缓）、nop-task（14 修+5 暂缓）、nop-report（21 修+2 暂缓+3 不修复）、nop-rule（12 修+1 复查非问题+2 暂缓）。Phase 1 全 10 单元处置完毕：13 条 P0 终态 = 12 已修复 + 1 复查非问题（nosql-cdc RESP3 实测推翻）；各模块测试绿；报告 226/226 条目标注。
- 2026-08-26: check2 处置战役（plan346）**Phase 2 收口**——最后 2 单元完成：nop-dao（18 修，含 2 处报告建议复核修正：translator Pattern.quote 不适用〔duckdb errorCode 值本身即正则〕、callFunc 不得按 execute() 返回值分流〔H2 恒 ResultSet 形态〕；runInTransactionAsync 修复中发现 ResolvedPromise.whenComplete 失败 stage 不替换语义，handle 为唯一正确挂点）、xlang-java-truffle（8 修 + 1 文档 + 1 不修复，含 per-request 翻译失败标志/descriptor 恒 Object/SyntheticSources 按路径共享）。Phase 2 全 8 单元 141/141 条标注；各模块测试绿；nop-sys-dao 经 `-am` reactor 编译验证重命名。启动 Phase 3（业务层其余单元）。
- 2026-08-28: check2 处置战役（plan346）**Phase 3 收口——全部 26 份报告 447/447 条处置完毕**。08-26 已完成的三单元回填勾选：nop-biz（12修+1暂缓，e3c2e4145a）、nop-graphql（15 全修，8a15ebccc7）、nop-auth（9修+6暂缓，72e7cc0ae3）。08-28 五单元并行子代理处置 + 主会话验收：nop-sys（10修+2复查非问题+1暂缓）、nop-wf（13修+2暂缓）、nop-batch（11修+9复查已修复）、nop-dyn（5修+11复查已修复）、nop-metadata（13 全修，owner doc 安全契约节补 4 条）。主会话 23 模块 reactor 独立复跑验证全绿，期间暴露并修复 1 处跨模块回归：nop-sys "死代码" claimNonBroadcastEvents/processClaimedNonBroadcastEvent 实被 nop-batch-sys 的 non-broadcast-consumer.batch.xml 以 XLang 调用（Java 向 grep 漏检 DSL 调用点，审计与处置复核均漏检），恢复方法并修正该条终态为复查非问题——方法论教训记 plan346 follow-ups。全系列终态分布：已修复 387 / 复查非问题 27 / 裁定暂缓 29 / 裁定不修复 5（449 条标注 = 447 发现 + 2 超条目处置）。
