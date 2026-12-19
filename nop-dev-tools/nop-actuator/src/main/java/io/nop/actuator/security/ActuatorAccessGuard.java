/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.security;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.context.IServiceContext;

import static io.nop.actuator.ActuatorConstants.ROLE_ADMIN;
import static io.nop.actuator.ActuatorConstants.ROLE_NOP_ADMIN;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_NO_AUTH;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_NO_AUTH_CHECKER;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_PERMISSION_DENIED;

/**
 * Fail-closed administrator guard (design §5.2). Independent of {@code nop.auth.enable-action-auth}: it always
 * requires an authenticated user, an installed {@link IActionAuthChecker} and an admin/nop-admin role.
 */
public class ActuatorAccessGuard {
    /**
     * Resolves the caller and rejects unless it is an administrator. Returns the resolved user context.
     */
    public IUserContext requireAdmin(IServiceContext context) {
        IUserContext user = context == null ? null : context.getUserContext();
        if (user == null)
            user = IUserContext.get();
        if (user == null)
            throw new NopException(ERR_ACTUATOR_NO_AUTH);

        IActionAuthChecker checker = context == null ? null : context.getActionAuthChecker();
        if (checker == null && BeanContainer.isInitialized())
            checker = BeanContainer.instance().tryGetBeanByType(IActionAuthChecker.class);
        if (checker == null)
            throw new NopException(ERR_ACTUATOR_NO_AUTH_CHECKER);

        if (!(user.isUserInRole(ROLE_ADMIN) || user.isUserInRole(ROLE_NOP_ADMIN)))
            throw new NopException(ERR_ACTUATOR_PERMISSION_DENIED);

        return user;
    }
}
