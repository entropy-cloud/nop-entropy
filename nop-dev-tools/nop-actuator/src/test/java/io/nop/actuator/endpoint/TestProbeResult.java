/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Test-only probe result: metadata plus a bounded content field and a bounded list that share one budget.
 */
@DataBean
public class TestProbeResult {
    private NopActuatorResultMeta meta;
    private NopActuatorContent content;
    private List<String> items = new ArrayList<>();

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public NopActuatorContent getContent() {
        return content;
    }

    public void setContent(NopActuatorContent content) {
        this.content = content;
    }

    public List<String> getItems() {
        return items;
    }

    public void setItems(List<String> items) {
        this.items = items == null ? new ArrayList<>() : items;
    }
}
