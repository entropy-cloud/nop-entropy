/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

/**
 * Delivery layer of an endpoint (design §6.3). It only expresses exposure risk and implementation
 * dependency order, not a version promise.
 */
public enum ActuatorEndpointLayer {
    P0("P0"),
    P1("P1"),
    P2("P2");

    private final String value;

    ActuatorEndpointLayer(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
