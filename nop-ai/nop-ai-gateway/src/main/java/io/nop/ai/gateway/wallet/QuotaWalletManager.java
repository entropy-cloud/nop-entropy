package io.nop.ai.gateway.wallet;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.commons.util.StringHelper;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 订阅钱包记账（plan 2684 Phase 2，Cost-Aware C3，设计 D4；§3.7 进程内近似口径）。
 *
 * <p><b>周期折算（periodStartOf，review M1/M2 裁定）</b>：periodStart 为
 * {@code yyyy-MM-dd} 字符串口径——
 * <ul>
 *   <li>{@code day} = 本地日（当日历日）；</li>
 *   <li>{@code month} = 自然月首（{@code yyyy-MM-01}）；</li>
 *   <li>{@code fixed} = <b>不折算</b>——行内起点即唯一键，等值匹配；行缺失/过期 =
 *       无钱包 = 直通（fixed 写起点责任移交 C7 管理面/运维 SQL）。</li>
 * </ul>
 * 时区复用 {@code nop.ai.gateway.cost.timezone}（缺省系统时区，CostConfigs 既有读取）——
 * 钱包日界与计价 slot 日界同旋钮，避免 cost.timezone 配置后 JVM 缺省导致记账日界与
 * slot 日界错位。</p>
 *
 * <p><b>记账（recordCredit）</b>：UPSERT 钱包行（creditUsed 累加）+ 内存 AtomicLong 计数
 * （键 {@code userId@periodType@periodStart}，computeIfAbsent 惰性 init 自 DB creditUsed，
 * init 失败按 0 起步 log-and-continue——与 UsageQuotaManager 同款协议）。DB 写失败
 * log-and-continue（与聚合表同口径，不影响响应）。</p>
 *
 * <p><b>内存计数过期裁定</b>：键含 periodStart 天然隔离——周期翻篇后新键自然生效、旧键
 * 不再命中（无查询路径命中旧键），不做主动淘汰，接受为已知近似（类注释声明；残余键空间
 * 增长 watch-only，plan Non-Blocking Follow-ups）。</p>
 *
 * <p><b>零回归</b>：无钱包行 / 无 costCredit 场景行为与现状逐位一致（periodStartOf 仅
 * 在有 costCredit 时被调用；无行不入账）。</p>
 */
public class QuotaWalletManager {

    private static final Logger LOG = LoggerFactory.getLogger(QuotaWalletManager.class);

    public static final String PERIOD_DAY = "day";
    public static final String PERIOD_MONTH = "month";
    public static final String PERIOD_FIXED = "fixed";

    private static final DateTimeFormatter PERIOD_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE;

    /**
     * 进程内钱包计数器：键 = userId@periodType@periodStart，值 = 该周期已用 credit。
     * 惰性初始化自 DB 钱包行 creditUsed（§3.7 协议）。
     */
    private final ConcurrentHashMap<String, AtomicLong> periodUsage = new ConcurrentHashMap<>();

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    /**
     * 周期起点折算（yyyy-MM-dd 字符串口径）。fixed 不折算（返回 null——调用方以行内
     * periodStart 精确匹配；无行即直通）。
     *
     * @throws IllegalArgumentException periodType 非 day/month/fixed（显式裁定不静默：
     *         非法周期类型属于配置/编程错误，直通会掩盖错误口径）
     */
    public String periodStartOf(String userId, String periodType) {
        return periodStartOf(periodType, java.time.LocalDateTime.now(costTimeZone()));
    }

    /**
     * 可注入时刻的变体（测试钉边界）。
     */
    public String periodStartOf(String periodType, java.time.LocalDateTime now) {
        if (PERIOD_DAY.equals(periodType)) {
            return now.toLocalDate().format(PERIOD_FORMAT);
        }
        if (PERIOD_MONTH.equals(periodType)) {
            return now.toLocalDate().withDayOfMonth(1).format(PERIOD_FORMAT);
        }
        if (PERIOD_FIXED.equals(periodType)) {
            return null; // fixed 不折算：按行内起点等值匹配
        }
        throw new IllegalArgumentException("invalid wallet periodType: " + periodType
                + " (expected day/month/fixed)");
    }

    /**
     * 钱包记账：UPSERT 钱包行（creditUsed 累加）+ 内存计数增量。DB 写失败 WARN
     * log-and-continue（不影响响应；内存计数仍推进——与聚合表「重启窗口内未落库增量
     * 会丢」的 §3.7 近似口径一致）。
     */
    public void recordCredit(String userId, String periodType, String periodStart, long credit) {
        if (StringHelper.isEmpty(userId) || credit == 0L) {
            return; // 无归属键 / 零 credit 不入账（缺表直通形态）
        }
        // 内存计数先于 DB 写：computeIfAbsent 惰性 init 读「写前」DB creditUsed，
        // 再加本笔增量——顺序反了会把本笔双计（init 读到刚落库的本笔 + 再 addAndGet）
        periodUsage.computeIfAbsent(counterKey(userId, periodType, periodStart),
                        k -> new AtomicLong(initCreditUsed(userId, periodType, periodStart)))
                .addAndGet(credit);
        try {
            upsertWallet(userId, periodType, periodStart, credit);
        } catch (Exception e) {
            // log-and-continue（与聚合表同口径）：内存计数已推进，DB 未落库的增量
            // 在重启后丢失——§3.7 已知近似性显式声明
            LOG.warn("nop.ai.gateway.wallet-record-failed:userId={},periodType={},periodStart={}",
                    userId, periodType, periodStart, e);
        }
    }

    /**
     * 查询当前已用 credit（读内存计数，供 C4 钱包闸消费）。
     *
     * @return 该周期已用 credit；无记录（无行/无键）→ <b>0</b>（显式裁定：无钱包 =
     *         无额度消耗视图，闸语义由 C4 决定 null-limit 直通；此处 0 与「未消费」同义，
     *         与 {@link #recordCredit} 无行不记的直通口径闭环）。
     */
    public long creditUsedOf(String userId, String periodType, String periodStart) {
        AtomicLong counter = periodUsage.get(counterKey(userId, periodType, periodStart));
        return counter == null ? 0L : counter.get();
    }

    private long initCreditUsed(String userId, String periodType, String periodStart) {
        try {
            NopAiQuotaWallet row = dao().findFirstByQuery(byKeyQuery(userId, periodType, periodStart));
            return row == null || row.getCreditUsed() == null ? 0L : row.getCreditUsed();
        } catch (Exception e) {
            LOG.warn("nop.ai.gateway.wallet-init-failed:userId={},periodType={},periodStart={}",
                    userId, periodType, periodStart, e);
            return 0L;
        }
    }

    private void upsertWallet(String userId, String periodType, String periodStart, long credit) {
        IEntityDao<NopAiQuotaWallet> entityDao = dao();
        if (ormTemplate != null) {
            ormTemplate.runInSession(s -> {
                upsertInSession(entityDao, userId, periodType, periodStart, credit);
                return null;
            });
        } else {
            upsertInSession(entityDao, userId, periodType, periodStart, credit);
        }
    }

    private void upsertInSession(IEntityDao<NopAiQuotaWallet> entityDao, String userId,
                                 String periodType, String periodStart, long credit) {
        NopAiQuotaWallet row = entityDao.findFirstByQuery(byKeyQuery(userId, periodType, periodStart));
        if (row == null) {
            row = entityDao.newEntity();
            if (StringHelper.isEmpty(row.getId())) {
                row.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
            }
            row.setUserId(userId);
            row.setPeriodType(periodType);
            row.setPeriodStart(periodStart);
            // creditLimit 不在此写：null=不限；上限由管理面/C7 写入（fixed 行同路径）
            row.setCreditUsed(credit);
            row.setVersion(1);
            java.sql.Timestamp now = new Timestamp(System.currentTimeMillis());
            if (row.getCreateTime() == null) {
                row.setCreateTime(now);
            }
            if (row.getUpdateTime() == null) {
                row.setUpdateTime(now);
            }
            entityDao.saveEntity(row);
        } else {
            // MANAGED 实体只做字段增量（session flush 持久化）
            row.setCreditUsed(nvl(row.getCreditUsed()) + credit);
        }
    }

    /**
     * 查询指定周期钱包 creditLimit（plan 2685 C4）：periodStartOf 折算当前周期起点 →
     * DB 查行 creditLimit。
     *
     * @return 行内 creditLimit；无行 / limit null（=不限）/ fixed（不折算，C7 承接）→
     * <b>null</b> 直通。
     */
    public Long creditLimitOf(String userId, String periodType) {
        String periodStart = periodStartOf(userId, periodType);
        if (periodStart == null) {
            return null; // fixed 不折算（C7 承接）
        }
        NopAiQuotaWallet row = dao().findFirstByQuery(byKeyQuery(userId, periodType, periodStart));
        return row == null ? null : row.getCreditLimit();
    }

    /**
     * 钱包闸判定（plan 2685 Phase 2，设计 D4 双闸第二闸）：双周期（day+month）各判
     * {@code creditUsed + estimatedCost > creditLimit} → 抛
     * {@link NopAiGatewayErrors#ERR_AI_GATEWAY_CREDIT_EXCEEDED}（429；拦截器零 catch
     * 逻辑，与 checkQuota 抛错风格一致）。
     *
     * <p>直通形态（逐位零回归）：estimatedCost null（无价格表）/ fixed / 无钱包行 /
     * creditLimit null / enabled=false（由调用方守卫，见 precheck）。</p>
     *
     * <p><b>一致性口径（review F2）</b>：used 读内存计数（本方法先 ensure 惰性 init 自
     * DB，防「计数器未建 → used=0 漏放」的反向分叉）、limit 读 DB；内存 &gt; DB 的分叉
     * 方向保守安全（只提前拒不漏放），重启窗口近似沿 §3.7。</p>
     */
    public void checkCredit(String userId, Long estimatedCost) {
        if (estimatedCost == null) {
            return; // 无价格表直通（D1/D5 口径一致）
        }
        for (String periodType : new String[]{PERIOD_DAY, PERIOD_MONTH}) {
            String periodStart = periodStartOf(userId, periodType);
            Long limit = creditLimitOf(userId, periodType);
            if (limit == null) {
                continue; // 无行 / limit null = 不限直通
            }
            long used = ensureCreditUsed(userId, periodType, periodStart);
            if (used + estimatedCost > limit) {
                throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED)
                        .param(NopAiGatewayErrors.ARG_USER_ID, userId);
            }
        }
    }

    /**
     * 非抛覆盖判定（plan 2686 C5 R4）：双周期（day+month）口径与 {@link #checkCredit}
     * <b>同源同判</b>（任一周期 {@code creditUsed + est > creditLimit} → 不覆盖）——
     * 两处判定互指本注释防漂移。直通形态：est null / fixed / 无行 / limit null → true
     * （覆盖，与 checkCredit 直通逐位一致）。
     */
    public boolean isCovered(String userId, Long estimatedCost) {
        if (estimatedCost == null) {
            return true;
        }
        Long remaining = remainingCreditOf(userId);
        // remaining null = 无受限周期 = 不限直通；est > remaining ⟺ used+est>limit（同 checkCredit）
        return remaining == null || estimatedCost <= remaining;
    }

    /**
     * 当前周期剩余 credit（plan 2686 C5 cost 视图填充）：双周期（day/month）各算
     * {@code limit - used}（limit null 周期不受限不参与），取<b>较紧者（min）</b>。
     *
     * @return 剩余 credit；无受限周期（无行/limit null，fixed 不折算）→ <b>null</b>
     * = 不限直通。与 {@link #checkCredit}/{@link #isCovered} 同源口径（本方法为
     * remaining 视角，used+est>limit ⟺ est>remaining），互指注释防漂移。
     */
    public Long remainingCreditOf(String userId) {
        Long min = null;
        for (String periodType : new String[]{PERIOD_DAY, PERIOD_MONTH}) {
            String periodStart = periodStartOf(userId, periodType);
            Long limit = creditLimitOf(userId, periodType);
            if (limit == null) {
                continue;
            }
            long used = ensureCreditUsed(userId, periodType, periodStart);
            long remaining = limit - used;
            if (min == null || remaining < min) {
                min = remaining;
            }
        }
        return min;
    }

    /**
     * 内存计数确保已建（惰性 init 自 DB creditUsed）——闸判定用，防漏放。
     */
    private long ensureCreditUsed(String userId, String periodType, String periodStart) {
        return periodUsage.computeIfAbsent(counterKey(userId, periodType, periodStart),
                k -> new AtomicLong(initCreditUsed(userId, periodType, periodStart))).get();
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static String counterKey(String userId, String periodType, String periodStart) {
        return userId + "@" + periodType + "@" + periodStart;
    }

    private IEntityDao<NopAiQuotaWallet> dao() {
        if (daoProvider == null) {
            throw new IllegalStateException("QuotaWalletManager: daoProvider not configured");
        }
        return daoProvider.daoFor(NopAiQuotaWallet.class);
    }

    private static QueryBean byKeyQuery(String userId, String periodType, String periodStart) {
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.and(
                FilterBeans.eq("userId", userId),
                FilterBeans.eq("periodType", periodType),
                FilterBeans.eq("periodStart", periodStart)));
        return query;
    }

    static ZoneId costTimeZone() {
        String tz = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_TIMEZONE.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_TIMEZONE.getDefaultValue());
        if (StringHelper.isEmpty(tz)) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(tz);
        } catch (Exception e) {
            LOG.warn("nop.ai.gateway.cost-invalid-timezone:tz={},fallback=system", tz);
            return ZoneId.systemDefault();
        }
    }
}
