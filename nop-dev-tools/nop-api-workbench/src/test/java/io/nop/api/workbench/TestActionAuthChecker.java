/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;

/**
 * Permissive checker for container tests: the actuator guard only checks that a checker is installed, while
 * platform @Auth checks use the user context's roles.
 */
public class TestActionAuthChecker implements IActionAuthChecker {
    @Override
    public boolean isPermitted(String permission, ISecurityContext context) {
        return true;
    }
}
