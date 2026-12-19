/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * VFS capability flags (design §7.1). {@code deltaLayerIdsSupported=false} means the implementation
 * returns null and the count is unknown, not zero.
 */
@DataBean
public class NopActuatorVfsInfo {
    private boolean deltaLayerIdsSupported;
    private Integer deltaLayerCount;
    private boolean inMemoryLayerPresent;
    private boolean tenantLayerEnabled;

    public boolean isDeltaLayerIdsSupported() {
        return deltaLayerIdsSupported;
    }

    public void setDeltaLayerIdsSupported(boolean deltaLayerIdsSupported) {
        this.deltaLayerIdsSupported = deltaLayerIdsSupported;
    }

    public Integer getDeltaLayerCount() {
        return deltaLayerCount;
    }

    public void setDeltaLayerCount(Integer deltaLayerCount) {
        this.deltaLayerCount = deltaLayerCount;
    }

    public boolean isInMemoryLayerPresent() {
        return inMemoryLayerPresent;
    }

    public void setInMemoryLayerPresent(boolean inMemoryLayerPresent) {
        this.inMemoryLayerPresent = inMemoryLayerPresent;
    }

    public boolean isTenantLayerEnabled() {
        return tenantLayerEnabled;
    }

    public void setTenantLayerEnabled(boolean tenantLayerEnabled) {
        this.tenantLayerEnabled = tenantLayerEnabled;
    }
}
