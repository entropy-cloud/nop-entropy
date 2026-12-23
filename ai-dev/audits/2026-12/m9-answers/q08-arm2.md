Q8: 权限校验的 interceptor 链是什么？
Answer:
BizModel 执行管道在方法调用前做权限检查：入口是 `IBizAuthChecker`，默认实现 `DefaultBizAuthChecker.checkAuth(bizObjName, objId, fieldName, ISecurityContext)`，内部委托 `GraphQLActionAuthChecker.checkAuth(bizObjName, fieldName, field.getAuth(), ctx.getActionAuthChecker(), ...)` 按 `bizObjName + ':' + action` 权限串校验（nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/DefaultBizAuthChecker.java:34-70；docs-for-ai/02-core-guides/service-layer.md:197）。
数据层另有 `checkDataAuth` 数据权限检查与 `checkMetaFilter`（在 I*Biz.get()/requireEntity() 与 CrudBizModel 查询中追加数据权限过滤，service-layer.md:19、44）。
注：xbiz 动作未声明 `<auth>` 即公开，`nop.auth.enable-action-auth` 默认关闭（service-layer.md:214）。
ToolCalls: 4
