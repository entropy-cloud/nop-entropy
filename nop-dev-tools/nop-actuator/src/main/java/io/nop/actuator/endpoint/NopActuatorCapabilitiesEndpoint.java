/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorCapabilitiesCollector;
import io.nop.actuator.model.NopActuatorCapabilitiesResult;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.context.IServiceContext;
import io.nop.core.module.ModuleManager;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.tenant.ResourceTenantManager;

import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * Self-describing endpoint (design §7.1): which endpoints are open, the configured limits and the runtime
 * capability flags. The endpoint resolves platform singletons and hands them to the collector.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorCapabilitiesEndpoint extends AbstractNopActuatorEndpoint {
    private final ActuatorCapabilitiesCollector collector = new ActuatorCapabilitiesCollector();

    public NopActuatorCapabilitiesEndpoint(ActuatorRuntime runtime) {
        super(runtime, "capabilities");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorCapabilitiesResult capabilities(IServiceContext context) {
        return execute(context, null, (budget, meta) -> {
            IVirtualFileSystem vfs = VirtualFileSystem.instance();
            IBeanContainer container = BeanContainer.isInitialized() ? BeanContainer.instance() : null;

            IUserContext user = context == null ? null : context.getUserContext();
            if (user == null)
                user = IUserContext.get();

            IActionAuthChecker checker = context == null ? null : context.getActionAuthChecker();
            if (checker == null && container != null)
                checker = container.tryGetBeanByType(IActionAuthChecker.class);

            return collector.collect(budget, meta, ModuleManager.instance(), container, vfs,
                    vfs.getDeltaLayerIds(), ResourceTenantManager.instance().isEnableTenantResource(),
                    user != null, checker != null, AppConfig.isDebugMode());
        });
    }
}
