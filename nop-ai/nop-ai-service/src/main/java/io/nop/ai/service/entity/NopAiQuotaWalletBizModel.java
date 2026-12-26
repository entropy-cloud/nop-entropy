package io.nop.ai.service.entity;

import io.nop.api.core.annotations.biz.BizAction;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.biz.crud.CrudBizModel;
import io.nop.core.context.IServiceContext;

import io.nop.ai.biz.INopAiQuotaWalletBiz;
import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.ai.service.NopAiErrors;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.nop.api.core.annotations.biz.BizModel;

/**
 * 订阅钱包管理面 BizModel（plan 2688 Phase 3，R1/R2 裁定）。
 *
 * <p><b>写入校验（R1）</b>：手工建行只允许 {@code periodType=fixed}（day/month 行由网关
 * 记账 UPSERT 自动生成，手工建会与系统折算错位）；{@code periodStart} / {@code periodType}
 * 一经创建不可变更（唯一键漂移 + 历史账错位）；fixed 行 {@code periodStart} 必须
 * {@code yyyy-MM-dd} 可解析（与网关 {@code PERIOD_FORMAT} / ISO_LOCAL_DATE 同口径）；
 * {@code creditUsed} 不可经管理面直写（记账唯一出口 = 网关 recordCredit，防内存计数与
 * DB 分叉）——违例全部显式抛错（新错误码见 {@link NopAiErrors}），无静默覆盖。
 *
 * <p>形态先例：{@link NopAiUserAccountBizModel}（同一 gen-crud-api 生成文件内覆写
 * save/update 做手写校验，先例未被重生成冲掉）。
 */
@BizModel("NopAiQuotaWallet")
public class NopAiQuotaWalletBizModel extends CrudBizModel<NopAiQuotaWallet> implements INopAiQuotaWalletBiz {

    private static final String PERIOD_DAY = "day";
    private static final String PERIOD_MONTH = "month";
    private static final String PERIOD_FIXED = "fixed";

    public NopAiQuotaWalletBizModel() {
        setEntityName(NopAiQuotaWallet.class.getName());
    }

    @Override
    public NopAiQuotaWallet save(Map<String, Object> data, IServiceContext context) {
        if (data != null) {
            checkWritablePeriodType(data, null);
            checkPeriodStartParsable(data);
            checkCreditUsedNotWritable(data, null);
            // creditUsed 不可直写（上），但 ORM mandatory 要求非空——新建行缺省 0
            //（记账 UPSERT 首笔前 used=0 为唯一合法初始值），非调用方输入。
            if (!data.containsKey("creditUsed")) {
                Map<String, Object> safe = new LinkedHashMap<>(data);
                safe.put("creditUsed", 0L);
                return super.save(safe, context);
            }
        }
        return super.save(data, context);
    }

    @Override
    public NopAiQuotaWallet update(Map<String, Object> data, IServiceContext context) {
        if (data != null) {
            NopAiQuotaWallet existing = loadExisting(data);
            checkWritablePeriodType(data, existing);
            checkPeriodStartImmutable(data, existing);
            checkCreditUsedNotWritable(data, existing);
        }
        return super.update(data, context);
    }

    /**
     * 余额查询（R2）：按 userId 读全部钱包 DB 行，逐行输出
     * {@code periodType/periodStart/creditLimit/creditUsed/remaining}；
     * {@code creditLimit null = 不限}（remaining 同为 null）。
     *
     * <p><b>口径声明</b>：used 为 DB 落库值，网关进程内内存计数可能领先（设计 §3.7
     * 重启窗口近似）——本查询以 DB 行为准，不读 gateway 内存计数（nop-ai-service
     * 不依赖 nop-ai-gateway，反向依赖禁止）。
     */
    @BizAction
    @Description("Query wallet balance rows (DB authoritative, in-process count may lead)")
    public Map<String, Object> queryBalance(@Name("userId") @Description("Owner user id") String userId,
                                            IServiceContext context) {
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.eq("userId", userId));
        List<NopAiQuotaWallet> rows = dao().findAllByQuery(query);

        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (NopAiQuotaWallet row : rows) {
            Long limit = row.getCreditLimit();
            long used = row.getCreditUsed() == null ? 0L : row.getCreditUsed();
            Long remaining = limit == null ? null : limit - used;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("periodType", row.getPeriodType());
            item.put("periodStart", row.getPeriodStart());
            item.put("creditLimit", limit);
            item.put("creditUsed", used);
            item.put("remaining", remaining);
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("items", items);
        result.put("total", items.size());
        result.put("note", "Credit used values are DB persisted rows; the gateway in-process "
                + "counter may lead them (approximation) - DB rows are authoritative");
        return result;
    }

    /** periodType 值域校验 + 新建仅 fixed（R1①/④）+ 已存在行 periodType 不可变（R1②）。 */
    private void checkWritablePeriodType(Map<String, Object> data, NopAiQuotaWallet existing) {
        Object periodType = data.get("periodType");
        if (periodType == null) {
            // 新建缺 periodType 由 ORM mandatory 承担；update 缺 = 不变更该字段
            return;
        }
        String value = periodType.toString();
        if (!PERIOD_DAY.equals(value) && !PERIOD_MONTH.equals(value) && !PERIOD_FIXED.equals(value)) {
            throw new NopException(NopAiErrors.ERR_AI_WALLET_PERIOD_TYPE_INVALID)
                    .param(NopAiErrors.ARG_FIELD_NAME, "periodType");
        }
        if (existing == null) {
            // 手工新建：仅 fixed（day/month 行由记账 UPSERT 生成）
            if (!PERIOD_FIXED.equals(value)) {
                throw new NopException(NopAiErrors.ERR_AI_WALLET_MANUAL_PERIOD_ROW_REJECTED)
                        .param(NopAiErrors.ARG_FIELD_NAME, "periodType");
            }
        } else {
            String old = existing.getPeriodType();
            if (old != null && !old.equals(value)) {
                throw new NopException(NopAiErrors.ERR_AI_WALLET_PERIOD_IMMUTABLE)
                        .param(NopAiErrors.ARG_FIELD_NAME, "periodType");
            }
        }
    }

    /** fixed 行 periodStart 格式校验（R1③）+ 已存在行 periodStart 不可变（R1②）。 */
    private void checkPeriodStartParsable(Map<String, Object> data) {
        Object periodStart = data.get("periodStart");
        if (periodStart == null) {
            return; // 缺失由 ORM mandatory 承担
        }
        assertIsoDate(periodStart.toString());
    }

    private void checkPeriodStartImmutable(Map<String, Object> data, NopAiQuotaWallet existing) {
        Object periodStart = data.get("periodStart");
        if (periodStart == null) {
            return; // update 未携带 = 不变更
        }
        assertIsoDate(periodStart.toString());
        if (existing != null && existing.getPeriodStart() != null
                && !existing.getPeriodStart().equals(periodStart.toString())) {
            throw new NopException(NopAiErrors.ERR_AI_WALLET_PERIOD_IMMUTABLE)
                    .param(NopAiErrors.ARG_FIELD_NAME, "periodStart");
        }
    }

    private static void assertIsoDate(String value) {
        try {
            LocalDate.parse(value); // ISO_LOCAL_DATE = yyyy-MM-dd（与网关 PERIOD_FORMAT 同口径）
        } catch (DateTimeParseException e) {
            throw new NopException(NopAiErrors.ERR_AI_WALLET_PERIOD_START_INVALID)
                    .param(NopAiErrors.ARG_FIELD_NAME, "periodStart");
        }
    }

    /** creditUsed 不可直写（R1⑤）：新建任意非 null 值拒绝；update 仅拒绝真实变更（表单回显同值放行）。 */
    private void checkCreditUsedNotWritable(Map<String, Object> data, NopAiQuotaWallet existing) {
        Object creditUsed = data.get("creditUsed");
        if (creditUsed == null) {
            return;
        }
        if (existing == null) {
            throw new NopException(NopAiErrors.ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE)
                    .param(NopAiErrors.ARG_FIELD_NAME, "creditUsed");
        }
        Long oldValue = existing.getCreditUsed();
        long newValue = ((Number) creditUsed).longValue();
        if (oldValue == null || oldValue.longValue() != newValue) {
            throw new NopException(NopAiErrors.ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE)
                    .param(NopAiErrors.ARG_FIELD_NAME, "creditUsed");
        }
    }

    private NopAiQuotaWallet loadExisting(Map<String, Object> data) {
        Object id = data.get("id");
        if (id == null) {
            return null; // update 缺 id 由基类 ERR_BIZ_NO_ENTITY_ID 承担
        }
        return dao().getEntityById(id);
    }
}
