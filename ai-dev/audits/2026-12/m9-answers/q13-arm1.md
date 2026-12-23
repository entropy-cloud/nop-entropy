Q13: NopIoC 的 AOP 支持是什么形式？（注解拦截还是代码生成？）
Answer:
1. 不是 Spring @Aspect 注解式，也不做运行时字节码增强：仓库明确"不要把 Spring 专有注解和 Spring AOP 用法当作当前仓库默认模式"（docs-for-ai/02-core-guides/ioc-and-config.md:12），Spring `@Aspect/@Around` 样式被列为反例（同文件:402）；平台采用源码生成式 AOP（AGENTS.md: Nop uses source-code generated AOP, not runtime bytecode manipulation）。
2. IoC 层：beans.xml 中声明 `<ioc:interceptor bean="!bean-name" order="!#int=100" xdef:name="BeanInterceptorModel">`，按 bean 名 + 顺序注册拦截器（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/beans.xdef:140）。
3. 容器保证拦截器 bean 先于宿主 bean init（`BeanDefinition.collectDepends` 包含 `ioc:interceptors` 依赖边）（docs-for-ai/02-core-guides/ioc-and-config.md:344）。
4. Biz 层：xbiz 模型 `<interceptors><interceptor name order forAnnotations forMethods><source>xpl</source>` 用 XPL 片段在生成 BizModel 时织入方法拦截（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/xbiz.xdef:100-105）。
ToolCalls: 6
