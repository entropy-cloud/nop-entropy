/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * Module-level configuration. The master switch {@code nop.api-workbench.enabled}
 * has no static default: {@link io.nop.api.workbench.initialize.ApiWorkbenchInitializer}
 * computes the effective default from the active profile at startup (design
 * decision D-02), and explicit configuration always wins.
 */
@Locale("zh-CN")
public interface ApiWorkbenchConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(ApiWorkbenchConfigs.class);

    @Description("总开关。缺省值跟随运行模式：profile 为 dev/test 时启用，其余关闭；显式配置覆盖缺省。")
    IConfigReference<Boolean> CFG_API_WORKBENCH_ENABLED = varRef(s_loc, "nop.api-workbench.enabled",
            Boolean.class, null);

    @Description("代理端点静态允许的目标 host 集合。缺省仅本机。")
    IConfigReference<java.util.Set> CFG_PROXY_ALLOWED_HOSTS = varRef(s_loc, "nop.api-workbench.proxy.allowed-hosts",
            java.util.Set.class, null);

    @Description("运行时信任 host 集合的上限。")
    IConfigReference<Integer> CFG_PROXY_TRUSTED_HOST_LIMIT = varRef(s_loc, "nop.api-workbench.proxy.trusted-host-limit",
            Integer.class, 20);

    @Description("运行时『信任并添加 host』机制开关。false 时仅静态允许集生效。")
    IConfigReference<Boolean> CFG_PROXY_TRUST_EXTENSION = varRef(s_loc, "nop.api-workbench.proxy.trust-extension",
            Boolean.class, true);

    @Description("代理转发超时（毫秒）。")
    IConfigReference<Integer> CFG_PROXY_TIMEOUT_MS = varRef(s_loc, "nop.api-workbench.proxy.timeout-ms",
            Integer.class, 30000);

    @Description("代理响应体上限（字节）。")
    IConfigReference<Integer> CFG_PROXY_MAX_RESPONSE_BYTES = varRef(s_loc, "nop.api-workbench.proxy.max-response-bytes",
            Integer.class, 10 * 1024 * 1024);
}
