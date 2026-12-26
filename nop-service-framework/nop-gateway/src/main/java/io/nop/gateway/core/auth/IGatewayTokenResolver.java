package io.nop.gateway.core.auth;

import io.nop.api.core.exceptions.NopException;

/**
 * Token resolver SPI（plan 2672 WI4，契约 owner =
 * ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md §3.2/§3.3）。
 *
 * <p>接口下沉 nop-gateway（纯 JDK 类型签名，本模块零 nop-ai-* 依赖）：它是本模块
 * {@code AiAuthGatewayInterceptor} 的挂接契约；实现（虚拟 key 查表 / Keycloak JWT
 * 验签）落 nop-ai-gateway。</p>
 *
 * <p>失败语义（§3.2，全部 fail-closed）：</p>
 * <ul>
 *   <li>{@link #supports(String)} 不适用 → {@code false}，让 resolver 链继续；</li>
 *   <li>适用但校验失败 → 抛 {@link NopException}，携带建议 httpStatus
 *       （401 = token 无效/过期，403 = scope 不足）。拦截器只读该建议码转换出口，
 *       不感知实现模块的错误码段。</li>
 * </ul>
 *
 * <p>解析结果为空（无法确定身份）按失败处理，不产生匿名用户。</p>
 *
 * <p>本接口常量 {@link #ATTR_USER_PRINCIPAL} 是 {@code IGatewayContext} attribute
 * 键契约（§3.4）：auth 拦截器解析成功后写入，后端组件读取，不重复解析 token。</p>
 */
public interface IGatewayTokenResolver {

    /**
     * {@code IGatewayContext} attribute 键：身份解析结果
     * （{@link GatewayTokenIdentity}）在拦截器链上的传递契约。
     */
    String ATTR_USER_PRINCIPAL = "nop.gateway.ai-auth.userPrincipal";

    /**
     * token 形态判定。只允许做纯形态判定（字符串结构），禁止查表/网络 I/O 进
     * supports——查表失败绝不能折叠成 not-supported（防降级绕过）。
     *
     * @param token Bearer 后的 token 串（已 trim），非 null
     */
    boolean supports(String token);

    /**
     * 解析 token → 用户身份。仅在本 resolver {@link #supports(String)} 返回
     * {@code true} 时被调用。
     *
     * @return 身份结果，非 null 且 userId 非空（空身份 = 失败路径）
     * @throws NopException 适用但失败：{@link NopException#getStatus()} 携带建议
     *                      httpStatus（401/403），统一对外转 401/403 出口
     */
    GatewayTokenIdentity resolve(String token);
}
