
package io.nop.metadata.service.quality;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.api.IDaoProvider;
import io.nop.metadata.service.NopMetadataHelper;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmTemplate;
import io.nop.metadata.core._NopMetadataCoreConstants;
import io.nop.metadata.dao.entity.NopMetaDataSource;
import io.nop.metadata.dao.entity.NopMetaEntity;
import io.nop.metadata.dao.entity.NopMetaEntityField;
import io.nop.metadata.dao.entity.NopMetaQualityCheckpoint;
import io.nop.metadata.dao.entity.NopMetaQualityResult;
import io.nop.metadata.dao.entity.NopMetaQualityRule;
import io.nop.metadata.service.connection.IMetaDataSourceConnectionProcessor;
import io.nop.metadata.service.tableref.MetaEntityReferenceResolver;
import io.nop.metadata.service.tableref.TableReference;
import io.nop.metadata.service.tableref.TableReferenceExecutor;
import io.nop.metadata.service.NopMetadataErrors;
import io.nop.metadata.service.NopMetadataException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.metadata.service.query.AggregationHelper.safeProductName;

/**
 * 质量检查点执行器（架构基线 §2.7.3 D3）。无状态编排器：按 checkpoint 配置解析规则集（D2），逐条**复用既有
 * §2.7.1 单规则执行路径**（resolve 目标表 → {@link MetaEntityReferenceResolver} → {@link TableReferenceExecutor}
 * → {@link MetaQualityRuleExecutor#judge} → {@link QualityResultWriter} 写 NopMetaQualityResult），per-rule
 * try/catch + flushSession/clearSession 失败隔离（对齐 {@code executeQualityRulesForDataSource} 模式）。
 *
 * <p>本类**不自建连接**（连接由 {@link TableReferenceExecutor} 按 ref 形态分派）、**不重写判定逻辑**
 * （judge 算法在 §2.7.1 D3，本层仅调用）、**不复制结果写入**（共用 {@link QualityResultWriter}）。
 *
 * <p>失败/不可执行路径均显式（不静默跳过、不伪造、不静默空返回）：
 * <ul>
 *   <li>checkpoint status 非 ACTIVE（PAUSED/DISABLED）→ 抛 {@link #NopMetadataErrors.ERR_CHECKPOINT_NOT_ACTIVE}（D5）</li>
 *   <li>配置了 store/webhook/notify 之外的动作类型且 enabled=true → 抛 {@link #NopMetadataErrors.ERR_CHECKPOINT_ACTION_NOT_SUPPORTED}（D4）</li>
 *   <li>解析后规则集为空 → 抛 {@link #NopMetadataErrors.ERR_CHECKPOINT_NO_RULES}（D2，不静默空集）</li>
 *   <li>引用的 ruleId/tableId 不存在 → 记入 errors 不中断（D2 per-item 隔离）</li>
 *   <li>单规则执行抛异常 → 记入 errors、errorCount+1、clearSession、不中断后续规则（D3 失败隔离，
 *       MA7.5-02：异常失败规则计入 errorCount，全量失败时摘要不再呈现"0 错误"假象）</li>
 *   <li>entityType=database 规则 → 写 SKIP 结果行（不剔除，与 §2.7.1 D1 单规则语义一致）</li>
 * </ul>
 *
 * <p>D6（受影响表集合）：执行循环收集 {@code affectedTableIds}（仅实际被判定 judge 的非 database 规则的去重
 * {@code rule.getEntityId()}），加入返回摘要。executor **不感知 scorer**——自动评分触发由 BizModel 层
 * 按 {@code affectedTableIds} 逐表调 {@code computeQualityScore}（§2.7.3 D6，详见架构基线）。
 */
public class MetaQualityCheckpointExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(MetaQualityCheckpointExecutor.class);


    private final MetaQualityRuleExecutor ruleExecutor;
    private final MetaEntityReferenceResolver tableRefResolver;
    private final TableReferenceExecutor tableRefExecutor;
    private final QualityResultWriter resultWriter;
    private final IDaoProvider daoProvider;
    private final IOrmTemplate orm;
    // W-07（裁定⑤）：分组复用的建连服务——external/sql 组单次 withConnection；ENTITY 规则仍经
    // tableRefExecutor 平台事务路径（分派层零触碰）。
    private final IMetaDataSourceConnectionProcessor connectionService;

    public MetaQualityCheckpointExecutor(MetaQualityRuleExecutor ruleExecutor,
                                         MetaEntityReferenceResolver tableRefResolver,
                                         TableReferenceExecutor tableRefExecutor,
                                         QualityResultWriter resultWriter,
                                         IDaoProvider daoProvider,
                                         IOrmTemplate orm,
                                         IMetaDataSourceConnectionProcessor connectionService) {
        this.ruleExecutor = ruleExecutor;
        this.tableRefResolver = tableRefResolver;
        this.tableRefExecutor = tableRefExecutor;
        this.resultWriter = resultWriter;
        this.daoProvider = daoProvider;
        this.orm = orm;
        this.connectionService = connectionService;
    }

    /**
     * 执行检查点（架构基线 §2.7.3 D2-D5）。
     *
     * <p>执行循环中收集 {@code affectedTableIds}（仅实际被判定 judge 的非 database 规则的去重
     * {@code rule.getEntityId()}，即真正命中某 NopMetaEntity 的规则），加入返回摘要，供 BizModel
     * 层按表触发自动评分（§2.7.3 D6，executor 不感知 scorer）。
     *
     * @param cp            检查点（非 null，已由 BizModel 加载）
     * @param runId         执行批次 ID（UUID，由入口一次生成；本次执行的幂等键载体之一）
     * @param schemaPattern 可选 schema 限定（null/空串时按各规则目标表 NopMetaEntity.metaSchema 回退，
     *                      与单规则路径 resolveDefaultSchema 语义一致，AR-07）
     * @return 执行摘要 {@code {checkpointId, runId, executedCount, passCount, failCount, errorCount,
     *         affectedTableIds:[...], results:[...], errors:[...]}}
     */
    public Map<String, Object> execute(NopMetaQualityCheckpoint cp, String runId, String schemaPattern) {
        // D5：状态门禁——非 ACTIVE 显式失败（不静默跳过）
        if (!_NopMetadataCoreConstants.CHECKPOINT_STATUS_ACTIVE.equals(cp.getStatus())) {
            throw new NopMetadataException(NopMetadataErrors.ERR_CHECKPOINT_NOT_ACTIVE)
                    .param("checkpointId", cp.getCheckpointId())
                    .param("status", String.valueOf(cp.getStatus()));
        }

        // D4：动作校验——store/webhook/notify 合法，其余（含 update_docs）enabled 显式失败（不静默跳过）
        validateActionsOrThrow(cp);

        // D2：规则集解析（显式 ruleIds ∪ tableIds 下挂载规则，去重；missing ref 记入 errors）
        ResolutionResult resolution = resolveRules(cp);
        if (resolution.rules.isEmpty()) {
            // 解析后规则集为空 → 显式失败（不静默空集、不伪造零计数）
            throw new NopMetadataException(NopMetadataErrors.ERR_CHECKPOINT_NO_RULES)
                    .param("checkpointId", cp.getCheckpointId());
        }

        IEntityDao<NopMetaQualityResult> resultDao = daoProvider.daoFor(NopMetaQualityResult.class);

        int[] counters = new int[4]; // pass, fail, error, skip
        List<Map<String, Object>> results = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>(resolution.errors);
        // D6：受影响表集合（仅实际被判定 judge 的非 database 规则的去重 entityId），
        // 供 BizModel 层按表触发自动评分。database SKIP 规则不纳入（其 entityId 不指向待评实体）。
        Set<String> affectedTableIds = new LinkedHashSet<>();

        // W-07（裁定⑤）两阶段：先逐规则解析 table-reference（解析失败沿同一 catch 面隔离），
        // 再按数据源分组复用单次建连——同数据源 N 条规则不再产生 N 次「建连+认证+拆连」。
        List<RulePlan> entityPlans = new ArrayList<>();
        List<RulePlan> groupedPlans = new ArrayList<>();
        for (NopMetaQualityRule rule : resolution.rules) {
            try {
                RulePlan plan = planRule(cp, rule, schemaPattern);
                if (plan == null) {
                    // entityType=database → SKIP（同单规则语义，不参与分组）
                    recordSuccess(resultDao, cp, runId, rule, skipJudgment(rule), counters, results, affectedTableIds);
                    continue;
                }
                if (plan.ref.getKind() == TableReference.Kind.ENTITY) {
                    entityPlans.add(plan);
                } else {
                    groupedPlans.add(plan);
                }
            // nop-lint-disable-next-line nop/silent-swallow --reason "recordFailure logs ERR_CHECKPOINT_RULE_EXEC_ISOLATED and stores an ErrorCode-bearing error entry (adjudicated clause-b isolation)"
            } catch (Throwable e) {
                recordFailure(resultDao, cp, runId, rule, e, counters, results, errors, affectedTableIds);
            }
        }

        // ENTITY 规则（平台事务路径）：维持逐规则 tableRefExecutor.execute（零触碰面）
        for (RulePlan plan : entityPlans) {
            executePlannedRule(resultDao, cp, runId, plan, null, null, counters, results, errors, affectedTableIds);
        }

        // W-07（裁定⑤）：按 ref.getDataSource() 的 dataSourceId 等值分组（ref 解析为独立实例，
        // 禁用对象引用身份比较）；每组单次 withConnection，callback 内逐规则 judge。
        Map<String, List<RulePlan>> groups = new LinkedHashMap<>();
        for (RulePlan plan : groupedPlans) {
            groups.computeIfAbsent(plan.ref.getDataSource().getDataSourceId(), k -> new ArrayList<>()).add(plan);
        }
        for (List<RulePlan> group : groups.values()) {
            executeGroup(resultDao, cp, runId, group, counters, results, errors, affectedTableIds);
        }

        int executedCount = counters[0] + counters[1] + counters[2] + counters[3];
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("checkpointId", cp.getCheckpointId());
        summary.put("runId", runId);
        // AR-14：totalRuleCount = 解析后规则集大小（含异常/SKIP 规则），与 ruleResults 条目数对账；
        // skipCount = 显式 SKIP 计数（此前只作局部变量从未进摘要）
        summary.put("totalRuleCount", resolution.rules.size());
        summary.put("executedCount", executedCount);
        summary.put("passCount", counters[0]);
        summary.put("failCount", counters[1]);
        summary.put("errorCount", counters[2]);
        summary.put("skipCount", counters[3]);
        summary.put("affectedTableIds", new ArrayList<>(affectedTableIds));
        summary.put("results", results);
        summary.put("errors", errors);
        return summary;
    }

    // ============================================================
    // D3'（W-07 裁定⑤）：规则执行计划 + 分组执行
    // ============================================================

    /** 单规则执行计划：解析上提后的目标表 + table-reference + schema（database 规则返回 null=SKIP）。 */
    private static final class RulePlan {
        final NopMetaQualityRule rule;
        final TableReference ref;
        final String effectiveSchema;

        RulePlan(NopMetaQualityRule rule, TableReference ref, String effectiveSchema) {
            this.rule = rule;
            this.ref = ref;
            this.effectiveSchema = effectiveSchema;
        }
    }

    /** database 规则的 SKIP 判定（与既有单规则语义一致）。 */
    private static QualityRuleJudgment skipJudgment(NopMetaQualityRule rule) {
        QualityRuleJudgment skip = new QualityRuleJudgment();
        skip.setStatus(_NopMetadataCoreConstants.QUALITY_RESULT_STATUS_SKIP);
        skip.setMessage("entityType=database not supported in first version (external-table-only execution)");
        skip.getDetails().put("reason", "database-not-supported-first-version");
        skip.getDetails().put("ruleType", rule.getRuleType());
        skip.getDetails().put("entityType", rule.getEntityType());
        return skip;
    }

    /**
     * 解析单规则的 table-reference（database→null=SKIP；目标表缺失→抛 {@code ERR_CHECKPOINT_RULE_TARGET_TABLE_NOT_FOUND}
     * 由调用方沿同一 catch 面隔离）。解析上提自原 executeSingleRule（W-07 裁定⑤）。
     */
    private RulePlan planRule(NopMetaQualityCheckpoint cp, NopMetaQualityRule rule, String schemaPattern) {
        if (_NopMetadataCoreConstants.QUALITY_ENTITY_TYPE_DATABASE.equals(rule.getEntityType())) {
            return null;
        }
        IEntityDao<NopMetaEntity> tableDao = daoProvider.daoFor(NopMetaEntity.class);
        NopMetaEntity table = tableDao.getEntityById(rule.getEntityId());
        if (table == null) {
            throw new NopMetadataException(NopMetadataErrors.ERR_CHECKPOINT_RULE_TARGET_TABLE_NOT_FOUND)
                    .param("checkpointId", cp.getCheckpointId())
                    .param("qualityRuleId", rule.getQualityRuleId())
                    .param("entityId", rule.getEntityId());
        }
        TableReference ref = tableRefResolver.resolve(table,
                daoProvider.daoFor(NopMetaDataSource.class),
                daoProvider.daoFor(NopMetaEntity.class),
                daoProvider.daoFor(NopMetaEntityField.class),
                orm);
        // AR-07：schema 解析与单规则路径语义一致
        return new RulePlan(rule, ref, resolveDefaultSchema(schemaPattern, table));
    }

    /**
     * 默认 schema 解析（AR-07）：未显式传 schemaPattern（null/空/纯空白）且 {@code table.metaSchema}
     * 非空 → 默认取 {@code table.metaSchema}；否则维持入参。与
     * {@code NopMetaQualityRuleBizModel.resolveDefaultSchema} 同语义（单规则路径）。
     */
    private static String resolveDefaultSchema(String schemaPattern, NopMetaEntity table) {
        if (schemaPattern != null && !schemaPattern.trim().isEmpty()) {
            return schemaPattern;
        }
        return table.getDbSchema();
    }

    /** ENTITY 路径（平台事务）：维持逐规则 tableRefExecutor.execute 分派。 */
    private void executePlannedRule(IEntityDao<NopMetaQualityResult> resultDao,
                                    NopMetaQualityCheckpoint cp, String runId, RulePlan plan,
                                    Connection sharedConn, DatabaseMetaData sharedMeta,
                                    int[] counters, List<Map<String, Object>> results,
                                    List<Map<String, Object>> errors, Set<String> affectedTableIds) {
        try {
            QualityRuleJudgment judgment;
            if (sharedConn != null) {
                judgment = judgeOnSharedConnection(plan, sharedConn, sharedMeta);
            } else {
                judgment = tableRefExecutor.execute(plan.ref,
                        (conn, metaData, productName) -> ruleExecutor.judge(conn, plan.ref, plan.effectiveSchema,
                                plan.rule.getRuleType(), plan.rule.getEntityType(),
                                plan.rule.getParams(), plan.rule.getSqlExpression(),
                                plan.rule.getThreshold(), productName));
            }
            recordSuccess(resultDao, cp, runId, plan.rule, judgment, counters, results, affectedTableIds);
        // nop-lint-disable-next-line nop/silent-swallow --reason "recordFailure logs ERR_CHECKPOINT_RULE_EXEC_ISOLATED and stores an ErrorCode-bearing error entry (adjudicated clause-b isolation)"
        } catch (Throwable e) {
            recordFailure(resultDao, cp, runId, plan.rule, e, counters, results, errors, affectedTableIds);
        }
    }

    /**
     * W-07（裁定⑤）：同数据源规则组单次 withConnection，callback 内逐规则 judge——
     * 失败隔离粒度保持 per-rule（连接级失败影响组内后续规则的窗口，但逐规则 try/catch
     * 保证失败进 errors + ERROR 结果行，不拖累其余规则）。组级建连失败（SQLException 逃出
     * withConnection）时组内规则统一落 ERROR 隔离，不静默跳过。
     */
    private void executeGroup(IEntityDao<NopMetaQualityResult> resultDao,
                              NopMetaQualityCheckpoint cp, String runId, List<RulePlan> group,
                              int[] counters, List<Map<String, Object>> results,
                              List<Map<String, Object>> errors, Set<String> affectedTableIds) {
        TableReference firstRef = group.get(0).ref;
        try {
            connectionService.withConnection(firstRef.getDataSource().getDatasourceType(),
                    firstRef.getDataSource().getConnectionConfig(), (conn, metaData) -> {
                        for (RulePlan plan : group) {
                            executePlannedRule(resultDao, cp, runId, plan, conn, metaData,
                                    counters, results, errors, affectedTableIds);
                        }
                    });
        // nop-lint-disable-next-line nop/silent-swallow --reason "group-level isolation propagates the ErrorCode-bearing failure to every rule via recordFailure"
        } catch (Throwable e) {
            // 组级建连/预算失败（ERR_DATASOURCE_CONNECT_FAILED 等）：组内规则逐条 ERROR 隔离
            for (RulePlan plan : group) {
                recordFailure(resultDao, cp, runId, plan.rule, e, counters, results, errors, affectedTableIds);
            }
        }
    }

    /**
     * W-07（裁定⑤ m3）：分组形态绕过 {@code TableReferenceExecutor.executeOnExternalConnection}，
     * 其 SQLException 包装（{@code ERR_TABLEREF_EXEC_FAILED} + {@code ARG_META_ENTITY_ID}）在组内
     * callback 内复刻同型包装——checkpoint 规则错误面错误码与参数零漂移。
     */
    private QualityRuleJudgment judgeOnSharedConnection(RulePlan plan, Connection conn, DatabaseMetaData metaData) {
        String productName = safeProductName(metaData);
        try {
            return ruleExecutor.judge(conn, plan.ref, plan.effectiveSchema,
                    plan.rule.getRuleType(), plan.rule.getEntityType(),
                    plan.rule.getParams(), plan.rule.getSqlExpression(),
                    plan.rule.getThreshold(), productName);
        } catch (Exception e) {
            if (e instanceof NopException) {
                throw (NopException) e;
            }
            throw new NopMetadataException(NopMetadataErrors.ERR_TABLEREF_EXEC_FAILED, e)
                    .param(NopMetadataErrors.ARG_META_ENTITY_ID, plan.ref.getMetaEntityId())
                    .param(NopMetadataErrors.ARG_ERROR, NopMetadataHelper.toErrorMessage(e));
        }
    }

    /** 判定成功路径落账（原 execute 循环成功分支语义：结果行 + flush + 计数 + affectedTableIds）。 */
    private void recordSuccess(IEntityDao<NopMetaQualityResult> resultDao,
                               NopMetaQualityCheckpoint cp, String runId, NopMetaQualityRule rule,
                               QualityRuleJudgment judgment, int[] counters,
                               List<Map<String, Object>> results, Set<String> affectedTableIds) {
        resultWriter.append(resultDao, rule.getQualityRuleId(), cp.getCheckpointId(), runId, judgment);
        orm.flushSession();
        if (!_NopMetadataCoreConstants.QUALITY_ENTITY_TYPE_DATABASE.equals(rule.getEntityType())) {
            if (rule.getEntityId() != null) {
                affectedTableIds.add(rule.getEntityId());
            }
        }
        String status = judgment.getStatus();
        if (_NopMetadataCoreConstants.QUALITY_RESULT_STATUS_PASS.equals(status)) {
            counters[0]++;
        } else if (_NopMetadataCoreConstants.QUALITY_RESULT_STATUS_FAIL.equals(status)) {
            counters[1]++;
        } else if (_NopMetadataCoreConstants.QUALITY_RESULT_STATUS_ERROR.equals(status)) {
            counters[2]++;
        } else {
            // SKIP（entityType=database / 方言不支持等）——写结果行审计，但不计入 pass/fail/error
            counters[3]++;
        }
        results.add(buildResultEntry(rule, judgment));
    }

    /**
     * 失败隔离路径落账（原 execute 循环 catch 分支语义完整保留：W-11 Throwable 宽度、AR-14 ERROR
     * 补行时序、MA7.5-02 errorCount 计数、orm.clearSession 失败隔离）。
     */
    private void recordFailure(IEntityDao<NopMetaQualityResult> resultDao,
                               NopMetaQualityCheckpoint cp, String runId, NopMetaQualityRule rule, Throwable e,
                               int[] counters, List<Map<String, Object>> results,
                               List<Map<String, Object>> errors, Set<String> affectedTableIds) {
        // W-11 同根因随单闭合（plan 2496 Phase 4）：per-rule 失败隔离的捕获宽度从
        // Exception 放宽到 Throwable——否则单条规则的 Error 逃逸会杀掉整个 checkpoint
        // 运行（后续规则全部失评），并沿 executeScheduledCheckpoint 的调用链被其
        // Error 半边守卫兜住后整轮记错。失败隔离语义不变：单规则失败不拖累其余规则。
        LOG.error("checkpoint execute failed for rule: errorCode={} ruleId={}",
                NopMetadataErrors.ERR_CHECKPOINT_RULE_EXEC_ISOLATED.getErrorCode(),
                rule.getQualityRuleId(), e);
        errors.add(buildExecutionErrorEntry(rule, e));
        // MA7.5-02：异常失败的规则必须计入 errorCount（此前只进 errors 列表——全量失败时摘要
        // 显示 executedCount=0/errorCount=0 的"0 错误"假象，掩盖外部数据源宕机等链路故障）
        counters[2]++;
        // 失败隔离：清理未刷出的脏实体，不影响已 flush 的规则与后续规则
        orm.clearSession();
        // AR-14：抛异常规则补写 ERROR 结果行——否则 findLatestResult 取到前一轮旧行（可能旧 PASS），
        // 失败运行后自动评分仍显健康。时序：append 必须在 clearSession **之后**（clear 前 append 的
        // 未 flush 行会被清掉静默丢失）；新写行 flush 落盘。失败规则的表（非 database）同样进入
        // affectedTableIds，使本次 run 的 autoScore 即用 ERROR 行重算该表。catch 路径也进
        // summary.results，保证 ruleResults 条目数与 totalRuleCount/errorCount 可对账。
        QualityRuleJudgment errorJudgment = buildErrorJudgment(rule, e);
        results.add(buildResultEntry(rule, errorJudgment));
        if (!_NopMetadataCoreConstants.QUALITY_ENTITY_TYPE_DATABASE.equals(rule.getEntityType())
                && rule.getEntityId() != null) {
            affectedTableIds.add(rule.getEntityId());
        }
        try {
            resultWriter.append(resultDao, rule.getQualityRuleId(), cp.getCheckpointId(), runId, errorJudgment);
            orm.flushSession();
        } catch (Exception appendEx) {
            // ERROR 行落盘失败不掩盖原始规则异常——errors 已含原始失败，此处留证即可
            LOG.error("checkpoint failed to append ERROR result row for rule: errorCode={} ruleId={}",
                    NopMetadataErrors.ERR_CHECKPOINT_RULE_EXEC_ISOLATED.getErrorCode(),
                    rule.getQualityRuleId(), appendEx);
        }
    }

    // ============================================================
    // D2：规则集解析
    // ============================================================

    /** 解析结果（去重后的规则集 + 解析期收集的错误，如 missing ruleId/tableId）。 */
    private static class ResolutionResult {
        final List<NopMetaQualityRule> rules;
        final List<Map<String, Object>> errors;

        ResolutionResult(List<NopMetaQualityRule> rules, List<Map<String, Object>> errors) {
            this.rules = rules;
            this.errors = errors;
        }
    }

    /**
     * 规则集解析（D2）：∪（每组 validations 的显式 ruleIds）∪（tableIds 下挂载的
     * {@code NopMetaQualityRule where entityId ∈ tableIds}）；去重。
     * ruleId 不存在 / tableId 不存在 → 记入 errors 不中断（per-item 隔离）。
     */
    private ResolutionResult resolveRules(NopMetaQualityCheckpoint cp) {
        IEntityDao<NopMetaQualityRule> ruleDao = daoProvider.daoFor(NopMetaQualityRule.class);
        IEntityDao<NopMetaEntity> tableDao = daoProvider.daoFor(NopMetaEntity.class);

        List<Map<String, Object>> errors = new ArrayList<>();
        Set<String> explicitRuleIds = new LinkedHashSet<>();
        Set<String> tableIds = new LinkedHashSet<>();

        // 解析 validations JSON：[{ruleIds:[...], tableIds:[...]}]
        List<Map<String, Object>> validations = parseValidations(cp.getValidations(), cp.getCheckpointId());
        for (Map<String, Object> v : validations) {
            explicitRuleIds.addAll(asStringList(v.get("ruleIds")));
            tableIds.addAll(asStringList(v.get("tableIds")));
        }

        // 显式 ruleIds：逐条加载，missing 记入 errors（per-item 隔离，不中断）
        List<NopMetaQualityRule> rules = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String rid : explicitRuleIds) {
            NopMetaQualityRule rule = ruleDao.getEntityById(rid);
            if (rule == null) {
                errors.add(buildResolutionErrorEntry("ruleId", rid, "quality rule not found"));
                continue;
            }
            if (seen.add(rid)) {
                rules.add(rule);
            }
        }

        // tableIds：校验存在性（missing 记入 errors），存在的表加载其上挂载的规则（entityId ∈ tableIds，去重）
        if (!tableIds.isEmpty()) {
            Set<String> existingTableIds = new LinkedHashSet<>();
            for (String tid : tableIds) {
                NopMetaEntity table = tableDao.getEntityById(tid);
                if (table == null) {
                    errors.add(buildResolutionErrorEntry("tableId", tid, "meta table not found"));
                } else {
                    existingTableIds.add(tid);
                }
            }
            if (!existingTableIds.isEmpty()) {
                QueryBean q = new QueryBean();
                q.addFilter(FilterBeans.in(NopMetaQualityRule.PROP_NAME_entityId, new ArrayList<>(existingTableIds)));
                List<NopMetaQualityRule> mounted = ruleDao.findAllByQuery(q);
                for (NopMetaQualityRule r : mounted) {
                    if (seen.add(r.getQualityRuleId())) {
                        rules.add(r);
                    }
                }
            }
        }

        return new ResolutionResult(rules, errors);
    }

    // ============================================================
    // D4：动作校验
    // ============================================================

    /**
     * actions 为空/null/[] 视为合法（store-only 默认）；存在 store/webhook/notify 之外且 enabled 的动作 → 显式失败
     * （store/webhook/notify 合法，update_docs 及任何未知 actionType 仍显式失败，不静默跳过）。
     */
    @SuppressWarnings("unchecked")
    private void validateActionsOrThrow(NopMetaQualityCheckpoint cp) {
        String actionsJson = cp.getActions();
        if (actionsJson == null || actionsJson.trim().isEmpty()) {
            return;
        }
        Object parsed;
        try {
            parsed = JsonTool.parse(actionsJson);
        } catch (Exception e) {
            // actions 存在但不可解析为 JSON —— 配置错误，回退为 store-only 默认（不静默伪造动作执行）
            LOG.warn("checkpoint actions is not valid JSON, falling back to store-only: errorCode={} checkpointId={}",
                    NopMetadataErrors.ERR_CHECKPOINT_RULE_EXEC_ISOLATED.getErrorCode(), cp.getCheckpointId(), e);
            return;
        }
        if (!(parsed instanceof List)) {
            return;
        }
        for (Object o : (List<Object>) parsed) {
            if (!(o instanceof Map)) {
                continue;
            }
            Map<String, Object> action = (Map<String, Object>) o;
            String actionType = String.valueOf(action.get("actionType"));
            boolean enabled = !Boolean.FALSE.equals(action.get("enabled"));
            if (enabled && !isSupportedActionType(actionType)) {
                throw new NopMetadataException(NopMetadataErrors.ERR_CHECKPOINT_ACTION_NOT_SUPPORTED)
                        .param("checkpointId", cp.getCheckpointId())
                        .param("actionType", actionType);
            }
        }
    }

    /** store/webhook/notify 合法；其余（含 update_docs）为不支持。 */
    private static boolean isSupportedActionType(String actionType) {
        return _NopMetadataCoreConstants.CHECKPOINT_ACTION_TYPE_STORE.equals(actionType)
                || _NopMetadataCoreConstants.CHECKPOINT_ACTION_TYPE_WEBHOOK.equals(actionType)
                || _NopMetadataCoreConstants.CHECKPOINT_ACTION_TYPE_NOTIFY.equals(actionType);
    }

    // ============================================================
    // helpers
    // ============================================================

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseValidations(String validationsJson, String checkpointId) {
        if (validationsJson == null || validationsJson.trim().isEmpty()) {
            return java.util.Collections.emptyList();
        }
        Object parsed;
        try {
            parsed = JsonTool.parse(validationsJson);
        } catch (Exception e) {
            // validations 不可解析 → 空规则集（ERR_CHECKPOINT_NO_RULES 兜底显式失败），但留 WARN 根因
            LOG.warn("checkpoint validations is not valid JSON, falling back to empty rule set: errorCode={} checkpointId={}",
                    NopMetadataErrors.ERR_CHECKPOINT_RULE_EXEC_ISOLATED.getErrorCode(), checkpointId, e);
            return java.util.Collections.emptyList();
        }
        if (!(parsed instanceof List)) {
            return java.util.Collections.emptyList();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object o : (List<Object>) parsed) {
            if (o instanceof Map) {
                result.add((Map<String, Object>) o);
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<String> asStringList(Object value) {
        if (value == null) {
            return java.util.Collections.emptyList();
        }
        if (value instanceof List) {
            List<String> result = new ArrayList<>();
            for (Object o : (List<Object>) value) {
                if (o != null) {
                    result.add(String.valueOf(o));
                }
            }
            return result;
        }
        return java.util.Collections.emptyList();
    }

    private static Map<String, Object> buildResultEntry(NopMetaQualityRule rule, QualityRuleJudgment j) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("qualityRuleId", rule.getQualityRuleId());
        m.put("ruleName", rule.getRuleName());
        m.put("status", j.getStatus());
        m.put("actualValue", j.getActualValue());
        m.put("expectedValue", j.getExpectedValue());
        m.put("message", j.getMessage());
        return m;
    }

    /** AR-14：异常规则的 ERROR 判定（用于补写 ERROR 结果行 + summary.results 条目）。 */
    private static QualityRuleJudgment buildErrorJudgment(NopMetaQualityRule rule, Throwable e) {
        QualityRuleJudgment j = new QualityRuleJudgment();
        j.setStatus(_NopMetadataCoreConstants.QUALITY_RESULT_STATUS_ERROR);
        j.setMessage("checkpoint rule execution failed: " + NopMetadataHelper.toErrorMessage(e));
        j.getDetails().put("ruleType", rule.getRuleType());
        j.getDetails().put("entityType", rule.getEntityType());
        j.getDetails().put("error", NopMetadataHelper.toErrorMessage(e));
        return j;
    }

    private static Map<String, Object> buildExecutionErrorEntry(NopMetaQualityRule rule, Throwable e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", "execution");
        m.put("qualityRuleId", rule.getQualityRuleId());
        m.put("ruleName", rule.getRuleName());
        m.put("error", NopMetadataHelper.toErrorMessage(e));
        return m;
    }

    private static Map<String, Object> buildResolutionErrorEntry(String refType, String refValue, String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", "resolution");
        m.put("refType", refType);
        m.put("refValue", refValue);
        m.put("error", error);
        return m;
    }

}
