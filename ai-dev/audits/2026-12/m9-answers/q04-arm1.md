Q4: beans.xml 中 ioc:default 的含义是什么？
Answer:
`ioc:default` 标记"缺省 bean"。XDef 定义明确说明：`@ioc:default 是否缺省bean。如果设置为true，则相当于自动为bean增加condition-on-missing-bean的条件`（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/beans.xdef:218）。
即该 bean 仅在容器中没有同类型/同 id 其他 bean 时才生效，因此模块可以提供一个默认实现，而应用或另一个模块通过定义自己的 bean（同 id 覆盖，`ioc:allow-override`，同文件:224）替换它。
实例：nop-message 通过 `ioc:default="true"` 注册默认 broker，切换 Kafka 就是覆盖同 id bean（docs-for-ai/03-modules/nop-message.md:19-24）。
注意：`ioc:default` 是无条件兜底，与配置项取值无关（docs-for-ai/03-modules/nop-credential.md:109）。
ToolCalls: 2
