# 05-examples — 应用开发代码示例

> **派生视图，以 X 为准**：示例文件与速记为教学摘要，规范主体为 `02-core-guides/` 各 guide 与 `03-modules/` 各 owner doc；如有冲突，以 owner 文档为准。
>
> 从真实项目（nop-app-erp 等）抽取并**大幅精简**的参考模板。类名/方法名已泛化，与任何具体业务无关。
> 不是可直接编译的代码，而是展示关键模式和约定的最小骨架。
>
> **从零创建外部应用项目时**，配合 `../03-runbooks/bootstrap-new-application.md` 阅读以下配置/模型示例。

## 文件清单

| 文件 | 展示的模式 |
|------|-----------|
| `orm-model.orm.xml` | **完整最小 ORM 源模型**（代码生成源头）：`<orm>` 根属性 + `<domains>` + `<dicts>` + 主子表实体（主键策略、逻辑删除、字典、to-one/to-many 关系、唯一键、索引） |
| `beans-registration.beans.xml` | `app-service.beans.xml` 写法：导入生成物 + 自定义 BizModel 注册（`ioc:type="@bean:id"`）+ 普通 bean 注册 + 条件注册 |
| `application.yaml` | 最小可运行 Quarkus 应用配置：H2 数据源、auth/jwt、site-map、ORM 自动建表、端口、dev profile |
| `entity-class.java` | 简单实体 + 领域方法 + `requireBiz` 只读查询关联实体 + `computeIfAbsent` 缓存 |
| `ibiz-and-bizmodel.java` | IBiz 接口 + BizModel：Order（@RequestBean/@Name/@Optional/@BizAction）+ Product（defaultPrepareSave/Update/Delete 钩子 + sql-lib mapper） |
| `dto-and-errors.java` | `@DataBean` DTO + `ErrorCode.define()` 错误码（含 `.param()` 参数） |
| `test-examples.java` | 简单测试 + 快照录制回放 + 多步骤流程 + 复杂断言，四种测试模式 |
| `sql-lib-and-mapper.java` | `<eql>`（实体属性名）vs `<sql>`（数据库列名）+ `@SqlLibMapper` 接口 |
| `delta-customization.java` | 继承平台 BizModel + beans 替换注册 |

## 核心速记

覆盖 ORM 源模型、Entity/BizModel 写法、参数与 DTO、错误码、Delta、配置六大主题的最小骨架。此处不复制规则正文，规范结论以各 owner 文档为准：ORM/模型见 `../02-core-guides/model-first-development.md`，服务/BizModel 见 `../02-core-guides/service-layer.md`，错误码见 `../02-core-guides/error-handling.md`，Delta 见 `../02-core-guides/delta-customization.md`，IoC/配置见 `../02-core-guides/ioc-and-config.md`。
