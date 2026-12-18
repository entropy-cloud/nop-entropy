# E2E 测试排障指南

> **受众**：基于 Nop 平台编写 E2E 测试（flux-test 运行器）的开发者与 AI。列出常见失败模式、根因和修复方向。flux-test 运行面约定（页内导航、登录、mock 策略、内核启用）以 `e2e-testing.md` 末节为准，本文不重复。

## 通用调试方法

### 0. 先取证，再猜

- **浏览器侧证据**：渲染超时时先确认页面本身渲染了正确组件，不要猜断言目标是否写错。典型例子：Flux 模式 `waitForList` 超时的根因可能是前端 bundle 加载错误（error boundary 显示组件错误信息），而不是断言写错。flux-test 下用 `_shared.ts` 的 `retryEvalTrue` / `safeEvaluate` 轮询页面状态，用 `ft.errors()` 与内核 `queryEvents({ kind: 'error' })` 重建 console/error 门禁；运行历史与报告见 Console UI `<base-url>/__flux_test__`。
- **服务端证据**：按 `errorCode=`（错误码）→ `@_loc=[行:列]/vfs路径`（view.xml/xmeta 层定位）→ `Caused by:`（异常链）顺序读结构化错误日志。

### 1. `curl` 验证后端 API

在后端 API 层面验证数据是否正确返回：

```bash
curl -s -X POST http://localhost:8080/r/SiteMapApi__getSiteMap \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <token>' \
  -H 'nop-locale: zh-CN' -H 'nop-tenant: 0' \
  | python3 -m json.tool | head -50
```

### 2. 日志优先：超时/空白是"果"，先查服务端

页面超时、空白、列表不出现都是**症状**，根因几乎总在服务端或页面模型层。六步法：

1. **自起干净 server**（不沿用遗留/他人占用 server），保证日志可追踪；
2. **最小复现 + pass/fail 对照**：同一请求的已知成功路径 vs 失败路径，缩小变量；
3. **倒查服务端日志**（按上面第 0 节的服务端证据顺序）；
4. **后端 mvn 全绿 ≠ 前端渲染绿**：页面模型错误后端单测覆盖不到（`validate-page-model` 类检查在启动期页面聚合才触发），后端全绿页面仍可能渲染失败；
5. **长期跨计划携带的"环境问题"几乎都是未诊断的真实缺陷**：不要用"环境问题"兜底，先按 1-3 排除；
6. 判别分工：浏览器侧证据看**组件是否渲染**，服务端日志看**根因**（为什么失败）——先服务端后浏览器，参见 `04-reference/debugging-checklist.md`。

## 页面显示「500 模块渲染失败」

### 1. SiteMapApi 返回 `children: null` 导致侧边栏崩溃

**症状**：登录后浏览器控制台报渲染错误，所有页面均显示「500 模块渲染失败」。侧边栏 DOM 存在但渲染中断。

**根因**：`SiteMapApi__getSiteMap` 返回的 TOPM（顶级菜单）资源如果无子节点，`children` 字段为 `null` 而非空数组 `[]`。SPA 的菜单渲染器遍历 `children` 时遇到 `null` 崩溃，导致整个侧边栏渲染失败，所有页面均无法加载。

**排查**：

```bash
# 用 curl 直接查看 SiteMapApi 返回值中的 children 字段
curl -s -X POST http://localhost:8080/r/SiteMapApi__getSiteMap \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <token>' \
  -H 'nop-locale: zh-CN' -H 'nop-tenant: 0' \
  | python3 -c "
import json,sys
data = json.load(sys.stdin)
def check(node, path):
    c = node.get('children')
    if c is None:
        print(f'{path}/children = null (CRASH!)')
    elif isinstance(c, list):
        for i, child in enumerate(c):
            check(child, f'{path}/{i}')
check(data.get('data',{}), 'root')
"
```

**触发条件**：任何 TOPM 类型的 `NopAuthResource` 记录（包括测试创建的资源）只要出现在 SiteMapApi 响应中，且没有子菜单，就会触发此问题。

**修复/规避**：

| 方式 | 说明 |
|------|------|
| 先登录 SPA 再创建资源 | SPA 加载后只拉取一次 SiteMapApi；此后 fragment 路由切换不会重拉 |
| 避免在 SPA 加载前创建 TOPM 资源 | 先 RPC 创建 TOPM 资源再登录，会污染 SiteMapApi 响应 |
| 使用 `SUBM` 类型 | 测试资源改用 `resourceType: 'SUBM'`（子菜单），不会出现在顶级菜单中 |
| 不要整页 reload | SPA 已加载后再 reload 会重拉 SiteMapApi，新建的 TOPM 资源会触发崩溃 |

**关键顺序**：登录 SPA 后资源的增删不影响已加载的 SiteMapApi。正确顺序：先登录 SPA → 创建测试资源 → fragment 路由切到 CRUD 页面。

### 2. 侧边栏菜单为空（已加载但无数据）

**症状**：登录后菜单容器内无子元素，但无渲染错误。

**排查顺序**：

1. curl SiteMapApi 看 `data.children` 是否为空（见上节）。
2. 确认站点记录存在：`NopAuthSite__save` 首次 INSERT 成功、后续因 `siteId` 已存在报 duplicate-key 被吞（详见下文「ensureDefaultSite 报 duplicate-key」）。站点记录缺失会影响菜单加载。
3. 确认没有走 mock 兜底会话——不要用登录表单，一律 RPC 登录（见 `e2e-testing.md` 末节）。

### 3. CRUD 列表不可见

**症状**：`waitForList` 超时，CRUD 表格未渲染。

**排查顺序**：

1. **检查后端 render-mode**：渲染引擎已收敛为 flux 单引擎（amis 分支与引擎切换变量已删除）。`nop-entropy-e2e/scripts/e2e-server.sh` 已内置 `-Dnop.web.render-mode=flux`；手动起后端时必须自行补上，否则页面按 amis 渲染、flux 适配器全部落空。
2. **检查前端站点资源是否为最新构建**：`nop-web-site` JAR 里的静态资源决定被测前端；换过前端后必须重装该模块（日常构建走 `02-core-guides/incremental-build.md` 的 nop-ib 快路径；快速单模块打包 `./mvnw install -pl nop-frontend-support/nop-web-site -DskipTests`）。
3. **检查导航规则**：整页 reload 会触发 runner 重注入并重跑 spec（spec 必须幂等），路由切换只用 fragment-only goto——见 `e2e-testing.md` 末节。
4. **RPC 创建的数据在已渲染列表中不可见**：CRUD 列表只在渲染/查询时取数，不自动拉取后续 RPC 创建的数据。断言前先触发列表刷新或重进路由；`_crud.ts` 的 `FtCrudPage` 已封装行等待与回读。

## RPC 调用失败

### 1. LoginApi__login 返回 400/500

**常见原因**：参数格式必须为：

```json
{ "principalId": "nop", "principalSecret": "123", "loginType": 1 }
```

- 不要省略 `loginType: 1`，否则参数验证失败
- 优先用 `_shared.ts` 的 `loginRpc` / `login`（已处理 origin 与重试）；页内裸 fetch 用当前 origin，Node 侧直连传完整 `BASE_URL`

### 2. ensureDefaultSite 报 duplicate-key

**根因**：`NopAuthSite__save` 中未传 `version` 字段，ORM 无法判断是 INSERT 还是 UPDATE。首次调用 INSERT 成功，后续调用因 `siteId: 'main'` 唯一键冲突而失败。

**修复方向**：如果站点肯定已存在，跳过 `ensureDefaultSite`；或用 `NopAuthSite__get` 先查再决定是否 save；或在 `save` 对象中包含 `version` 字段。

## RPC 返回值判定

### 1. Nop RPC 总是返回 HTTP 200，错误编码在 JSON body

```json
{"status": -1, "code": "nop.err.dao.sql.duplicate-key", "msg": "数据库记录的键值冲突"}
```

因此**判断 RPC 是否成功不能只看 HTTP 状态码**，必须解析 body 并检查 `status` 字段。

### 2. 不要用 `.catch(() => {})` 吞掉 RPC 错误

`.catch(() => {})` 只能捕获异常（网络中断、JSON 解析失败），**无法捕获 Nop 业务错误**（`status: -1`）。`rpc()` 对 Nop 错误不会抛异常，而是返回 `ok: false` 的结果对象。

| 场景 | 正确做法 |
|------|----------|
| 清理操作（可容忍失败） | 检查 `resp.ok`，失败时至少 `console.warn` |
| 前置条件（必须成功） | 检查 `resp.ok` 并断言为 true |
| 仅用于调试 | 检查 `resp.errors` 或 `resp.status` 打印完整错误信息 |

### 3. `_shared.ts` 的 `rpc()` 契约

签名 `rpc(path, action, body, token?, timeoutMs?)`，瞬时 fetch 错误（连接中断、导航、超时）自动重试 3 次。

| 字段 | 类型 | 说明 |
|------|------|------|
| `ok` | `boolean` | HTTP 成功且 body `status === 0` |
| `status` | `number` | HTTP 状态码 |
| `data` | `T` | body `data` |
| `errors` | `unknown[]` | body `errors` 原样 |

## 测试间状态泄漏

- **清理登记数组跨 spec 共享时**：各 spec 只清理自己登记的 ID，避免误删其他用例创建的同名资源。
- **H2 数据库状态**：e2e 后端用内存 H2（dev profile），后端重启后数据清零；不重启则前一运行的记录残留到下一运行。
- **逻辑删除**：`NopAuthResource` 使用 `useLogicalDelete="true"`，`__delete` 只设 `DEL_FLAG=1`，记录仍在表中；软删除记录不会被业务查询返回，但站点地图等缓存可能返回过期数据。
- **乐观锁**：`NopAuthResource` 有 `versionProp="version"`。`save` 传 `version` 按 UPDATE 执行，否则按 INSERT；更新已存在记录不传 `version` 可能报乐观锁异常。

## E2E 收口验证门禁

- **不得用无错误守卫的调试 spec 宣称收口**——flux-test 下用 `ft.errors()` + 内核 `queryEvents({ kind: 'error' })` 重建 console/error 门禁（`_shared.ts` 提供通道）；bundle 重复注册、运行时错误都可能造成假绿。
- **页面范式重写批（如 page.yaml → flux 原生）必须同步扫描消费旧页面契约的 spec**（等待谓词/断言 token）——"页面改了、测试谓词没跟"是迁移期高发回归形态。

## 同账号并行登录互踢（roles=[] no-permission）

- **症状**：多 worker 并行跑 e2e 时，部分用例的 `__save`/`__submit` 等 mutation 间歇报 `nop.err.auth.no-permission` 且 `roles=[]`；同一 spec 串行跑则全绿。
- **根因**：`nop.auth.login.allow-multiple-sessions-same-user` 默认 `false`——同一账号每次登录会挤下线（RELOGIN logout）该账号既有会话，旧 token 的 session 被 stamp 后，其请求解析出的用户上下文 roles 为空。并行 worker 各自以同一账号（如 `nop`）登录时互相踢，时序竞态决定哪个 worker 的 token 失效。
- **修复**：e2e 场景开启 `nop.auth.login.allow-multiple-sessions-same-user=true`（`LoginServiceImpl.allowMultipleSessionsSameUser`）。最简注入方式是 JVM 系统属性（如批跑脚本的 jvm-args 文件加一行 `nop.auth.login.allow-multiple-sessions-same-user=true`，Quarkus 对 `-D` 的优先级高于打包内 application.yaml，且不触发增强重建门槛）。开启后复验：同账号连续多次登录的 token 均可独立通过权限检查。
- **注意**：开启后是"多会话并存"，不是免登录——每个 worker 仍需各自登录拿到自己的 token。生产/安全姿态默认值保持 false 不受影响（仅测试 profile 或 e2e 启动参数开启）。

## 多 spec 批跑只跑了第一个 spec

- **症状**：并行/串行批跑脚本给 CLI 传多个 `--spec A --spec B --spec C`，结果每个 worker 只跑了第一个 spec 就退出，脚本却报批完成。
- **根因**：flux-test CLI 2026-12-18 前的 `collectSpecFiles` 只认**第一个** `--spec` 参数（`--dir` 才是多文件入口）。重复 `--spec` 被静默忽略。
- **修复**：2026-12-18 起 CLI 支持可重复 `--spec`（`--spec A --spec B` 收集为多文件批，去重排序，`--workers N` 可叠加并行）；旧部署（JAR 构建早于该日期）仍需逐 spec 调用一次 CLI 或用 `--dir`。

## 批跑/复跑前必须 `daemon stop`

- **症状**：改了 `_shared.ts` 等 helper 或 fixture 后复跑，行为仍是旧代码。
- **根因**：daemon 复用缓存的 spec bundle；helper 文件变更不改变 spec 文件 mtime，daemon 判定无变化而回喂旧 bundle。
- **修复**：每次修改 helper/fixture/启动参数后、批跑前执行 `cli.js daemon stop`（或对 `--no-reuse-browser` 零 daemon 模式确认无残留 driver 进程）。另注意 CLI 多实例并行会互抢同一 daemon，启动前确认无残留 driver 进程。

## 绝对值断言因共享 DB 漂移失败（fresh-DB 依赖）

- **症状**：对种子基线做绝对值断言的 spec（如库存移动的移动平均成本 6401=1200、dashboard KPI 总数）在批跑中失败，单独 fresh-DB 重启后复跑即绿。
- **根因**：其他 spec 在共享 DB 里创建/消耗同仓库同物料的单据，移动平均成本、计数等基线随之漂移。
- **修复**：绝对值断言 spec 属"严格值 spec"，运行前必须以 fresh DB 重启后端（H2：删 db 文件重启即可）；或把断言改为相对口径（如读取清理后的余额平均成本动态计算期望值，仍锚定公式而非任意数）。
- **另类漂移**：固定日期窗口的业务守卫（如休假日期重叠校验）会被此前**失败运行遗留**的同窗口单据拒绝重跑——严格值/状态机类 spec 需在创建前按业务键+窗口预清理遗留行，且清理必须能覆盖"用例中途失败跳过尾部 cleanup"的路径。

## Playwright 兼容 shim 常见缺口（下游迁移高发）

下游业务项目（如 nop-app-erp）为迁移 Playwright spec 会在 `tests/e2e/flux/` 内置 Playwright-Locator 形态的兼容 shim（`pw-page.ts`）。迁移期反复踩到的缺口形态——**spec 用 Playwright API 形态调用、shim 只实现了子集**，错误常表现为 `xxx is not a function` 或 CDP `Invalid parameters`。已修清单（供其他项目迁移时对照自查）：

- `setViewportSize({width,height})` 对象形态——只实现 `(w,h)` 位置形态时，对象被当作 width、height=undefined，Chrome 回 `Invalid parameters`（且被 shim 构造器的 `.catch(()=>{})` 吞掉，桌面用例无感、移动用例爆雷）。
- `getByPlaceholder`（placeholder 属性匹配）、`getByRole('spinbutton')`、`getByRole(name, { exact: true })` 精确语义。
- `locator(sel, { hasText })` 的 opts 转发（丢弃后 `hasText` 过滤失效，确认按钮等定位落空）。
- `locator.or()` 真**并集**（简单回退首个选择器会丢弃备选分支——确认按钮文案是「确认」时「确定」分支落空）。
- `locator.clear()`；`waitForResponse` 响应体的 `ok()` **方法**（Playwright Response.ok 是方法不是布尔属性）。
- Playwright 选择器链后缀 `>> visible=true`（非合法 CSS，querySelectorAll 抛错被吞后表现为空 candidates 超时）——shim 需在 normalize 阶段剥离。
- 页内 shim 无 `process`——`process.pid` 等改用 `Date.now()+Math.random`。

## 改 application.yaml 触发 quarkus baseline stale

- **症状**：nop-ib dev launcher 拒绝启动：`quarkus baseline stale (newer: .../application.yaml) — rerun augmentation`。
- **根因**：增量启动器按文件 mtime 对比 `target/quarkus-app/quarkus/quarkus-application.dat` 判定增强基线是否过期；`git checkout`/touch 让 yaml mtime 变新即触发（即使内容无变化）。
- **修复**：优先用 JVM 系统属性（`-D`，见上文多会话开关）替代改 application.yaml；确需改 yaml 则重新跑一次打包/增强。`touch` 基线 dat 文件绕过检查仅在确认内容未变时可用。

## 历史 Playwright 套件（已退役）

- 上游 nop-chaos-flux 已于 E4 删除 Playwright，平台 e2e 唯一运行器是 flux-test。历史 Playwright 工作区归档于 `nop-entropy-e2e/_tmp/playwright-archive/`（gitignored）；`nop-entropy-e2e/packages/e2e-shared` 是冻结源副本（见其 `FROZEN.md`），仅供下游（nop-app-erp）同步与历史对照。
- 仅在接触冻结副本/归档套件时以下事实才相关：Playwright 同一 context 下的 cookies、localStorage、sessionStorage 跨 page 共享直至 context 关闭——测试 A 写入的存储测试 B 能读到，依赖干净存储的用例须在 beforeEach 显式 clear。

## 相关文档

- `e2e-testing.md`（E2E 测试模式与标准 CRUD）
- `../00-required-reading-e2e-testing.md`（E2E 必读索引）
- `nop-entropy-e2e/README.md`（平台内部实现参考）
