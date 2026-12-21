# API 调试工作台 — 前端架构与信息架构

> Status: active（规范性设计）
> 父文档：`ai-dev/design/api-workbench/README.md` · 对标验收基准：`ai-dev/analysis/2026-12/2026-12-21-api-workbench-external-benchmark.md`（P0/P1/P2 清单）

## 分层（对标 GraphiQL Provider/Interface，架构建议①）

```
core/    状态核（无 DOM 依赖）：ConnectionStore / EnvStore / HistoryStore / RequestState
         持久化 = localStorage，namespace `nop-api-workbench:`（P0-9 隔离）
transport/ 请求执行抽象：LocalTransport（同源 fetch，cookie 认证）
                          ProxyTransport（经 /r/ApiWorkbench__proxy，x-access-token 注入）
         两工作台共享同一套连接/环境/凭据状态核（架构建议①）
ui/      纯渲染组件（函数式组件 + 轻量 h() helper），只订阅 core
```

- 约束：`ui/` 不得直接 fetch；`core/` 不得碰 DOM。与 xlang 调试「前端不得依赖后端仓」精神同构（E11），单模块内以分层落实。
- 语言：vanilla ES modules + CSS custom properties（design tokens），无构建步骤，产物直放 `META-INF/resources/api-workbench/`（E4/E6/E14）。

## 信息架构

```
┌────────────────────────────────────────────────────────────┐
│ ConnectionBar: 连接下拉（P0-5）· 新建/编辑连接 · Authorize(P0-8) │
│ │ 环境切换（P0-6）· 能力徽标（introspection/rest 表单可用性 R-2a/b）│
├──────────────┬─────────────────────────────┬───────────────┤
│ Sidebar      │ Editor 区                    │ Response 区    │
│ Workbench Tab│ ┌ Query / REST 请求编辑 ┐     │ 状态码/耗时/    │
│  GraphQL|REST│ │ 变量 / Headers 分栏(P0-4)│  │ headers/body树 │
│ Schema 树    │ └───────────────────────┘    │ 错误定位       │
│ Docs 浏览器  │ [Execute] [Prettify] [Format] │ 历史内联重放    │
│ (可搜索,P0-2)│                              │               │
│ History(P0-10)│                             │               │
└──────────────┴─────────────────────────────┴───────────────┘
```

- REST Workbench Editor 区 = spec 驱动表单（服务树选择 → 参数表单按 args 生成：type 字符串映射 input 控件族；JSON 模式手输兜底 R-2b）+ Execute → curl 回显 + 响应三段展示（P0-7）。
- 多 tab 会话（P1-15）：tab = (workbenchType × connection × document)，逐 tab 独立持久化。

## 安全渲染（R-6 落地）

- CSP meta：`default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:`。
- 所有远端文本（SDL、响应体、错误消息）走 `textContent` 渲染，代码高亮用纯词法着色器（不注入 HTML）；全仓禁用 `innerHTML`/`insertAdjacentHTML`（实现期 lint 检查项）。
- token 输入框 `type=password` + 掩码切换；localStorage 键不含明文 token 的导出功能。

## 编辑器（R-5 裁定）

- 自实现轻量编辑层：`contenteditable`/`textarea` + 覆盖层高亮 + SDL 词法补全（type/field/arg 三级）；不做 Monaco/CodeMirror 引入（体积与无构建约束）。
- 叶子节点自动补全（P0-3）：补全选字段时按 SDL 自动展开非标量字段的子选择集。

## 主题（P1-17）

- CSS custom properties 双层：`--aw-*` design tokens（色板/间距/字号）+ 深浅色两套值；跟随系统 `prefers-color-scheme`，手动覆盖存 localStorage。
- 与 Nop 管理端观感对齐：色板基线取 `nop-web-site` 产物中的主题变量实测值（实现期抽取）。
