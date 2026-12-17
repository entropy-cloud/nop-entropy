# 认证与权限控制

Nop 平台的认证和权限控制分为三层：HTTP 路径认证、操作权限、数据权限。

## 默认结论

1. HTTP 路径认证由 `nopAuthFilterConfig` bean 控制，默认静态资源（js/css/html 等）全部公开。
2. 操作权限由 `nopActionAuthChecker` 控制，默认关闭（`nop.auth.enable-action-auth=false`）。
3. 数据权限由 `nopDataAuthChecker` 控制，自动附加到查询条件中。
4. 开发调试时可用 `-Dnop.auth.service-public=true` 跳过认证。

## HTTP 路径认证

### 判定逻辑

`AuthFilterConfig#isPublicPath(path)` 的判定顺序：

1. 匹配 `publicPaths` → 公开
2. 匹配 `loginUrl` → 公开
3. 匹配 `authPaths` → 需要认证
4. 都没匹配 → 取 `defaultPublic` 值（默认 `true`；配置键全集与默认值表以 `03-modules/nop-auth.md` 为准）

**关键**：`defaultPublic=true` 意味着所有不在 `authPaths` 中的路径都公开访问。这是为了让静态资源（前端 js/css/html/images 等）无需登录即可加载。

### 路径模式

| 模式 | 含义 | 认证要求 |
|------|------|---------|
| `/graphql*` | GraphQL 端点 | 需认证 |
| `/r/*` | REST API（BizModel 方法） | 需认证 |
| `/p/*` | 指定 contentType 的内容 | 需认证 |
| `/f/*` | 文件上传下载 | 需认证 |
| `/jsonrpc` | JSON-RPC 调用 | 需认证 |
| `/px/*` | 分布式服务代理 | 需认证 |
| `/r/LoginApi_*` | 登录相关 API | 公开 |
| `/q/health*`、`/q/metrics*` | 健康检查、指标 | 公开 |
| 其他所有路径 | 静态资源 | 公开 |

模式使用 `*` 通配符（`StringHelper.matchSimplePattern`），不是正则。

### 新增公开路径

在 Delta 层覆盖 `nopAuthFilterConfig` bean：

```xml
<!-- _delta/default/nop/auth/beans/auth-service.beans.xml -->
<beans>
    <bean id="nopAuthFilterConfig" class="io.nop.auth.core.filter.AuthFilterConfig">
        <property name="defaultPublic" value="true"/>
        <property name="publicPaths">
            <list>
                <value>/r/LoginApi_*</value>
                <value>/q/health*</value>
                <value>/q/metrics*</value>
                <value>/r/MyPublicApi_*</value>
            </list>
        </property>
        <property name="authPaths">
            <list>
                <value>/graphql*</value>
                <value>/r/*</value>
                <value>/p/*</value>
                <value>/f/*</value>
                <value>/jsonrpc</value>
                <value>/px/*</value>
            </list>
        </property>
        <property name="servicePaths">
            <list>
                <value>/graphql*</value>
                <value>/r/*</value>
                <value>/p/*</value>
                <value>/f/*</value>
                <value>/jsonrpc</value>
                <value>/px/*</value>
            </list>
        </property>
        <property name="loginUrl" value="@cfg:nop.auth.login-url|/index.html#/login"/>
        <property name="logoutUrl" value="/r/LoginApi__logout"/>
        <property name="servicePublic" value="@cfg:nop.auth.service-public|false"/>
    </bean>
</beans>
```

### 新增前端静态资源目录

前端静态资源放在 `META-INF/resources/` 下，路径不在 `authPaths` 中，自动按 `defaultPublic=true` 公开。**不需要为新的前端目录额外配置匿名访问权限**。

## 开发调试配置

### 跳过登录认证

启动参数：`-Dnop.auth.service-public=true`

`servicePublic=true` 时，未登录访问服务路径会自动创建 `sys` 用户上下文，不返回 401。

> **安全契约（DR-1b）**：`sys` 是**匿名主体**——不分配任何角色，无法满足管理员/权限受限操作（配合 `nop.auth.skip-check-for-admin=false`）。`servicePublic` 路径**不再信任客户端 `nop-tenant` 头**，避免租户注入；默认 `tenantId=null`。仅当显式启用 `nop.auth.trust-forwarded-tenant=true` 时，才从可信反向代理的 `X-Forwarded-Tenant` 头采纳租户。

### 完全移除认证

从 pom.xml 移除 `nop-auth-web` 和 `nop-auth-service` 依赖，完全去掉认证过滤器。但同时失去用户管理和登录页。

### 关键配置项

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `nop.auth.http-server-filter.enabled` | `true` | 是否启用认证过滤器 |
| `nop.auth.service-public` | `false` | 服务路径是否免认证 |
| `nop.auth.login-url` | `/index.html#/login` | 登录页 URL |
| `nop.auth.enable-action-auth` | `false` | 是否启用操作权限检查 |
| `nop.auth.graphql.enable-audit` | `false` | 是否启用 GraphQL 审计日志 |
| `nop.auth.auto-refresh-token` | `true` | 是否自动刷新 token |
| `nop.auth.quarkus-dev-public` | (未设置) | 开发模式下公开 `/q/*` 路径 |

## 操作权限

### 概述

操作权限由 `nopActionAuthChecker` 控制，**默认关闭**（`nop.auth.enable-action-auth=false`）。

启用后，系统会检查用户角色是否拥有对应菜单/功能点的权限。菜单也会根据角色过滤，未授权的资源被标记为 DISABLED。

### action-auth.xml 结构

菜单和操作权限通过 `*.action-auth.xml` 文件声明为静态配置树。

**资源类型**：

| resourceType | 含义 | 用途 |
|-------------|------|------|
| `TOPM` | 一级菜单 | 侧边栏分组，显示为顶级菜单项 |
| `SUBM` | 子菜单 | 页面入口，对应一个后台管理页面 |
| `FNPT` | 功能点 | 细粒度权限（如查询、修改），挂载在 SUBM 下 |

**典型结构**：

```xml
<auth x:schema="/nop/schema/action-auth.xdef" xmlns:x="/nop/schema/xdsl.xdef">
  <site id="main">
    <resource id="my-module" displayName="我的模块" icon="shield"
              resourceType="TOPM" orderNo="10000" routePath="/my-module"
              component="layouts/default/index">
      <children>
        <resource id="NopAuthUser-main" displayName="用户管理" icon="user-round"
                  component="AMIS" resourceType="SUBM"
                  url="/nop/auth/pages/NopAuthUser/main.page.yaml">
          <children>
            <resource id="FNPT:NopAuthUser:query" displayName="查询用户"
                      resourceType="FNPT">
              <permissions>NopAuthUser:query</permissions>
            </resource>
            <resource id="FNPT:NopAuthUser:mutation" displayName="修改用户"
                      resourceType="FNPT">
              <permissions>NopAuthUser:mutation</permissions>
            </resource>
          </children>
        </resource>
      </children>
    </resource>
  </site>
</auth>
```

**文件命名约定**：

| 文件 | 来源 | 可否手改 |
|------|------|---------|
| `_{moduleName}.action-auth.xml` | 代码生成 | 禁止 |
| `{moduleName}.action-auth.xml` | 手写/Delta 定制 | 允许，通过 `x:extends` 继承生成文件 |
| `app.action-auth.xml` | 应用层聚合入口 | 允许，通过 `x:extends` 继承本模块手写文件 |

> 运行时并非按模块扫描所有 `*.action-auth.xml`，而是只加载 `nop.auth.site-map.static-config-path` 指向的**单一文件**（默认 `/nop/main/auth/app.action-auth.xml`，各 app 在自己 `application.yaml` 中改写为 `/{moduleId}/auth/app.action-auth.xml`）。多模块的菜单聚合，是靠这一个聚合文件通过 `x:extends` 链合并各模块手写文件达成的，而非框架自动扫描。

#### `roles` 属性匹配的是 roleId，不是角色名称

`<resource roles="...">` / `<auth roles="...">` 中的角色值**匹配角色 ID（roleId）**，不是角色显示名——菜单过滤由 `SiteMapProvider.containsRole` 按 roleId 判断。若 seed 数据/权限配置中的 roleId 字面与角色名不同，以 roleId 为准（配置与 seed 之间以哪一方为唯一权威，需在应用层核对并保持一致，否则守卫形同虚设）。

Java 侧判断角色守卫时同样使用 roleId：

```java
IUserContext ctx = IUserContext.get();
Set<String> roleIds = ctx.getRoles();          // 返回 roleId 集，不是角色名称
if (!ctx.isUserInRole(HR_ROLE_ID)) {           // 参数是 roleId
    throw new NopException(ERR_ROLE_REQUIRED);
}
```

> `IUserContext.getRoles()` 的返回类型是 `Set<String>`（roleId 集）；`isUserInRole(String roleId)` 按 roleId 判断。不要在 Java 代码里拿角色显示名与返回值比较。

### 菜单资源生成链路

ORM 模型通过 codegen 自动生成菜单资源：

1. `model/*.orm.xml` 中的实体 `ext:icon` → 生成为 SUBM 的 `icon` 属性
2. 根 `<orm ext:icon>` → 生成为 TOPM 的 `icon` 属性
3. 每个实体自动生成两个 FNPT：`{objName}:query` 和 `{objName}:mutation`
4. 生成的 `_*.action-auth.xml` 文件可被手写文件通过 `x:extends` 继承和扩展

### 删除测试菜单与新增业务菜单

codegen 生成的 `_*.action-auth.xml` 会带一个测试用的 TOPM 根（id 形如 `test-orm-{moduleName}`），下面挂着所有实体的 SUBM。正式业务菜单不会沿用这个结构，标准做法是在手写层 `{moduleName}.action-auth.xml`（`x:extends="_*.action-auth.xml"`）里：

1. 用 `<resource id="test-orm-{moduleName}" x:override="remove"/>` 删除测试 TOPM（连同其下自动生成的 SUBM）。
2. 新增真正的业务 TOPM（如「采购管理」），在它的 `<children>` 下重新组织 SUBM。SUBM 的 `id` 可以引用生成层已有的（如 `ErpPurOrder-main`）以继承其 `url`，也可以完全自定义。
3. 不需要的菜单项（如明细行 Line 实体）直接不列出，即从菜单隐藏（页面本身仍可通过头部单据下钻访问）。

```xml
<auth x:extends="_erp-pur.action-auth.xml" ...>
  <site id="main">
    <resource id="test-orm-erp-pur" x:override="remove"/>
    <resource id="erp-pur" displayName="采购管理" icon="shopping-cart" resourceType="TOPM" ...>
      <children>
        <resource id="erp-pur-sourcing" displayName="采购寻源" icon="search" resourceType="SUBM" ...>
          <children>
            <resource id="ErpPurRfq-main" displayName="采购询价单" icon="message-circle-question"
                      component="AMIS" resourceType="SUBM"
                      url="/erp/pur/pages/ErpPurRfq/main.page.yaml"/>
          </children>
        </resource>
      </children>
    </resource>
  </site>
</auth>
```

### 操作权限检查流程

1. GraphQL 引擎对每个请求调用 `GraphQLActionAuthChecker.check()`
2. 读取字段定义上的 `ActionAuthMeta`（包含 `publicAccess`、`roles`、`permissions`）
3. 如果需要权限检查，调用 `DefaultActionAuthChecker.isPermitted(permission, context)`
4. 检查逻辑：`permissionToRoles` 映射表 → 当前用户是否拥有对应角色
5. `admin` 和 `nop-admin` 角色仅在 `nop.auth.skip-check-for-admin=true` 时跳过操作权限检查；**默认 `false`**（管理员同样接受权限检查）

### 权限声明层同步（新增动作/掩码/字段可见性）

平台权限是**分层声明**的，改动一处不更新其余层会静默失效：

1. **新增自定义 BizModel mutation/query 必须同步 `action-auth.xml` FNPT 声明 + 角色资源种子**。手写 `<mutation>` 的首个子元素必须是 `<auth permissions="Entity:action"/>`；同时该权限点要在聚合 `app.action-auth.xml` 链上有 FNPT 声明、且有角色被授予——否则 enforcement（`enable-action-auth=true`）下**没有任何账号能走通该功能**（功能死锁）。
2. **掩码/脱敏落地必须同步授权矩阵**。@BizLoader 掩码只改展示，若未同步"谁有权读明文"（角色授权 + 自定义 mutation FNPT），E2E 层会观察空洞（断言不到数值）。
3. **敏感字段默认全开**：平台默认全字段暴露 GraphQL——金额/隐私字段必须在 XMeta 声明可见性（`published=false`/`internal`）或 `auth`，不能依赖"没人查"。

判别：新增/改动 mutation、掩码、字段可见性时，逐项核对 action-auth.xml、XMeta、角色 seed 三处同步，缺一即按"enforcement 下功能死锁/观察空洞"处理。

### 关键配置项

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `nop.auth.enable-action-auth` | `false` | 启用后菜单和操作权限检查生效 |
| `nop.auth.require-auth-checker` | `false` | 严格模式：enable-action-auth=true 但 `IActionAuthChecker` bean 缺席时，请求入口直接失败（`ERR_GRAPHQL_NO_ACTION_AUTH_CHECKER`），已声明权限的字段/动作按 fail-closed 拒绝，而非告警后跳过检查。开启前置：部署环境必须保证 checker bean 在位（部署 nop-auth-service 或注册 checker bean） |
| `nop.auth.strict-action-auth` | `false` | 严格模式：未声明 auth 的动作/字段按 deny 处理（缺省 allow = 显式声明模型）。开启前置见下方「严格模式（fail-closed 收敛）」章节 |
| `nop.auth.skip-check-for-admin` | `false` | admin/nop-admin 角色跳过操作权限检查。默认关闭（DR-1e），管理员同样接受权限检查。该默认值由 `IConfigReference` 单一来源决定 |
| `nop.auth.site-map.static-config-path` | `/nop/main/auth/app.action-auth.xml` | site-map 加载的唯一 action-auth 文件。**改了菜单没生效，头号排查点**：确认改的是这个配置指向的文件。各 app 在 `application.yaml` 改写为 `/{moduleId}/auth/app.action-auth.xml`。 |
| `nop.auth.site-map.cache-timeout` | `10m` | site-map 合并结果缓存时长。调试时可调小（如 `1s`）以便频繁看到变更。 |
| `nop.auth.site-map.support-debug` | `false` | 仅写入返回给前端的 `SiteMapBean.supportDebug` 字段，控制前端调试行为。**与 `_dump` 输出无关**——dump 只看 `nop.debug=true`。 |

### 严格模式（fail-closed 收敛）

平台的显式声明模型存在三处 fail-open 判定点（`GraphQLActionAuthChecker`）+ 一处同族点（`ObjMetaBasedValidator`），`require-auth-checker` / `strict-action-auth` 两个 opt-in 配置键（P1-2.6 修复族，plan 2378）对其逐点收敛。默认全部 `false`，默认部署行为零变化：

| 判定点 | 默认行为（fail-open） | require-auth-checker=true | strict-action-auth=true |
|--------|----------------------|--------------------------|------------------------|
| 引擎入口：enable-action-auth=true 但 checker bean 缺席 | WARN 后跳过权限检查 | 抛 `ERR_GRAPHQL_NO_ACTION_AUTH_CHECKER`（请求入口 fail-fast） | 不适用（该点由 require 收敛） |
| `isAllowAccess`：auth==null（未声明权限） | 放行 | 不变（显式声明模型保持） | deny（按 `ERR_AUTH_NO_PERMISSION`/字段级错误拒绝，错误参数 null 安全） |
| `isAllowAccess`：auth!=null（已声明权限）但 checker==null | 放行 | deny → `ERR_AUTH_NO_PERMISSION`（封堵 `DefaultBizAuthChecker.checkAuth` 旁路形态） | 不适用（该点由 require 收敛） |
| `ObjMetaBasedValidator.doCheckAuth`：字段写权限已声明但 checker==null | 跳过检查 | 抛 `ERR_AUTH_NO_PERMISSION_FOR_FIELD` | 不变（auth==null 半支保持显式声明模型） |

**开启前置**：

- `require-auth-checker=true` 的部署要求：目标部署必须装配 `IActionAuthChecker` bean（nop-auth-service 的 `nopActionAuthChecker`）——否则所有经过 enable-action-auth 引擎的请求都会失败。
- `strict-action-auth=true` 的开启前置 = 公开面 auth 声明盘点完成（P1-2.6-005/006 已收口：approval-support 五 mutation、NopWfDefinition/NopDynModule publish/unpublish、NopAuthUser/NopDynModule active_findPage、NopMetaDataContract/NopMetaTagLabel approve/reject、NopRuleDefinition.getOutputFieldsEditSchema）**且**无声明 loader 群体已登记——loader 不补缺省权限（见 `./service-layer.md` 的 loader auth 章节），当前已知无 @Auth 生产 loader：`NopAuthRoleBizModel.roleUsers`/`roleResourceIds`、`NopDynEntityMetaBizModel.allProps`、`NopRuleNodeBizModel.predicateLabel`（demo 模块 2 个不计）。开启 strict 后这些字段将按 deny 处理，需要逐个补声明或确认可拒绝。

### site-map 加载时机与调试 dump

- **加载时机**：`SiteMapProviderImpl` 用 `IResourceLoadingCache`（按 locale、可租户隔离，默认超时 `10m`），合并 `static-config-path` 指向的 action-auth.xml 与数据库动态配置。debug 模式下（`nop.debug=true`）`@PostConstruct init()` 会主动触发一次预加载，及早暴露 action-auth.xml 合并问题；非 debug 模式为懒加载，首次调用 `getSiteMap` 等方法时才合并。
- **调试 dump**：debug 模式下缓存重新加载（启动/过期/手动清缓存）时，最终菜单树输出到 `_dump/nop-app/nop/main/site/{locale}-menu.yaml`（如 `zh-CN-menu.yaml`、`en-menu.yaml`）。`{locale}-menu.yaml` **不是** action-auth.xml 的格式转换——全链路是：`action-auth.xml` → `DslModelParser` → `ActionAuthModel` → `List<SiteMapBean>` → `SiteCacheDataBuilder` 合并数据库动态配置 + 树重建 + i18n → 最终 `Map<String, SiteMapBean>` → YAML 序列化。action-auth.xml 本身不会被单独 dump（因为它不走标准 XDSL 差量合并管线）。改了菜单后想看运行时实际结构，看 `{locale}-menu.yaml`。
- **手动强制刷新 dump**：修改 action-auth.xml 或数据库菜单后，调用 `DevTool__clearComponentCache` 清空缓存，下次前端请求时重建并产出新 dump：`curl -X POST "http://localhost:8080/r/DevTool__clearComponentCache"`。详见 `./debugging-and-diagnostics.md` 的"DevDoc / DevTool"。
- 前端拉取菜单：通过 `SiteMapApiBizModel` 暴露的 GraphQL/REST 接口（`LoginApi__login` 登录后调用）。

## 数据权限

### 概述

数据权限通过 `nopDataAuthChecker` 自动附加到查询条件中。`CrudBizModel#prepareFindPageQuery` 会在查询预处理阶段追加数据权限过滤。

### data-auth.xml 结构

数据权限规则通过 `*.data-auth.xml` 文件声明：

```xml
<data-auth x:schema="/nop/schema/data-auth.xdef">
  <objs>
    <obj name="NopAuthUser">
      <role-auths>
        <!-- admin 角色：无过滤 -->
        <role-auth id="admin" roleIds="nop-admin"/>

        <!-- 普通用户：只能看到同租户数据 -->
        <role-auth id="default" roleIds="user">
          <filter>
            <eq name="tenantId" value="${$context.tenantId}"/>
          </filter>
        </role-auth>
      </role-auths>
    </obj>
  </objs>
</data-auth>
```

**关键概念**：

| 属性 | 说明 |
|------|------|
| `obj name` | 匹配 bizObj 名称（通常是实体短名） |
| `role-auth.roleIds` | CSV 角色集合，用户拥有其中任一角色时匹配此规则 |
| `role-auth.priority` | 优先级，数值越高越先检查（默认 100） |
| `role-auth.filter` | XPL 节点，生成 QueryBean 过滤条件 |
| `role-auth.check` | XPL 断言，用于单实体访问检查 |
| `role-auth.when` | XPL 断言，动态判断规则是否适用 |

### 数据权限应用点

1. **查询过滤**：`CrudBizModel.prepareFindPageQuery()` → `AuthHelper.appendFilter()` → 自动追加 SQL 过滤条件
2. **实体检查**：`CrudBizModel.checkDataAuth()` → `dataAuthChecker.isPermitted()` → 单条记录访问控制
3. **SQL 级过滤**：`DataAuthEntityFilterProvider` 在 ORM 层注入数据权限条件

### 默认行为

| 场景 | 行为 |
|------|------|
| bizObj 无任何规则 | `isPermitted` 返回 `true`，`getFilter` 返回 `null`（无限制） |
| 有规则但用户角色不匹配 | `isPermitted` 返回 `false`（拒绝），`getFilter` 抛异常 |

### 数据库驱动的数据权限

默认关闭（`nop.auth.use-data-auth-table=false`）。启用后，`NopAuthRoleDataAuth` 表中的规则与静态 XML 规则合并。

### 配置项

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `nop.auth.use-data-auth-table` | `false` | 是否启用数据库表驱动的数据权限 |
| `nop.auth.data-auth-config-path` | `/nop/main/auth/app.data-auth.xml` | 静态数据权限配置路径 |

## Bearer Token 认证流程

Nop 平台的认证使用 JWT Bearer Token，流程如下：

### 登录获取 Token

向公开端点 `POST /r/LoginApi__login` 发送凭证，返回 `accessToken`（JWT）：

```bash
curl -s -X POST "http://localhost:8080/r/LoginApi__login" \
  -H "Content-Type: application/json" \
  -d '{"principalId":"nop","principalSecret":"123","loginType":1}'
```

**响应**（`LoginResult`）：

| 字段 | 说明 |
|------|------|
| `accessToken` | JWT 字符串，默认 1800 秒（30 分钟）过期 |
| `refreshToken` | 刷新 Token，默认 5 小时过期 |
| `expiresIn` | accessToken 剩余秒数 |
| `tokenType` | 固定 `"bearer"` |
| `userInfo` | 用户信息（userName, nickName, roles, deptName 等） |

### 后续请求携带 Token

```bash
curl -s "http://localhost:8080/r/NopAuthUser__findList" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <accessToken>" \
  -d '{}'
```

### Token 解析与验证流程

`AuthHttpServerFilter._filterAsync()` 的完整处理链路：

1. **路径判断**：检查请求路径是否公开（`isPublicPath`）→ 公开路径跳过认证
2. **解析 Token**：`parseAuthToken(routeContext)` → 从以下位置依次读取（先到先用）：
   - `Authorization` header（忽略大小写，`Bearer ` 前缀自动去除）
   - `X-Access-Token` header
   - `nop-token` cookie
3. **验签与解析**：`JwtAuthTokenProvider.parseAuthToken(token)` → `JwtHelper.parseToken(token, keyLocator, iss, aud, typ, ...)`
   - 按 JWT 头的 KID 选择对应用途的 HMAC-SHA256（HS256）密钥验签（access/refresh/code 各自独立密钥）
   - 检查是否过期（`exp` 时间戳）
   - 校验 `iss`/`aud`/`typ` 声明，**拒绝跨用途令牌**（refresh 令牌不能用作 access，反之亦然），校验失败抛出带明确错误码的 `NopException`（不会返回 null 或静默放行）
   - 提取 claims 构建 `AuthToken` 对象（含 sessionId、userName、expireAt）
4. **加载用户上下文**：`loginService.getUserContextAsync(authToken, headers)` → 从 session 缓存中加载 `IUserContext`
5. **处理用户上下文**：`handleUserContext(userContext, ...)` → 设置到当前线程的 `IContext`
   - 若 Token 已过半衰期，自动刷新 Token：`loginService.refreshToken(userContext, authToken)` → 新 Token 设置在 `X-Access-Token` 响应 header 和 cookie
6. **无 Token 或无效**：返回 401 `{"code":"nop.err.auth.not-authorized","status":401,"msg":"用户未登录或者会话已过期"}`

### JWT Claims 结构

| Claim | 值 | 说明 |
|-------|-----|------|
| `iss` | `"nop"`（可配置 `nop.auth.jwt.issuer`） | 签发者，验签时校验 |
| `aud` | `"nop"`（可配置 `nop.auth.jwt.audience`） | 受众，验签时校验 |
| `sub` | `"a"`（access）/ `"r"`（refresh）/ `"c"`（code） | 历史用途标记 |
| `typ` | `access` / `refresh` / `code` | **令牌用途**（payload claim），验签时按消费者期望校验，防止令牌混用 |
| `exp` | Unix 时间戳（秒） | 过期时间 |
| `iat` | Unix 时间戳（秒） | 签发时间 |
| `jti` | UUID | JWT ID = sessionId |
| `preferred_username` | 用户名 | 登录名 |

JWT 头中的 `kid`（`access`/`refresh`/`code`）标识令牌用途对应的签名密钥。

> **用途隔离（DR-1a/H-1）**：access/refresh/code 三类令牌使用各自独立的签名密钥（按 KID 区分）+ 独立的 `typ` 声明。各消费者（`parseAuthToken`/`parseRefreshToken`/`parseAccessCode`）只接受匹配用途的令牌，令牌混用会被拒绝。旧版令牌（无 KID、单一密钥）可通过 `nop.auth.jwt.legacy-token-grace-seconds`（默认 `0`=不接受）配置迁移宽限期：宽限期内按令牌签发时间接受旧令牌，过期后强制重新登录。

> **浏览器边界（DR-1c）**：相对重定向采用严格定义，拒绝 `//host`、`/\host`、`/\\host`、控制字符；绝对重定向仅允许 `allowedRedirectPrefixes`。认证 cookie 默认 `Secure=true`、`HttpOnly`、`Path=/`、`SameSite=Lax`，并在启用 Secure 时自动加 `__Host-` 前缀（开发 HTTP 可设 `nop.auth.use-secure-cookie=false` 关闭）。

### Token 自动刷新

当 `nop.auth.auto-refresh-token=true`（默认开启）：

- `AuthHttpServerFilter.isNeedRefresh()` 检查：当前 Token 剩余时间 < 半衰期时长
- 需要刷新时调用 `loginService.refreshToken()` 生成新 JWT
- 新 Token 通过 `X-Access-Token` 响应 header 和 cookie 返回给客户端

### Token 存储

用户上下文（`IUserContext`）通过 sessionId 缓存：

| 实现类 | 用途 | 激活条件 |
|--------|------|---------|
| `LocalUserContextCache` | 进程内内存缓存（LocalCache） | 默认 |
| `DaoUserContextCache` | 数据库持久化（NopAuthSession 表） | `nop.auth.login.use-dao-user-context-cache=true` |

### 密码编码

默认使用 SHA256 加盐哈希（`IPasswordEncoder`），可扩展。

### 密码策略基线

`DefaultPasswordPolicy` **默认基线**（`auth-core-defaults.beans.xml` 实际装配值）：最少 **8** 位，且必须包含**特殊字符至少 1 个**（大写/小写/数字不强制）。强基线（DR-1d 设计目标：最少 12 位 + 大写/小写/数字/特殊字符各至少 1 个）是 **opt-in**——生产部署应通过下列配置项显式启用：

| 配置项 | 默认值 | 推荐生产值 | 说明 |
|--------|--------|-----------|------|
| `nop.auth.password.min-length` | `8` | `12` | 最小密码长度 |
| `nop.auth.password.need-upper-case` | `0` | `1` | 最少大写字母数 |
| `nop.auth.password.need-lower-case` | `0` | `1` | 最少小写字母数 |
| `nop.auth.password.need-digits` | `0` | `1` | 最少数字数 |
| `nop.auth.password.need-special-char` | `1` | `1` | 最少特殊字符数 |

> 强基线的可配置性由 `TestPasswordPolicyBaseline` 钉定（强基线 opt-in + 部署可放宽到旧基线 `8/全部 0` 两个方向都有断言）。

> **迁移**：不满足目标基线的存量用户，部署时可临时将上述配置放宽（如设为 `0`/降低 `min-length`），或升级后重置这些用户密码。默认种子用户（`nop/123`）经 `encodePassword` 直接落库，不经过策略校验，因此不会被锁定（生产部署必须禁用自动创建并重置种子用户，见 `nop.auth.login.allow-create-default-user`）。

### curl 测试速查

```bash
# 1. 登录获取 token
TOKEN=$(curl -s -X POST "http://localhost:8080/r/LoginApi__login" \
  -H "Content-Type: application/json" \
  -d '{"principalId":"nop","principalSecret":"123","loginType":1}' \
  | python3 -c "import sys,json; print(json.load(sys.stdin).get('data',{}).get('accessToken',''))")

# 2. 携带 Bearer token 访问受保护 API
curl -s "http://localhost:8080/r/NopAuthUser__findList" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d '{}'

# 3. 无 token（预期 401）
curl -s "http://localhost:8080/r/NopAuthUser__findList" \
  -H "Content-Type: application/json" -d '{}'

# 4. 无效 token（预期 401）
curl -s "http://localhost:8080/r/NopAuthUser__findList" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer invalidtoken123" -d '{}'

# 5. 刷新 token
curl -s -X POST "http://localhost:8080/r/LoginApi__refreshToken" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d "{\"refreshToken\":\"$REFRESH_TOKEN\"}"
```

### 源码锚点

| 组件 | 路径 |
|------|------|
| 认证过滤器主逻辑 | `AuthHttpServerFilter._filterAsync()` — `nop-biz-auth-core/.../filter/AuthHttpServerFilter.java` |
| 从 Header 提取 Token | `getAuthTokenFromHeader()` — 同上 |
| JWT 签名/验证 | `JwtHelper.genToken()` / `parseToken()` — `nop-biz-auth-core/.../jwt/JwtHelper.java` |
| Token 提供者 | `JwtAuthTokenProvider` — `nop-biz-auth-core/.../jwt/JwtAuthTokenProvider.java` |
| 登录处理 | `LoginServiceImpl.loginAsync()` / `saveSession()` — `nop-auth-service/.../login/LoginServiceImpl.java` |
| 登录 API 端点 | `LoginApiBizModel` — `nop-auth-service/.../biz/LoginApiBizModel.java` |
| 登录请求/响应 DTO | `LoginRequest` / `LoginResult` — `nop-biz-auth-api/.../messages/` |
| `AuthToken` 模型 | `AuthToken` — `nop-biz-auth-core/.../login/AuthToken.java` |
| 用户上下文接口 | `IUserContext` — `nop-api-core/.../auth/IUserContext.java` |
| 用户上下文实现 | `UserContextImpl` — `nop-biz-auth-core/.../login/UserContextImpl.java` |
| 用户上下文缓存 | `LocalUserContextCache` / `DaoUserContextCache` — `nop-biz-auth-core` / `nop-auth-service` |
| SSO 认证 | `OAuthLoginServiceImpl` — `nop-auth-sso/.../login/OAuthLoginServiceImpl.java` |
| JWK 密钥定位 | `JWKPublicKeyLocator` — `nop-auth-sso/.../jwk/JWKPublicKeyLocator.java` |

## 两阶段登录（MFA）

启用 MFA 后，登录变为两阶段：第一因子（密码/SSO/信道）校验通过后，不直接签发 token，而是抛 `ERR_AUTH_MFA_REQUIRED`（`nop.err.auth.mfa-required`）携带 challenge 参数，客户端完成第二因子验证后才签发 token。未启用 MFA 的用户零感知（直接签发）。

### loginType 登录类型

| 值 | 含义 |
|----|------|
| 1 | 用户名 + 密码 |
| 2 | 邮箱 + 密码 |
| 3 | 手机号 + 密码 |
| 4 | 单点登录（SSO） |
| 5 | 手机号 + 短信验证码（短信登录） |
| 20-23 | 信道登录（飞书 / 钉钉 / 企微 / Webhook） |

字典定义：`nop-biz-auth-core/.../_vfs/dict/auth/login-type.dict.yaml`。

### 两阶段流程

1. `LoginApi__login`（`loginType` + 凭证）→ `LoginServiceImpl.loginAsync()` 校验第一因子。
2. `checkMfaRequired()` 判定 `nop.auth.mfa.enabled` + 用户 MFA 设置 status==enabled。
3. 命中 MFA → `MfaChallengeStore.create()` 生成 challengeToken → 抛 `ERR_AUTH_MFA_REQUIRED`（errorParams 携带 `challengeToken`/`mfaType`/`loginType`）。
4. 客户端调 `LoginApi__mfaVerify`（`challengeToken` + 第二因子码）→ `LoginServiceImpl.mfaVerifyAsync()`：校验 TOTP/SMS/恢复码 → 成功后签发 token。
5. SSO（loginType=4）与信道登录（20-23）同样经 `createSessionForUserAsync` 拦截（loginType 参数化保证审计不失真）。

### 扫码登录 MFA 适配

扫码登录（nop-ai-gateway `loginByScan`）捕获 `ERR_AUTH_MFA_REQUIRED` → 返回 `ScanLoginResult{mfaRequired=true}`。时序：手机扫码 → 输码 → `mfaVerify` → accessCode → PC 轮询 `getLoginResultAsync`。

> MFA 数据模型、TOTP 验证器、存储后端、用户自助/管理员 API、配置项详见 `../03-modules/nop-auth.md`（"多因子验证（MFA）"章节）。

## 平台默认权限实体

| 实体 | 表 | 用途 |
|------|---|------|
| NopAuthUser | `nop_auth_user` | 用户账户 |
| NopAuthRole | `nop_auth_role` | 角色（支持复合角色 childRoleIds） |
| NopAuthUserRole | `nop_auth_user_role` | 用户-角色映射 |
| NopAuthResource | `nop_auth_resource` | 菜单/功能点资源 |
| NopAuthRoleResource | `nop_auth_role_resource` | 角色-资源映射 |
| NopAuthRoleDataAuth | `nop_auth_role_data_auth` | 角色-数据权限规则 |
| NopAuthDept | `nop_auth_dept` | 部门层级 |
| NopAuthTenant | `nop_auth_tenant` | 多租户 |

内置角色：`admin`（管理员）、`nop-admin`（系统超级管理员）、`user`（普通用户，菜单过滤时始终放行）。

## 源码锚点

| 组件 | 路径 |
|------|------|
| 认证过滤器 | `nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/beans/auth-service.beans.xml` (bean `nopAuthHttpServerFilter`) |
| 认证配置 | 同上 (bean `nopAuthFilterConfig`) |
| 配置类 | `nop-service-framework/nop-biz-auth-core/src/main/java/io/nop/auth/core/filter/AuthFilterConfig.java` |
| 过滤器实现 | `nop-service-framework/nop-biz-auth-core/src/main/java/io/nop/auth/core/filter/AuthHttpServerFilter.java` |
| 操作权限检查器 | `nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/auth/DefaultActionAuthChecker.java` |
| 数据权限检查器 | `nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/auth/DefaultDataAuthChecker.java` |
| SiteMap 提供者 | `nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/sitemap/SiteMapProviderImpl.java` |
| GraphQL 权限检查 | `nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLActionAuthChecker.java` |
| action-auth schema | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/action-auth.xdef` |
| data-auth schema | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/data-auth.xdef` |
| 资源类型字典 | `nop-service-framework/nop-biz-auth-core/src/main/resources/_vfs/dict/auth/resource-type.dict.yaml` |
| ORM codegen 模板 | `nop-kernel/nop-codegen/src/main/resources/_vfs/nop/templates/orm-web/src/main/resources/_vfs/{moduleId}/auth/_{moduleName}.action-auth.xml.xgen` |

## 相关文档

- `debugging-and-diagnostics.md` — 调试时跳过认证的方法
- `service-layer.md` — 数据权限在查询中的体现
- `ioc-and-config.md` — IoC bean 覆盖与配置注入
- `model-first-development.md` — 菜单图标生成链路
