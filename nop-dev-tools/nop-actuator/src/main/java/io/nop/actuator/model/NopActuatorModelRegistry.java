/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Model type registry view of the models endpoint (design §7.2).
 */
@DataBean
public class NopActuatorModelRegistry {
    private int total;
    private List<NopActuatorModelTypeInfo> modelTypes = new ArrayList<>();

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public List<NopActuatorModelTypeInfo> getModelTypes() {
        return modelTypes;
    }

    public void setModelTypes(List<NopActuatorModelTypeInfo> modelTypes) {
        this.modelTypes = modelTypes == null ? new ArrayList<>() : modelTypes;
    }
}
