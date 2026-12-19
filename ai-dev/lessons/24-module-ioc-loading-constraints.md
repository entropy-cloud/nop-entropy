# Lesson：新模块的 IoC 装载三硬约束（`_module` 标记 / `app-*.beans.xml` 命名 / collect-beans 前缀）

> Status: active lesson
> Created: 2026-12-19
> Source: observability WI4（plan 2622）装配集成测试实证；plan 2620 的 WI2 装配缺口修复

## 现象

新模块 `nop-observability` 的 `_vfs` bean 文件在一切 IoC 容器（含 autotest 容器）中**从未装载**：`TraceFacadeProvider` 注册器与边界 span 拦截器 bean 静默缺席，单元测试全绿（测试不经容器），集成装配测试（guide 规则 23）才暴露。

## 三条硬约束（缺一即静默失效，无任何报错）

1. **模块发现标记**：`src/main/resources/_vfs/<族>/<moduleId>/_module`（空文件即可）。`ModuleManager` 以 VFS 模式 `*/*/_module` 发现模块；无标记 = 模块不存在——`app-*.beans.xml` 再正确也不会被装载。
2. **bean 文件命名**：模块自动装载只认 `<module>/beans/` 下的 `app.beans.xml` 与 `app-*.beans.xml`（`IocConfigs.CFG_IOC_APP_BEANS_FILE_*`，`AppBeanContainerLoader.isAppBeans`）。其他命名（如 `<module>.beans.xml`）被静默忽略（日志仅 `nop.ioc.app-beans-file-is-ignored`）。
3. **collect-beans 前缀匹配是纯 bean-id 字符串匹配**：跨模块收集要求 (a) 提供方模块已被发现（约束 1）、(b) bean id 前缀与消费方 `name-prefix` 完全一致、(c) 无需消费方 pom 依赖（VFS 合并面）。新链首 bean 无顺序参照，`ioc:sort-order` 默认 100。

## 规则

- 新建模块时，脚手架清单必须同时包含：pom、`_module` 标记、`beans/app-<module>.beans.xml`（如有 bean）、`nop-vfs-index.txt`（graalvm/索引面备用）。
- **规则 23（接线验证）不可省**：本缺陷在组件级单测全绿下存活了两轮 plan 与全部 WI2 验收，直到 WI4 的装配 autotest 才暴露。
- 排查口诀：bean 不在容器 → 先查 `_module` 标记，再查文件名是否 `app-*`，最后查 collect-beans 前缀。

## 关联

- 实证：plan 2622（commit 66e6b0887a）；回归钉 `TestTraceRpcInterceptorWiring`（nop-biz autotest，断言 collect-beans 链含拦截器实例）。
