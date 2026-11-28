# 2598 nop-devtools-gateway WI3——capture.upload / baseline.get/put 归档落地：文件系统存档 SPI + 脱敏终检 + ffmpeg 转码钩子 + 视觉基线版本化

> Plan Status: completed
> Completed: 2026-11-28
> Last Reviewed: 2026-11-28
> Source: nop-chaos-flux 仓库 docs/research/2026-11-17-flux-debugger-roadmap.md M6 任务 4（归档）；总体设计 §10.1（store/ SessionStore）；截图与媒体采集专章 §6（脱敏）、§8（视觉基线）、§9（归档）；M0 冻结协议 screenshot-result / dev-session / visual-baseline schema
> Related: 2594-nop-devtools-gateway-wi1.md（WI1——本 plan 替换其 `capture.upload` / `baseline.get` / `baseline.put` 三方法的快速失败留置（`ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`））；2597-nop-devtools-gateway-wi2.md（completed）

## Purpose

把 WI1 留置的两个 M0 方法（`capture.upload`、`baseline.get/put`）落地为真实归档实现：容器无关存档 SPI（模块内文件系统默认实现，对象存储/DB 适配器归宿主 successor）、脱敏终检（命中即拒绝——M6 验收"漏配规则被拦截的负向用例"）、可选 ffmpeg 转码钩子（不可用/失败诚实标记）、按 schemaFingerprint 版本化的视觉基线库。全部在 nop-devtools-gateway 模块内闭环，零 protected-area 写入。

## Current Baseline

- WI1（completed，plan 2594）：`DevToolsGatewayHandler` 对 `capture.upload` / `baseline.get` / `baseline.put` 三方法抛 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`（显式快速失败，规则 #24 留置）；M0 协议（经 2597 扩展后 methods 枚举 11 方法）编解码/校验、会话三方法、log.emit 中继、拦截帧引擎、WI2 织入/审计/关联面均已落地；runtime 含 `serviceBoundary()` / `auditRing()` / `correlator()` 取用面。
- M0 schema 已冻结：`screenshot-result.schema.json`（id/backend/width/height/encoding=base64/bytes/mime/hash/createdAt，additionalProperties:false）、`dev-session.schema.json`（version/meta(schemaFingerprint)/clock/inputs/envFrames/checkpoints/logs，"All payloads pass redaction before recording"）、`visual-baseline.schema.json`（key/imageRef/createdAt/schemaFingerprint/viewport/…）。`ProtocolSchemaValidator` 支持跨文件 $ref 解析，`RpcCodec.requireValid` 为既有校验入口。
- WI2（completed，plan 2597）：`DevToolsServiceBoundary` / `InterceptAuditRing` / `TraceCorrelator` + 双查询方法路由先例（schema 校验 + `devtools:debug` gating 的 handler 方法实现模式）；java-lint gate（3 规则）0 diagnostics 基线。
- gap：归档能力零（两个 M0 方法快速失败）；脱敏终检零（M6 验收负向用例无法执行）；视觉基线版本化零。

## Goals

- `DevToolsArchiveStore` SPI：blob put/read/list + 元数据附着，引用格式 `archive://{id}`；模块内默认实现 = 文件系统存档（根目录配置化 `nop.devtools.gateway.archive-dir`，默认 `{java.io.tmpdir}/nop-devtools-archive`），对象存储 / DB 适配器为宿主 successor。
- `capture.upload` 实装（**M0 definitions 冻结形状**，2026-11-28 实测核对）：params `{id, kind:screenshot|video|session, encoding:base64, bytes, mime, refs?}` → `RpcCodec.requireValid(params, METHODS, "definitions/captureUploadParams")` → bytes 解码 → kind=session 时 JSON 解析并按 `dev-session.schema.json` 整体校验 → **脱敏终检**（**M2 裁定：扫描对象 = 载荷解析后的字符串叶子值递归遍历**（非序列化全文——JSON 转义态会使明文 regex 漏配），负向用例以叶子值内嵌敏感模式构造；screenshot/video 二进制不扫描——范围显式化）→ 存 blob + 元数据（kind/mime/size/sha256/recordedAt）→ **M1 裁定（DoS 面）**：decoded bytes 超过 `maxUploadBytes`（配置化，默认 32MB）→ `ERR_DEVTOOLS_UPLOAD_TOO_LARGE`（新错误码），先于存档写入拒绝→ 返回 `{mediaId, url:"archive://<id>"}`（M0 captureUploadResult 冻结形状；转码状态只入存档元数据，不进协议 result——协议零变更）。
- `RedactionGuard` 脱敏终检：可配置规则集（regex 模式列表，配置化 `redaction-patterns`），对上传载荷的文本面（dev-session 全文 JSON、screenshot 元数据）扫描；命中即拒绝 `ERR_DEVTOOLS_REDACTION_BLOCKED`（负向用例：漏配规则被拦截——M6 验收）。
- ffmpeg 转码钩子：`MediaTranscoder` 可选接口 + 默认 `FfmpegTranscoder`（ProcessBuilder 调 `ffmpeg -i in.webm -c:v libx264 out.mp4`，`ffmpeg` 不可达/退出非零 → 保留原 blob + 元数据 `transcode:{status:"skipped"|"failed", reason}`——诚实标记非静默；仅对 `mime=video/webm` 触发）。
- `baseline.put` / `baseline.get` 实装（**M0 definitions 冻结形状**）：put `{baseline: VisualBaseline}`（`$ref` visual-baseline schema 校验）→ 按 `baseline.key` append-only 追加版本（imageRef 为客户端提供的引用，网关版本链记录每次 put 的完整 baseline 条目）→ 返回 `{ok:true}`（M0 冻结形状；版本号语义只存于网关版本链元数据）；get `{key}` → 最新版本条目（`{baseline: …|null}`），key 无记录 → `ERR_DEVTOOLS_BASELINE_NOT_FOUND`（新错误码；与 result 的 null 分支裁定：null 仅用于合法存在但为空的注册表态？**裁定：key 从未 put 过 → 显式错误；保证 get 永不把"未注册"伪装成空基线**）。
- 端到端测试（#22/#23）：真实 handler 入站——attach → `capture.upload`(screenshot bytes) → `{mediaId,url}` + 落盘存在；redaction 命中负向拒绝（kind=session 载荷含敏感模式）；`capture.upload`(kind=session 合法 DevSession) → 归档 + 脱敏通过；`baseline.put` ×2 同 key → `baseline.get` 返回最新条目（字段与最后一次 put 一致）；未知 key get → `ERR_DEVTOOLS_BASELINE_NOT_FOUND` 显式错误；转码 skip 标记入存档元数据（测试环境 ffmpeg 不可达为预期路径，经元数据读取断言）。

## Non-Goals

- 对象存储（OSS/S3）与 DB 元数据适配器（宿主 successor；SPI 已预留语义位）。
- ffmpeg 产物的缩略图 / 转码质量参数化（capture 专章 §9 的完整转码流水线面）。
- 归档生命周期策略（TTL 清理 / 配额 LRU——flux 侧 IndexedDB LRU 已在 M5 前端面交付，服务端保留策略随宿主集成裁定）。
- 会话重放调度（replay/ ReplayService 属总体设计 §10.1 的独立面，M6 任务未单列，保持未建）。
- 脱敏规则的自动发现/学习（规则集纯配置化；规则挖掘归 AI 面）。

## Scope

### In Scope

- `nop-dev-tools/nop-devtools-gateway` 模块内：存档 SPI + 文件系统实现、`RedactionGuard`、`MediaTranscoder` + ffmpeg 默认实现、`VisualBaselineLibrary`、handler 三方法实装、runtime 装配、错误码两条（REDACTION_BLOCKED / BASELINE_NOT_FOUND）
- 模块内 JUnit 端到端 + 单元测试
- flux 仓库 roadmap 台账注记（WI3 落地状态）

### Out Of Scope

- Non-Goals 全部；任何 nop-api-core / nop-core / nop-biz / nop-graphql-core 文件修改；协议红线核对：三方法均在 M0 冻结 definitions（captureUploadParams/Result、baselineGetParams/Result、baselinePutParams/Result）内实现——**不做任何协议 schema 变更**；版本化/转码态等超出 frozen 协议的表达全部下沉为模块内存档元数据，不进 RPC 面（draft review B1–B4 修订裁定）。

## Execution Plan

### Phase 1 - 存档 SPI + 脱敏终检 + capture.upload

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/store/`、`ws/DevToolsGatewayHandler.java`、`NopDevToolsErrors.java`

- Item Types: `Feature | Proof`

- [x] Feature: `DevToolsArchiveStore` SPI + `FileSystemArchiveStore`（根目录配置化；put(bytes,meta)→ref、read(ref)、exists(ref)；id = hash 前缀 + 序号）
- [x] Feature: `RedactionGuard`（规则集配置化；文本面扫描；命中拒绝 + 命中规则名入错误 param；不对 base64 bytes 做扫描——扫描范围显式文档化）
- [x] Feature: handler `capture.upload` 实装（type 分发 schema 校验 → 脱敏 → 存档；debug 权限 gating）
- [x] Proof: 单元测试——FS 存档 round-trip；redaction 命中拒绝 + 漏配负向用例；screenshot/dev-session schema 反例拒绝
- [x] Proof: 接线验证——`capture.upload` 经真实 handler 入站实测可达（规则 #23）

Exit Criteria:

- [x] Phase 1 各 Feature 对应新增单测全绿
- [x] 脱敏终检负向用例（M6 验收）：构造含敏感模式载荷 → REDACTION_BLOCKED 拒绝且错误含命中规则
- [x] 无静默跳过：redaction 未配置规则集时的行为显式（默认内置规则集，非空跑）
- [x] No owner-doc update required（设计决策落 `ai-dev/design/devtools-gateway-wi3-decisions.md`；**N3：存档 id 语义显式化**——blob id = 网关自派生（sha256 前缀 + 序号），与 M0 screenshot-result.hash（前端内容哈希增量复用键）语义独立、不做去重合并）
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 2 - ffmpeg 转码钩子 + 视觉基线版本化 + 端到端

Status: completed
Targets: `.../store/`、`.../ws/DevToolsGatewayHandler.java`

- Item Types: `Feature | Proof`

- [x] Feature: `MediaTranscoder` 接口 + `FfmpegTranscoder`（ProcessBuilder；不可达/非零退出 → skipped/failed 标记 + reason 入存档元数据；仅 `mime=video/*` 触发；协议 result 不携带转码态——M0 冻结形状）
- [x] Feature: `VisualBaselineLibrary`（key → append-only 版本链；get 返回最新条目 `{baseline}`；key 未注册 → `ERR_DEVTOOLS_BASELINE_NOT_FOUND` 显式错误）
- [x] Feature: handler `baseline.put` / `baseline.get` 实装（imageRef 落存档 SPI；debug 权限 gating）
- [x] Proof: 端到端测试全链（Goals 末条）——经真实 handler 的 upload/redaction-reject/session-archive/baseline 版本化/未知 key 显式错误
- [x] Proof: 转码判别测试（**M4 裁定：注入 fake `MediaTranscoder` 覆盖 success/failed/skipped 三分支 + 探测分支断言**——FfmpegTranscoder 真实 ProcessBuilder 路径仅在 ffmpeg 可达时断言转码产物，不可达时断言 skipped 标记；两种环境判别性均成立）

Exit Criteria:

- [x] Phase 2 各 Feature 对应新增单测全绿
- [x] **端到端验证**（规则 #22）：Goals 末条全链经真实 handler 入站测试通过
- [x] **接线验证**（规则 #23）：baseline.put/get 经 handler 入站分发实测可达
- [x] 协议红线核对：三方法 params/result 校验全部经 M0 既有 definitions 通过；零 schema 变更（B1–B4 修订：超出 frozen 协议的表达下沉模块内元数据）
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 3 - Closure

Status: completed
Targets: plan、daily log

- [x] `./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` 全绿 + java-lint gate 0 diagnostics
- [x] 独立子 agent closure audit 并回写证据

Exit Criteria:

- [x] Closure Gates 全勾选 + `check-plan-checklist.mjs --strict` exit 0

## Draft Review Record

- dispatch review to 独立子 agent（对抗性 draft review，2026-11-28）
- iteration 1：**rejected**——B1–B4（三方法 params/result 设计与 frozen M0 definitions 不匹配：扁平 params / `{mediaId,url}` / `{ok}` / get 仅 key 无 version / 版本字段无处表达）+ M1（bytes 无大小上限 DoS 面）+ M2（脱敏扫描序列化形态未裁定）+ M3（put 并发竞态未裁定）+ M4（ffmpeg 测试判别性不足）+ N1（WI1 留置表述与代码不符）+ N2（null 分支分工）+ N3（blob id 与 M0 hash 关系）+ N4（错误码命名模式提示）。
- 修订：B1–B4 = 全部改为 frozen 形状内实现（扁平 params 校验、`{mediaId,url:"archive://"}`、put `{ok}`、get 仅 latest；版本链/转码态下沉模块内存档元数据，零 schema 变更）；M1 = `maxUploadBytes`（默认 32MB）+ 新错误码 UPLOAD_TOO_LARGE；M2 = 字符串叶子值递归扫描裁定；M3 = 同步块 + 原子版本自增；M4 = fake transcoder 三分支注入 + 探测分支断言；N1–N3 = 表述/裁定修正。Plan Status → active。

## Closure

> Completed: 2026-11-28

Status Note: 本 plan 三方法在 frozen M0 definitions 内实现（draft review B1–B4 修订裁定，零 schema 变更）；Phase 1–3 全部完成。前置 closure audit（独立子 agent，commit f06bd7d068 基线）PASS，findings A1–A3 已修缮（A1 转码三分支 fake 用例补齐 + 探测分支断言、A2 措辞随 A1 收敛、A3 matchedRule param 断言补齐）+ import 分组机械归位；修缮后 54/54 复跑绿。

Closure Audit Evidence:

Reviewer / Agent: 独立子 agent closure audit（对抗性全文审计，Phase 3 前置轮；draft review 亦为独立子 agent iteration 1 rejected → 修订）

Evidence:
- `./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` exit 0（54/54，A1–A3 修缮后复跑；audit 实测 52/52 于修缮前基线）；
- `ai-dev/tools/run-java-lint.sh nop-dev-tools/nop-devtools-gateway` → gate rules 0 diagnostics（修缮前后均 0）；
- M6 验收负向面：TestArchiveEndToEnd 步骤 2（userAgent 叶子值 `password=…` → redaction-blocked 经真实 handler）；
- 协议零变更：WI3 两 commit 对 src/test/resources/protocol/ diff 为空；模块 schema/fixtures 与 flux 仓库语义逐定义一致（audit 实测 SAME×6 + JSON identical；字节差异为 2597 期间既有格式排序，非本 plan 引入）；
- 非 Goal 面零侵入：`git diff 6313cf6ce4..HEAD --stat -- nop-api-core nop-core nop-biz nop-graphql-core` 为空（audit 核对）。

## Closure Gates

- [x] 行为/契约结果达成：capture.upload（screenshot + dev-session）/ baseline.put/get 最新版本返回 / redaction 负向拒绝端到端全链测试绿
- [x] 转码不可用诚实标记路径有判别性测试（无静默跳过）
- [x] M0 协议红线核对完成：三方法校验走既有 definitions；若有缺口已按红线回写并登记
- [x] 无被静默降级的 in-scope defect / contract gap（对象存储/DB 为显式 Non-Goal + successor，非静默）
- [x] owner docs：`ai-dev/design/devtools-gateway-wi3-decisions.md` 已落档（SPI 边界、FS 默认实现语义、脱敏扫描范围显式化、转码诚实标记）
- [x] `./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` exit 0
- [x] import 分组规范符合（io.nop.* → java.* → static，组间空行）
- [x] 独立子 agent closure audit 完成并回写 plan Closure 段证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2598-nop-devtools-gateway-wi3.md --strict` exit 0

## Deferred But Adjudicated

### 对象存储 / DB 元数据适配器

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 容器无关 SPI 已预留语义位（put/read/list + 元数据）；OSS/DB 依赖宿主部署形态，模块内 FS 实现已满足 M0 方法契约与 M6 归档语义验证。
- Successor Required: yes
- Successor Path: 宿主集成 WI（随 WI4 联调立 plan）

### 归档生命周期策略（TTL/配额）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 服务端保留策略依赖宿主部署与合规要求，前端侧 LRU 已在 M5 交付。
- Successor Required: yes
- Successor Path: 宿主集成 WI