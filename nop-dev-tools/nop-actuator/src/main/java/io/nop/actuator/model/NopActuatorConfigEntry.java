/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * One configuration variable (design §7.5). Masked entries carry null value/defaultValue and a reason;
 * {@code valueOmitted} is also set when values were not requested at all.
 */
@DataBean
public class NopActuatorConfigEntry {
    private String name;
    private String type;
    private String location;
    private boolean dynamic;
    private boolean staticValue;
    private String value;
    private String defaultValue;
    private boolean valueOmitted;
    private boolean masked;
    private String maskReason;
    private boolean valueTruncated;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public boolean isDynamic() {
        return dynamic;
    }

    public void setDynamic(boolean dynamic) {
        this.dynamic = dynamic;
    }

    public boolean isStaticValue() {
        return staticValue;
    }

    public void setStaticValue(boolean staticValue) {
        this.staticValue = staticValue;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public boolean isValueOmitted() {
        return valueOmitted;
    }

    public void setValueOmitted(boolean valueOmitted) {
        this.valueOmitted = valueOmitted;
    }

    public boolean isMasked() {
        return masked;
    }

    public void setMasked(boolean masked) {
        this.masked = masked;
    }

    public String getMaskReason() {
        return maskReason;
    }

    public void setMaskReason(String maskReason) {
        this.maskReason = maskReason;
    }

    public boolean isValueTruncated() {
        return valueTruncated;
    }

    public void setValueTruncated(boolean valueTruncated) {
        this.valueTruncated = valueTruncated;
    }
}
