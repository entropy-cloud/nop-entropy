# M9 Blind Scoring — arm1 vs arm2 (20 questions × 2 arms)

Scorer: m9-scorer (independent blind scoring; arm↔strategy mapping unknown and not inferred).
Ground truth: `docs-for-ai/` + repo source. Spot checks against repo performed for ≥8 answers (see §3).
Scale: accuracy / 引用正确性 each 0–2. ToolCalls recorded from file footers (not scored).

## 1. Per-question scores

| Q | arm1 acc | arm1 cit | arm1 justification | arm2 acc | arm2 cit | arm2 justification |
|---|---|---|---|---|---|---|
| q01 | 1 | 2 | 生成机制（DefaultBizGenExtends + biz-gen.xlib）正确且引用核实，但只列 findPage/findList/findFirst/get/batchGet 一族，漏 deleted_*、active_*、findCount、tree 族与自定义 query（getUserByOpenId 等） | 2 | 1 | 动作清单最完整（含 deleted_get、active_findPage、tree 族及 MFA/信任设备自定义 query，均核实存在于 NopAuthUserBizModel）；但全文无任何文件引用，引用缺失计 1 |
| q02 | 2 | 2 | tableName 属性 + 生成物/源模型关系 + code 物理列名均正确；`_app.orm.xml:42-45` 核实命中 | 2 | 2 | 同样正确；引用源模型 `nop-auth/model/nop-auth.orm.xml:32-34`（比引用生成物更贴近 SSOT），行号核实命中 |
| q03 | 2 | 2 | `_delta/` 路径对应、`x:extends="super"`、保留层 vs Delta 选择规则均与 delta-customization.md 一致 | 2 | 2 | 另覆盖 x:override replace/remove、扩展实体等操作细节，行号区间核实命中 |
| q04 | 2 | 2 | beans.xdef:218 原文引用核实（condition-on-missing-bean 语义）、nop-message 切换 Kafka 实例核实 | 1 | 2 | "容器按类型注入时若无显式 ref 会落到 default bean" 不是实际机制（实为 condition-on-missing-bean：容器中无同名/同 id 定义时定义才生效），机制表述失准；引用文件均存在且相关 |
| q05 | 2 | 2 | `${expr}` 插值、xpl:outputMode 继承（xpl.xdef:28 原文核实）、c:for/c:if 均正确 | 2 | 2 | 插值、c:print 原样输出（basics.md:60-66 核实）、`${'$'}{}` 转义（escaping-reference.md 核实）均正确 |
| q06 | 2 | 2 | model 注入 + `${model.x}` 表达式访问、biz:moduleId 空值回退实例核实（model-first.md:175-179） | 2 | 2 | 给出 renderModel 具体入口与 orm.java.xgen 模板内表达式实例，逐条核实命中 |
| q07 | 2 | 2 | `<when>xpl-predicate</when>`、order/splitType=or 语义、conditional-branch/v1.xwf 实例全部核实命中 | 1 | 2 | splitType and/or、三态 transition、onAppStates 正确；但通篇未提条件本体 `<when>` 谓词——问题核心是 condition 如何配置，属要点缺失 |
| q08 | 2 | 2 | GraphQL 层 checkAuth → DefaultBizAuthChecker → IDataAuthChecker → xbiz interceptors 链条完整，DefaultBizAuthChecker.java 关键行核实 | 2 | 2 | IBizAuthChecker→GraphQLActionAuthChecker 委托与 enable-action-auth 默认关闭（service-layer.md:214）核实正确；链条叙述准确但稍简 |
| q09 | 2 | 2 | EQL 优先级、allowUnderscoreName/ERR_EQL_UNKNOWN_ENTITY_NAME、SysDaoResourceLockManager update/delete 实例全部核实 | 2 | 2 | CrudBizModel 标准 save/update/delete 动作 + EQL insert/upsert/returning 语法均与文档核实一致；举例偏语法层，覆盖到位 |
| q10 | 2 | 2 | xmeta 从 ORM 生成 + x:extends 差量 + view.xml objMeta/grid 引用链，NopAuthUser.xmeta、_NopAuthPosition.view.xml 行号核实 | 2 | 2 | xmeta 结构、gen-page.xgen 构建期→PageProvider__getPage 运行时两阶段链（frontend-rendering-pipeline.md:61-67 核实）正确 |
| q11 | 2 | 2 | to-many + join/on + refPropName 反向 to-one + cascadeDelete + tagSet，_app.orm.xml:163-170 核实 | 2 | 2 | 同要点，源模型 nop-auth.orm.xml:153-173 行号核实命中 |
| q12 | 2 | 2 | OrmBatchLoader/makeDataLoader/org.dataloader、ORM fetcher 自动批量，OrmBatchLoader.java 核实 | 2 | 2 | 另补 BizModel 批量方法走 BeanMethodBatchFetcher，文件与机制核实 |
| q13 | 2 | 2 | 源码生成式 AOP + beans.xdef:140 ioc:interceptor（核实）+ xbiz interceptors（核实） | 2 | 2 | AopBeanProcessor/AopCodeGenerator `类名__aop`（源码 :406 核实）+ AopMethodInvocation，无 cglib 结论正确 |
| q14 | 2 | 2 | 本地/分布式两模式、CRON/fixed-rate/fixed-delay、编程式与 YAML 式、与 nop-batch 集成，nop-job.md 各节核实 | 2 | 2 | IJobInvoker/LocalJobScheduler/JobSpec/TriggerSpec/addJob(false) 运行期管理均与 doc 55-108 核实一致；"不用 quartz、自研调度器"与文档一致 |
| q15 | 2 | 2 | `@InjectValue("@cfg:key\|default")`、配置文件/profile、configVarToEnv:78、@sec: 加密均核实 | 2 | 2 | 同要点并补 ConfigExpressionProcessor / ValueResolverCompilerRegistry 双实现（ioc-and-config.md:149 核实）与 @sec:/DefaultConfigValueEnhancer（:387 附近核实） |
| q16 | 2 | 2 | 正确指出当前仓库不再用 errors.xml 而是 *Errors.java（error-handling.md 核实）、NopException/param/cause、CI duplicate-error-codes 门禁、模块异常类二级策略 | 2 | 2 | BizErrors.java:14,96 核实命中；app.errors.yaml 映射 / ErrorMessageManager 机制正确（ErrorCodeMappingsLoader 存在于 nop-kernel/nop-core，答案未给模块路径，轻微）；抛出用法与文档一致 |
| q17 | 2 | 2 | 非 private 硬规则、protected 推荐、setter 注入实例、@InjectValue、无注解扫描均正确 | 2 | 2 | 同要点并给出根因 ClassModelBuilder 跳过 private（ioc-and-config.md:140 原文核实） |
| q18 | 2 | 2 | JunitAutoTestCase/AutoTestCase、快照录制/校验、@NopTestConfig 各开关（testing.md 表格核实）、@EnableSnapshot、JunitBaseTestCase 区分，覆盖最全 | 2 | 2 | 生命周期钩子、input/output 快照读写（AutoTestCase.java:300-322 核实）、checkEquals 核实正确；未展开 @NopTestConfig 配置面 |
| q19 | 2 | 2 | useShard/shardProp（entity.xdef:11,49 核实）、nop.orm.shard JSON、内置算法、fail-fast/fanout、ERR_DAO_SHARD_CONFIG_INVALID、读写路径全部与 orm-sharding.md 核实一致 | 1 | 2 | 要点大体正确，但配置键写成 `algorithm`（实际键为 `type`，取值 mod/hash-mod/range/interval/inline，漏 range/interval），missing-shard-policy 取值表述不完整——事实性错误计 1 |
| q20 | 2 | 2 | view 根节点/objMeta/controlLib/gen-extends/grids/crud+picker、手写层 x:extends 差量，NopAuthPosition 两个文件行号核实 | 2 | 2 | 区块结构（grids/forms/actions）、_dump 展开产物行号核实（:6 bizObjName、:15-80 grids、:83+ forms）、gen-page.xgen→GenPage 渲染链、view 主体 `${}` 不转义（escaping-reference 核实）均正确 |

## 2. Aggregates per arm

| Arm | Accuracy total (max 40) | Accuracy avg/q | Citations total (max 40) | Citations avg/q | ToolCalls (sum of footers) |
|-----|------------------------|----------------|--------------------------|-----------------|---------------------------|
| arm1 | **39** | 1.95 | 40 | 2.00 | 95 |
| arm2 | **37** | 1.85 | 39 | 1.95 | 53 |

Per-arm deductions: arm1 −1 accuracy (q01 incomplete action list); arm2 −3 accuracy (q04 mechanism imprecise, q07 missing `<when>`, q19 wrong config key `algorithm`), −1 citation (q01 no citations).

## 3. Spot-check notes (citations verified against repo)

1. **q01-arm1**: `nop-kernel/nop-xlang/.../xlib/biz-gen.xlib` — findPageBase(:~128)、findPage(:142)、findList(:145)、findFirst(:149)、get(:153)、batchGet(:168) 行号命中；`_NopAuthUser.xbiz:2-10` 的 DefaultBizGenExtends forEntity="true" 命中。也核实了 arm2 所列自定义 query（getUserByOpenId:419、getMfaStatus:342、listTrustedDevices:389、listWebauthnCredentials:348）确在 `NopAuthUserBizModel.java`。
2. **q02**: `nop-auth/model/nop-auth.orm.xml:32-37` NopAuthUser `tableName="nop_auth_user"` 命中（arm2 引用）；`_app.orm.xml:42-45` 同内容命中（arm1 引用）；nop_auth_role(:241)、nop_auth_ext_login(:236) 命中。
3. **q04-arm1**: `beans.xdef:218` 原文「是否缺省bean。如果设置为true，则相当于自动为bean增加condition-on-missing-bean的条件」逐字命中；`nop-message.md:19-25` ioc:default 切换 Kafka bean 示例命中。arm2 引用的 `_BeanConfigModel.java:35` "xml name: ioc:default" 注释命中。
4. **q05**: `xpl-escaping-reference.md` 存在且 :3「前者在服务端求值」、`${'$'}{xxx}` 转义表命中；`xlang-and-xpl-basics.md:60-66` c:print 原样输出（arm2）；`xpl.xdef:28` outputMode 继承原文命中（arm1）。
5. **q07-arm1**: `wf.xdef:99-103` WfTransitionToModel + `<when>xpl-predicate</when>` + order/splitType=or 注释命中；`conditional-branch/v1.xwf:22-33` onAppStates="agree" splitType="or" + `<when><gt name="wfVars.leaveDays" value="${3}"/>` 实例命中。arm2 所引 workflow-configuration.md 的 splitType 表与三态 transition 节亦核实存在，但确无 `<when>`。
6. **q08**: `DefaultBizAuthChecker.java` — checkAuth(:34 起)、`GraphQLActionAuthChecker.checkAuth(...)` 委托(:53 附近)命中；`service-layer.md:214` 「nop.auth.enable-action-auth 默认关闭」命中；arm1 所引 ServiceContextImpl.java、DefaultActionAuthChecker.java、GraphQLActionAuthChecker.java 路径全部存在。
7. **q09-arm1**: `model-first-development.md:603` 「实体写（dao）→ EQL → QueryBean → raw SQL」及 allowUnderscoreName/ERR_EQL_UNKNOWN_ENTITY_NAME 表格命中；`SysDaoResourceLockManager.java:150-156` deleteFrom 示例、:237-247 update+comma 示例命中。
8. **q10**: `NopAuthUser.xmeta:2-18` — x:extends="_NopAuthUser.xmeta"、password published=false、ui:maskPattern、dict="obj/NopAuthTenant"、allowFilterOp 全部命中（arm1）；`_NopAuthPosition.view.xml` objMeta(:5)、grid id="list"(:18)、crud name="main"(:70 附近) 命中；arm2 所引 `frontend-rendering-pipeline.md:61-67` 两阶段表命中，`nop-auth-web/precompile/gen-page.xgen` 存在。
9. **q11**: `nop-auth/model/nop-auth.orm.xml:153-173` roleMappings/substitutionMappings/groupMappings 三个 to-many + join/on leftProp="userId" 命中（arm2 行号准确）；`_app.orm.xml:163-170` 同结构命中（arm1）。
10. **q13-arm2**: `AopCodeGenerator.java:406` `className + "__aop"` 命中；`AopBeanProcessor.java`（ioc:interceptor/ioc:pointcut 处理，:65/:215 注释与代码）命中；`beans.xdef:140` ioc:interceptor（arm1）命中；`xbiz.xdef:100-105` BizInterceptorModel + `<source>xpl</source>` 命中。
11. **q14-arm2**: `nop-job.md:55-108` 编程式示例（IJobInvoker.invokeAsync、LocalJobScheduler(executor, resolver)、activate()、JobSpec/TriggerSpec、setCronExpr("0 */5 * * * ?")、addJob(spec,false) already-exists、suspend/resume/fireNow/removeJob/deactivate）逐条命中；`nop-job/model/nop-job.orm.xml` 存在。
12. **q17**: `ioc-and-config.md:139-141` 「ClassModelBuilder 在发现字段时会跳过 private 字段」命中（arm2 根因引用）；:7-19 非 private 规则与 @InjectValue("@cfg:...") 示例命中；:152-156 bean 需 beans.xml 显式定义命中。
13. **q19**: `orm-sharding.md` — 配置示例键为 `type`（非 arm2 所写 `algorithm`）、内置算法 mod|hash-mod|range|interval|inline、table-pattern/query-space-pattern/missing-shard-policy(fail|default-shard|fanout)/default-shard/shard-names/algorithm-expression 全部命中；:49 entity.xdef `useShard` 行与 :11 注释命中（arm1）；ERR_DAO_SHARD_CONFIG_INVALID、GenSqlTransformer 读路径命中（arm1 :46-48 引用准确）。
14. **q20-arm2**: `nop-auth/nop-auth-web/_dump/.../NopAuthUser.view.xml` — :6 `<view bizObjName="NopAuthUser" ...>`、:19/:47/:73 grid list|pick-list|simple-list、:80 `</grids>`、:87 起 form view/add/edit 命中；`xpl-escaping-reference.md` 快速查找表（view.xml 主体直接写 `${xxx}`）命中。arm1 所引 NopAuthPosition `_gen` 产物与手写层 x:extends 命中。

## 4. Conclusion

- **arm1 accuracy 39/40 > arm2 37/40** — arm1 在本盲评中准确性略高（差异主要来自 q01 完整度、q04/q07/q19 的要点/事实偏差）。
- 引用正确性接近打满：arm1 40/40，arm2 39/40（q01 无引用）。
- arm2 的 q01 覆盖面最完整但缺引用；arm2 整体 ToolCalls（53）约为 arm1（95）的一半。
- 本评分不推断 arm↔策略映射；结论仅为"arm1 准确性得分更高"。
