/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Result of the graphqlSchema endpoint (design §7.6): the effective SDL with parameter defaults removed.
 */
@DataBean
public class NopActuatorSchemaTextResult {
    private NopActuatorResultMeta meta;
    private boolean defaultsOmitted;
    private NopActuatorOperationCounts operationCounts;
    private int typeCount;
    private NopActuatorContent content;

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public boolean isDefaultsOmitted() {
        return defaultsOmitted;
    }

    public void setDefaultsOmitted(boolean defaultsOmitted) {
        this.defaultsOmitted = defaultsOmitted;
    }

    public NopActuatorOperationCounts getOperationCounts() {
        return operationCounts;
    }

    public void setOperationCounts(NopActuatorOperationCounts operationCounts) {
        this.operationCounts = operationCounts;
    }

    public int getTypeCount() {
        return typeCount;
    }

    public void setTypeCount(int typeCount) {
        this.typeCount = typeCount;
    }

    public NopActuatorContent getContent() {
        return content;
    }

    public void setContent(NopActuatorContent content) {
        this.content = content;
    }
}
