/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of the config endpoint (design §7.5).
 */
@DataBean
public class NopActuatorConfigListResult {
    private NopActuatorResultMeta meta;
    private int total;
    private List<NopActuatorConfigEntry> entries = new ArrayList<>();

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public List<NopActuatorConfigEntry> getEntries() {
        return entries;
    }

    public void setEntries(List<NopActuatorConfigEntry> entries) {
        this.entries = entries == null ? new ArrayList<>() : entries;
    }
}
