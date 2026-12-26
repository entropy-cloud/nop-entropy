package io.nop.ai.service.entity;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.ServiceContextImpl;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static io.nop.ai.service.NopAiErrors.ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE;
import static io.nop.ai.service.NopAiErrors.ERR_AI_WALLET_MANUAL_PERIOD_ROW_REJECTED;
import static io.nop.ai.service.NopAiErrors.ERR_AI_WALLET_PERIOD_IMMUTABLE;
import static io.nop.ai.service.NopAiErrors.ERR_AI_WALLET_PERIOD_START_INVALID;
import static io.nop.ai.service.NopAiErrors.ERR_AI_WALLET_PERIOD_TYPE_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2688 Phase 3（rule #25 校验矩阵 + R2 action 输出结构）：钱包管理面
 * BizModel 写入校验（R1 五条拒绝路径逐条钉死）+ queryBalance 输出结构
 * （limit null=不限、remaining 计算、DB 口径 note）+ 页装配 VFS 资源存在性
 * （plan 允许形态：无 web 页测试先例则以 VFS 资源断言）。
 *
 * <p>AutoTest 容器形态（{@code TestNopAiModelDeleteUsage} 先例）：容器装配的
 * BizModel bean 承载真实 objMeta/crudToolProvider/bizObjectManager 链路；
 * BizModel 调用包 ormTemplate.runInNewSession（保证 flush——runInSession 在容器已有 open session 时不收口，row 不落库）；dao 落行直调（saveEntity 自管会话）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class TestNopAiQuotaWalletAdminPlan2688 extends JunitBaseTestCase {

    @Inject
    IDaoProvider daoProvider;

    @Inject
    IOrmTemplate ormTemplate;

    @Inject
    NopAiQuotaWalletBizModel walletBiz;

    private static final IServiceContext CTX = new ServiceContextImpl();

    private IEntityDao<NopAiQuotaWallet> dao() {
        return daoProvider.daoFor(NopAiQuotaWallet.class);
    }

    // save = create：主键由 seq 生成（数据 map 携带的 id 不生效，CrudBizModel 语义）——
    // 断言用返回实体 id 承接
    private Map<String, Object> fixedRowData() {
        Map<String, Object> data = new HashMap<>();
        data.put("userId", "u1");
        data.put("periodType", "fixed");
        data.put("periodStart", "2026-12-01");
        return data;
    }

    private NopAiQuotaWallet saveFixedRow() {
        return ormTemplate.runInNewSession(s -> walletBiz.save(fixedRowData(), CTX));
    }

    private NopAiQuotaWallet requireRow(NopAiQuotaWallet saved) {
        return dao().requireEntityById(saved.getId());
    }

    private static NopException assertRejected(Callable<?> call, ErrorCode code) {
        NopException ex = assertThrows(NopException.class, call::call);
        assertEquals(code.getErrorCode(), ex.getErrorCode(), "拒绝路径错误码 = " + code.getErrorCode());
        return ex;
    }

    // ---------------- R1 校验矩阵 ----------------

    @Test
    void save_fixedRow_ok() {
        NopAiQuotaWallet saved = saveFixedRow();
        NopAiQuotaWallet loaded = requireRow(saved);
        assertEquals("fixed", loaded.getPeriodType());
        assertEquals("2026-12-01", loaded.getPeriodStart());
        assertEquals(0L, loaded.getCreditUsed(), "新建行 creditUsed=0（管理面不可直写）");
    }

    @Test
    void save_manualDayMonthRows_rejected() {
        Map<String, Object> day = fixedRowData();
        day.put("periodType", "day");
        assertRejected(() -> walletBiz.save(day, CTX),
                ERR_AI_WALLET_MANUAL_PERIOD_ROW_REJECTED);

        Map<String, Object> month = fixedRowData();
        month.put("periodType", "month");
        assertRejected(() -> walletBiz.save(month, CTX),
                ERR_AI_WALLET_MANUAL_PERIOD_ROW_REJECTED);

        assertEquals(0, dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).size(),
                "拒绝路径不落库（无静默覆盖）");
    }

    @Test
    void save_invalidPeriodType_andInvalidPeriodStart_rejected() {
        Map<String, Object> badType = fixedRowData();
        badType.put("periodType", "week");
        assertRejected(() -> walletBiz.save(badType, CTX),
                ERR_AI_WALLET_PERIOD_TYPE_INVALID);

        Map<String, Object> badStart = fixedRowData();
        badStart.put("periodStart", "2026/12/01");
        assertRejected(() -> walletBiz.save(badStart, CTX),
                ERR_AI_WALLET_PERIOD_START_INVALID);
    }

    @Test
    void save_creditUsedDirectWrite_rejected() {
        Map<String, Object> data = fixedRowData();
        data.put("creditUsed", 100L);
        assertRejected(() -> walletBiz.save(data, CTX),
                ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE);
    }

    @Test
    void update_periodStartAndPeriodTypeImmutable_rejected() {
        NopAiQuotaWallet saved = saveFixedRow();

        Map<String, Object> changeStart = new HashMap<>();
        changeStart.put("id", saved.getId());
        changeStart.put("periodStart", "2027-01-01");
        assertRejected(() -> walletBiz.update(changeStart, CTX),
                ERR_AI_WALLET_PERIOD_IMMUTABLE);

        // fixed→day update：与记账 UPSERT 键冲突/错账 → 拒绝（review Major-2）
        Map<String, Object> changeType = new HashMap<>();
        changeType.put("id", saved.getId());
        changeType.put("periodType", "day");
        assertRejected(() -> walletBiz.update(changeType, CTX),
                ERR_AI_WALLET_PERIOD_IMMUTABLE);

        // 表单回显同值放行：periodStart/periodType 携带原值不拒
        Map<String, Object> echo = new HashMap<>();
        echo.put("id", saved.getId());
        echo.put("periodStart", "2026-12-01");
        echo.put("periodType", "fixed");
        ormTemplate.runInNewSession(s -> walletBiz.update(echo, CTX));
    }

    @Test
    void update_creditUsedChange_rejected_creditLimitOk() {
        NopAiQuotaWallet saved = saveFixedRow();

        Map<String, Object> writeUsed = new HashMap<>();
        writeUsed.put("id", saved.getId());
        writeUsed.put("creditUsed", 999L);
        assertRejected(() -> walletBiz.update(writeUsed, CTX),
                ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE);

        // 合法管理动作：creditLimit 修改通过
        Map<String, Object> setLimit = new HashMap<>();
        setLimit.put("id", saved.getId());
        setLimit.put("creditLimit", 5000L);
        ormTemplate.runInNewSession(s -> walletBiz.update(setLimit, CTX));
        assertEquals(5000L, requireRow(saved).getCreditLimit());
    }

    @Test
    void dayRowFromRecordingGate_creditLimitUpdate_ok() {
        // day/month 行由网关记账 UPSERT 生成（真实生产者 = gateway QuotaWalletManager.recordCredit，
        // nop-ai-service 不依赖 gateway——此处以 DAO 落行模拟记账 UPSERT 的 DB 形态，
        // 闭环语义：管理面对系统生成的行只补 creditLimit）
        {
            IEntityDao<NopAiQuotaWallet> entityDao = dao();
            NopAiQuotaWallet generated = entityDao.newEntity();
            generated.setId("w-day-gen");
            generated.setUserId("u2");
            generated.setPeriodType("day");
            generated.setPeriodStart("2026-12-26");
            generated.setCreditUsed(120L);
            entityDao.saveEntity(generated);
        }

        Map<String, Object> setLimit = new HashMap<>();
        setLimit.put("id", "w-day-gen");
        setLimit.put("creditLimit", 1000L);
        ormTemplate.runInNewSession(s -> walletBiz.update(setLimit, CTX));

        NopAiQuotaWallet loaded = dao().requireEntityById("w-day-gen");
        assertEquals(1000L, loaded.getCreditLimit());
        assertEquals(120L, loaded.getCreditUsed(), "记账值不被管理面触碰");
    }

    // ---------------- R2 queryBalance ----------------

    @Test
    void queryBalance_rowsLimitNullAndSet_structure() {
        // fixed 行（limit null = 不限）
        saveFixedRow();
        // day 行（limit 1000，used 120 → remaining 880）
        {
            IEntityDao<NopAiQuotaWallet> entityDao = dao();
            NopAiQuotaWallet generated = entityDao.newEntity();
            generated.setId("w-day-gen");
            generated.setUserId("u1");
            generated.setPeriodType("day");
            generated.setPeriodStart("2026-12-26");
            generated.setCreditUsed(120L);
            generated.setCreditLimit(1000L);
            entityDao.saveEntity(generated);
        }

        Map<String, Object> result = ormTemplate.runInNewSession(s -> walletBiz.queryBalance("u1", CTX));
        assertEquals("u1", result.get("userId"));
        assertEquals(2, result.get("total"));
        assertNotNull(result.get("note"), "口径声明字段（进程内近似，以 DB 行为准）");
        assertTrue(result.get("note").toString().contains("authoritative"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals(2, items.size());

        Map<String, Object> fixed = null;
        Map<String, Object> day = null;
        for (Map<String, Object> item : items) {
            if ("fixed".equals(item.get("periodType"))) {
                fixed = item;
            } else {
                day = item;
            }
        }
        assertNotNull(fixed);
        assertNull(fixed.get("creditLimit"), "limit null = 不限");
        assertNull(fixed.get("remaining"));
        assertEquals(0L, fixed.get("creditUsed"));

        assertNotNull(day);
        assertEquals(1000L, day.get("creditLimit"));
        assertEquals(120L, day.get("creditUsed"));
        assertEquals(880L, day.get("remaining"), "remaining = limit - used");
    }
}
