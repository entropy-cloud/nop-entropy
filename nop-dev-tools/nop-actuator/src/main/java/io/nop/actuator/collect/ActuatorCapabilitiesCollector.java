/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.ActuatorConstants;
import io.nop.actuator.ActuatorEndpointDescriptor;
import io.nop.actuator.ActuatorEndpointRegistry;
import io.nop.actuator.endpoint.IActuatorEndpoint;
import io.nop.actuator.model.NopActuatorAuthInfo;
import io.nop.actuator.model.NopActuatorCapabilitiesResult;
import io.nop.actuator.model.NopActuatorEndpointInfo;
import io.nop.actuator.model.NopActuatorFeatures;
import io.nop.actuator.model.NopActuatorLimits;
import io.nop.actuator.model.NopActuatorModuleInfo;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.model.NopActuatorVfsInfo;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.module.ModuleManager;
import io.nop.core.module.ModuleModel;
import io.nop.core.resource.IVirtualFileSystem;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_BEANS_XML_ENABLED;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_DEFAULT_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_DELTA_OVERRIDES_CONTENT_ENABLED;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_DUMP_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_LINEAGE_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_LINEAGE_NODES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_MODEL_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_RESPONSE_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_SQL_TEXT_LENGTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_ENTRIES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MODEL_CONTENT_ENABLED;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND;

/**
 * Builds the self-description of design §7.1 from platform objects passed in by the endpoint. It owns no
 * global lookup so the "capability missing / not supported" branches are unit testable without replacing
 * global singletons.
 */
public class ActuatorCapabilitiesCollector {
    public NopActuatorCapabilitiesResult collect(OutputBudget budget, NopActuatorResultMeta meta,
                                                 ModuleManager moduleManager, IBeanContainer beanContainer,
                                                 IVirtualFileSystem vfs, List<String> deltaLayerIds,
                                                 boolean tenantLayerEnabled, boolean userContextPresent,
                                                 boolean actionAuthCheckerPresent, boolean debugMode) {
        NopActuatorCapabilitiesResult result = new NopActuatorCapabilitiesResult();
        result.setMeta(meta);
        result.setModule(moduleInfo(budget, moduleManager, vfs));
        result.setEndpoints(endpointInfos(budget, enabledEndpointIds(beanContainer)));
        result.setLimits(limits());
        result.setFeatures(features());
        result.setAuth(authInfo(budget, userContextPresent, actionAuthCheckerPresent));
        result.setVfs(vfsInfo(vfs, deltaLayerIds, tenantLayerEnabled));
        result.setDebugMode(debugMode);
        return result;
    }

    private NopActuatorModuleInfo moduleInfo(OutputBudget budget, ModuleManager moduleManager,
                                             IVirtualFileSystem vfs) {
        ModuleModel module = moduleManager == null ? null
                : moduleManager.getEnabledModuleMap(false).get(ActuatorConstants.MODULE_NAME);
        boolean classpathPresent = module != null
                || (vfs != null && vfs.getResource("/nop/actuator/_module", true) != null);

        NopActuatorModuleInfo info = new NopActuatorModuleInfo();
        info.setModuleId(text(budget, ActuatorConstants.MODULE_ID));
        info.setModuleName(text(budget, ActuatorConstants.MODULE_NAME));
        info.setVersion(module == null ? null : text(budget, module.getVersion()));
        info.setClasspathPresent(classpathPresent);
        return info;
    }

    private Set<String> enabledEndpointIds(IBeanContainer beanContainer) {
        Set<String> ids = new HashSet<>();
        if (beanContainer == null)
            return ids;
        for (IActuatorEndpoint endpoint : beanContainer.getBeansOfType(IActuatorEndpoint.class).values()) {
            if (endpoint.getEndpointId() != null)
                ids.add(endpoint.getEndpointId());
        }
        return ids;
    }

    private List<NopActuatorEndpointInfo> endpointInfos(OutputBudget budget, Set<String> enabledIds) {
        List<NopActuatorEndpointInfo> infos = new java.util.ArrayList<>();
        for (ActuatorEndpointDescriptor descriptor : ActuatorEndpointRegistry.all()) {
            String id = budget.consumeText(descriptor.getId());
            if (id.isEmpty() && budget.isTruncated())
                break;

            NopActuatorEndpointInfo info = new NopActuatorEndpointInfo();
            info.setId(id);
            info.setLayer(text(budget, descriptor.getLayer().getValue()));
            info.setConfigKey(text(budget, descriptor.getConfigKey()));
            info.setEnabled(enabledIds.contains(descriptor.getId()));
            info.setReadOnly(true);
            info.setAdminOnly(true);
            info.setSensitivity(text(budget, descriptor.getSensitivity().getValue()));
            info.setDescription(text(budget, descriptor.getDescription()));
            infos.add(info);
        }
        return infos;
    }

    private NopActuatorLimits limits() {
        NopActuatorLimits limits = new NopActuatorLimits();
        limits.setMaxResponseBytes(CFG_ACTUATOR_MAX_RESPONSE_BYTES.get());
        limits.setDefaultPageSize(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get());
        limits.setMaxPageSize(CFG_ACTUATOR_MAX_PAGE_SIZE.get());
        limits.setMaxModelBytes(CFG_ACTUATOR_MAX_MODEL_BYTES.get());
        limits.setMaxDumpBytes(CFG_ACTUATOR_MAX_DUMP_BYTES.get());
        limits.setMaxVfsDepth(CFG_ACTUATOR_MAX_VFS_DEPTH.get());
        limits.setMaxVfsEntries(CFG_ACTUATOR_MAX_VFS_ENTRIES.get());
        limits.setMaxLineageDepth(CFG_ACTUATOR_MAX_LINEAGE_DEPTH.get());
        limits.setMaxLineageNodes(CFG_ACTUATOR_MAX_LINEAGE_NODES.get());
        limits.setMaxConfigValueLength(CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH.get());
        limits.setMaxSqlTextLength(CFG_ACTUATOR_MAX_SQL_TEXT_LENGTH.get());
        limits.setRateLimitPermitsPerSecond(CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.get());
        limits.setRateLimitMaxKeys(CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.get());
        return limits;
    }

    private NopActuatorFeatures features() {
        NopActuatorFeatures features = new NopActuatorFeatures();
        features.setModelContentEnabled(CFG_ACTUATOR_MODEL_CONTENT_ENABLED.get());
        features.setBeansXmlEnabled(CFG_ACTUATOR_BEANS_XML_ENABLED.get());
        features.setDeltaOverridesContentEnabled(CFG_ACTUATOR_DELTA_OVERRIDES_CONTENT_ENABLED.get());
        return features;
    }

    private NopActuatorAuthInfo authInfo(OutputBudget budget, boolean userContextPresent,
                                         boolean actionAuthCheckerPresent) {
        NopActuatorAuthInfo auth = new NopActuatorAuthInfo();
        auth.setUserContextPresent(userContextPresent);
        auth.setActionAuthCheckerPresent(actionAuthCheckerPresent);

        List<String> roles = new java.util.ArrayList<>();
        for (String role : ActuatorConstants.ADMIN_ROLES) {
            roles.add(text(budget, role));
        }
        auth.setAdminRoles(roles);
        return auth;
    }

    private NopActuatorVfsInfo vfsInfo(IVirtualFileSystem vfs, List<String> deltaLayerIds,
                                      boolean tenantLayerEnabled) {
        NopActuatorVfsInfo info = new NopActuatorVfsInfo();
        info.setDeltaLayerIdsSupported(deltaLayerIds != null);
        info.setDeltaLayerCount(deltaLayerIds == null ? null : deltaLayerIds.size());
        info.setInMemoryLayerPresent(vfs != null && vfs.getInMemoryLayer() != null);
        info.setTenantLayerEnabled(tenantLayerEnabled);
        return info;
    }

    private String text(OutputBudget budget, String text) {
        if (text == null)
            return null;
        return budget == null ? text : budget.consumeText(text);
    }
}
