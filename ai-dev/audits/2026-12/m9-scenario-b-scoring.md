# M9 场景 B 盲评打分（arm1 vs arm2）

- Date: 2026-12-23
- Scorer: m9b-scorer（独立子代理，盲评，仅按内容质量）
- 题面: `_tmp/m9-scenario-b/TASKS.md`
- 产物: `_tmp/m9-scenario-b/{arm1,arm2}/`（两 arm 均已通过 `mvnw -o package` BUILD SUCCESS，评分前已由 lead 独立验证）
- 判据: 每任务 completeness / compliance 各 0–2，满分 20/arm。

## 打分依据（对照主仓真实 schema 与示例）

- `/nop/schema/orm/orm.xdef` + `orm/entity.xdef`（nop-kernel/nop-xdefs）：确认 `entity displayName/className/tableName`、`column code/propId/stdSqlType/precision/mandatory`、`relations/to-many/to-one + join/on(leftProp,rightProp)`、`refPropName`、`tagSet`、`<comment>`、`registerShortName` 均为合法元素/属性。
- `/nop/schema/wf/wf.xdef` + `wf/assignment.xdef`：确认 `<start startStepName>`、`<end>`、`<step>`、`<transition splitType="or">`、`<to-step stepName order>`（WfTransitionToModel 带 `caseValue/order/label`，子元素 `<when>xpl-predicate`）、`<to-end>`、`<actions>/<action common local>`、`<assignment><actors><actor actorId actorType actorModelId>`、根属性 `bizEntityStateProp` 均合法。
- `/nop/schema/task/batch.xdef` + 真实样例 `nop-batch/nop-batch-sys/.../non-broadcast-consumer.batch.xml`：确认 `taskName/batchSize/saveState/transactionScope/concurrency/taskKeyExpr`、`loader/orm-reader entityName + query/filter(eq name value)`、`loader <source>`、`processor <source>`、`consumer <source>` 合法；**batch.xdef 不存在根级 `<listener name=...>` 元素**（监听语义由 `onTaskEnd` 等 `xpl-fn` 回调承担）。
- `@BizModel` 惯例：`nop-auth-service` 等所有真实 BizModel 均用简单名（如 `@BizModel("DemoAuth")`）；`nop-ai/nop-ai-rag` 测试注释明确记录 **`/` 前缀（历史 `@BizModel("/NopAiRag")`）会产生非法 GraphQL 名称**，属平台违规。
- XPL：真实模板（如 `nop-benchmark-xpl/templates/stocks.xpl`、`nop-wf .../impl_GenWorkflow.xpl`）根标签自由，`<c:for var items="${...}">` 为标准循环写法。

## 分任务评分表

| 任务 | Arm | 完成度 | 合规 | 理由 |
|---|---|---|---|---|
| T1 ORM+实体 | arm1 | 2 | 2 | 双实体+全部指定字段+to-many(items)+join/on 与 entity.xdef 完全吻合；子表还带反向 to-one。JavaBean 含完整 getter/setter 及 items 集合。 |
| T1 ORM+实体 | arm2 | 2 | 2 | 同样双实体+字段+to-many/refPropName；额外用 registerShortName/comment/tagSet（均为 entity.xdef 合法项）；JavaBean 多 addItem 辅助方法，无碍。 |
| T2 审批流 | arm1 | 2 | 2 | start→经理审批→(when 金额>10000 → 总经理→end / to-end)，splitType="or"、to-step order/label、actions 均符合 wf.xdef。 |
| T2 审批流 | arm2 | 2 | 2 | 同样结构（managerApprove→gmApprove→end，条件 to-step + to-end），另配 assignment/actors（assignment.xdef 合法）与 description。 |
| T3 batch | arm1 | 2 | 1 | orm-reader+filter(eq status)+processor 累加汇总，读/过滤/汇总齐备；但根级 `<listener name="report">` 在 batch.xdef 中不存在，schema 违规。 |
| T3 batch | arm2 | 2 | 1 | loader `<source>` 内 QueryBean+FilterBeans 按 status 过滤、processor 累加、consumer 输出汇总，结构合法；但 `<param xdef:mandatory="false">` 用错属性（schema 为 `mandatory="boolean"`），未知属性属 schema 偏差。 |
| T4 BizModel | arm1 | 2 | 1 | @BizQuery findOrder + @BizMutation updateStatus + @Name 齐备；但 `@BizModel("/demo/DemoOrder")` 的 `/` 前缀被主仓明确判为非法（见 nop-ai-rag 测试注释），且未接 DAO（updateStatus 无持久化）。 |
| T4 BizModel | arm2 | 2 | 2 | @BizModel("DemoOrder") 符合全仓惯例；query 走 DaoProvider+QueryBean 过滤 orderNo，mutation 取实体改 status 并 save，注解/注入规范正确。 |
| T5 XPL | arm1 | 1 | 2 | 实现了金额累加并 `${total}` 输出，但循环写在 `<c:script>` 的 `for(...in...)` 里，**未使用题面要求的 `c:for` 标签**，缺一个规定要素。 |
| T5 XPL | arm2 | 2 | 2 | `<c:unit>` 根 + `<c:for var items="${items}">` + `${total}` 输出，完全符合题面与 XPL 惯例。 |

## 汇总

| Arm | 完成度小计 | 合规小计 | 总分（/20） |
|---|---|---|---|
| arm1 | 9 | 8 | **16** |
| arm2 | 10 | 10 | **18** |

**结论：arm2 总分更高（18 vs 16）。** 差距来自三处平台细节：arm1 的 BizModel `/` 前缀违规、batch 使用不存在的 `<listener>` 元素、XPL 未用题面指定的 `c:for`；arm2 仅有一处 `xdef:mandatory` 属性名偏差。两 arm 在任务结构性要求（实体/字段/关系、审批流节点与条件、batch 读-滤-汇总、query+mutation 注解）上均达标。

## 验证备注

1. 两 arm 的 XML 均声明 `x:schema` 指向真实 xdef 路径（orm/wf/task/batch），与主仓 nop-kernel/nop-xdefs 实际文件逐项对照，非凭记忆判断。
2. `<listener>` 缺失性验证：`grep -i listener batch.xdef` 仅有 `xdef:ref="BatchListenersModel"` 回调定义（onTaskEnd 等），无 `<listener>` 子元素。
3. `@BizModel("/...")` 违规证据：`nop-ai/nop-ai-rag/src/test/java/.../TestNopAiRagBizModelAnnotations.java` 注释「no '/' prefix — the historical @BizModel("/NopAiRag") produced an illegal GraphQL …」。
4. `xdef:mandatory` 属性错误证据：batch.xdef 中 `<param>` 合法属性为 `name/displayName/defaultValue/type/mandatory`（`xdef:mandatory` 是 xdef 模式文件内部的 DSL 指令，不应出现在实例文档中）。
5. 评分未考虑构建结果（两 arm 均已 BUILD SUCCESS，由 lead 独立验证）；XML schema 违规未导致编译失败是正常的——离线 package 不做 xdef 校验，这正是合规维度单独评分的原因。
