Q4: beans.xml 中 ioc:default 的含义是什么？
Answer:
`ioc:default="true"` 把该 bean 标记为同类型 SPI 的默认实现/兜底 bean：容器按类型注入时若无显式 ref，会落到 default bean；部署方在同 id 或同类型上声明自己的 bean 即可覆盖切换后端（如 nop-message 的 Kafka/Pulsar/Local 切换，docs-for-ai/03-modules/nop-message.md:5-24）。
`ioc:default` 是无条件兜底，与配置项取值无关（docs-for-ai/03-modules/nop-credential.md:109）。
模型上它是 bean 定义的属性（xml name: ioc:default，见 nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/model/_gen/_BeanConfigModel.java:35、_BeanSetModel.java:35）。用例：`<bean id="nopSequenceGenerator" class="io.nop.dao.seq.UuidSequenceGenerator" ioc:default="true"/>`（nop-datav/nop-datav-service/src/test/resources/_vfs/test/datav/auth-test.beans.xml:10）。
ToolCalls: 4
