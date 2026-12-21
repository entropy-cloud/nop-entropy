/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestApiWorkbenchDefaults {
    @Test
    void devAndTestProfilesEnabled() {
        assertTrue(ApiWorkbenchDefaults.computeDefault("dev"));
        assertTrue(ApiWorkbenchDefaults.computeDefault("test"));
        assertTrue(ApiWorkbenchDefaults.computeDefault(" DEV "));
    }

    @Test
    void productionAndUnknownProfilesDisabled() {
        assertFalse(ApiWorkbenchDefaults.computeDefault("prod"));
        assertFalse(ApiWorkbenchDefaults.computeDefault("production"));
        assertFalse(ApiWorkbenchDefaults.computeDefault(null));
        assertFalse(ApiWorkbenchDefaults.computeDefault(""));
    }
}
