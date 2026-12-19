/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

/**
 * Highest sensitivity level an endpoint can return with default arguments (design §6.3).
 */
public enum ActuatorSensitivity {
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    private final String value;

    ActuatorSensitivity(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
