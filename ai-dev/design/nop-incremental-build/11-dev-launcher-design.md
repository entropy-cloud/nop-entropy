# `ib dev` — 免打包的应用启动（Spring Boot / Quarkus）

**范围**：`nop-tools/nop-ib` 的命令面与服务面；`nop-demo/nop-spring-demo`、`nop-demo/nop-quarkus-demo` 两类试点应用。

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **启动态不再调用 Maven 插件，也不再整体打包**。首包之后，"编辑 → 增量编译 → 可见行为变化"的循环只走 nop-ib 快路径 + 一个薄 launcher；目标是与 IDEA "改完即跑" 相同的反馈节奏，同时保持与最终产物的启动形态一致。
2. **Spring Boot 调试态零打包**：直接用模块的 classes 输出目录（target 下）+ 依赖 classpath 启动主类（与 IDEA 的 classpath 运行一致），不生成、不依赖任何应用 exec.jar，也不用 `PropertiesLauncher` + overlay。Quarkus 例外只保留它既有的 augmentation 产物（fast-jar），稳态 `java -jar target/quarkus-app/quarkus-run.jar`，不为每次调试重打应用 jar。
3. **不新增 `ib dev` 服务命令**。长驻进程与 `/v1/run` 终态作业模型冲突；只新增只读的 `ib classpath`（可输出 Java argfile），启动/停止交给 `~/nop-ib/bin/` 的薄脚本维护 PID。Quarkus 的条件检查是该脚本里的只读预检，不是新命令。
4. **Quarkus 的 augmentation 基线需一致性校验**：fast-jar 的生成类与 `quarkus-application.dat` 由 augmentation 固定，源码/pom 与基线漂移时 fail-fast 要求重跑 augmentation。Spring 无基线 jar，直接吃 classes 输出目录，不存在该约束。
5. **正确性靠显式状态重置，不靠 ClassLoader 替换**。任何"两级 loader"优化都必须以 `CoreInitialization.destroy()` / `reinitialize(fromLevel)` 与桥接层 stop 为前置；新 ClassLoader 不会重置 Nop 的静态状态。

## 二、背景与动机

框架自身的启动成本与业务无关：`NopApplication.run()` → `CoreInitialization.initialize()` 是两种框架都要走的大头。IDEA 式调试的价值不在于省掉 JVM，而在于消除**每次启动前的 Maven 插件启动与全量 repackage**。仓库现状：

- Spring Boot 集成是标准 `@SpringBootApplication` + `SpringApplication.run`，JVM 模式无 build-time 字节码生成（`nop-spring-demo/.../SpringDemoMain.java:13`）。
- Quarkus 集成是 `@QuarkusMain` + `@Observes StartupEvent`（`nop-quarkus-demo/.../QuarkusDemoMain.java:19-36`），fast-jar 的 `generated-bytecode.jar` / `quarkus-application.dat` 由 augmentation 生成，裸 `java -cp target/classes` 不等价。
- nop-ib 已具备闭环所需的全部底层零件：有序 classpath 物化、增量编译、JVM fork/流回收/看门狗、进程树 kill、服务队列、`mvn package` 白名单透传。缺的只是 classpath 组装 + launcher 选择 + 生命周期这层薄封装。

## 三、核心设计

### 3.1 拓扑

```mermaid
flowchart LR
    A[AI 编辑源码] --> B[ib compile --paths]
    B --> C{框架}
    C -->|Spring| D[classpath = target/classes + 依赖 jars]
    C -->|Quarkus| E{变更是否触及 augmentation 面}
    E -->|否| F[复用既有 fast-jar]
    E -->|是| G[重跑 augmentation 一次性更新基线]
    D --> H[薄脚本启动/重启（PID）]
    F --> H
    G --> H
    H --> I[端口健康检查 + curl 验收]
```

### 3.2 命令面（最小实现）

不新增 `ib dev` 服务命令：长驻进程与 `/v1/run` 的终态作业模型冲突，收益不足以支撑一套独立会话端点。只在 nop-ib 暴露一个只读能力：

```
ib classpath --module <app> [--scope main|test|runtime] [--format raw|argfile]
             [--out <path>] --json
```

- 输出有序 classpath：模块 classes 输出目录优先，外部依赖只读解析（复用 `ClasspathMaterializer`）；相对输出目录统一解析成绝对路径（launcher 在干净 cwd 下运行）。`runtime` 视图 = main + runtime 作用域外部依赖，供应用 main 启动（如 metrics exporter），不带 test 输出。`--format argfile` 输出 `-cp "<路径列表>"` 的 Java argfile，分隔符按平台取 `;`/`:`。
- 不修改任何构建状态，也不占用作业 lane。
- `--format argfile` 由 nop-ib 直接生成 Java argfile（见 3.4），解决 Windows 命令行长度限制；`--out` 指定短路径（如系统临时目录下无空格文件名）。
- 启动/停止由 `~/nop-ib/bin/` 中的薄脚本承担（由 `package-ib.sh` 打包，与 `ib-run` 同层）：`ib-run-dev <module> <main> [--debug-port N] [--stop|--restart]`。脚本调 `ib classpath` 拿 argfile，拼 `java @<argfile>`，维护 PID 文件与端口健康检查。
- Spring 与 Quarkus 共用脚本；Quarkus 分支只额外跑 augmentation 基线预检。

### 3.3 启动流程（伪代码）

```
dev(module, main, debugPort?, action):
    if action == stop|restart: PID 文件 → 进程树 kill → 清理
    argsFile = ib classpath --module <module> --format argfile --out <short path>
    if spring:
        cwd = 干净目录（如 <repo>/_tmp/）         # 避免 VFS 重复资源冲突
        exec = java @<argsFile> [-agentlib:jdwp=...] <main>
    if quarkus:
        assert target/quarkus-app/quarkus-run.jar exists
        assert generated-bytecode.jar / quarkus-application.dat 与源码 pom 指纹一致
            else fail-fast("需重跑 augmentation")
        cwd = <app 模块目录>
        exec = java -Dquarkus.profile=<profile> -jar target/quarkus-app/quarkus-run.jar
    ProcessBuilder(exec, cwd) → PID 文件
    轮询端口 → 就绪后返回会话状态
```

### 3.4 classpath 与 cwd 规则（正确性关键）

1. **Spring 用真实 classpath，不做任何 overlay/jar 重打**。应用 classes 取模块的 classes 输出目录（nop-ib 增量编译的直接产物），依赖入 classpath；这正是 IDEA "以 classpath 运行 main" 的形态。实测：`java -cp <target/classes>:<deps> io.nop.demo.spring.SpringDemoMain` → `Started SpringDemoMain in 3.723s`、CoreInit 到 5100、HTTP 200，无 bean 环、无 VFS 重复资源。
2. **cwd 必须干净**。从模块根启动会把 `src/main/resources/_vfs` 当文件资源二次装配进 VFS，触发 `nop.err.core.resource.duplicate-vfs-resource`；从空目录启动是硬约束。Quarkus fast-jar 按既有 `java -jar` 指南在应用模块目录启动。
3. **不把应用自身打成 jar**。调试态不生成 exec.jar、不 `propertieslauncher` overlay；应用代码变更由 nop-ib 增量编译落入模块的 classes 输出目录，下一次启动直接生效。
4. **Quarkus 的 augmentation 面单独处理**：新增/删除 bean、observer、端点，改注解/方法签名，新增包或 `_vfs` 资源根，依赖变化 —— 这些令 `generated-bytecode.jar` 与 `quarkus-application.dat` 过期，需重跑一次 augmentation；这是 Quarkus build-time recording 架构的固有约束，也是唯一允许的预打包例外。Spring 侧由正常 classpath 扫描发现，无此回落规则。

#### Windows 命令行长度：argfile

Windows `CreateProcess` 命令行上限约 32K（`cmd.exe` 仅 8191），数百个依赖 jar 的 classpath 容易超限。由 nop-ib 生成 Java argfile（JEP 293，Java 9+），启动命令固定为 `java @<argfile>`：

- 文件内容形如 `-cp "<有序 classpath>"`；Windows 用 `;` 分隔、Unix 用 `:`；整串 classpath 加双引号，路径中的空格因此被正确保留；
- 转义按 JEP 293：反斜杠只在引号或另一个反斜杠之前才转义。Windows 路径的反斜杠后跟普通字符时原样保留；jar 路径不会以反斜杠结尾，不会与闭合引号相撞；
- 用平台默认字符集写文件，路径避免非 ASCII；argfile 自身放在短路径（如系统临时目录下 `ib-<module>.args`），避免 `@` 后路径再触发长度/空格问题；
- JVM 参数（`-D`、`-agentlib:jdwp`、主类）同样可写入 argfile，但主类留在脚本侧以便切换；argfile 由 nop-ib 生成而非 shell 手写，避免跨平台转义错误。
- 实测（macOS，顺序执行）：`ib-run-dev` 从干净 cwd 启动 Spring demo → `Started SpringDemoMain`、CoreInit 到 5100、`/actuator/health` 返回 200；JDWP 端口按 `--debug-port` 监听；`--status` 读取持久化的端口并回报健康码；`--restart` / `--stop` 正常。Quarkus demo 经只读预检后 `java -jar fast-jar` → `started in 6.228s`、`nop.app.run-success`、端口 200 响应。argfile 方案对长 classpath 不再受命令行长度限制。
- 关键坑（已修并验证）：argfile 中的 reactor 输出目录必须是绝对路径（相对路径在干净 cwd 下失效）；应用启动 classpath 必须含 `runtime` 作用域依赖（如 metrics exporter）；Spring 与 Quarkus 都必须用干净 cwd（否则 `src/main/resources/_vfs` 被二次扫入触发 `duplicate-vfs-resource`）。

### 3.5 与 spring-delta 的边界

主线集成顺序是 Spring 先刷新、Nop 后初始化：`NopSpringCoreAutoConfig.onStart(ApplicationStartedEvent)` 在 refresh 之后注册桥接容器并调 `new NopApplication().run()` → CoreInit。这个顺序不因本设计改变。

HEAD 的 Spring demo 不可直接启动，根因在 **spring-delta 自己的装配期发现机制**，是一个独立问题：`NopBeansAutoConfiguration.NopBeansRegistrar` 与 `NopMybatisSessionFactoryCustomizer` 在 refresh 内访问 `ModuleManager`，而 `ModuleManager.discover()` 依赖已初始化的 VFS；标准启动路径下该发现原本静默为空，R4-28 把静默失败改成 fail-fast（`nop.err.spring-delta.core-not-initialized`）。

**裁定：spring-delta 独立实现自己的装配期发现入口，不要求应用预初始化完整平台，但复用 Nop 的实现。** 落点为 `SpringDeltaVfsDiscovery.ensureInitialized()`，按分层初始化契约只推进到 `CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT`：

- 该层覆盖配置、VFS 与模块发现、xlang 与模型注册表——正好是 `ModuleManager.findModuleResources()` 与 `DslNodeLoader` 所需的全部前置；IoC/ORM/服务层不启动，不会触发数据源别名问题；
- 只用 `DefaultVirtualFileSystem` 手工建 VFS 不够：`DslNodeLoader` 还依赖 xdef 模型类型注册表（由 `RegisterModelDiscovery` 在 `REGISTER_COMPONENT` 层注册），且手工注册会与宿主后续 CoreInit 重复装配。分层 API 把初始化 level 停在 `REGISTER_COMPONENT`，宿主后续 `CoreInitialization.initialize()` 从该层继续，不会重复；
- 模块资源枚举与解析保持原样：`ModuleManager.findModuleResources()` + `DslNodeLoader`，发现结果仍是 `/{moduleId}/beans/spring-*.beans.xml` 与 `/mapper/*.mapper.xml`；
- 生命周期所有权：`ensureInitialized()` 仅在它自己推进了初始化时才置所有权，`destroyOwned()` 只在该情形下调 `CoreInitialization.destroy()`；宿主已预初始化时为 no-op，不拆别人的平台；
- 两处 `CoreInitialization.isInitialized()` guard 已移除，原 typed-guard 测试改为钉住"无预初始化时两站点都能完成发现"。

**这条独立轨不是 `ib dev` 的前置**。launcher 只负责 classpath 组装与启动形态；该修复已让 Spring demo 可启动（exec.jar 与直接 classpath 两种形态都实测 HTTP 200），可作为后续 `ib dev` 的 Spring pilot 基线。

### 3.6 生命周期与可观测

- `start` / `stop` / `restart` / `status`：PID 文件 + 端口健康检查；stop 先杀子进程树再删 PID。
- watch 模式挂接 nop-ib 既有变更检测；会话结束时必须回收子进程（PID 文件 + 退出清理）。
- 日志落 `_tmp/nop-ib/dev/<module>/`，与既有运行记录同层；启动分段（JVM / 框架 bootstrap / CoreInit）按现成日志计时点输出，避免把"8 秒 Started"误读为已含 CoreInit。

### 3.7 不变量

1. 稳态启动不调用 Maven 插件、不 repackage。
2. 基线指纹不一致时 fail-fast，不带病启动。
3. Spring 调试态不生成应用 jar；依赖 jar 仅为已发布产物，被调试应用自身始终以 classes 输出目录形态进入 classpath。
4. 任何 loader 层优化都不得替代显式状态重置。
5. 不污染 nop-ib 既有作业队列：dev 会话不占用 runner lane。

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 每次 `quarkus:dev` | Maven 插件启动 + 每次热重载重跑 augmentation；存在重启循环问题，不满足"跳插件/最快"。 |
| 裸 `java -cp target/classes` 直接跑 Main | Spring 侧触发 bean 环与 VFS 重复资源；Quarkus 侧缺 augmentation 生成类，不等价于最终产物。 |
| 首版就做进程内热重载 / 双 ClassLoader | 新 loader 不重置静态状态；`CoreInitialization.initializeTo` 提前返回留下陈旧模型/缓存/数据源与重复 Gauge；风险高于收益，须以显式 destroy/reinit 为前提分阶段落地。 |
| 为缩短调试启动迁移 Solon | 仓库零 Solon 集成；启动大头是框架无关的 CoreInit，换框架不消除；迁移本身是一条独立产品线。 |
| JRebel 式 hot-swap / CRaC | 前者受 JVM retransform 限制且 bean 定义不刷新；后者恢复旧进程快照，对代码变更无效。 |

## 五、与已有设计的关系

- 复用 `nop-incremental-build` 的 05（引擎与命令面）、07（服务化队列）、09（异步 Job/取消）与既有 `ClasspathMaterializer`、`TaskRunner`、`JUnitForkExecutor`、`ProcessTracker`；本设计不修改编译正确性门。
- 不引入 child-first ClassLoader、不允许 intra-project jar 进 classpath，继续遵守 06 的静态状态隔离裁定。
- 实现落地后，使用方式应同步到 `docs-for-ai/` 的调试/构建指南；本设计保留决策与边界。
