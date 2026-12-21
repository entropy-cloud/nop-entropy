/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import java.util.Locale;
import java.util.Set;

/**
 * Computes the effective default of {@code nop.api-workbench.enabled}: enabled
 * for dev/test profiles, disabled otherwise (design decision D-02, aligned with
 * the dev-on / prod-off convention of Java dev workbenches).
 */
public final class ApiWorkbenchDefaults {
    /**
     * Profiles for which the workbench is enabled out of the box.
     * {@code nop.profile} is a single value; {@code nop.profile.parent} chains are
     * not considered here.
     */
    public static final Set<String> ENABLED_PROFILES = Set.of("dev", "test");

    private ApiWorkbenchDefaults() {
    }

    public static boolean computeDefault(String profile) {
        if (profile == null)
            return false;
        return ENABLED_PROFILES.contains(profile.trim().toLowerCase(Locale.ROOT));
    }
}
