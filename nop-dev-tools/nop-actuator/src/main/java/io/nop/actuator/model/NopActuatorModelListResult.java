/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Result of the models endpoint (design §7.2): exactly one of registry/inventory applies, the other is
 * null.
 */
@DataBean
public class NopActuatorModelListResult {
    private NopActuatorResultMeta meta;
    private String mode;
    private NopActuatorModelRegistry registry;
    private NopActuatorModelInventory inventory;

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public NopActuatorModelRegistry getRegistry() {
        return registry;
    }

    public void setRegistry(NopActuatorModelRegistry registry) {
        this.registry = registry;
    }

    public NopActuatorModelInventory getInventory() {
        return inventory;
    }

    public void setInventory(NopActuatorModelInventory inventory) {
        this.inventory = inventory;
    }
}
