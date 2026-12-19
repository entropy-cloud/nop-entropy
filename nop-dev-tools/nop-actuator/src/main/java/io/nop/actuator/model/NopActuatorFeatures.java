/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * The three sub-capability switches (design §4.5 / §7.1).
 */
@DataBean
public class NopActuatorFeatures {
    private boolean modelContentEnabled;
    private boolean beansXmlEnabled;
    private boolean deltaOverridesContentEnabled;

    public boolean isModelContentEnabled() {
        return modelContentEnabled;
    }

    public void setModelContentEnabled(boolean modelContentEnabled) {
        this.modelContentEnabled = modelContentEnabled;
    }

    public boolean isBeansXmlEnabled() {
        return beansXmlEnabled;
    }

    public void setBeansXmlEnabled(boolean beansXmlEnabled) {
        this.beansXmlEnabled = beansXmlEnabled;
    }

    public boolean isDeltaOverridesContentEnabled() {
        return deltaOverridesContentEnabled;
    }

    public void setDeltaOverridesContentEnabled(boolean deltaOverridesContentEnabled) {
        this.deltaOverridesContentEnabled = deltaOverridesContentEnabled;
    }
}
