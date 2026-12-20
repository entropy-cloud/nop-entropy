# 调试与诊断

本页只保留当前仓库里最适合 AI 使用的排障路径。

## 默认结论

1. 需要看最终合并结果时，先看 `_dump/`，不要只盯源文件。
2. 需要看实际启用的 bean、配置变量或运行时 GraphQL schema（`DevDoc__graphql`）时，先确认 `nop.debug=true`；需要 `_dump/` 里的 GraphQL schema 文件时，确认 `nop.graphql.dump-schema-enabled=true`（默认 false，与 `nop.debug` 相互独立）。
3. 新增了 `_vfs` 文件但运行中没生效时，先考虑虚拟文件系统和缓存刷新。
4. `NopException` 的源码位置和 XLang 执行堆栈通常比表面报错更重要。

## 调试开关

最常用的开关是：

```yaml
nop:
  debug: true
```

通常放在 `bootstrap.yaml` 或 `application.yaml` 中。

## 先看什么

| 问题类型 | 先看哪里 |
|---------|---------|
| Bean 没按预期注入 | `_dump/{appName}/nop/main/beans/merged-app.beans.xml`，以及 `DevDoc__beans` |
| 配置值不对 | `DevDoc__configVars`，以及 `bootstrap.yaml` / `application.yaml` / `application-{profile}.yaml` |
| GraphQL schema 或字段不对 | `_dump/{appName}/nop/main/graphql/schema.graphql`（仅 `nop.graphql.dump-schema-enabled=true` 时启动 dump）或运行时 `DevDoc__graphql`（需 `nop.debug=true`） |
| Delta 合并结果不对 | `_dump/{appName}/...` 下对应模型的最终文件 |
| 新增 `_vfs` 文件不生效 | 刷新 VFS / 清理缓存 |
| 生成链路结果不对 | `../03-runbooks/debug-codegen-and-generated-files.md` |
| 页面生成结果不对 | `PageProvider__getPage`（见下方） |
| TOPM 图标或模块菜单不对 | 先看 `/{moduleId}/model/module-meta.json`，再看对应 `_*.action-auth.xml` |

## `_dump` 是什么

平台会把以下内容输出到 `_dump/{appName}/...`：除 GraphQL schema 行外，表中列出的产物在 `nop.debug=true` 时产生；GraphQL schema 由 `nop.graphql.dump-schema-enabled` 单独门控。

| 资源类型 | dump 路径 | 说明 |
|---------|-----------|------|
| XDSL 模型合并结果 | `_dump/{appName}/{moduleId}/...`（xmeta/view/orm 等） | 所有 XDSL 模型差量合并后的最终结果（XML + LOC 注释） |
| IoC bean 配置 | `_dump/{appName}/nop/.../merged-app.beans.xml` | 所有 bean 配置合并后的最终结果 |
| GraphQL schema | `_dump/{appName}/nop/main/graphql/schema.graphql` | 完整 GraphQL schema（SDL 格式）；由 `nop.graphql.dump-schema-enabled` 门控（默认 false），不受 `nop.debug` 控制 |
| i18n 合并结果 | `_dump/{appName}/i18n/...` | 各 locale 的 i18n 合并产物 |
| **site-map 菜单树** | `_dump/{appName}/nop/main/site/{locale}-menu.yaml` | action-auth.xml + 数据库动态配置合并后的**最终菜单树**（如 `zh-CN-menu.yaml`） |

**关于 site-map dump 的特殊性**（调试菜单时最易踩的坑）：

- `{locale}-menu.yaml` **不是** action-auth.xml 的格式转换。全链路如下：
  1. `action-auth.xml`（XDSL 格式的静态源文件，定义菜单/资源/权限树）被 `DslModelParser` 解析为 `ActionAuthModel`
  2. `ActionAuthModel.getSites()` 提取 `List<SiteMapBean>`，与数据库表（`NopAuthSite`/`NopAuthResource`/`NopAuthRoleResource`）的动态配置由 `SiteCacheDataBuilder` 合并
  3. 合并后经过树结构重建、i18n 归一化、非活跃资源剔除等处理
  4. 最终 `Map<String, SiteMapBean>` 序列化为 YAML → `{locale}-menu.yaml`
- action-auth.xml **本身不会被单独 dump**（它不是通过标准 XDSL 差量合并管线加载的；`SiteMapProviderImpl` 直接调 `DslModelParser.parseFromResource` 解析）。想看"运行时实际菜单结构"（测试 TOPM 是否删除、业务分组是否正确、图标是否生效），看 `{locale}-menu.yaml`。
- **dump 更新时机**：`SiteMapProviderImpl` 使用 `IResourceLoadingCache`（默认超时 `10m`，由 `nop.auth.site-map.cache-timeout` 配置）。dump 只在**缓存重新加载**时产生，**不是每次前端请求都刷新**。三种触发场景：
  | 场景 | 条件 |
  |------|------|
  | 启动时 | debug 模式下 `@PostConstruct init()` 主动触发一次 |
  | 缓存过期 | 默认每 10 分钟重新加载时 |
  | 手动清缓存 | 调用 `DevTool__clearComponentCache` 后下次访问时 |
- **手动强制刷新**（改了 action-auth.xml 或数据库菜单后想立即看到 dump）：
  1. 调小 `nop.auth.site-map.cache-timeout`（如 `1s`）并重启，或
  2. 调用 `DevTool__clearComponentCache`（清除所有组件/GraphQL/缓存，下次请求时重建并产出新 dump）
- `DevTool` 的调用方式见下方"DevDoc / DevTool"。
- 详见 `./auth-and-permissions.md` 的"site-map 加载时机与调试 dump"。

`_dump/` 是调试期临时输出目录，不是源码目录：

1. 不要手工修改 `_dump/` 下文件。
2. 不要把 `_dump/` 当成常规质量修复目标。
3. 需要修复 `_dump` 中看到的问题时，回到源模型、Delta、保留层文件或模板，再让 debug 输出自动刷新。

### `_dump` 清单（manifest.json）

应用启动序列结束时，若 dump 根目录已存在实际产物，平台会在 `_dump/{appName}/manifest.json`（或 `nop.core.resource.store.dump-root-dir` 对应的根目录）生成机器可读清单，回答“`_dump` 里有哪些文件、每个文件对应的源 VFS 路径是什么、该路径归属哪一层”。清单只读取已有 dump，不触发任何 dump；它不新增调试门控：GraphQL schema 等由其它开关产生的 dump 同样会被列出。没有 dump 时不会创建目录或清单。

字段：

| 字段 | 说明 |
|---|---|
| `formatVersion` | 清单格式版本（当前 `1`）；加性字段不升版本 |
| `entries[]` | dump 文件条目，按 `dumpPath` 升序 |
| `entries[].dumpPath` | 相对 dump 根目录的路径（以 `/` 起始） |
| `entries[].sourcePath` | 由 dump 路径逆映射得到的源 VFS 路径（dump 路径把 `:` 写作 `__`；只有前缀是已注册名字空间时才还原） |
| `entries[].effectivePath` | 层归属解析时实际命中的资源路径；不可解析为 `null` |
| `entries[].layer` | 差量层 id；非差量来源或不可解析为 `null` |
| `entries[].layerKind` | `base` / `delta` / `tenant` / `namespace` / `unresolved` / `inconsistent` |
| `skipped[]` | 被跳过的树节点及原因（`symbolic-link`、`not-regular-file`、`not-exists`、`unreadable`、`children-unreadable`） |

`layerKind` 的解释：

- `delta`：`effectivePath` 来自差量层，`layer` 是按查找优先级命中的第一个层 id。
- `base`：命中基础层（或不存在差量层）。
- `tenant`：租户层；它不是差量层，`layer` 恒为 `null`。
- `namespace`：源路径带非 dump 名字空间（如 `classpath:`），自身就是有效路径。
- `unresolved`：源路径在当前 VFS 中不存在（合成路径、已删除资源或逆映射歧义）；**不是** base。
- `inconsistent`：有效路径上的层不在当前差量层快照中（层集合已变化或配置不一致）；`effectivePath` 保留为证据。

清单是**观测时刻的索引**，不是实时状态：启动后懒加载产生的 dump 不会自动进入清单，需要最新结果时重新生成。清单不含时间戳，也不保证跨进程并发写时条目不丢失（最后写者胜）。`manifest.json` 本身不出现在条目中。完整契约以 AI 开发记录区的 `_dump` manifest owner design 为准，本页只保留使用面。

### 属性来源追踪

`_dump` 输出的核心价值不仅是看"最终长什么样"，更重要的是**通过 XML 注释记录每个节点和属性的实际来源源码位置**。格式如下：

```xml
<!--LOC:[17:6:0:0]/nop/auth/orm/_app.orm.xml-->
<domains>
    ...
</domains>

<!--LOC:[41:10:0:0]/nop/auth/orm/_app.orm.xml
 @name=[370:56:0:0]/nop/orm/xlib/orm-gen.xlib#/nop/auth/orm/app.orm.xml
-->
<entity name="io.nop.auth.dao.entity.NopAuthUser" ...>
```

含义：
- `<!--LOC:[行:列:0:0]/vfs路径-->`：该节点的来源文件和位置
- `@属性名=[行:列:0:0]/vfs路径`：某个属性的来源与节点主体不同时，单独标注该属性来自哪个文件（例如节点来自 `_app.orm.xml`，但 `name` 属性由 `x:gen-extends` 中的 `orm-gen.xlib` 生成）

通过 LOC 注释可以定位：
1. 某个 Delta 到底有没有生效——看 LOC 注释中的路径是否指向 Delta 文件。
2. 某个值是被哪一层覆盖的——看 LOC 路径指向的是基础模型、`x:gen-extends` 产物（`.xlib#`）还是 Delta 文件。
3. 合并顺序是否正确——结合 `./xdef-and-xdsl.md` 中的合并链理解覆盖关系。

也可以在单个模型根节点设置 `x:dump="true"` 打印合并过程的中间结果（不仅是最终结果）。

### `_dump` 中的 GraphQL schema

`nop.graphql.dump-schema-enabled=true` 且应用启动完成后，`_dump/{appName}/nop/main/graphql/schema.graphql` 会包含完整的 GraphQL schema 定义（SDL 格式）。该开关默认关闭，与 `nop.debug` 相互独立：`nop.debug` 只影响下面的运行时 `DevDoc__graphql`，不会产生这个文件。内容包括：

- 所有 Query / Mutation / Subscription 操作
- 所有 Object / Input / Enum / Interface / Scalar 类型定义
- 所有类型字段、参数、返回值

这个文件只在 `nop.graphql.dump-schema-enabled=true` 时于启动过程中产生（默认关闭），与运行时 `DevDoc__graphql` 返回的内容一致（后者需要 `nop.debug=true`），但无需启动服务即可离线查看。

**典型用途：**
1. 确认某个字段/操作是否已注册到 schema 中
2. 对比不同模块版本间的 schema 差异
3. 作为 API 文档离线参考

## 页面生成调试

通过 REST 接口获取 view.xml 经过模板展开后的最终页面 JSON，用于验证页面配置是否正确：

```bash
curl -s "http://localhost:8080/p/PageProvider__getPage?path=/nop/code/pages/dashboard/main.page.yaml"
```

- `path` 参数为 `.page.yaml` 的 VFS 路径，不是 `.view.xml`。
- 只有存在 `.page.yaml` 入口文件的页面才能独立获取。view.xml 中的 `<simple>` 页面如果没有对应的 `.page.yaml`，只能被其他页面内嵌引用，无法独立访问。
- 返回的 JSON 即前端实际渲染用的页面 schema，可直接对比 view.xml 中的 grid 列、form 字段、action 配置是否正确生成了。
- **渲染模式相关**：应用默认即 Flux 渲染（`nop.web.render-mode=flux`），同一条路径返回 flux 格式 schema（`toolbar`/`footerToolbar` 数组等）；仅当显式配置 `render-mode=amis`（legacy 回退，已 deprecated）时返回 AMIS 格式（`body` 为 amis schema）。`/p/` GET 方式要求 `nop.debug=true` 或开发期配置；**运行时一律可用 `POST /r/PageProvider__getPage`，body 为 `{"path": "..."}`**（参数名是 `path`，不是 bizObjName/pageId）。

### 页面生成链路与单元测试

view.xml 到 JSON 的翻译由 `nop-web` 模块的 xpl 模板完成：

- **legacy AMIS 实现**（deprecated）：`_vfs/nop/web/xlib/web/*.xpl`（如 `web/grid_crud.xpl`）
- **Flux 实现**：`_vfs/nop/web/xlib/flux-web/*.xpl`（如 `flux-web/grid_crud.xpl`，被 `flux-web.xlib` 按渲染模式选择）

**两个实现同源同构**：`web/` 与 `flux-web/` 目录下同名模板一一对应，legacy amis 版是 flux 版的语义基准。**当不清楚 view.xml 中某个配置翻译到 flux JSON 后应该长什么样时，先读 `web/` 下同名模板**——flux 模板有意保持等价语义（如 `web/grid_crud.xpl` 的 `<bulkActions>`+`<itemActions>` 对应 `flux-web/grid_crud.xpl` 的 `<toolbar>` 数组 + batch 标记）。

**怀疑生成代码有 bug 时，在 nop-web 模块写单元测试验证**（先例）：

| 测试类 | 验证什么 |
| --- | --- |
| `io.nop.web.page.TestFluxNormalizeAction` | 加载 `/nop/web/xlib/flux-web.xlib` 直接调用 `NormalizeAction` tag，序列化断言输出 |
| `io.nop.web.page.TestFluxControlLib` | flux 控件库的 xpl 展开 |
| `io.nop.web.page.TestPageProvider` | `PageProvider__getPage` 整页 JSON 展开 |
| `io.nop.web.page.TestRenderModeSwitch` | 渲染模式切换（flux/legacy amis）行为 |

测试基类 `JunitBaseTestCase`（autotest）。**修改 `flux-web.xlib`（或其他 xpl 模板）后必须**：写/跑对应单测 → `mvn install -pl nop-frontend-support/nop-web`（及依赖它的模块）重新打包 → 依赖方（如 nop-app-erp）重建生效。

## Flux 页面三层定位法

页面问题先定层，再调试，不要直接从 DOM 现象跳到改配置：

| 层 | 位置 | 验证方式 |
| --- | --- | --- |
| 1. 配置层 | `*.view.xml` / `*.orm.xml`（应用仓库） | 读 XML 对照业务意图 |
| 2. 生成层 | nop-entropy `nop-web` 的 `flux-web.xlib` 模板 | `POST /r/PageProvider__getPage {path}` 抓最终 JSON 对照 view.xml |
| 3. 渲染层 | nop-chaos-flux 渲染器 + nop-chaos-next 宿主 | `window.__FLUX_DEBUG__` / monitor / 运行器探针（详见 nop-chaos-flux 仓库的 flux-guide 第 17 节 debugging） |

- JSON 缺东西 → 问题在配置层或生成层（上面「页面生成链路与单元测试」）
- JSON 有但 DOM 无 → 问题在渲染层，去 nop-chaos-flux 侧调试（其仓库自带 debug 文档与测试规范）
- 渲染层怀疑渲染器本身 → 在 nop-chaos-flux 写最小渲染测试复现，不要只靠浏览器观察

## DevDoc / DevTool

在 `nop.debug=true` 时，仓库会注册开发期调试能力。

最常用的是：

1. `DevDoc__beans`：查看最终启用的 bean。
2. `DevDoc__configVars`：查看配置变量。
3. `DevDoc__graphql`：运行时查看 GraphQL 文档（返回 SDL 格式文本）。
4. `DevTool__refreshVirtualFileSystem`：刷新虚拟文件系统。
5. `DevTool__clearComponentCache`：清理组件与 GraphQL 缓存。

**调用方式**（所有 `DevDoc__*` 和 `DevTool__*` 均支持以下两种方式）：

- **REST**：`POST /r/{BizModel}__{method}`，例如：
  - `curl -X POST "http://localhost:8080/r/DevTool__clearComponentCache"`
  - `curl -X POST "http://localhost:8080/r/DevDoc__graphql"`
- **GraphQL**：`POST /graphql`，例如：
  ```json
  {"query": "mutation { DevTool__clearComponentCache }"}
  ```

> `DevDoc__graphql` 返回 SDL 格式文本，可直接重定向到文件：`curl -s "http://localhost:8080/r/DevDoc__graphql" > schema.graphql`

### `_dump` vs DevDoc — 关系说明

| 机制 | 时机 | 内容格式 | 适用场景 |
|------|------|---------|---------|
| `_dump/{appName}/...`（XDSL/beans 模型） | 启动时自动产生 | XML + LOC 注释 | 追踪 Delta 合并来源、属性覆盖层 |
| `_dump/{appName}/nop/main/graphql/schema.graphql` | `nop.graphql.dump-schema-enabled=true` 时启动产生 | GraphQL SDL 文本 | 查看完整 schema 类型定义、操作列表 |
| `DevDoc__graphql` | 运行时按需查询 | GraphQL SDL 文本 | 运行时对比当前 schema、热加载后确认变更 |
| `DevDoc__beans` | 运行时按需查询 | XML | 运行时确认 bean 定义 |

- `_dump` 是静态快照，适合离线查看和对比。
- DevDoc 是动态查询，反映当前运行时状态（包括热加载/动态注册的变更）。
- **如果 `_dump` 中看不到预期内容，先确认 `nop.debug=true` 且应用已完成启动；GraphQL schema 是例外，需确认 `nop.graphql.dump-schema-enabled=true`。**

## 常见定位路径

### Bean 注入失败

先排查：

1. `@Inject` 字段是不是 `private`。
2. 目标 bean 是否真的被装配进最终 `merged-app.beans.xml`。
3. 是否被条件 bean、profile 或测试 beans 覆盖。

### Delta 不生效

先排查：

1. 文件路径是否在 `_vfs/_delta/{deltaDir}/...`。
2. 是否使用了正确的 `x:extends` / `x:override`。
3. `_dump` 中的最终模型是否已经出现你的变更。
4. `_dump` 中 LOC 注释的路径指向哪个文件——如果指向的不是 Delta 文件，说明被其他层覆盖了。检查合并顺序（见 `./xdef-and-xdsl.md` 的合并链）。

### 新文件没被运行时看到

已有文件修改通常能触发依赖失效；但新文件有时需要显式刷新 VFS。

可优先：

1. 使用 DevTool 的刷新能力。
2. 重新启动应用。
3. 再检查 `_dump` 或最终加载结果。

### 页面或标签修改看起来没生效

先区分：

1. 你改的是源模型还是生成物。
2. 页面文字是否又被 i18n key 覆盖。
3. 视图是否来自 `_gen` 输出而不是保留层文件。

### TOPM 图标没按预期生成

先区分：

1. 你要的是模块级 TOPM icon，还是实体级 SUBM icon。
2. 模块级 icon 看 source `model/*.orm.xml` 根 `<orm ext:icon>`，不要只看 `entity ext:icon`。
3. 先检查 `*-meta` 下的 `/{moduleId}/model/module-meta.json` 是否已经带上 `icon`。
4. 再检查 `*-web` 下生成的 `_*.action-auth.xml` 是否读取到 `moduleMeta.icon`，未配置时会回退到 `ion:grid-outline`。

## 日志与异常

1. Java 代码默认用 SLF4J。
2. 调试时优先读取异常里的 `SourceLocation` 和 XLang 堆栈。
3. 如果只是想确认配置/bean/schema 的最终状态，先看 `_dump` 和 DevDoc，不要一开始就盲目加日志。

### SQL 语句日志（logger `io.nop.dao.sql`）

所有 SQL 语句日志（执行的 SQL 文本、耗时、批处理结果、分页 SQL 转储，日志码 `nop.jdbc.run` / `nop.jdbc.executeUpdate` / `nop.jdbc.execute-batch-success` 等）通过**专用 logger `io.nop.dao.sql`** 以 **INFO 级别**输出，**缺省打印**。该 logger 与应用类 logger 相互独立（类似 Hibernate 的 `org.hibernate.SQL` 机制），因此可以单独控制而不影响应用其他日志。

高吞吐场景下需要关闭 SQL 日志时，在日志配置（如 logback.xml）中单独调高该 logger 的级别即可：

```xml
<logger name="io.nop.dao.sql" level="WARN"/>
```

说明：

- 该配置只影响 SQL 语句日志，不会影响 `io.nop.dao.jdbc` 等其他 logger。
- 无需改动任何应用配置属性；如需临时排查，也可以在线上通过日志管理接口动态调整该 logger 级别。
- 对应实现：`JdbcHelper.SQL_LOG`（nop-dao），测试参见 `TestSqlLogSwitch`。

### 指标与统计（GlobalStatManager / ORM-DAO metrics）

- `GlobalStatManager`（JVM 级单例，`nop-core`）：按 SQL 文本聚合 `JdbcSqlStat`（执行次数/成功/失败、平均/最大耗时、并发、batch、fetch/update 行数、直方图、`lastSlowParameters`）；`getAllJdbcSqlStat(orderByAvgTime)` / `clear()`；容量 `nop.core.stat.sql-cache-max-size`（默认 1000）。
- `DaoMetricsImpl`：同时写 Micrometer（`GlobalMeterRegistry`）与 `GlobalStatManager`；`IOrmMetrics` 提供 session/load/save/update/delete 计数；`ITransactionMetrics` 提供事务 open/success/failure。
- **现状边界**：`lastSlowParameters` 无生产 setter，慢查询捕获尚未接线；无 N+1 检测、SQL 审计、OTel tracing（全仓无 OTel 依赖）。这些缺口与补全方向见 `observability-defaults.md`。

## 免打包调试启动（IDEA 式 classpath 运行）

调试态不生成应用 jar：应用 classes 直接来自模块 classes 输出目录，依赖以只读方式解析成有序 classpath。由 `ib classpath --format argfile` 生成 Java argfile（JEP 293）规避 Windows 命令行长度限制；启动/停止由 `~/nop-ib/bin/ib-run-dev` 薄脚本维护 PID，不是 nop-ib 的构建作业。

```bash
# Spring Boot：runtime classpath + 可选 JDWP 调试端口
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo io.nop.demo.spring.SpringDemoMain \
    --debug-port 5005 --port 8080

# Quarkus：复用既有 fast-jar（augmentation 唯一允许的预打包），启动前只读预检
~/nop-ib/bin/ib-run-dev nop-demo/nop-quarkus-demo io.nop.demo.quarkus.QuarkusDemoMain \
    --framework quarkus --port 8080

~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --status
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --restart
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --stop
```

要点：

- Spring 的 classpath 必须含 `runtime` 作用域依赖（如 metrics exporter），否则启动期 `NoClassDefFoundError`；
- 两个框架都必须从**干净 cwd** 启动，否则 `src/main/resources/_vfs` 会被扫成文件资源并与 jar 内资源冲突（`nop.err.core.resource.duplicate-vfs-resource`）；
- Quarkus 预检确认 `quarkus-run.jar`、`generated-bytecode.jar`、`quarkus-application.dat` 存在且未比源码/pom 更旧，不满足时须重跑 augmentation；
- PID、日志、argfile、端口记录位于 `<仓库根>/_tmp/nop-ib/dev/<module>/`；`ib classpath` 单独调用见 `./incremental-build.md`。

## 启动与调试 Quarkus 应用

Nop 平台的 `*-app` 模块基于 Quarkus。以 `nop-code-app` 为例：

### 前提：构建

`nop-code` 已包含在根 `pom.xml` 的 `<modules>` 中，可以直接从根目录构建：

```bash
./mvnw clean install -pl nop-code -am -DskipTests -T 1C
```

其他在根 `pom.xml` `<modules>` 中的模块（如 `nop-auth-app`）可以直接从根目录构建。

### java -jar 启动

```bash
cd nop-code/nop-code-app
java -Dquarkus.profile=dev -jar target/quarkus-app/quarkus-run.jar
```

指定端口：`-Dquarkus.http.port=9090`

### Maven quarkus:dev（支持热重载）

```bash
cd nop-code/nop-code-app
../../mvnw quarkus:dev -Dquarkus.profile=dev
```

指定端口：加 `-Dquarkus.http.port=9090`

### dev profile 的作用

`-Dquarkus.profile=dev` 激活 `%dev` 配置段，典型配置：

```yaml
"%dev":
  nop:
    core:
      resource:
        check-duplicate-vfs-resource: false  # 开发模式跳过 VFS 重复资源检查
    debug: true
```

### 跳过登录认证

引入了 `nop-auth-web` 的应用默认要求登录才能访问 `/graphql`、`/r/*` 等服务路径。开发调试时可通过配置跳过：

启动参数：`-Dnop.auth.service-public=true`

或在 `application.yaml` 的 `%dev` 段中：

```yaml
"%dev":
  nop:
    auth:
      service-public: true
```

`service-public=true` 时，未登录访问服务路径会自动创建 `sys` 用户上下文，不返回 401。

另一种方案是从 pom.xml 移除 `nop-auth-web` 和 `nop-auth-service` 依赖，完全去掉认证过滤器，但同时失去用户管理和登录页。

### 验证启动成功

```bash
curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/
# 返回 200 即启动成功
```

同样的模式适用于仓库中所有 Quarkus 应用模块（`nop-quarkus-demo`、`nop-auth-app` 等），替换路径即可。

## 测试失败调试铁律

### 第一步永远是看完整堆栈

**不猜，先看证据。** 这是最重要的原则。

当测试失败时：

1. **读 surefire 报告**：`{module}/target/surefire-reports/{TestClass}.txt` 包含完整堆栈
2. **从最内层 `Caused by` 往外读**：最内层是真正出错的地方，外层是传播链
3. **关注 `at` 行中的文件名和行号**：直接跳到源码对应行

### 反面教材（真实案例）

测试返回 `status=-1`，排查过程走了以下弯路：

| 猜测方向 | 耗时 | 结果 |
|---------|------|------|
| 命名转换 `addCart` → `addToCart` | 30分钟 | 无关 |
| classpath 缓存问题 | 20分钟 | 无关 |
| `mvn clean` vs `mvn test` 差异 | 20分钟 | 无关 |
| xbiz/xmeta 配置问题 | 15分钟 | 无关 |
| **最终看堆栈：`findFirst(query, null, null)` 传了 null context** | **5分钟** | **根因** |

堆栈直接显示了 `CrudBizModel.prepareFindPageQuery:381` → `context.getDataAuthChecker()` NPE，追溯到 `findUserCartByProduct` 方法把 null 传给了 `findFirst` 的 context 参数。

### 正确的排查顺序

```
1. 看 surefire 报告完整堆栈（1分钟）
2. 定位最内层异常类型和消息（30秒）
3. 看 at 行的源码位置（30秒）
4. 如果堆栈不够，加 System.out 打印 response（2分钟）
5. 只在堆栈信息不足时才扩大排查范围
```

### 常见测试失败模式

| 现象 | 根因 | 排查方式 |
|------|------|---------|
| `status=-1` | 业务异常或 NPE | 看 surefire 报告的完整堆栈 |
| `ApiResponse.getData() is null` | 业务方法抛异常，GraphQL engine 返回错误响应 | 先看 `result.getMsg()` 和 `result.getCode()` |
| `ClassNotFoundException` | 依赖版本不匹配或 surefire classpath 问题 | `mvn clean` 后重新编译 |
| `BizObject not support action` | BizModel 方法名与 xbiz 生成的 action 名不匹配 | 检查 `_dump/` 中 xbiz 的 action 列表 |
| `context is null` NPE | 私有辅助方法没传 `IServiceContext` 参数 | 检查 `findFirst`/`findList` 等 CrudBizModel 方法的 context 参数 |
| IoC 启动失败 `create-bean-fail` | BizObject 初始化时发现不存在的 tryMethod 或方法 | 检查 `_dump/` 中 xbiz 的 action 配置，确认 BizModel 有对应方法 |

### 快速获取错误信息的技巧

在测试中加打印（仅调试时用，提交前删除）：

```java
ApiResponse<?> result = graphQLEngine.executeRpc(ctx);
if (result.getStatus() != 0) {
    System.out.println("ERROR: status=" + result.getStatus()
        + ", code=" + result.getCode()
        + ", msg=" + result.getMsg());
}
```

surefire 的 stdout 输出在 `{module}/target/surefire-reports/{TestClass}-output.txt`。

### E2E（flux-test）调试铁则

**不要猜断言为什么失效。第一步永远是取浏览器侧证据看页面实际渲染状态。**

- flux-test 下用 `nop-entropy-e2e/tests/e2e/flux/_shared.ts` 的 `retryEvalTrue` / `safeEvaluate` 轮询页面状态；console/error 门禁用 `ft.errors()` + 内核 `queryEvents({ kind: 'error' })` 重建（运行历史：`<base-url>/__flux_test__`）。
- **常见陷阱**：
  - 侧边栏加载成功 ≠ 主内容区渲染完成。必须检查主内容区是否有 error boundary。
  - React error boundary 的文字信息直接出现在 DOM 中，页内读取 DOM 可精确捕获当前页面内容。
  - 不要依赖控制台无报错来判断页面正常——必须显式经错误通道断言，无守卫的调试 spec 会假绿。
- 详细排错条目见 `e2e-testing-troubleshooting.md`；flux-test 运行面约定见 `e2e-testing.md` 末节。

### CrudBizModel 方法调用必须传 context

`CrudBizModel` 的 `findFirst`、`findList`、`findPage` 等方法内部会调用 `context.getDataAuthChecker()`。在私有辅助方法中调用这些方法时，**必须把 context 透传下去**，不能传 null：

```java
// 错误
private LitemallCart findByProduct(String userId, String productId) {
    return findFirst(query, null, null); // NPE!
}

// 正确
private LitemallCart findByProduct(String userId, String productId, IServiceContext context) {
    return findFirst(query, null, context);
}
```

## XLang 在线调试（WebSocket 网关 + REPL）

浏览器端在线调试 XLang 脚本的能力由 `nop-dev-tools/` 模块组承载（xlang-web-debugger roadmap items 1-23，2026-10-18 全部完成）。设计权威：ai-dev/design/xlang-web-debugger/ 设计目录（00-overview 总纲 ~ 07-repl-security REPL 安全详设，平台内部文档——按 docs-for-ai 边界规则不直接链接）。

**启用开关**（均默认关闭）：

- `nop.xlang.debugger.enabled`——调试引擎（会话路由执行器）。
- `nop.xlang.debug-web.enabled`——WS 网关 + REPL 服务（`DebugWebServerConfig` 初始化门）。

租约/日志/REPL 参数族（lease ttl/renew/grace、log batch/flush、repl timeout/bytes/concurrent/whitelist、watch eval-timeout 等 11 键）以 `XLangDebuggerConfigs` 为准；开关矩阵见上述设计目录 00-overview 的 §3.3（租约参数表见 02-lease-lifecycle、REPL 限制见 07-repl-security）。

**端点**（由宿主 web 适配器绑定，quarkus 与 spring 双 twin）：

- WS `/ws/xlang-debugger`——D1 JSON-RPC 协议（握手鉴权经 `nopDebugToken` 查询参数；浏览器原生 WS 无自定义头；`session.open` 需权限码 `nop/xlang/debug/DebugSession`，无权限拒绝并以 4403 关闭——权限校验器缺失时 fail-closed 同款拒绝）。
- HTTP `/r/nop-xlang-debug/compile`、`/r/nop-xlang-debug/execute`——在线 REPL（编译诊断 / 受控执行：属主校验、AST 级 import 白名单默认拒绝（`nop.xlang.debug-web.repl.import-whitelist`，空=拒绝一切 import）、编译面禁用清单（RegExp/正则字面量/inject/loadDslModel/loadDeltaJson/Promise）、审计日志（含 denied 拒绝路径）、超时与并发门控；未鉴权不开放）。watch 求值（getExprValue/expandExprValue）同一沙箱校验 + deadline 窗口（`nop.xlang.debug-web.watch.eval-timeout-ms` 默认 5000）。

**前端消费**：flux 前端 `@nop-chaos/flux-xlang-debug` 包提供装配组件（schema type `xlang-debug-editor`，经 `registerXlangDebugEditorRenderers` 注册；bundle 交付形态为懒加载异步 chunk）。使用说明见 flux 仓 flux-bundle 包 README 的「XLang online debug editor」小节与 flux 仓 renderer-lazy-loading 架构文档（nop-chaos-flux 仓内文档，本仓不做跨仓链接）；演示页 = flux playground `#/xlang-debug`。

**后端场景蓝本**：`nop-dev-tools/nop-xlang-debug-web` 测试树 `DebugDemoTask`（双 xpl step 任务资源）+ `TestXdslTaskDebugFullChain`（WS 网关全链集成测试：断点→挂起→求值→单步→放行→完成），是业务 XDSL 资源接入在线调试的参考形态。

**关键源码锚点**：`04-reference/source-anchors.md` DBG-006 ~ DBG-013（网关帧分发/初始化门/会话管理/执行器路由/REPL 服务与守卫/日志管道/端点适配器）。

## 相关文档

- `../03-runbooks/debug-codegen-and-generated-files.md`
- `./ioc-and-config.md`
- `./testing.md`
- `../04-reference/source-anchors.md`

## Flux DevTools 网关

前端低代码渲染器（nop-chaos-flux）调试内核与 Java 平台的服务端通道，模块 `nop-dev-tools/nop-devtools-gateway`：M0 冻结协议（RPC envelope / 拦截帧 / 会话）的 Java 承载面。架构决策与权限位矩阵见模块内 javadoc（`DevToolsGatewayRuntime` / `DevToolsPermissions` 类注释）。协议 canonical schema 在 nop-chaos-flux 仓库 `packages/nop-debugger/protocol/`；开关 `nop.devtools.gateway.enabled` 默认关闭。
