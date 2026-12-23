Q8: 权限校验的 interceptor 链是什么？
Answer:
1. GraphQL 层：GraphQLEngine 执行前检查 `context.getActionAuthChecker()`（nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLEngine.java:380），GraphQLActionAuthChecker 逐 field 调 `checkAuth(objTypeName, fieldSelection, checker, serviceContext, ...)` 校验字段级权限（nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLActionAuthChecker.java:53-91）。
2. IActionAuthChecker 由 ServiceContextImpl 持有（nop-kernel/nop-core/src/main/java/io/nop/core/context/ServiceContextImpl.java:31,159），默认实现为 DefaultActionAuthChecker implements IActionAuthChecker（nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/auth/DefaultActionAuthChecker.java:26）。
3. Biz 层：DefaultBizAuthChecker implements IBizAuthChecker，内部转调 `GraphQLActionAuthChecker.checkAuth(bizObjName, fieldName, field.getAuth(), ctx.getActionAuthChecker(), ctx, false)`（nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/DefaultBizAuthChecker.java:34,61）。
4. 数据权限：CrudBizModel 用 `AuthHelper.appendFilter(context.getDataAuthChecker(), ...)` 追加过滤、IDataAuthChecker 做行级过滤（nop-service-framework/nop-biz/src/main/java/io/nop/biz/crud/CrudBizModel.java:417,815）；字段级由 ObjMetaBasedValidator 检查 permissionSet（nop-service-framework/nop-biz/src/main/java/io/nop/biz/crud/ObjMetaBasedValidator.java:333-361）。
5. 方法拦截：xbiz 模型支持 `<interceptors>`（BizInterceptorModel，按 order / forAnnotations / forMethods 匹配，`<source>xpl</source>` 注入逻辑）（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/xbiz.xdef:100-105）。
ToolCalls: 10
