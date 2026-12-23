# AI 端到端验收设计（N9.2）

**日期**：2026-09-28
**状态**：final（2026-12-23 执行完毕，plan 41；执行记录：m9-index-build.md / m9-scoring.md / m9-scenario-b-scoring.md / m9-acceptance-report.md；结论=不达标，缺口回灌 N12.1/N12.2）

## 验收场景

### 场景 A：平台知识获取

20 个覆盖 nop 平台核心领域的问题，nop-code 辅助 agent 与仅 grep/read 基线 agent 对比。

| 领域 | 示例问题 |
|------|---------|
| BizModel | "NopAuthUser 的 GraphQL query 有哪些？" |
| ORM | "orm.xml 中 entity 的 tableName 是怎么配置的？" |
| Delta | "Delta 定制如何覆盖基线模型？" |
| IoC | "beans.xml 中 ioc:default 的含义是什么？" |
| XLang | "XPL 模板引擎如何输出表达式结果？" |
| CodeGen | "codegen 模板如何访问 model 属性？" |
| Workflow | "workflow 的 transition 如何配置 condition？" |
| Security | "权限校验的 interceptor 链是什么？" |

### 冻结题目清单（20 题，2026-12-23 定稿；arm 执行期间不得修改）

1. NopAuthUser 的 GraphQL query 有哪些？
2. orm.xml 中 entity 的 tableName 是怎么配置的？
3. Delta 定制如何覆盖基线模型？
4. beans.xml 中 ioc:default 的含义是什么？
5. XPL 模板引擎如何输出表达式结果？
6. codegen 模板如何访问 model 属性？
7. workflow 的 transition 如何配置 condition？
8. 权限校验的 interceptor 链是什么？
9. Nop 平台的增加/修改/删除 SQL 如何通过 EQL 执行？举例。
10. xmeta 与 orm 模型的关系是什么？前端表格如何用 xmeta 渲染？
11. NopOrm 的主子表（one-to-many）在 orm.xml 中如何建模？
12. GraphQL 的 batch 加载（DataLoader）在 Nop 中如何配置或实现？
13. NopIoC 的 AOP 支持是什么形式？（注解拦截还是代码生成？）
14. 定时任务（quartz/job 模块）如何定义与调度？
15. NopConfig 的配置变量引用语法（@ConfigInject 或 cfg:）是什么？
16. 错误码如何在 errors.xml 定义并抛出（NopException 用法）？
17. 依赖注入 @Inject 在 NopIoC 中的字段可见性要求是什么？
18. Nop 平台的单元测试基类（JunitAutoTestCase）提供哪些能力？
19. 分库分表或 sharding 在 NopOrm 中如何配置？
20. 前端（nop-web/antd）页面定义文件（.view.xml）的结构是什么？

### 场景 B：应用开发任务

5 个基于 Nop 的开发任务（新增实体+CRUD 页面、实现审批流、编写 batch 任务、新增 GraphQL API、编写 XLang 脚本）。

### 评分维度

1. **准确性**：回答与 docs-for-ai ground truth 的一致性
2. **引用正确性**：引用的文件路径/类名/方法名是否正确
3. **工具调用效率**：nop-code 组的工具调用次数 vs 基线组
4. **token 效率**：nop-code 组的 token 消耗 vs 基线组

### 通过标准

- nop-code 组在准确性上不低于基线组
- nop-code 组在工具调用效率上优于基线组 ≥ 20%
- 如果不达标 → 缺口回灌为新的 Work Item（N9.7 负责）
