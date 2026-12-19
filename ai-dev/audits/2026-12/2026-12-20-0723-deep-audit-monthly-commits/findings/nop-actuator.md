# nop-actuator 审查结果

## 范围与覆盖
- 读取的 patch 文件：`html/modules/nop-dev-tools_nop-actuator.patch`（6208 行，已分 5 块完整读完；对应 HEAD 提交 `4880c5a391`、`d06fb39e74`）
- 补充核对的 HEAD 文件：`app-actuator.beans.xml`、`app.module.yaml`、`pom.xml`、`nop-dev-tools/pom.xml`、`BeanConditionEvaluator.java`、`beans.xdef`（if-property 语义）、`IRateLimiter`/`DefaultRateLimiter`/`LocalCache`、`IUserContext`、`IConfigProvider`、`XNodeParser`、`src/test/**`（30 个测试类）
- 未覆盖/跳过：测试代码仅抽查断言意图，未逐行评审；`ai-dev/` 设计文档未核对（不在本批次范围）

## Findings

### [Major] F-nop-actuator-01 `model` 端点可读取任意 VFS 根路径文件，`/_` 黑名单无法保护 classpath 根下的配置文件
- 位置：`nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/support/ActuatorPathHelper.java:56-58`；读取点 `collect/ActuatorModelCollector.java:252-262`
- 证据：
  ```java
  // ActuatorPathHelper.normalizeVirtualPath
  String normalized = "/" + String.join("/", segments);
  if (normalized.startsWith("/_"))
      throw new NopException(ERR_ACTUATOR_INTERNAL_PATH_NOT_ALLOWED).param(ARG_PATH, normalized);
  return normalized;
  // ActuatorModelCollector.fillTextContent
  read = TextLimitReader.read(resource.getInputStream(), cap);
  ActuatorRedactor.RedactionResult<String> redacted = VIEW_XML.equals(view)
          ? redactor.redactXml(read.getText()) : redactor.redactText(read.getText());
  ```
- 问题：路径校验只拦截「以 `/_` 开头」和 `..`/`:`/`\`，其余任何绝对 VFS 路径都放行。classpath 根下的 `application.yaml`/`bootstrap.yaml`（VFS 路径 `/application.yaml`）与各模块的 `*-datasource.beans.xml`（如 `/nop/orm/beans/...`）都不以 `/_` 开头，管理员开启 `nop.actuator.endpoint.model.content-enabled=true` 后，`view=text` 即可返回全文。`redactText` 只做 value-shape 规则：`client-secret: xxx` 这类 `key=value` 形态会被 INLINE_CREDENTIAL 规则遮蔽（已验证 `nop-spring-demo/application.yaml:8` 形态），但 YAML 中独立的值行（`password:\n    xxx`）、`accessKey: AKIA...`（无 `=`）、base64 编码的 keystore、私钥文件、`.pem`/`.p12`/`.env` 等均原样返回。这是「按路径名黑名单」而非「按允许清单放行」，与同模块 Redactor 注释中「Deterministic, over-masking」的设计取向不一致。
- 建议：改为白名单：(1) `model` 端点只允许 `componentManager.getModelConfigByModelPath(path) != null`（即注册过的模型类型）的路径读取内容，或至少只允许 xdef 已注册的文件后缀；(2) 显式拒绝 `/application.*`、`/bootstrap.*`、`/nop-config.*`、`*.beans.xml`、`*.yaml`/`*.yml`/`*.properties`、`*.pem`/`*.key`/`*.p12`/`*.env`；(3) 在 `ActuatorPathHelper` 增加单元测试覆盖这些路径（现有 `TestActuatorPathValidation` 仅测 `/_dump`、`/_tenant`、`/_internal`）。

### [Major] F-nop-actuator-02 `vfs`/`models(inventory)` 端点返回 `resolvedPath`（物理文件系统路径或 jar URL），泄漏服务器目录结构
- 位置：`collect/ActuatorVfsCollector.java:44,89`；`collect/ActuatorModelCollector.java`（`collectDetail` 中 `result.setResolvedPath(resource.getPath())` 与 `toEntry` 中 `entry.setResolvedPath(...)`）；`collect/ActuatorBeanCollector.java:126`
- 证据：
  ```java
  // ActuatorVfsCollector
  result.setResolvedPath(text(budget, root.getPath()));
  ...
  entry.setResolvedPath(text(budget, resource.getPath()));
  // ActuatorBeanCollector
  summary.setLocation(location == null ? null : text(budget, location.toString()));
  ```
- 问题：`IResource.getPath()` 对 classpath 目录返回形如 `file:/opt/app/classes/nop/...` 或 `jar:file:/opt/app/lib/nop-core-2.0.0.jar!/nop/core/...` 的物理路径；`SourceLocation.toString()` 同样包含物理路径。这些值没有经过 `redactor.redactValue`，也不受任何开关控制（`vfs` 端点 `MEDIUM` 敏感度，默认开启后即可读）。对后续攻击（路径猜测、版本指纹、目录遍历目标定位）有直接价值。设计 §7.8 把 `resolvedPath` 列为返回字段，但未区分「VFS 标准路径」与「物理路径」。
- 建议：(1) `resolvedPath` 只在 `AppConfig.isDebugMode()` 或新增 `nop.actuator.expose-resolved-path=false`（默认关）子开关下返回，否则返回 `null`；(2) 或返回脱敏形式：把物理前缀替换为 `<classpath>`/`<jar>` 占位符，仅保留 VFS 相对部分；(3) `location` 字段同样处理（仅保留 `path:line` 中的 VFS 路径）。

### [Minor] F-nop-actuator-03 `config` 端点：值形态遮蔽的正则 `value.matches(".*\\b(...)\\s*=.*")` 为大小写敏感且仅识别 `=` 形态
- 位置：`collect/ActuatorConfigCollector.java:202`
- 证据：
  ```java
  if (value.matches(".*\\b(password|passwd|pwd|secret|token|access[_-]?key|api[_-]?key|credential)\\s*=.*"))
      return MASK_EMBEDDED_CREDENTIAL;
  ```
- 问题：此处与 `ActuatorRedactor.INLINE_CREDENTIAL`（`(?i)`、支持 `client_secret`、`encrypt_key`、引号值）规则重复且不一致：小写不匹配 `Password=`、`Token=`；`accessKey=`（无 `_`/`-`）不匹配。虽然 `shapeMask` 在此之前已调用 `redactor.redactValue` 判定是否「有变化」，实际遮蔽效果由 Redactor 决定，此方法只影响 `maskReason` 的分类，不会漏遮蔽——但两份相似规则是设计 E 类「重复实现」问题，且随 Redactor 演进会漂移。另：`value` 截断到 `maxValueLength`（`:181`）发生在遮蔽判定之后、但截断后不再复检——若密钥值在截断点之后才开始（如长 JSON 前 4096 字符无密钥、之后有），由于整值已被 `redactValue` 扫过，不会泄漏；此点已核对无问题。
- 建议：删除 `shapeMask` 中的本地正则，改为让 `ActuatorRedactor.redactValue` 返回 `(redactedValue, reason)` 的结构化结果，`config` 与 `BoundedJsonHandler` 共用。

### [Minor] F-nop-actuator-04 `ActuatorRateLimiter.cacheFor` 的双重检查读取 `cacheMaxKeys`（volatile）与 `limiters` 非同一快照；`destroy()` 与并发 `acquire` 存在竞态
- 位置：`security/ActuatorRateLimiter.java:33-37, 74-86, 60-62`
- 证据：
  ```java
  private LocalCache<String, DefaultRateLimiter> cacheFor(int maxKeys) {
      LocalCache<String, DefaultRateLimiter> cache = limiters;
      if (maxKeys == cacheMaxKeys)
          return cache;
      synchronized (this) {
          if (maxKeys == cacheMaxKeys)
              return limiters;
          LocalCache<String, DefaultRateLimiter> rebuilt = newCache(maxKeys);
          LocalCache<String, DefaultRateLimiter> old = limiters;
          limiters = rebuilt;
          cacheMaxKeys = maxKeys;
          old.destroy();   // 另一线程可能刚从旧 cache 取到 limiter 正要 tryAcquire
  ```
- 问题：(1) 快照顺序 `cache = limiters` 再读 `cacheMaxKeys`，若在两句之间发生重建，会返回旧 cache（其 `maxKeys` 与当前值不等）——下一请求会自愈，影响有限；(2) `old.destroy()` 后，持有旧 `DefaultRateLimiter` 引用的线程调用 `tryAcquire()` 的行为取决于 Guava `RateLimiter`，不会抛异常，故无崩溃风险；(3) `destroy()`（`:60`）无 `synchronized`，与 `cacheFor` 重建并发时可能 destroy 新 cache 后又被重建覆盖。此 bean 由 IoC 管理，生命周期结束时并发请求概率极低。
- 建议：把 `limiters` 与 `cacheMaxKeys` 合并为单个不可变 `volatile Holder` 字段，一次读取保证一致；`destroy()` 加 `synchronized`。

### [Minor] F-nop-actuator-05 `NopActuatorModelCollector.errorInfo` 把底层异常 `getMessage()` 前 200 字符原样返回给调用方
- 位置：`collect/ActuatorModelCollector.java:416-419`
- 证据：
  ```java
  String message = e.getMessage() == null ? "" : e.getMessage();
  if (message.length() > 200)
      message = message.substring(0, 200);
  return new NopActuatorErrorInfo(code, message);
  ```
- 问题：`loadComponentModel` 解析失败时 `NopException.getMessage()` 常包含文件物理路径（`SourceLocation`）、xdef 路径、片段内容；`catch (Exception e)`（`:157`）还会吞 `IOException`/`RuntimeException` 并以 `nop.err.actuator.read-failed` 返回其消息。模型类注释「Error information safe to return to a caller (design §6.4): ... no stack trace and no file content」仅保证无堆栈，未对消息做路径脱敏。仅 `view=json` + content-enabled 时触发，且需管理员。
- 建议：`errorInfo` 对 `message` 调用 `redactor.redactValue` 并用正则去除 `file:`/`jar:file:` 前缀；非 `NopException` 统一返回固定英文消息（如 "Failed to load model"），不透传 `e.getMessage()`。

### [Minor] F-nop-actuator-06 配置项缺少启动期校验：负数 `max-page-size`/`default-page-size` 与 `maxBytes` 上限只在运行时被 clamp 或抛错
- 位置：`support/ActuatorRuntime.java:63-70`（`clampLimit`）、`ActuatorConfigs.java:36-41`
- 证据：
  ```java
  int effectiveMax = Math.max(1, Math.min(CFG_ACTUATOR_MAX_PAGE_SIZE.get(), endpointMax));
  int requested = limit == null ? CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get() : limit;
  int clamped = Math.max(1, Math.min(requested, effectiveMax));
  ```
- 问题：`default-page-size` 被配成 0 或负数时静默 clamp 到 1 并打出 `limit-clamped` 警告，配置错误不可见；`max-response-bytes`/`max-model-bytes` 为 0 或负数时 `new OutputBudget` 抛 `invalid-argument`，但只在第一次请求时暴露。rate-limit 两项已在每次 `acquire` 时校验（好）。属 E 类「可配置项是否可校验」。
- 建议：在 `ActuatorRuntime` 构造函数（或 `@PostConstruct`）集中校验所有数值配置 > 0 且 `default <= max`，失败时 fail-fast 抛 `ERR_ACTUATOR_INVALID_ARGUMENT`。

### [Nit] F-nop-actuator-07 `ActuatorConstants.ADMIN_ROLES`/`isAdminRole` 与 `ActuatorAccessGuard` 内联判断重复
- 位置：`ActuatorConstants.java:24, 84-86`；`security/ActuatorAccessGuard.java:39`
- 证据：
  ```java
  // ActuatorAccessGuard
  if (!(user.isUserInRole(ROLE_ADMIN) || user.isUserInRole(ROLE_NOP_ADMIN)))
  // ActuatorConstants (未被 guard 使用)
  static boolean isAdminRole(String role) { return ROLE_ADMIN.equals(role) || ROLE_NOP_ADMIN.equals(role); }
  ```
- 问题：管理员角色集合有四处表达：`ADMIN_ROLES` 列表、`isAdminRole()`、guard 内联 `||`、以及各端点 `@Auth(roles = "admin,nop-admin")` 字符串。`isAdminRole` 仅被测试使用。
- 建议：guard 改为遍历 `ADMIN_ROLES`；删除 `isAdminRole` 或让 `@Auth` 的 roles 字符串由测试断言与 `ADMIN_ROLES` 一致（现有 `TestActuatorEndpointRegistry` 可能已覆盖，可核对后保留一处）。

### [Nit] F-nop-actuator-08 `ActuatorCursor.sha256Hex` 抛裸 `IllegalStateException`
- 位置：`support/ActuatorCursor.java:109`
- 证据：
  ```java
  } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
  }
  ```
- 问题：SHA-256 在所有 JVM 必存在，此分支不可达；但按项目约定（模块内禁止裸 `RuntimeException` 子类，应使用 `NopException`）属偏差。消息为英文，符合要求。
- 建议：改为 `new NopException(ERR_ACTUATOR_INVALID_CURSOR, e)` 或 `ExceptionHelper.adapt`。

## 已核对无问题项
- **默认关闭（opt-in）**：`app-actuator.beans.xml:12-16` 的 `nopActuatorRuntime` 由 `<if-property name="nop.actuator.enabled"/>` 门控；`beans.xdef:134` 与 `BeanConditionEvaluator.checkProperty:324-343` 确认 `enableIfMissing=false`、`enableIfDebug=false`，值缺失时返回 `false`（fail-closed，debug 模式也不会自动开启）。8 个端点 bean 均同时要求 `<on-bean>nopActuatorRuntime</on-bean>` + 各自 `if-property`，配置键由 `ActuatorConstants.endpointConfigKey` 统一派生，与 `beans.xml` 中字面量一致（`capabilities`/`models`/`model`/`beans`/`config`/`graphql-schema`/`graphql-operations`/`vfs`）。
- **鉴权 fail-closed**：`ActuatorAccessGuard.requireAdmin` 顺序为 无用户→`NO_AUTH`、无 `IActionAuthChecker`→`NO_AUTH_CHECKER`、非 admin/nop-admin→`PERMISSION_DENIED`；不依赖 `nop.auth.enable-action-auth`（测试 `TestActuatorAccessGuardAuthEnabled`/`...AuthEnabled` 两套均覆盖）。`IUserContext.get()` 直接读 `ContextProvider` 属性，无隐式匿名用户。`AbstractNopActuatorEndpoint.execute` 在 body 之前强制 guard→rate limit→budget，无绕过路径。
- **无写操作**：所有端点均为 `@BizQuery`（`TestActuatorReadOnlySurface`/`TestOnlyQueriesNoMutations` 断言）；`collectSchema` 对 `GraphQLDocument.deepClone()` 后再清默认值，不触碰共享文档；`BoundedJsonHandler` 只读流式输出。
- **路径穿越**：`normalizeVirtualPath` 拒绝 `..`、`:`、`\`、相对路径；`validateDumpPath`（P1，尚未注册 bean）同样拒绝。`collectTree` BFS 以 `vfs.getChildren` 返回的 `resource.getName()` 拼接，不接受用户提供的子路径名。深度 `Math.max(1, Math.min(value, maxDepth))` 只降不升。
- **资源上限**：`OutputBudget.consumeText` 按 UTF-8 字节与码点边界截断；`TextLimitReader.read` 不越过 `maxBytes`，`validUtf8PrefixLength` 处理半字符；`collectTree` 受 `maxEntries` 限制并置 `truncated`。`rate-limit.max-keys` 限制 limiter 缓存条目数（1 小时 expireAfterAccess）。
- **敏感信息遮蔽**：`ActuatorRedactor` 名称匹配（分段窗口 + `StringHelper.isSecretVar` 子集）与值形态（PEM/JWT/`@sec:`/`v1:`/URL userinfo/内联 credential）双层；`config` 端点遮蔽时同时丢弃 value 与 defaultValue（`MASK_SECRET_NAME` 分支）；`BoundedJsonHandler` 对 secret key 的 object/array 值整体 `suppressDepth` 抑制。`graphqlSchema` 清除参数默认值。`capabilities` 仅返回能力标志与限制数值，不返回密钥。
- **XML 解析 XXE**：`XNode.parse` 走自研 `XNodeParser`（字符扫描器），不解析外部实体、不发起网络/文件请求。
- **未误注册到生产**：模块仅由 `nop-dev-tools/pom.xml:27` 聚合；grep 全仓 `application.yaml`/`beans.xml` 无任何地方默认设置 `nop.actuator.*=true`。
- **NopIoC 注入可见性**：两处 `@Inject` 均为 `protected`，无 `@Inject private`；无 `@Value`/`@Component`/`@Aspect`。
- **错误处理**：全部使用 `NopException` + `ErrorCode`（`NopActuatorErrors`，英文模板、参数名受限）；仅 F-08 一处裸 `IllegalStateException`。错误码 `@Locale("zh-CN")`，消息英文。
- **生成文件**：98 个变更文件中无 `_` 前缀 Java/XML（`_vfs/` 目录名是 VFS 挂载点约定，非生成文件；`_module` 为空标记文件）。
- **导入分组**：抽查 8 个文件，均按 `io.nop.*` → `jakarta.*` → `java.*` 分组、静态导入置末。
- **测试覆盖**：30 个测试类覆盖 guard、gating（默认关/单端点/L2）、redactor、rate limiter、path validation、registry anti-drift、分页边界；安全相关测试充分。

## 统计
- Blocker: 0, Major: 2, Minor: 4, Nit: 2
