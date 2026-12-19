/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import java.util.Objects;

/**
 * Immutable description of one actuator endpoint: identity, delivery layer, sensitivity, switch key and a
 * single-line English description. Used by the registry and by anti-drift tests.
 */
public final class ActuatorEndpointDescriptor {
    private final String id;
    private final ActuatorEndpointLayer layer;
    private final ActuatorSensitivity sensitivity;
    private final String description;
    private final String configKey;

    public ActuatorEndpointDescriptor(String id, ActuatorEndpointLayer layer, ActuatorSensitivity sensitivity,
                                      String description, String configKey) {
        this.id = id;
        this.layer = layer;
        this.sensitivity = sensitivity;
        this.description = description;
        this.configKey = configKey;
    }

    public String getId() {
        return id;
    }

    public ActuatorEndpointLayer getLayer() {
        return layer;
    }

    public ActuatorSensitivity getSensitivity() {
        return sensitivity;
    }

    public String getDescription() {
        return description;
    }

    public String getConfigKey() {
        return configKey;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ActuatorEndpointDescriptor))
            return false;
        ActuatorEndpointDescriptor that = (ActuatorEndpointDescriptor) o;
        return Objects.equals(id, that.id) && layer == that.layer && sensitivity == that.sensitivity
                && Objects.equals(description, that.description) && Objects.equals(configKey, that.configKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, layer, sensitivity, description, configKey);
    }

    @Override
    public String toString() {
        return "ActuatorEndpointDescriptor{id='" + id + "', layer=" + layer + ", sensitivity=" + sensitivity
                + ", configKey='" + configKey + "'}";
    }
}
