/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

/**
 * Common type of every endpoint bean. The registry validates endpoint bean definitions against it.
 */
public interface IActuatorEndpoint {
    String getEndpointId();
}
