/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of the beans endpoint (design §7.4): {@code beans} applies to the summary view and {@code xml} to
 * the xml view; the non-applicable one is null.
 */
@DataBean
public class NopActuatorBeanListResult {
    private NopActuatorResultMeta meta;
    private String view;
    private int total;
    private List<NopActuatorBeanSummary> beans = new ArrayList<>();
    private NopActuatorContent xml;

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public String getView() {
        return view;
    }

    public void setView(String view) {
        this.view = view;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public List<NopActuatorBeanSummary> getBeans() {
        return beans;
    }

    public void setBeans(List<NopActuatorBeanSummary> beans) {
        // null is meaningful: the xml view has no bean summary list.
        this.beans = beans;
    }

    public NopActuatorContent getXml() {
        return xml;
    }

    public void setXml(NopActuatorContent xml) {
        this.xml = xml;
    }
}
