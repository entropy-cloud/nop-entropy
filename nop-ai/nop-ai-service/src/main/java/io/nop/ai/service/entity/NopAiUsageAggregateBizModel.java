package io.nop.ai.service.entity;

import io.nop.ai.biz.INopAiUsageAggregateBiz;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.biz.crud.CrudBizModel;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.core.context.IServiceContext;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 用量聚合 BizModel（plan 2675 WI7 Phase 3：用量报表页数据源）。
 *
 * <p>继承生成 CRUD（列表/过滤已够报表页按 userId/accountKey/model/窗口过滤浏览）；
 * 额外提供 {@link #report} 汇总查询（按过滤集求 tokens/请求数总和，单次返回管理面
 * 顶栏汇总值）。聚合行为只读报表——不覆盖写动作（配额事实源由网关记账点独占写入）。</p>
 */
@BizModel("NopAiUsageAggregate")
public class NopAiUsageAggregateBizModel extends CrudBizModel<NopAiUsageAggregate> implements INopAiUsageAggregateBiz {

    public NopAiUsageAggregateBizModel() {
        setEntityName(NopAiUsageAggregate.class.getName());
    }

    /**
     * 用量报表汇总查询（plan 2675 Phase 3）：按 userId/accountKey/model/窗口区间过滤，
     * 返回 tokens 与请求计数总和（空过滤 = 全量汇总，管理面只读）。
     */
    @BizQuery
    public Map<String, Object> report(@Name("userId") String userId,
                                      @Name("accountKey") String accountKey,
                                      @Name("model") String model,
                                      @Name("windowFrom") Timestamp windowFrom,
                                      @Name("windowTo") Timestamp windowTo,
                                      IServiceContext context) {
        QueryBean query = new QueryBean();
        java.util.List<io.nop.api.core.beans.TreeBean> conds = new java.util.ArrayList<>();
        if (notBlank(userId)) {
            conds.add(FilterBeans.eq("userId", userId));
        }
        if (notBlank(accountKey)) {
            conds.add(FilterBeans.eq("accountKey", accountKey));
        }
        if (notBlank(model)) {
            conds.add(FilterBeans.eq("model", model));
        }
        if (windowFrom != null) {
            conds.add(FilterBeans.ge("windowStart", windowFrom));
        }
        if (windowTo != null) {
            conds.add(FilterBeans.le("windowStart", windowTo));
        }
        if (!conds.isEmpty()) {
            query.setFilter(FilterBeans.and(conds));
        }
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(query);
        long prompt = 0;
        long completion = 0;
        long total = 0;
        long requests = 0;
        for (NopAiUsageAggregate row : rows) {
            prompt += nvl(row.getPromptTokens());
            completion += nvl(row.getCompletionTokens());
            total += nvl(row.getTotalTokens());
            requests += nvl(row.getRequestCount());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rowCount", rows.size());
        result.put("promptTokens", prompt);
        result.put("completionTokens", completion);
        result.put("totalTokens", total);
        result.put("requestCount", requests);
        return result;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isEmpty();
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }
}
