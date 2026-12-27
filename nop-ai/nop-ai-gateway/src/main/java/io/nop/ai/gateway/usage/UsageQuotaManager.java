package io.nop.ai.gateway.usage;

import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.ai.gateway.cost.CostCalculator;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * per-user 用量记账 + 虚拟 key 配额执行（plan 2675 WI7，Decision D1/D2/D3；
 * 契约 owner = ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md §3.5/§3.6/§3.7）。
 *
 * <p><b>记账（D1）</b>：消费点在 failover 响应路径（非流式 {@code whenCompleteBody} 成功
 * 分支 / 流式 {@code onStreamComplete}，recordSuccess 同位出口），按
 * (userId, accountKey, model, 窗口起始) UPSERT 聚合行 {@code nop_ai_usage_aggregate}
 * （持久事实源）；失败请求无 usage 不记 tokens，仅审计日志记结果。</p>
 *
 * <p><b>配额预检（D2）</b>：auth 解析后的快路径（failover attempt 循环之前）每请求一次
 * 判定：{@code quotaLimit != null 且 (tokenHash, 窗口) 内存累计 &ge; limit → 抛
 * ERR_AI_GATEWAY_QUOTA_EXCEEDED（429，mapper 专用分支直出 insufficient_quota wire）}。
 * 计量单位 = totalTokens（one-api 惯例）；请求计数列仅审计参考不参与判定。</p>
 *
 * <p><b>窗口语义（D2 钉死）</b>：固定栅格窗——{@code windowStart = floor(now/windowMs)*windowMs}
 * （起点对齐 epoch），跨窗自然重置；窗口长度配置项
 * {@code nop.gateway.ai-auth.quota.window-ms}（缺省 3600000 = 1h）。</p>
 *
 * <p><b>计数器/DB 协议（评审 Major-3）</b>：预检惰性初始化——窗口键 (tokenHash, windowStart)
 * 首次出现时从 DB 聚合行读该用户本窗口累计（无行 = 0）作初始值，之后内存增量；每请求记账
 * 同步 UPSERT 聚合行，写失败 log-and-continue（不影响响应）。预检只读内存计数器（不逐请求
 * 读 DB）。</p>
 *
 * <p><b>多实例近似性（03-design §3.7）</b>：计数为进程内近似值；重启窗口内未落库增量会丢，
 * 集中化共享存储显式拒绝（§四.6）。</p>
 *
 * <p><b>直通钉子（rule #25）</b>：identity null（无 userPrincipal 直通形态）、quotaLimit
 * null（不限，零回归）、tokenHash null（无键载体，D1b 老缓存形态）→ 预检显式直通，不抛错。</p>
 */
public class UsageQuotaManager {

    private static final Logger LOG = LoggerFactory.getLogger(UsageQuotaManager.class);

    /**
     * 流式终端 usage 帧捕获结果在 {@code IGatewayContext} attribute 上的暂存键
     * （onStreamElement 捕获 → onStreamComplete 消费，plan 2675 D1）。
     */
    public static final String ATTR_STREAM_USAGE_TOTALS = "nop.ai.gateway.usage.totals";

    public static final int IDX_PROMPT = 0;
    public static final int IDX_COMPLETION = 1;
    public static final int IDX_TOTAL = 2;

    private long windowMs = 3600000L;

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    /**
     * 订阅钱包记账（plan 2684 C3；null-safe——未装配（精简 classpath/测试）时整条
     * 钱包路径零改动直通，与 credentialResolver/usageQuotaManager 同款 null-safe 形态）。
     */
    private io.nop.ai.gateway.wallet.QuotaWalletManager quotaWalletManager;

    public void setQuotaWalletManager(io.nop.ai.gateway.wallet.QuotaWalletManager quotaWalletManager) {
        this.quotaWalletManager = quotaWalletManager;
    }

    /**
     * 成本指标（plan 2685 C4；null-safe——未装配时 request.credit 不打，观测面独立控制面）。
     */
    private io.nop.ai.gateway.cost.ICostMetrics costMetrics;

    public void setCostMetrics(io.nop.ai.gateway.cost.ICostMetrics costMetrics) {
        this.costMetrics = costMetrics;
    }

    /**
     * 进程内配额计数器：键 = tokenHash + "@" + windowStart，值 = 该窗口已用 totalTokens。
     * 惰性初始化自 DB 聚合行（Major-3 协议）。
     */
    private final ConcurrentHashMap<String, AtomicLong> windowUsage = new ConcurrentHashMap<>();

    public void setWindowMs(long windowMs) {
        if (windowMs <= 0) {
            throw new IllegalArgumentException("quota windowMs must be > 0: " + windowMs);
        }
        this.windowMs = windowMs;
    }

    public long getWindowMs() {
        return windowMs;
    }

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    /**
     * 固定栅格窗口起点（D2 钉死）：floor 对齐 epoch，跨窗自然重置。包内可见以便单测钉子。
     */
    public long windowStartOf(long nowMillis) {
        return Math.floorDiv(nowMillis, windowMs) * windowMs;
    }

    /**
     * 配额预检（D2）：快路径每请求一次判定，零 attempt 消费。
     *
     * @throws NopException {@link NopAiGatewayErrors#ERR_AI_GATEWAY_QUOTA_EXCEEDED}
     *                      （建议 httpStatus 429，mapper 专用分支直出 insufficient_quota wire）
     */
    public void checkQuota(GatewayTokenIdentity identity) {
        if (identity == null) {
            // 无 userPrincipal（本地适配器/直通形态）→ 预检直通零改动（03-design §3.2 先例）
            return;
        }
        Long limit = identity.getQuotaLimit();
        if (limit == null) {
            // null = 不限：零回归直通
            return;
        }
        String tokenHash = identity.getTokenHash();
        if (StringHelper.isEmpty(tokenHash)) {
            // D1b 老缓存形态（无键载体）：无法计量即不拒绝（limit 语义依赖窗口键）
            return;
        }
        long windowStart = windowStartOf(System.currentTimeMillis());
        // plan 2688 C7 R3：计量单位解析单点（字段非 null 以字段为准 → null 回退全局键 →
        // token；非法值在 CostCalculator.quotaUnit 内回退 token 并 WARN）。token/null/非法
        // 路径逐位不变（零回归）；credit 模式 quotaLimit 语义 = credit 上限，同一
        // windowUsage 计数器（键 tokenHash@windowStart，窗口内单位按 key 隔离——运行中
        // 改 key 的 quotaUnit 致窗口内单位漂移接受为已知近似，建议改后跨窗口生效）。
        String unit = resolveQuotaUnit(identity);
        AtomicLong counter = windowUsage.computeIfAbsent(counterKey(tokenHash, windowStart),
                k -> new AtomicLong(initWindowUsage(identity.getUserId(), windowStart,
                        "credit".equals(unit))));
        if (counter.get() >= limit) {
            LOG.info("nop.ai.gateway.quota-exceeded:userId={},windowStart={},used={},limit={},unit={}",
                    identity.getUserId(), windowStart, counter.get(), limit, unit);
            throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED);
        }
    }

    /**
     * 计量单位解析单点（plan 2688 C7 R3）：identity.quotaUnit 字段非 null 以字段为准 →
     * null 回退全局键 {@code CostCalculator.quotaUnit()} → token（非法值在
     * quotaUnit() 内回退 token 并 WARN）。
     */
    static String resolveQuotaUnit(GatewayTokenIdentity identity) {
        String fieldUnit = identity.getQuotaUnit();
        if (!StringHelper.isEmpty(fieldUnit)) {
            // 值域归一：字段值域 token/credit 与全局键共用判定（非法回退 token，WARN
            // 在 CostCalculator.quotaUnit 同构逻辑——plan 2688 R3 值域互指注释防漂移）
            if ("credit".equals(fieldUnit) || "token".equals(fieldUnit)) {
                return fieldUnit;
            }
            return io.nop.ai.gateway.cost.CostCalculator.quotaUnit();
        }
        return io.nop.ai.gateway.cost.CostCalculator.quotaUnit();
    }

    /**
     * 记账（D1）：UPSERT 聚合行 + 内存计数器增量。userId 缺失（无身份直通形态）→ 显式跳记
     * （无归属键，裁定落档）；DB 写失败 → WARN log-and-continue（不影响响应，已知近似性）。
     *
     * @param totalTokens usage 缺失时传 0（请求计数仍 +1——显式裁定，rule #24）
     */
    public void record(IGatewayContext svcCtx, String provider, String accountKey, String model,
                       long promptTokens, long completionTokens, long totalTokens) {
        // 聚合键列 NOT NULL；candidate 主形态（无 accountRef）accountKey 可为 null——
        // ORM 将空串绑定为 null（实测 23502），用 "-" 哨兵承载「平台默认主账号」键（落档）
        final String acctKey = StringHelper.isEmpty(accountKey) ? "-" : accountKey;
        GatewayTokenIdentity identity = identityOf(svcCtx);
        if (identity == null || StringHelper.isEmpty(identity.getUserId())) {
            return;
        }
        long windowStart = windowStartOf(System.currentTimeMillis());
        // plan 2683 Phase 2（D8）：响应时点 slot 折算 credit（单点函数 CostCalculator，审计同口径）；
        // 无定价表/未命中 → null = 不写列（缺表直通 D1，零回归）。折算在 try 内：与 DB 写同一
        // log-and-continue 出口（成本是观测维度，不因折算异常阻断响应路径）。
        // plan 2689 C8 B1 Fix（design D10 L158「false = 全链直通零回归」收敛）：enabled=false
        // → 局部 null——costCredit 不折算不写列、钱包不入账（off 形态价格表/钱包不被任何
        // 链路消费，含 record 持久面）。守卫落点钉死在 record 内 computeCostCredit 调用点：
        // 不放 CostCalculator 内部（其另有审计拦截器调用方与 off 底座单测断言非 null），
        // 不放钱包入账点（否则 off+有价格表 costCredit=null 断言不成立）。
        Long costCredit = io.nop.ai.gateway.cost.CostMetricsImpl.costEnabled()
                ? CostCalculator.computeCostCredit(provider, model, promptTokens, completionTokens)
                : null;
        // plan 2684 C3（同步双写裁定）：costCredit 非 null → 折算当前周期入钱包账，
        // 同步执行于响应完成回调（不加异步线程池——与 §3.7 进程内近似口径一致；
        // 请求路径 DB 写 1→2 次，recordCredit 自身 log-and-continue 不影响响应）。
        // 缺表直通（costCredit null）不入钱包账（D5 口径一致）。
        if (quotaWalletManager != null && costCredit != null) {
            // day/month 由日历折算入账；fixed 除外（无法由 now 折算出行内起点，
            // 其消费入账属 C4/C7 范围——plan review M1 裁定 fixed 不折算）
            quotaWalletManager.recordCredit(identity.getUserId(),
                    io.nop.ai.gateway.wallet.QuotaWalletManager.PERIOD_DAY,
                    quotaWalletManager.periodStartOf(identity.getUserId(),
                            io.nop.ai.gateway.wallet.QuotaWalletManager.PERIOD_DAY),
                    costCredit);
            quotaWalletManager.recordCredit(identity.getUserId(),
                    io.nop.ai.gateway.wallet.QuotaWalletManager.PERIOD_MONTH,
                    quotaWalletManager.periodStartOf(identity.getUserId(),
                            io.nop.ai.gateway.wallet.QuotaWalletManager.PERIOD_MONTH),
                    costCredit);
        }
        // plan 2685 C4：request.credit 指标（review F5）——record 出口经
        // CostCalculator.slotTagOf 对 pricing 重解析 slot tag（格式 begin-end×mult；
        // D3 口径：usage 终帧时点 slot，与记账倍率同时点）；缺价格表 / enabled=false 不打
        // （r2 Major：零回归——registry 无 cost meter）。
        if (costMetrics != null && costCredit != null
                && io.nop.ai.gateway.cost.CostMetricsImpl.costEnabled()) {
            costMetrics.onRequestCredit(identity.getUserId(), provider, model,
                    io.nop.ai.gateway.cost.CostCalculator.slotTagOf(
                            io.nop.ai.core.service.PricingConfigHelper.resolvePricing(provider, model)),
                    costCredit);
        }
        try {
            upsertAggregate(identity.getUserId(), acctKey, model, windowStart,
                    promptTokens, completionTokens, totalTokens, costCredit);
        } catch (Exception e) {
            // fire-and-forget 近似性（D2 Major-3）：记账失败不影响响应，WARN 可观测
            LOG.warn("nop.ai.gateway.usage-record-failed:userId={},model={}", identity.getUserId(), model, e);
        }
        String tokenHash = identity.getTokenHash();
        if (!StringHelper.isEmpty(tokenHash)) {
            // plan 2688 C7 R3：credit 模式窗口累加 costCredit（null 按 0 记——fail-open
            // 与 D8「usage 缺失按 0 记」口径一致；不退回 totalTokens：token 数与 credit 数
            // 不可比，混单位累加会腐蚀窗口判定；近似方向 = 漏拒不误拒，显式注释声明）。
            // costCredit null 时 WARN（review Major-3：credit 上限静默失效需可观测；
            // WARN 按窗口键去重节流防刷屏）。token 模式累加 totalTokens 不变。
            // credit 模式下聚合行 token 列继续累加仅作观测（review Minor-5，两列语义
            // 独立分列，勿混读）。
            if (isCreditUnit(identity)) {
                long creditDelta = costCredit == null ? 0L : costCredit;
                String ck = counterKey(tokenHash, windowStart);
                if (costCredit == null && creditNullWarnKeys.add(ck)) {
                    LOG.warn("nop.ai.gateway.credit-window-null-cost-credit:userId={},"
                            + "windowStart={},count-as=0 (fail-open)", identity.getUserId(), windowStart);
                }
                windowUsage.computeIfAbsent(ck, k -> new AtomicLong(0L)).addAndGet(creditDelta);
            } else {
                windowUsage.computeIfAbsent(counterKey(tokenHash, windowStart),
                                k -> new AtomicLong(0L))
                        .addAndGet(totalTokens);
            }
        }
    }

    /**
     * credit 模式判定（plan 2688 C7 R3）：与 {@link #resolveQuotaUnit} 同源解析序。
     */
    private static boolean isCreditUnit(GatewayTokenIdentity identity) {
        return "credit".equals(resolveQuotaUnit(identity));
    }

    /**
     * costCredit null WARN 去重键（每窗口键一次，防刷屏——review Major-3 节流口径）。
     */
    private static final java.util.Set<String> creditNullWarnKeys =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 从 wire 响应/流元素 data 抽取 usage 三元组（prompt/completion/total）。
     *
     * <p><b>plan 2690 D5 归一（单一收口钉死落点 = 本体）</b>：三消费方（流式
     * captureStreamUsage / 非流式 recordUsage / 审计 usage）共用本函数——双形态回退
     * 读取互不误读：chat 形态（顶层 {@code usage} + {@code prompt_tokens}/
     * {@code completion_tokens}/{@code total_tokens}）优先；responses 前端 wire 形态
     * （{@code response.completed} 事件的 {@code response.usage} 嵌套 +
     * {@code input_tokens}/{@code output_tokens}）兜底。两形态无同名字段冲突（design 05
     * D5 已核实）；total_tokens 缺失时按 input+output 兜底求和。无 usage / 畸形 usage
     * 沿用既有「返回 null → 调用方按 0 记 + 请求计数」口径（非新引入静默分支）。
     *
     * @return long[3]；data 无 usage（非 Map / 无 usage 键 / usage 非 Map）→ null（调用方按 0 记账）
     */
    public static long[] extractUsageTotals(Object data) {
        if (!(data instanceof Map)) {
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) data;
        Object usageObj = map.get("usage");
        if (!(usageObj instanceof Map)) {
            // responses 前端 wire：usage 位于 response.completed 的 response.usage 嵌套
            Object responseObj = map.get("response");
            usageObj = responseObj instanceof Map ? ((Map<?, ?>) responseObj).get("usage") : null;
        }
        if (!(usageObj instanceof Map)) {
            return null;
        }
        Map<?, ?> usage = (Map<?, ?>) usageObj;
        long prompt = usage.get("prompt_tokens") != null
                ? longOf(usage.get("prompt_tokens")) : longOf(usage.get("input_tokens"));
        long completion = usage.get("completion_tokens") != null
                ? longOf(usage.get("completion_tokens")) : longOf(usage.get("output_tokens"));
        long total = usage.get("total_tokens") != null
                ? longOf(usage.get("total_tokens")) : prompt + completion;
        return new long[]{prompt, completion, total};
    }

    /**
     * 流式终端 usage 帧捕获（D1 流式路径核实结论，评审 Minor-6）：onStreamElement 转换后的
     * 前端 chunk 携带 {@code usage} map（include_usage 终端帧经 canonical→wire 往返存活，
     * ILlmDialect.buildStreamChunk 缺省实现，WI2 裁定⑧数据源）→ 暂存 context attribute，
     * onStreamComplete 消费记账。缓冲重放层透传 usage 帧（元素级转换链不做丢弃），无需
     * 最小接面方案。
     */
    public static void captureStreamUsage(IGatewayContext svcCtx, Object element) {
        long[] totals = extractUsageTotals(element);
        if (totals != null) {
            svcCtx.setAttribute(ATTR_STREAM_USAGE_TOTALS, totals);
        }
    }

    /**
     * 窗口惰性 init（plan 2688 C7 R3 单位感知）：credit 模式按聚合表 {@code costCredit}
     * 列求和（null 按 0——D8 fail-open 口径）；token 模式 totalTokens 求和不变。
     * 反向切换（credit→token）init 自 totalTokens 不含 credit 段而内存值是 credit 累计
     * ——方向不变近似（只提前拒不漏放），javadoc/类注释声明（review Minor-4）。
     */
    private long initWindowUsage(String userId, long windowStart, boolean creditUnit) {
        try {
            List<NopAiUsageAggregate> rows = dao().findAllByQuery(byUserWindowQuery(userId, windowStart));
            long sum = 0L;
            for (NopAiUsageAggregate row : rows) {
                Long v = creditUnit ? row.getCostCredit() : row.getTotalTokens();
                if (v != null) {
                    sum += v;
                }
            }
            return sum;
        } catch (Exception e) {
            // 惰性初始化失败按 0 起步（log-and-continue，重启丢增量属已知近似性）
            LOG.warn("nop.ai.gateway.quota-init-failed:userId={}", userId, e);
            return 0L;
        }
    }

    private void upsertAggregate(String userId, String accountKey, String model, long windowStart,
                                 long promptTokens, long completionTokens, long totalTokens,
                                 Long costCredit) {
        IEntityDao<NopAiUsageAggregate> entityDao = dao();
        if (ormTemplate != null) {
            ormTemplate.runInSession(s -> {
                upsertInSession(entityDao, userId, accountKey, model, windowStart,
                        promptTokens, completionTokens, totalTokens, costCredit);
                return null;
            });
        } else {
            upsertInSession(entityDao, userId, accountKey, model, windowStart,
                    promptTokens, completionTokens, totalTokens, costCredit);
        }
    }

    private void upsertInSession(IEntityDao<NopAiUsageAggregate> entityDao, String userId,
                                 String accountKey, String model, long windowStart,
                                 long promptTokens, long completionTokens, long totalTokens,
                                 Long costCredit) {
        NopAiUsageAggregate row = entityDao.findFirstByQuery(
                byAggregateKeyQuery(userId, accountKey, model, windowStart));
        if (row == null) {
            row = entityDao.newEntity();
            if (StringHelper.isEmpty(row.getId())) {
                row.setId(java.util.UUID.randomUUID().toString().replace("-", ""));
            }
            row.setUserId(userId);
            row.setAccountKey(accountKey);
            row.setModel(model == null ? "" : model);
            row.setWindowStart(new Timestamp(windowStart));
            row.setPromptTokens(promptTokens);
            row.setCompletionTokens(completionTokens);
            row.setTotalTokens(totalTokens);
            row.setRequestCount(1L);
            // plan 2683：初建分支写折算 credit（null = 无定价视图，缺表直通不写列）
            row.setCostCredit(costCredit);
            java.sql.Timestamp now = new Timestamp(System.currentTimeMillis());
            if (row.getVersion() == null || row.getVersion() == 0) {
                row.setVersion(1);
            }
            if (row.getCreateTime() == null) {
                row.setCreateTime(now);
            }
            if (row.getUpdateTime() == null) {
                row.setUpdateTime(now);
            }
            entityDao.saveEntity(row);
        } else {
            // MANAGED 实体只做字段增量（session flush 持久化）；saveEntity 仅接受 TRANSIENT
            row.setPromptTokens(nvl(row.getPromptTokens()) + promptTokens);
            row.setCompletionTokens(nvl(row.getCompletionTokens()) + completionTokens);
            row.setTotalTokens(nvl(row.getTotalTokens()) + totalTokens);
            row.setRequestCount(nvl(row.getRequestCount()) + 1L);
            // plan 2683：增量分支累加语义——本请求 credit 并入窗口累计；本请求无定价
            // 视图（costCredit=null）时保持既有值不变（缺表直通不抹历史折算）
            if (costCredit != null) {
                row.setCostCredit(nvl(row.getCostCredit()) + costCredit);
            }
        }
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static long longOf(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String && !((String) value).isEmpty()) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
        return 0L;
    }

    private static String counterKey(String tokenHash, long windowStart) {
        return tokenHash + "@" + windowStart;
    }

    private static GatewayTokenIdentity identityOf(IGatewayContext svcCtx) {
        if (svcCtx == null) {
            return null;
        }
        Object principal = svcCtx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        return principal instanceof GatewayTokenIdentity ? (GatewayTokenIdentity) principal : null;
    }

    private IEntityDao<NopAiUsageAggregate> dao() {
        if (daoProvider == null) {
            throw new IllegalStateException("UsageQuotaManager: daoProvider not configured");
        }
        return daoProvider.daoFor(NopAiUsageAggregate.class);
    }

    private static QueryBean byUserWindowQuery(String userId, long windowStart) {
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.and(
                FilterBeans.eq("userId", userId),
                FilterBeans.eq("windowStart", new Timestamp(windowStart))));
        return query;
    }

    private static QueryBean byAggregateKeyQuery(String userId, String accountKey,
                                                 String model, long windowStart) {
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.and(
                FilterBeans.eq("userId", userId),
                FilterBeans.eq("accountKey", accountKey),
                FilterBeans.eq("model", model == null ? "" : model),
                FilterBeans.eq("windowStart", new Timestamp(windowStart))));
        return query;
    }
}
