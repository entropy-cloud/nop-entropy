/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.initialize;

import io.nop.api.core.config.AppConfig;
import io.nop.api.workbench.ApiWorkbenchConfigs;
import io.nop.api.workbench.ApiWorkbenchDefaults;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.ICoreInitializer;

/**
 * Writes the profile-dependent default of {@code nop.api-workbench.enabled} into
 * the config provider when the property is not explicitly configured. Runs before
 * the IoC container evaluates {@code if-property} bean conditions, so the gating
 * beans see the computed default.
 */
public class ApiWorkbenchInitializer implements ICoreInitializer {
    static final String ENABLED_CONFIG_NAME = "nop.api-workbench.enabled";

    @Override
    public int order() {
        // Run right before IoC initialization so the computed default is visible
        // to if-property bean conditions.
        return CoreConstants.INITIALIZER_PRIORITY_IOC;
    }

    @Override
    public void initialize() {
        // null means the property is absent from every config source; explicit
        // configuration always wins.
        Object configured = AppConfig.getConfigProvider().getConfigValue(ENABLED_CONFIG_NAME, null);
        if (configured != null)
            return;

        String profile = AppConfig.activeProfile();
        AppConfig.getConfigProvider().updateConfigValue(ApiWorkbenchConfigs.CFG_API_WORKBENCH_ENABLED,
                ApiWorkbenchDefaults.computeDefault(profile));
    }
}
