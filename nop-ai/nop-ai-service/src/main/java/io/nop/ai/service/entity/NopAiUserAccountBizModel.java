package io.nop.ai.service.entity;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;
import io.nop.ai.biz.INopAiUserAccountBiz;
import io.nop.ai.dao.entity.NopAiUserAccount;
import io.nop.ai.service.NopAiErrors;
import io.nop.biz.crud.CrudBizModel;
import io.nop.commons.util.StringHelper;

import java.util.List;
import java.util.Map;

import io.nop.api.core.annotations.biz.BizModel;

/**
 * 用户×后端账号绑定管理面 BizModel（plan 2673 WI5 Phase 1：DAO/BizModel 层落地；
 * 管理 CRUD 页面 owner = WI7 nop-ai-web，本计划不出 xbiz 页面）。
 *
 * <p><b>写入校验（评审 Minor 契约）</b>：可空 model 的类级绑定去重责任点在本层——
 * 同 {@code (userId, provider, modelClass)} 至多一行 {@code model NULL}（标准 SQL 唯一索引
 * 对 NULL 不去重，{@code uk_nop_ai_user_account} 无法承担该约束）。违反 → 显式抛错
 * （{@code nop.err.ai.user-account.duplicate-class-binding}），不静默覆盖。
 */
@BizModel("NopAiUserAccount")
public class NopAiUserAccountBizModel extends CrudBizModel<NopAiUserAccount> implements INopAiUserAccountBiz {

    public NopAiUserAccountBizModel() {
        setEntityName(NopAiUserAccount.class.getName());
    }

    @Override
    public NopAiUserAccount save(Map<String, Object> data, IServiceContext context) {
        checkClassLevelBindingDedup(data);
        return super.save(data, context);
    }

    /**
     * 类级绑定（model 空）写入前去重：查询同 (userId, provider, modelClass) 且 model NULL
     * 的既有行（排除本行 id）→ 命中即拒绝。
     */
    private void checkClassLevelBindingDedup(Map<String, Object> data) {
        if (data == null) {
            return;
        }
        Object model = data.get("model");
        if (model != null && !StringHelper.isEmpty(model.toString())) {
            // 精确绑定（model 非空）：DB uk 承担唯一性，无需本层校验。
            return;
        }
        Object userId = data.get("userId");
        Object provider = data.get("provider");
        Object modelClass = data.get("modelClass");
        if (StringHelper.isEmpty(str(userId)) || StringHelper.isEmpty(str(provider))
                || StringHelper.isEmpty(str(modelClass))) {
            // 必填字段缺失由 ORM mandatory 校验承担；本层只对可判定形态去重。
            return;
        }
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.and(
                FilterBeans.eq("userId", str(userId)),
                FilterBeans.eq("provider", str(provider)),
                FilterBeans.eq("modelClass", str(modelClass)),
                FilterBeans.isNull("model")));
        List<NopAiUserAccount> existing = dao().findAllByQuery(query);
        String selfId = str(data.get("id"));
        for (NopAiUserAccount row : existing) {
            if (!StringHelper.isEmpty(selfId) && selfId.equals(row.getId())) {
                continue;
            }
            throw new NopException(NopAiErrors.ERR_AI_USER_ACCOUNT_DUPLICATE_CLASS_BINDING)
                    .param(NopAiErrors.ARG_ENTITY_ID, row.getId());
        }
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }
}
