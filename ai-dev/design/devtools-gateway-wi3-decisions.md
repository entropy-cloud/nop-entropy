# DevTools 网关 WI3 设计决策（plan 2598）

> 记录架构决策与使用契约；代码层事实以源码为准（`nop-dev-tools/nop-devtools-gateway/store/`）。

## D1 存档面：容器无关 SPI + 文件系统默认实现

`DevToolsArchiveStore`（put/read/exists/readMetadata，引用 `archive://<id>`）+ `FileSystemArchiveStore`（布局 `<root>/blobs + <root>/meta`，根目录 `nop.devtools.gateway.archive-dir` 配置化，默认 tmpdir）。对象存储/DB 适配器归宿主 successor（plan Deferred）。**N3 裁定**：blob id = 网关自派生（sha256 前 12 hex + 序号），与 M0 `screenshot-result.hash`（前端内容哈希增量复用键）语义独立，不做跨面去重。

## D2 三方法全部在 frozen M0 definitions 内实现（draft review B1–B4 裁定）

- `capture.upload`：扁平 params 校验（`definitions/captureUploadParams`）→ bytes 解码 → **M1 大小上限**（`maxUploadBytes` 默认 32MB，超限 `ERR_DEVTOOLS_UPLOAD_TOO_LARGE`）→ kind=session 时 JSON 解析 + dev-session schema 整体校验 → 脱敏终检 → 转码钩子（先于存档，状态入同一 blob 元数据）→ 存档 → 返回冻结形状 `{mediaId, url}`。转码态只入存档元数据，不进 RPC 面。
- `baseline.put`：`definitions/baselinePutParams`（`$ref` visual-baseline 校验）→ key 版本链追加（**M3**：同步块 + 原子版本自增，网关单进程线性化）→ `{ok:true}`。
- `baseline.get`：仅 `{key}` → 最新版本条目 `{baseline}`；key 未注册 → `ERR_DEVTOOLS_BASELINE_NOT_FOUND`（**N2 裁定**：不以 null 伪装缺失；null 分支保留给未来"显式清空"语义）。版本链为模块内存档元数据，不进 RPC 面。

## D3 脱敏终检扫描面（M2 裁定）

`RedactionGuard` 扫描**载荷解析后的字符串叶子值递归遍历 + Map 键名**（非 JSON 序列化全文——转义态使明文 regex 漏配/误配）；screenshot/video 二进制不扫描（范围显式化）；命中即拒绝 `ERR_DEVTOOLS_REDACTION_BLOCKED`（param: matchedRule）。规则集配置化，内置默认集非空（规则 #24：无静默空跑）。M6 验收"漏配规则被拦截的负向用例"由 `TestArchiveEndToEnd` 步骤 2（userAgent 叶子值内嵌 `password=…`）承载。

## D4 转码钩子（M4 裁定）

`MediaTranscoder` 接口 + `FfmpegTranscoder`（ProcessBuilder webm→mp4）。状态机 TRANSCODED/SKIPPED/FAILED + reason 入存档元数据（诚实标记非静默）；仅 `mime=video/*` 且 transcoder.available() 时触发；不可达 → skipped。测试策略：fake transcoder 注入覆盖三状态分支，真实 ProcessBuilder 路径按探测可用性分支断言。
