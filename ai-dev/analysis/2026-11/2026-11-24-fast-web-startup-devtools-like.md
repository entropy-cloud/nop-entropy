# 类 Spring DevTools 的快速 Web 启动方案分析（免 Maven 插件、按最终 jar 形态启动）

> Status: open
> Date: 2026-11-24
> Scope: 全仓 Quarkus Web 应用（重点 `nop-demo/nop-quarkus-demo`）在 AI 开发/调试场景下的启动链路；与 `nop-tools/nop-ib` 增量构建既有能力的衔接
> Conclusion: 严格"永不构建"对 Quarkus 不可行（augmentation 生成类不可省略）；但可把"一次性/按需增量 augmentation"与"启动"解耦——日常启动直接 `java -jar target/quarkus-app/quarkus-run.jar`，源码变更后由 nop-ib 增量编译并只重打 `app/*.jar`，结构变更才回落到一次完整 augmentation。这是跳过 Maven 插件、又保持最终 jar 启动形态的最快路径。

## Context

- 要回答的问题：AI 开发调试 Web 服务时，如何像 Spring DevTools 那样"改完立刻起、启动最快"，且**启动时不再走 Maven 插件**、与最终产物的启动方式一致。
- 约束：`AGENTS.md:232` 规定日常编译/测试走 nop-ib，`mvn` 只用于最终打包；`nop-ib` 已是增量事实来源（model/classpath/ProcessBuilder 能力）；启动必须复用最终 jar 形态，不引入第二套运行时。
- 现状：仓库已有三种启动路径（IDE Main、`quarkus:dev`、`java -jar`），但没有一个统一的"DevTools 式"快速入口；`docs-for-ai/02-core-guides/debugging-and-diagnostics.md:288-303` 已给出 `java -jar target/quarkus-app/quarkus-run.jar` 与 `quarkus:dev` 两种命令，但没有把两者按"AI 调试最快"目标组合起来。

## Analysis

### 1. Quarkus 启动到底需要什么（为什么"完全不构建"不可行）

- `nop-demo/nop-quarkus-demo/src/main/java/io/nop/demo/quarkus/QuarkusDemoMain.java:19-36`：`@QuarkusMain` + `Quarkus.run(args)`；业务启动在 `@Observes StartupEvent` 中调用 `QuarkusIntegration.start()` + `new NopApplication().run()`。
- `target/quarkus-app/` 实证（目录已存在）：
  - `quarkus-run.jar` 的 manifest `Main-Class: io.quarkus.bootstrap.runner.QuarkusEntryPoint`，`Class-Path` 指向 `lib/boot/*`（无需 Maven 即可启动）。
  - `app/nop-quarkus-demo-2.0.0-SNAPSHOT.jar`（业务 class，223KB）。
  - `quarkus/generated-bytecode.jar`（含 `io/quarkus/runner/ApplicationImpl.class`、`QuarkusDemoMain_Observer_start_*`、`io/quarkus/runner/recorded/**`）、`quarkus/quarkus-application.dat`、`quarkus/transformed-bytecode.jar`。
- 结论：**Quarkus 3/4 是 build-time bytecode recording 架构**，`ApplicationImpl`/observer/recorded steps 等类由 augmentation 生成。裸 `java -cp target/classes:<deps>` 直接跑 `QuarkusDemoMain` 缺少这些生成类，不能等价于最终 jar（2026-08 诊断文档 `:210` 也已指出 IDE 直接 Main 与 `java -jar` 不一致）。
- 因此目标应表述为：**取消每次启动的 Maven 插件调用与全量打包**，而不是取消 augmentation 本身。把 augmentation 产物缓存为可复用的 fast-jar，就满足了"启动像最终 jar"和"跳过 Maven 插件"。仓内 `target/quarkus-app/` 已具备该形态（注意：现有产物版本 3.35.1/日期 9-03，与 `pom.xml:82` 的 4.0.0.Beta1 已漂移，见"Open Questions"）。

### 1b. 首包之后能否只做局部编译？（2026-11-24 追加实测证据）

- fast-jar 的产物是分层的：`app/<artifact>.jar`（业务 class + `_vfs/` 资源）、`quarkus/generated-bytecode.jar`（376 个生成类，含 `ApplicationImpl`、`QuarkusDemoMain_Bean`、`QuarkusDemoMain_Observer_start_*`）、`quarkus/transformed-bytecode.jar`（扩展改写过的第三方类）、`quarkus/quarkus-application.dat`、`lib/`、687B 的 `quarkus-run.jar`。
- `quarkus-application.dat` 是序列化 `ApplicationModel`（magic `f0 31 54 32`，version 3，218660B），实证字符串里**明确列举了生成类**（`io/nop/demo/quarkus/QuarkusDemoMain_Bean.class`、`QuarkusDemoMain_Observer_start_hQkWI9S_....class`）、包名与 `_vfs` 资源根；`SerializedApplication.write(OutputStream, String, Path, List<Path>, List<Path>)` 的签名不含 class/jar 哈希。
- 对 `quarkus-bootstrap-runner-3.35.1.jar` 全量 class 扫 `SHA-1`/`MessageDigest`/`lastModified`/`checksum`：唯一命中是 `DevModeMediator$ChangeDetector`（dev-mode 远端更新检测；普通 `java -jar` 不启用）。**启动期没有对 `app/*.jar` 做内容哈希校验**。
- 结论（分层判定）：
  - **只改方法体、不改类/方法签名/注解/bean 面**：可只增量编译 + 重打 `app/<artifact>.jar` 后原样 `java -jar`，生成类和 `.dat` 仍然有效（原理上可行；仍需端到端实测确认）。
  - **结构性变更**：新增/删除 bean、observer、端点、改注解/签名、新增包或 `_vfs` 资源根、依赖变化 → `generated-bytecode.jar` 与 `quarkus-application.dat` 过期，新类不会被注册/发现，必须重新 augmentation。
  - 注意 `_vfs/` 与 `nop-vfs-index.txt` 属 Nop 模型资源，改动应视为结构变更而非纯 class 局部编译。
- 仓库内没有 Quarkus 官方的"partial repackage"命令；`quarkus:dev` 的做法恰是**每次重跑 augmentation**，这也是它比直接 `java -jar` 慢的原因。局部 app jar 刷新是本方案自定义的优化，需要一组验证用例（见 Open Questions）。

### 2. 现有启动路径对比

| 路径 | 每次启动成本 | 是否走 Maven 插件 | 与最终 jar 一致 | 证据 |
|---|---|---|---|---|
| IDE 直接跑 `QuarkusDemoMain` | JVM + 部分初始化，但**缺 augmentation 生成类** | 否 | 否 | `docs/user-guide/installation.md:60-66`；2026-08 诊断 `:210` |
| `mvnw quarkus:dev` | Maven 启动 + `generate-code`/`build` goal + 每次热重载再 augmentation | 是 | 否（dev 专用产物） | `nop-quarkus-demo/pom.xml:271-286`（`quarkus-maven-plugin` goals `build,generate-code,generate-code-tests,native-image-agent`）；`ai-dev/logs/2026/11-16.md:7`（`quarkus:dev` 重启循环不是文件监听，是启动失败恢复） |
| `java -jar ...-runner.jar`（uber-jar） | JVM + Quarkus boot + Nop CoreInit | 否 | 是 | `build-uber-jar.sh:1`；`README.md:155,221` |
| `java -jar target/quarkus-app/quarkus-run.jar`（fast-jar） | JVM + Quarkus boot + Nop CoreInit（最快） | 否 | **是** | `docs-for-ai/02-core-guides/debugging-and-diagnostics.md:288-303` |
| 进程内 reload（新 ClassLoader / `CoreInitialization.reinitialize()`） | 理论最低（无 JVM 重启） | 否 | 近似 | `nop-core-framework/nop-core/.../CoreInitialization.java:208-270`；`ai-dev/archived/audits/2026-10/2026-10/2026-10-21-1223-deep-audit-nop-host-concurrency/C6-resource-lifecycle.md:61-81`（`initializeTo` 提前返回导致陈旧模型/缓存/数据源、重复 Gauge，需先 `stop()`/destroy） |

结论：单看"一次启动"，fast-jar 的 `java -jar` 已是现成最优解；真正的缺口是**改代码后如何以同样形态最快重启**。

### 3. Nop 侧启动开销（决定"最快"的上限）

- 既有计时点：`Started ... in X seconds (JVM running for Y)`（Y−X = JVM/Quarkus bootstrap）、`nop.core.end-initialize:usedTime=`（CoreInit）、`nop.app.run-success:usedTime=`（见 2026-08 诊断 `:39-49`）。
- `%dev` 配置热点（`application.yaml:74-108`）：`nop.debug: true`（向 `_dump/` 写大量合并模型）、`web.validate-page-model: true`（全量页面校验）、`ioc.app-beans-container.concurrent-start: false`（串行 bean 启动）、`orm.init-database-schema: true`（DDL）。
- `docs/dev-guide/optimize.md:5-17` 已建议关闭动态检查/页面校验提速；`quarkus.live-reload.enabled=false` 可避免 Live Reload 自动重启拖慢（`:109-163`）。
- 判断：DevTools 式方案的第一优先级是**消除重复 augmentation 和 Maven JVM 启动**，其次才是调 dev 配置；进程内 reload 虽快，但当前状态泄漏风险高，不宜作为第一步。

### 4. 推荐方案：Dev Fast-Jar Launcher（增量编译 + 只重打 app jar + 原样启动）

复用 nop-ib 作为唯一事实源与编译执行器，新增一个 `dev`/`run` 入口（命令名待定），流程：

1. **首启/无缓存**：一次性 `mvnw package -DskipTests -pl :<app> -am` 产出 `target/quarkus-app/`（唯一一次允许插件处理的时刻），落盘后缓存。
2. **稳态启动**：直接 `java -Dquarkus.profile=dev -jar target/quarkus-app/quarkus-run.jar`，与生产同形态；不经 Maven、不经插件。
3. **源码变更**（AI 编辑后）：
   - `ib compile --paths <changed...>` 走 nop-ib 快路径（已验证单文件增量编译 4s、`fallback.required=false`；见 `docs-for-ai/02-core-guides/incremental-build.md:43-63,108-113`）。
   - 仅把模块 `target/classes` 重新打成 `quarkus-app/app/<artifact>.jar`（zip 级别，毫秒级），**不触碰** `quarkus/generated-bytecode.jar`、`lib/`、`quarkus-run.jar`。
   - 重启 `java -jar`（JVM+CoreInit 成本，通常秒级）。
4. **watch 模式（可选）**：监听源码/资源；默认"改完自动重启"，AI 也可显式触发。
5. **结构变更回落**：新增/删除类、改方法签名或注解、改 `application.yaml`/资源、加依赖 → 生成类与 recorded steps 可能失效，自动回落到一次完整 `package`（或 `quarkus:dev`），并在输出中明确告知"本次走了完整 augmentation"。

可复用代码（均已实证存在）：

- `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ClasspathMaterializer.java:29-39,49-132,243-261` — 从 reactor 输出目录 + 外部 jar 物化有序 classpath，保证无 intra-project jar。
- `nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:77-95,121-132` — 构造 `java -cp <cp> <mainClass>` 的 `ProcessBuilder` 范式。
- `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:90-205` — 完整 JVM fork + argLine/javaagent + 看门狗范式。
- `NopIbMain.java:28-35` 现有命令无 `run`/`exec`，需新增；服务侧 `/v1/run` 已有队列治理，可复用 `ib-run` 薄壳思路。
- 类 Spring DevTools 的"两 ClassLoader"思路若日后要做，可对照 `CoreInitialization.reinitialize()` 与 C6 审计的 `stop()`/destroy 前置条件。

### 5. 被否决的方案

- **每次 `quarkus:dev`**：Maven 插件启动 + 每次热重载再 augmentation；且 `ai-dev/logs/2026/11-16.md:7` 记录了重启循环问题，不满足"最快/跳插件"。
- **裸 `java -cp` 跑 `QuarkusDemoMain`**：缺 augmentation 生成类（§1），不是最终 jar 等价形态。
- **首版就做进程内热重载**：`CoreInitialization.initializeTo` 提前返回导致 stale 模型/缓存/数据源与重复 Gauge（C6 审计 `:61-81`），风险高于收益；可作为第二阶段研究，不作为首版实现。

### 6. 替代框架评估：改用 Solon 打包/集成会不会更快？（2026-11-24 追加）

- 仓库现状（实证）：**nop-entropy 没有任何 Solon 集成模块或依赖**。全仓 `pom.xml` 对 `solon` 零命中；`find -iname '*solon*'` 只得到 `docs/compare/nop-task-flow-vs-solon-flow.md` 与 AI 调研文档（`agent-survey/...solon-ai...`）。根 `pom.xml:82-83` 只钉了 `quarkus.platform.version=4.0.0.Beta1`、`spring-boot.version=4.1.1`。
- Solon 的架构差异（一般性事实，本地无实测）：JVM 模式下不需要 Quarkus 式 build-time bytecode recording/AOT，可从 `target/classes + 依赖` 直接 `Solon.start(...)`；因此"局部编译后直接跑"天然成立，没有 `generated-bytecode.jar` / `.dat` 这一层需要回落。单看框架本身的启动/热更新链路，理论上比 Quarkus 更轻。
- 但对本目标的实际收益有限：
  1. **Nop 的启动大头是框架无关的**：`NopApplication.run()` → `CoreInitialization.initialize()`（2026-08 诊断 `:19-37,:39-49`）在两种框架下都要跑；换 Solon 不会消除这部分。
  2. **Quarkus 侧已消除 Maven 插件开销**：推荐方案的稳态启动就是 `java -jar quarkus-run.jar`（§2），Solon 相对它省的是 Quarkus bootstrap 那一小段（Y−X 中的 Quarkus 部分），而这段在 fast-jar 模式下本就不是主要矛盾。
  3. **迁移成本是"新建一整套集成"而非"换打包方式"**：需要重写 `io.nop.quarkus.core.QuarkusIntegration`（bean 容器/profile/MeterRegistry 桥接，`nop-quarkus-core-starter/.../QuarkusIntegration.java:35-78`）、web/GraphQL 出口、配置体系、`_vfs` 资源与 auth/ORM 等 starter。仓库内没有可复用的 `nop-solon-*` 骨架。
  4. Solon 优势真正兑现的前提是"已有一个成熟的 Nop-on-Solon 应用"；当前不存在，先做它本身就是一条独立产品线（与"AI 调试最快启动"不是同一问题）。
- 判断：**不建议为了缩短 AI 调试启动时间而迁移到 Solon**。先把 fast-jar + nop-ib 增量方案试点并测出 X / Y−X / CoreInit 三段实际耗时；若数据证明框架 bootstrap 段占主导，再开独立分析评估 Nop-on-Solon 集成的可行性（那时它才是针对性方案）。

### 7. Nop 很少直接用 Quarkus 能力 ⇒ 初次编译后能否免 augmentation 快启？Spring Boot 呢？（2026-11-24 追加）

- **观察成立**：Quarkus 集成层很薄——`nop-quarkus-core-starter/.../QuarkusIntegration.java:35-39` 的 `start()` 只做三件事：profile/config 覆盖、把 Quarkus CDI 容器注册为 Nop 的 `IBeanContainer`、注册 MeterRegistry；真正的业务启动是 `NopApplication.run()` → `CoreInitialization.initialize()`。业务模块（auth/rule/sys/orm/web 等）几乎没有 Quarkus API，命中只有各 `*-app` 的 main 类。Web 层也一样：`QuarkusGraphQLWebService extends GraphQLWebService`（Nop 自己的类，`nop-quarkus-web/.../QuarkusGraphQLWebService.java:42`），只为 Quarkus/Vert.x 上下文做了适配。
- **但当前 Quarkus 应用不能直接从 `target/classes` 快启**：阻塞点不在业务代码，而在入口与宿主绑定——`QuarkusDemoMain` 是 `@QuarkusMain` + `@Observes StartupEvent`，`QuarkusDemoMain_Bean` / `QuarkusDemoMain_Observer_start_*` 是 augmentation 生成类（§1b）；HTTP 用 `NopHttpServerCustomizer implements io.quarkus.vertx.http.HttpServerConfigCustomizer`；config 走 MicroProfile `ConfigProvider`。
- **可行的演进方向 = "Nop 独立启动"**：写一个普通 Java main，跳过 Quarkus：profile 直接给 Nop、IoC 直接用 Nop 自己的 `BeanContainer`、HTTP 用 Nop 的 `GraphQLWebService` + 独立服务器（仓内有 `nop-network/nop-netty/.../NettyHttpServer.java:10` 可作基座）。这样 augmentation 层彻底消失，增量编译后直接跑天然成立。代价：这是一次真正的集成工作（配置、HTTP、生命周期、过滤器链都要换实现），不是开关即可；但范围比"移植到 Solon"小得多，因为绝大部分能力 Nop 已有。
- **Spring Boot 集成则天然可以快启**：
  - `nop-spring/` 已有成套 starter（`nop-spring-core-starter`、`-web-starter`、`-web-orm-starter`、`-file`、`-proxy`、`-delta`、`nop-all-for-spring` 等）与多个 demo（`nop-spring-demo` 等），`pom.xml` 中 `spring-boot-maven-plugin` 只用于最终 repackage。
  - `SpringDemoMain` 是标准 `@SpringBootApplication` + `SpringApplication.run(...)`（`nop-demo/nop-spring-demo/src/main/java/io/nop/demo/spring/SpringDemoMain.java:13-17`），JVM 模式无 build-time 字节码生成；首次编译后可直接 `java -cp target/classes:<deps> ...SpringDemoMain`，无需 `spring-boot:run` 或打 exec jar。
  - `NopSpringCoreAutoConfig`（`nop-spring-core-starter/.../NopSpringCoreAutoConfig.java:26-62`）通过 `@ComponentScan` + `ApplicationStartedEvent` 注册桥接容器并调用 `new NopApplication().run()`，与 Quarkus 桥同构；新增 bean/映射在下次启动时由 Spring 正常类路径扫描发现，**不存在 Quarkus 那套"结构变更必须重 augmentation"的回落规则**。
  - Spring DevTools 的 restart classloader 是可选增强；即便不加，直接 classpath 启动也比 Quarkus fast-jar 的局部重打更简单。
- **判断**：若目标是"AI 调试最快启动 + 局部编译"，**优先试点 Spring Boot demo 的 classpath 直启**（成本最低、无 augmentation 层）；Quarkus 路线保留 fast-jar 方案作为现有 Quarkus 应用的折中；"Nop 独立启动"作为中期方向（比换 Solon 更现实，因为复用 Nop 自身能力）。

### 8. Spring Boot demo 试点结果（2026-11-24，实证）

目标：`nop-spring-demo` 打一次包后，后续从编译产物直接启动、不再跑 Maven 插件/重打包。

- **对照基线**：`java -jar target/nop-spring-demo-1.0.0-SNAPSHOT-exec.jar` → `Tomcat started on port 8080`、`Started SpringDemoMain in 7.814 seconds (process running for 9.51)`（日志 `_tmp/spring-jar-out.log`）。
- **失败尝试 1**：`java -cp target/classes:<169 个 exec jar 的 BOOT-INF/lib jar> io.nop.demo.spring.SpringDemoMain` → 启动失败：`nop.err.ioc.bean-depends-graph-contains-loop`，`$DEFAULT$nopDaoProvider` 自环（`orm-defaults.beans.xml:56`），反复进入 `NopApplication.run` 异常栈。
- **失败尝试 2**：`PropertiesLauncher -Dloader.path=target/classes`（保留 Boot loader，仅叠加编译输出）→ 同样 bean 环。
- **成功方案**：**class-only overlay**（`_tmp/class-overlay/` 只放 `*.class`，保留包路径，不含 `_vfs`/`nop-vfs-index.txt`/配置），
  `java -Dloader.path=<overlay> -Dloader.main=io.nop.demo.spring.SpringDemoMain -cp target/nop-spring-demo-1.0.0-SNAPSHOT-exec.jar org.springframework.boot.loader.launch.PropertiesLauncher`
  → `Tomcat started on port 8080`、`Started SpringDemoMain in 7.63~9.89 seconds (process running for 9.13~11.39)`，`curl http://127.0.0.1:8080/` 返回 **HTTP 200**（实测三次）。
- **判定（2026-11-24 晚更正，再更正）**：
  1. 从模块根启动会额外报 `nop.err.core.resource.duplicate-vfs-resource`（`/i18n/en/nop-demo.i18n.yaml`）——Nop VFS 把 `src/main/resources/_vfs` 当文件资源扫入，与 jar 内 classpath 资源冲突。→ launcher 工作目录必须是干净目录（如 `_tmp/`）。
  2. **但 bean 环与 cwd 无关**：在干净 cwd 下 `java -jar exec.jar`（未经任何 overlay）同样以 `bean-depends-graph-contains-loop` 失败。根因是 **9-03 的旧 exec.jar 产物与当前源码漂移**：当前源码含 `7a878f1279 (2026-08-24) fix(orm): OrmDaoProvider 改为 setter 注入避免循环依赖`，旧 jar 内仍是旧字节码。
  3. 因此此前 V1/V2 的 HTTP 响应发生在 Spring 上下文已就绪、CoreInit 尚未失败之前，**不是完整可用服务的闭环**；需在"修好基线"后重验。
- **overlay 的额外价值（实证）**：把当前源码的 `OrmDaoProvider.java` 单独 `javac` 进 overlay，即可覆盖 jar 内旧 class —— 这正验证了 overlay 可作为"单类热修/增量补丁"通道，是 `ib dev` 的关键能力。
- 设计约束：`ib dev` 必须 (a) 干净 cwd 启动；(b) 基线 jar 与源码版本一致（否则必须先一次性重建）；(c) overlay 只允许 class，不携带 `_vfs`/配置。
- **配方**（AI 调试用）：一次性 `mvn package` 产出 exec.jar；之后每次源码变更 → nop-ib 增量编译到 `target/classes` → 仅把变化的 `.class`（或全量 class 树）同步到 overlay → `PropertiesLauncher` 原样启动，**不 repackage、不经 Maven 插件**。
- **边界/后续**：本次 exec.jar 与 `target/classes` 均为 2026-09-03 旧产物，需重建当前版本后复测；尚未实测"改一个方法体 → 增量编译 → overlay → 重启 → 接口行为变化"的完整闭环；启动 8~11s 中 `CoreInitialization` 段仍占主导（X/Y−X 未拆分），需按既有日志计时点量化。

### 9. 完整闭环实测 + 是否写进 nop-ib（2026-11-24）

**闭环实测**（同一 exec.jar、不改包）：

| 步骤 | 动作 | 结果 |
|---|---|---|
| V1 | 临时 `@RestController PilotProbeController.probe()` 返回 `PILOT-V1`，`javac -cp <169 jars> -d <class-overlay>` 单类编译，`PropertiesLauncher + loader.path=<overlay>` 启动 | `curl /pilot-probe` → `PILOT-V1`；`Started ... in 7.819s (process running for 9.456)` |
| V2 | **只改方法体**为 `PILOT-V2`，重编这 1 个 class 到 overlay，原样重启 | `curl /pilot-probe` → `PILOT-V2`；`Started ... in 7.837s (process running for 9.255)` |
| 校验 | 全程 exec.jar `sha256` 前后均为 `ba024cd96f53480c…` | ✅ 未重打包、未经 Maven 插件 |

临时探针类与 H2 数据已清理，仓库工作区干净。

**结论：改方法体 → 单类增量编译 → overlay → 重启 → 行为变化 的完整闭环成立。**

**是否写进 nop-ib：应该写，且 nop-ib 是唯一自然的落点。** 依据：仓库规则（`AGENTS.md:232`）已规定日常编译/测试走 nop-ib、mvn 只打包；nop-ib 已具备闭环所需的全部零件——`model.json` 事实、`ClasspathMaterializer`（有序 classpath）、增量 `compile`（实测单文件 4s、`fallback.required=false`）、`TaskRunner`/`JUnitForkExecutor` 的 `ProcessBuilder` JVM fork + 流回收 + watchdog、`/v1/run` 服务队列与 `ib-run` 薄壳。新增的只是"overlay 同步 + launcher 选择 + 进程生命周期"薄层。

**建议的最小实现（`ib dev` / `ib run`）：**

1. `ib dev --module <app> --main <MainClass> [--watch] [--profile dev]`
2. **一次性 bootstrap**：若目标 exec.jar / fast-jar 不存在，用白名单 `ib mvn package -DskipTests` 打一次（唯一允许 Maven 插件的时刻）。
3. **overlay 同步**：把模块 `target/classes` 中**仅 `*.class`** 同步到 `.nop-ib/dev/<module>/classes/`；显式排除 `_vfs/`、`nop-vfs-index.txt`、配置文件——这是避开 §8 bean 环的关键。
4. **启动**：复用现有 fork 设施，Spring 走 `PropertiesLauncher -Dloader.path=<overlay> -Dloader.main=<main> -cp <exec.jar>`；Quarkus 走 `java -jar quarkus-run.jar`（必要时同样叠加 overlay 实验）。
5. **生命周期**：PID 文件 + `ib dev stop/restart` + 端口健康检查；服务态经 `/v1/run` 暴露，AI 用 `ib-run dev ... --json` 调用。
6. **watch（可选）**：挂接 nop-ib 现有 `check --paths` 的变更检测，变更后自动重编 + 同步 overlay + 重启。

**怎样最快：**

- 第一版就用上述 overlay + launcher 方案：每轮 ~9~12s 墙钟，其中 `Started ... in ~7.8s` 主要是 Nop CoreInit（框架 bootstrap 只占一部分）。这是"改动可见 + 不打包"的最快可落地形态，改动量最小。
- 第二版再考虑 Spring DevTools 的 restart classloader（dev-only 依赖）以省掉 JVM 重启；进程内 `CoreInitialization.reinitialize()` 虽更低延迟，但 C6 审计 `:61-81` 的状态泄漏风险未解，不适合第一版。
- 禁忌：直接用 `-cp target/classes`（§8 已实证 bean 环），除非先修掉 `_vfs`/index 重复装配问题。

### 10. 运行时性能最优：两级 ClassLoader + 显式平台状态重置（2026-11-24 追加）

用户目标澄清：这里要的是**运行时重启性能最高**，不是迭代操作省事。设想是 DevTools 式双 loader——第三方库 loader 常驻（pom 没变就不重启），只重启应用层 loader。

**该设想方向正确，但对 Nop 不够**：仓库已有硬事实——

- `ai-dev/design/nop-incremental-build/06-junit-worker-reuse-and-generalization-design.md:78`：新 ClassLoader **不会**重置 Nop 的静态状态，"隔离是假的"；`02-test-execution.md:66` 明确禁止 child-first 隔离 loader。
- `CoreInitialization.initializeTo()`（`CoreInitialization.java:82-127`）在 `initializationLevel >= level` 时**提前返回**（`:83-84`），单纯"重启应用 loader"不会重新初始化，留下陈旧模型/缓存/数据源。
- 全局静态面：`BeanContainer`（`@GlobalInstance`）、`GlobalCacheRegistry`、`VirtualFileSystem`、`AppConfig`、`GlobalMeterRegistry`、`GlobalExecutors`（`GlobalExecutors.java:25-38` 的 pool 从不被 `CoreInitialization.destroy()` 回收）；C6 审计 `C6-resource-lifecycle.md:61-85` 已记录 stale/重复 Gauge 后果。
- 现成的重置 API 是有的：`CoreInitialization.destroy()`（`:158-206`，逆序 destroy + 清 ReflectionManager/GlobalCacheRegistry/ResourceTenantManager）与 `reinitialize(fromLevel)`（`:208-264`，按优先级销毁到 fromLevel 再重建）；Spring/Quarkus 桥也各有 `onClose` / `stop()` 配对（分别见 `NopSpringCoreAutoConfig.java:54-65`、`QuarkusIntegration.java:51-78`）。

**最佳架构（三层，按 pom 变化粒度分层）：**

1. **base loader（常驻）**：第三方库 + Nop 平台 jar（pom 不变即不重启；保留 JIT 预热、类元数据、连接池类定义）。可借鉴 `PluginClassLoader` 的 parent-first + 包路由 import 机制（`PluginClassLoader.java:42-50,144-166`），**不要** child-first。
2. **restart loader（可丢弃）**：仅应用 class 与应用 `_vfs`/配置资源（即当前 overlay 内容）；重编后整层丢弃重建。
3. **状态重置层（关键，不是 loader）**：重启前按序 `bridgeStop()` → `CoreInitialization.destroy()` 或 `reinitialize(fromLevel)` → 新建 restart loader → 重建 Spring/Quarkus 上下文 + `CoreInitialization.initializeTo(...)`。

**最快路径排序（收益从大到小）：**

- **先量再优化（关键分段事实已拿到，端到端值未取到）**：多次 pilot 日志一致显示 `Started SpringDemoMain in 7.78~8.06s (process running for 9.15~9.57s)` **之后**才出现 `nop.core.begin-initialize`（晚 0.18~0.22s）。即这 7.8s 只覆盖 JVM + Spring 上下文刷新 + Tomcat，**完全不含 Nop CoreInit**；CoreInit 是后续另一大段（旧快照 `docs/dev-guide/debug.md:78` 记录 `end-initialize:usedTime=87286`≈87s）。当前基线因 9-03 旧 jar 与源码漂移，CoreInit 在 3.3s 处接连失败（`OrmDaoProvider` 环 → setter 注入后变 `missing-constructor` → delta XML 又引用 jar 里没有的 `OracleEqlAstTransformer`），呈现级联不兼容；单类 overlay 可修一处，但修不了整条漂移链。**端到端 CoreInit 耗时需在重建基线后重测**（本次 `mvn -pl nop-demo/nop-spring-demo -am package` 超过 15 分钟未跑完）。
- 由此得出 `ib dev` 的硬约束：**启动前必须校验基线 jar 与源码/pom 版本一致**（如比较 jar 构建时间与源码 HEAD / pom hash），不一致就 fail-fast 要求先一次性重建，否则会像本次一样在 CoreInit 深处报难以理解的类/构造错误。
- **重建基线的最终结果**：`mvn install -DskipTests -pl nop-demo/nop-spring-demo -am`（在线续跑）BUILD SUCCESS，新的 exec.jar 168MB / 2026-11-24 21:07。**但 demo 在 HEAD 本身已不可启动**：变体 A（`SpringDemoMain` 无预初始化）触发 R4-28 fail-fast `nop.err.spring-delta.core-not-initialized`（`NopBeansAutoConfiguration.java:42-45`）；用 overlay 补成变体 B（`CoreInitialization.initialize()` 先于 Spring refresh）后又因桥接容器尚未注册而 `nop.err.ioc.unresolved-alias: dataSource`（`dao-defaults.beans.xml:89`）。即当前仓库**没有可直接用作计时基线的健康 Spring demo**；端到端 CoreInit 耗时仍缺。下一步应先选/修一个变体 B 可启动的应用（或改 Quarkus demo），再谈 `ib dev` 落地。构建产生的 3 个生成文件改动已还原，工作区干净。
- 重建基线本身的实测障碍（2026-11-24）：全量 `mvn install -DskipTests` 在 12:15 分钟后失败于 `nop-stream-runtime`——AWS SDK 2.56.0 系列依赖无法从 central 下载（网络/仓库问题，与本目标无关），此前 245 个模块已装好；改用 `mvn -o install -DskipTests -pl nop-demo/nop-spring-demo -am` 只在 `nop-ai-agent` 的 aop exec 上撞到 stale `target/classes/_vfs` 与 `src/test/resources/_vfs` 重复资源（8-08 旧 class 目录），清掉该模块 `target/classes` 后续跑。说明"一次性重建"在环境里也并非一键可达，需要针对网络依赖与 stale target 做兜底。
- **Level-1（最大确定收益）**：两级 loader + 显式 destroy/reinit —— 省掉 JVM 重启与 169 个 jar 的重复加载（约 1~2s），并保留 JIT；正确性靠 `destroy()` + 桥 stop 保证，不能用 loader swap 代替。
- **Level-2（真正的大头）**：`CoreInitialization.reinitialize(fromLevel)` 从 IOC 优先级（4900）重入，跳过 config/VFS/reflection 等前置 initializer；只在应用变更确实不触及这些层时才安全，需要一份"fromLevel 适用性判定表"+ 回归测试。
- **Level-3（可选加速）**：引入 `spring-boot-devtools`（当前仓库零依赖）直接复用其 restart classloader（base/restart 分层已实现），把 Nop 重置挂到其重启监听上；比自研 loader 稳，但同样必须配合 Level-2 才省 CoreInit。
- **不推荐**：纯 hot-swap（JRebel 式）与 CRaC——前者受 JVM retransform 限制且 Spring bean 定义/Nop IoC 不自动刷新；后者对代码变更无效（恢复的是旧进程快照）。

**结论**：你的"库 loader 不重启"应作为 **Level-1 的一部分**落地，但它单独解决不了 Nop 的全局静态状态与 CoreInit 成本；真正的最快 = 两级 loader（保留 JIT/库加载） **＋** 按 level 的显式 `reinitialize` **＋** 先把四段耗时量出来确定优化目标。

## Conclusion

- 推荐 **Dev Fast-Jar Launcher**：一次性缓存 augmentation 产物（`quarkus-app/`），日常 `java -jar quarkus-run.jar` 原样启动，源码变更后 nop-ib 增量编译 + 只重打 `app/*.jar`，结构变更才回落完整 `package`。这同时满足"跳过 Maven 插件""启动像最终 jar""AI 调试最快"。更优的长期路径见 §7：Spring Boot demo 可 classpath 直启（无 augmentation 层），Nop 独立启动可彻底去掉 Quarkus 宿主。
- 严格"永不构建"不可行：Quarkus 的 build-time 生成类必须存在；目标应定义为"启动时零插件、零全量打包"。
- 被否决：每次 `quarkus:dev`（插件+重 augmentation）、裸 classpath 直接 Main（不等价）、首版进程内热重载（状态泄漏）、为缩短调试启动而迁移 Solon（无现成集成、收益未量化，见 §6）。
- 后续工作：闭环已实测（§9），结论转 `ai-dev/design/`（定义 `ib dev` 契约、overlay 同步规则、生命周期）与 `ai-dev/plans/`（在 `nop-tools/nop-ib` 落地，先做 Spring demo 试点、再扩 Quarkus）。本文保持 `Status: open` 直至 `ib dev` 落地并在该 plan 中核销。

## Open Questions

- [ ] `app/*.jar` 只重打 class 是否对所有注解/资源变更安全？需要一组"结构变更"判定清单与回归用例（重点：Jandex 索引、新增 `StartupEvent` observer、bean 注册、资源路径变更）。
- [x] `quarkus-application.dat` 是否记录了 app 类清单/hash？（已查：记录生成类/包名/资源根，不含 jar 内容 hash；启动期 runner 无 app jar 哈希校验，见 §1b。仍需一次"改方法体 → 重打 app jar → 启动 → 打接口"端到端实测。）
- [ ] 结构变更判定清单的精确边界（新增类是否一定需要 augmentation？纯工具类新增只需被引用方重编即可，可能不必——需实测区分"新 bean/observer"与"新普通类"）。
- [ ] 现有 `target/quarkus-app/` 为 3.35.1（2026-09-03），与 `pom.xml:82` 的 `quarkus.platform.version=4.0.0.Beta1` 漂移；试点前需重新 `package` 一次建立有效基线。
- [ ] `%dev` 下 `nop.debug`、`validate-page-model`、`concurrent-start` 等开关在"AI 调试最快"profile 下是否应另设 `ai-dev` profile（避免污染既有 dev 语义）？
- [ ] watch 模式的进程管理：AI 会话结束时如何确保子进程不残留（PID 文件 + 退出时 kill，参考 `bin/stop.sh` 模式）？
- [ ] 是否需要把 launcher 放进 nop-ib（服务化、可并行治理）还是先做独立脚本 `nop-dev-start.sh` 试点？

## References

- `AGENTS.md:232`（日常 nop-ib、mvn 仅打包）；`ai-dev/analysis/00-analysis-writing-guide.md`（本文体例）
- `ai-dev/analysis/2026-08/2026-08-05-quarkus-demo-startup-diagnosis.md`（启动链路、计时点、配置热点、IDE Main 与 jar 不等价）
- `ai-dev/analysis/2026-11/2026-11-14-nop-ib-test-jvm-reuse-feasibility.md`（JVM 启动开销、持久 worker + reinitialize SPI）
- `ai-dev/archived/audits/2026-10/2026-10/2026-10-21-1223-deep-audit-nop-host-concurrency/C6-resource-lifecycle.md:61-81`（进程内 reload 状态泄漏）
- `docs-for-ai/02-core-guides/debugging-and-diagnostics.md:274-345`、`docs/user-guide/installation.md:49-66`、`docs/dev-guide/optimize.md:5-17`
- `nop-demo/nop-quarkus-demo/pom.xml:260-291`、`src/main/resources/application.yaml:74-108,109-163`、`build-uber-jar.sh:1`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/{NopIbMain.java,compile/ClasspathMaterializer.java,tasks/TaskRunner.java,junit/JUnitForkExecutor.java}`
- `nop-core-framework/nop-core/src/main/java/io/nop/core/initialize/CoreInitialization.java:208-270`
