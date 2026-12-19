/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Self description of the actuator surface (design §7.1).
 */
@DataBean
public class NopActuatorCapabilitiesResult {
    private NopActuatorResultMeta meta;
    private NopActuatorModuleInfo module;
    private List<NopActuatorEndpointInfo> endpoints = new ArrayList<>();
    private NopActuatorLimits limits;
    private NopActuatorFeatures features;
    private NopActuatorAuthInfo auth;
    private NopActuatorVfsInfo vfs;
    private boolean debugMode;

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public NopActuatorModuleInfo getModule() {
        return module;
    }

    public void setModule(NopActuatorModuleInfo module) {
        this.module = module;
    }

    public List<NopActuatorEndpointInfo> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(List<NopActuatorEndpointInfo> endpoints) {
        this.endpoints = endpoints == null ? new ArrayList<>() : endpoints;
    }

    public NopActuatorLimits getLimits() {
        return limits;
    }

    public void setLimits(NopActuatorLimits limits) {
        this.limits = limits;
    }

    public NopActuatorFeatures getFeatures() {
        return features;
    }

    public void setFeatures(NopActuatorFeatures features) {
        this.features = features;
    }

    public NopActuatorAuthInfo getAuth() {
        return auth;
    }

    public void setAuth(NopActuatorAuthInfo auth) {
        this.auth = auth;
    }

    public NopActuatorVfsInfo getVfs() {
        return vfs;
    }

    public void setVfs(NopActuatorVfsInfo vfs) {
        this.vfs = vfs;
    }

    public boolean isDebugMode() {
        return debugMode;
    }

    public void setDebugMode(boolean debugMode) {
        this.debugMode = debugMode;
    }
}
