Q13: NopIoC 的 AOP 支持是什么形式？（注解拦截还是代码生成？）
Answer:
形式是“注解声明切点 + 源码生成代理类”：
- 容器启动时 `AopBeanProcessor` 收集实现了 IMethodInterceptor 且带 ioc:pointcut 的 interceptor bean，按注解（annForInterceptors）匹配需要拦截的 bean（nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/AopBeanProcessor.java:67-110）。
- 代理类由 `AopCodeGenerator` 生成，命名规则为包名 + `类名__aop`（nop-kernel/nop-core/src/main/java/io/nop/core/reflect/aop/AopCodeGenerator.java:40、406），测试产物可见 `MyClass__aop.java`（nop-core-framework/nop-ioc/src/test/resources/io/nop/ioc/aop/MyClass__aop.java）。
- 运行期调用链为 AopMethodInvocation 驱动 interceptor 列表（nop-kernel/nop-core/src/main/java/io/nop/core/reflect/aop/AopMethodInvocation.java），不做运行时字节码增强（无 cglib）。
ToolCalls: 4
