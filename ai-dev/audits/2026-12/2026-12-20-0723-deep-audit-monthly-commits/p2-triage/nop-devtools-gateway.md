# nop-devtools-gateway — P2 Minor 核查台账

统计：waived 0 / test 0 / fixed 7 / already-fixed 1 / skip 1 / concurrency-analysis 0（F-10 拆分：attach/sweep 部分 already-fixed，残留项并入 fixed）

### F-nop-devtools-gateway-05 `devtools:record:cross-user` 从未校验/置位
- 判定：fixed
- 处置：`record.start` 按 `DevToolsPermissions.RECORD_CROSS_USER` 实际核验后置位 options `allowCrossUser`（`IRecordingGatewaySpi.OPTION_ALLOW_CROSS_USER`，与 recorder `META_ALLOW_CROSS_USER` 同名，经 SPI options 透传为会话 metadata）；无权限位不置位（fail-closed 保持）。
- 验证：TestRecordingSpiWiring.recordStartSetsCrossUserOptionOnlyWithPermission（job 见文末）

### F-nop-devtools-gateway-06 `DevToolsCorsFilter` 未注册
- 判定：fixed
- 处置：新增 `_vfs/nop/devtools/gateway/beans/gateway-defaults.beans.xml` 注册 `nopDevToolsCorsFilter`（`nop.devtools.cors.enabled` 门控，默认 false 缺省装配零变化）；新增 `nop.devtools.cors.path-prefixes` 路径前缀作用域配置。`Vary: Origin` 追加合并未做：`IHttpServerContext` 无响应头读取 API，无法合并（记为接口面限制，登记遗留）。
- 验证：编译通过 + 既有 TestDevToolsGatewaySession 回归

### F-nop-devtools-gateway-07 `ICaptureMediaStoreSpi` 死接线
- 判定：fixed
- 处置：删除 `ICaptureMediaStoreSpi`、Runtime mediaStoreSpi 字段/getter/setter、Config 的 IoC 发现块、`DevToolsVfsStore.getMedia`（无任何 main 消费方；kind=session 已由 recordingSpi.appendClientEntries 承担）。
- 验证：全模块编译 + 测试（getMedia 测试删除，无消费面残留 grep 干净）

### F-nop-devtools-gateway-08 错误响应 code==message
- 判定：fixed
- 处置：`sendError` message 改取 `e.getMessage()`（异常默认描述）；整个出站包 try/catch 兜底，构造/校验失败时经 `sendRaw`（JsonTool 直出、不经 schema 校验）出站并 warn 日志，不再逸出 onMessage。params 子对象未加：rpc-envelope schema 属 M0 冻结协议，扩参数面须回上游两端同步（记遗留）。
- 验证：TestDevToolsGatewaySession.attachWithoutPermissionRejected 增加 message≠code 断言

### F-nop-devtools-gateway-09 ProtocolSchemas NPE + 重复快照
- 判定：fixed
- 处置：`getResourceAsStream` null 检查 → `NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("file")`；IOException 分支同改 NopException（弃用裸 IllegalStateException）；删除 `src/test/resources/protocol/` 全部重复快照（经 cmp 逐字节与 main 一致），测试直用 main 资源；javadoc 修正为快照唯一存放 `src/main/resources/protocol/`。
- 验证：TestProtocolConformance.missingSchemaResourceFailsExplicitly + 既有 conformance 全绿

### F-nop-devtools-gateway-10 attach/sweep 非原子 + boundSession 可见性 + pending 覆盖
- 判定：already-fixed（attach/sweep 部分）+ fixed（残留两项）
- 处置：attach 已 `compute` 原子化、sweep 已 `remove(id, session)`（plan 2646 T-4a 落地，证据 DevToolsSessionManager.attach/sweepExpired）；残留修复：`boundSession` 声明 `volatile`（onMessage 与 onClose 容器线程不同，真实可见性缺口）；`pendingByEventId` 改 `putIfAbsent`，冲突时追加 `#<seq>` 唯一化（前一个等待者不被覆盖/误删）。
- 验证：TestInterceptFrameEngine 既有 eventId 断言 + 全模块回归

### F-nop-devtools-gateway-11 拦截帧同步阻塞等待 resolve
- 判定：skip(design-tradeoff)
- 处置：运行场景分析——织入面 `RecordingServiceBoundaryCollector.interceptBoundary` 消费方为平台服务边界（servlet/阻塞式请求线程模型，`IHttpServerContext`/`Supplier<CompletionStage>` 语义），非 vert.x 事件循环；超时已有配置面 `nop.devtools.gateway.intercept-default-timeout-ms`（默认 3000，方法级覆盖需织入层传参）。异步化属跨模块设计变更（返回 CompletionStage 需重构织入层契约），成本远超本批次 Minor 收益。
- 验证：不适用

### F-nop-devtools-gateway-12 putContent/getContent 不转义 + applyPatch 非真 RFC 6902
- 判定：fixed
- 处置：`putContent/getContent` 增加 `requireSegment`：fileName 为空/含 `/`/含 `..` 抛新错误码 `ERR_DEVTOOLS_STORE_PATH_INVALID`（dir 为模块常量、fileName 可携带外部输入如 ledgerId）；`applyPatch` 对含 `/` 的 path（去前导 / 后）显式抛 `ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID` 并声明仅支持顶层键。
- 验证：TestDevToolsVfsStore.putContentRejectsPathTraversalFileName / getContentRejectsPathTraversalFileName + TestInterceptFrameEngine.patchRejectsNestedPointerPathExplicitly

### F-nop-devtools-gateway-13 上传无上限 + extractUserContext 吞异常 + base64 落通用错误
- 判定：fixed
- 处置：新增配置 `nop.devtools.gateway.max-upload-bytes`（默认 5MB），capture.upload 解码前检查长度 → 新错误码 `ERR_DEVTOOLS_MEDIA_TOO_LARGE`（附 limit/actual 参数）；kind=session base64 解码失败映射既有 `ERR_DEVTOOLS_MEDIA_INVALID_BASE64`；`extractUserContext` 捕获分支新增 warn 审计日志 `nop.devtools.gateway.auth-failed`（不含 token）。token 无效 vs 缺失仍统一 NO_AUTH（不向外区分，避免探测面）。
- 验证：TestDevToolsGatewaySession.captureUploadRejectsOversizedPayload + TestRecordingSpiWiring.captureUploadSessionInvalidBase64FailsExplicitly

---
验证 job id：
- 编译：job-mxv73wn0-527（nop-ib check，nop-devtools-gateway ok=true，exit 0）
- 测试：job-mxv73wn0-573 + job-mxv73wn0-578（nop-ib test --class 快路径）：
  - TestInterceptFrameEngine 8/0；TestDevToolsVfsStore 8/0；TestProtocolConformance 6/0
  - TestRecordingSpiWiring 15/0；TestDevToolsGatewaySession 11/0
- 环境性备注：全模块 `test -pl` 因并行批次的 nop-wf-core 未提交文件（IWorkflowStore/TestIWorkflowStoreOverloadCompat）编译失败无法走通（job-mxv73wn0-553），以 focused --class 结果为准；pom 陈旧触发 Maven 回退（nop-cli-core pom，非本批次）。
遗留登记：Vary 追加合并需 IHttpServerContext 响应头读取 API（现无）；rpcError params 子对象需回 M0 上游同步 schema；F-11 异步裁决为跨模块设计变更未实施（超时可配 nop.devtools.gateway.intercept-default-timeout-ms）。
