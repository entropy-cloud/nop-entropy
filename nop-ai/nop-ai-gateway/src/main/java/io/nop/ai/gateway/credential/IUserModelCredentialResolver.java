package io.nop.ai.gateway.credential;

/**
 * user 维度模型凭证解析 SPI（plan 2673 WI5，契约 owner =
 * ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md §3.2；接口归属 nop-ai-gateway，
 * 依赖 nop-ai-api 类型裁定见 §四.4——不进 nop-ai-api）。
 *
 * <p>主实现 = DB 表 {@code nop_ai_user_account}（{@link DbUserModelCredentialResolver}）；
 * 第二实现 = 外部发证接口 HTTP 适配器（{@link HttpUserModelCredentialResolver}，fail-closed）。
 *
 * <p><b>per-attempt 匹配键（评审 Major 裁定）</b>：{@code (userId, provider, model, modelClass)}——
 * provider+model 来自当前候选，modelClass 为原始请求模型类（候选 model 重算失败沿用原始值）。
 * 表查询三级回退：(userId, provider, model) 精确 → (userId, provider, modelClass 类级绑定
 * model NULL) → 部署模式判别（单用户回退平台默认 / 多用户该候选视为未授权）。
 *
 * <p><b>返回语义</b>：
 * <ul>
 *   <li>返回非 null = 该候选已授权且产出认证凭据（validUntil 见
 *       {@link UserModelCredential}）；命中任一级均写入 (userId, modelClass, model) 缓存。</li>
 *   <li>返回 null = 多用户模式下该候选未被覆盖 → 调用方把该候选从候选集排除继续游走
 *       （不整请求 403——403 仅属预检阶段）。</li>
 * </ul>
 *
 * <p><b>零回归约束</b>：userId 为 null（本地适配器形态 / 无 userPrincipal）时实现必须立即
 * 返回 null，调用方保持既有 candidate.accountKey → resolveApiKey 回退链不变。
 */
public interface IUserModelCredentialResolver {

    /**
     * 按 per-attempt 匹配键解析该候选的用户凭证。
     *
     * @param userId     用户身份（null = 无用户形态，返回 null）
     * @param provider   候选 provider
     * @param model      候选 model
     * @param modelClass 原始请求模型类（候选 model 重算失败时为原始值）
     * @return 凭据（非 null = 已授权）；null = 多用户模式下候选未覆盖
     */
    UserModelCredential resolve(String userId, String provider, String model, String modelClass);

    /**
     * 绑定预检（403 抛出层裁定：attempt 循环前 non-switchable 快路径）。多用户模式下：
     * 用户无绑定 → 抛 403（nop.err.ai.gateway.user-no-binding）；有绑定但全部停用 →
     * 抛 403（user-binding-disabled，不回退）。单用户模式 / userId null = 无操作直通
     * （零回归路径）。无列表能力的实现（HTTP 适配器）契约 = 直通，per-candidate
     * fail-closed 由 resolve 在游走期执行。
     *
     * @param userId 用户身份
     * @throws io.nop.api.core.exceptions.NopException 预检失败（携带建议 httpStatus 403）
     */
    void checkAccess(String userId);
}
