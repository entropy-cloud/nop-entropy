/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of the graphqlOperations endpoint (design §7.7).
 */
@DataBean
public class NopActuatorOperationListResult {
    private NopActuatorResultMeta meta;
    private int total;
    private List<NopActuatorOperationInfo> operations = new ArrayList<>();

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

    public List<NopActuatorOperationInfo> getOperations() {
        return operations;
    }

    public void setOperations(List<NopActuatorOperationInfo> operations) {
        this.operations = operations == null ? new ArrayList<>() : operations;
    }
}
