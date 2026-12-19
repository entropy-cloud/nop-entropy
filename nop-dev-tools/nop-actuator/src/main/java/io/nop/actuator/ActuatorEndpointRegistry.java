/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.exceptions.NopException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.actuator.ActuatorEndpointLayer.P0;
import static io.nop.actuator.ActuatorEndpointLayer.P1;
import static io.nop.actuator.ActuatorEndpointLayer.P2;
import static io.nop.actuator.ActuatorSensitivity.HIGH;
import static io.nop.actuator.ActuatorSensitivity.LOW;
import static io.nop.actuator.ActuatorSensitivity.MEDIUM;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * The single endpoint inventory (design §6.3): 17 endpoints, P0 8 / P1 6 / P2 3. Ids are lowerCamelCase and
 * the endpoint switch key is always {@code nop.actuator.endpoint.<kebab-id>.enabled}.
 */
public final class ActuatorEndpointRegistry {
    private static final List<ActuatorEndpointDescriptor> ALL;

    private static final Map<String, ActuatorEndpointDescriptor> BY_ID;

    private static final Set<String> IDS;

    static {
        List<ActuatorEndpointDescriptor> list = new ArrayList<>();
        list.add(descriptor("capabilities", P0, LOW,
                "Describes enabled actuator endpoints, configured limits and runtime capability flags."));
        list.add(descriptor("models", P0, MEDIUM,
                "Lists registered model resources with their path, type and layer metadata."));
        list.add(descriptor("model", P0, MEDIUM,
                "Returns one model resource by path with redacted, size-limited content."));
        list.add(descriptor("beans", P0, HIGH,
                "Lists IoC bean definitions as summaries or redacted bean XML."));
        list.add(descriptor("config", P0, HIGH,
                "Lists configuration references with redacted values and defaults."));
        list.add(descriptor("graphqlSchema", P0, MEDIUM,
                "Returns the effective GraphQL schema source."));
        list.add(descriptor("graphqlOperations", P0, MEDIUM,
                "Lists GraphQL business objects, operations and authorization metadata."));
        list.add(descriptor("vfs", P0, MEDIUM,
                "Lists virtual file system entries under a path with layer classification."));
        list.add(descriptor("modules", P1, LOW,
                "Lists enabled Nop modules and their metadata."));
        list.add(descriptor("routes", P1, MEDIUM,
                "Lists HTTP routes, filter order and auth path classification."));
        list.add(descriptor("stats", P1, HIGH,
                "Returns JDBC, RPC server and RPC client statistics."));
        list.add(descriptor("dumpManifest", P1, LOW,
                "Lists files under the debug dump namespace with size and time."));
        list.add(descriptor("dump", P1, HIGH,
                "Returns a dump file's redacted, size-limited text content."));
        list.add(descriptor("classpath", P1, MEDIUM,
                "Lists classpath resources and java.class.path entries."));
        list.add(descriptor("deltaOverrides", P2, MEDIUM,
                "Lists delta layer overrides for a path with per-layer redacted content."));
        list.add(descriptor("modelLineage", P2, MEDIUM,
                "Returns the dependency lineage of a model resource."));
        list.add(descriptor("gaps", P2, LOW,
                "Lists known capability gaps detected in this deployment."));

        list.sort(Comparator.comparing(ActuatorEndpointDescriptor::getId));
        ALL = Collections.unmodifiableList(list);

        Map<String, ActuatorEndpointDescriptor> byId = new HashMap<>();
        for (ActuatorEndpointDescriptor descriptor : list) {
            byId.put(descriptor.getId(), descriptor);
        }
        BY_ID = Collections.unmodifiableMap(byId);
        IDS = Collections.unmodifiableSet(new HashSet<>(byId.keySet()));
    }

    private ActuatorEndpointRegistry() {
    }

    /**
     * All endpoints sorted by id.
     */
    public static List<ActuatorEndpointDescriptor> all() {
        return ALL;
    }

    public static ActuatorEndpointDescriptor get(String endpointId) {
        return endpointId == null ? null : BY_ID.get(endpointId);
    }

    public static boolean contains(String endpointId) {
        return endpointId != null && BY_ID.containsKey(endpointId);
    }

    public static Set<String> ids() {
        return IDS;
    }

    public static String configKey(String endpointId) {
        return ActuatorConstants.endpointConfigKey(endpointId);
    }

    /**
     * Validates a descriptor list as a registry: ids must be unique and known, every known id must appear once,
     * and each config key must equal the canonical derivation. Rejects with
     * {@code nop.err.actuator.invalid-argument} instead of silently accepting a partial inventory.
     */
    public static void validate(List<ActuatorEndpointDescriptor> descriptors) {
        if (descriptors == null)
            throw invalid("endpoint descriptors must not be null");

        Map<String, ActuatorEndpointDescriptor> byId = new HashMap<>();
        for (ActuatorEndpointDescriptor descriptor : descriptors) {
            if (descriptor == null || descriptor.getId() == null)
                throw invalid("endpoint descriptor and id must not be null");
            if (byId.put(descriptor.getId(), descriptor) != null)
                throw invalid("duplicate endpoint id: " + descriptor.getId());
        }

        for (String id : byId.keySet()) {
            if (!BY_ID.containsKey(id))
                throw invalid("unknown endpoint id: " + id);
        }

        for (String id : BY_ID.keySet()) {
            if (!byId.containsKey(id))
                throw invalid("missing endpoint id: " + id);
        }

        for (ActuatorEndpointDescriptor descriptor : descriptors) {
            String expected = ActuatorConstants.endpointConfigKey(descriptor.getId());
            if (!expected.equals(descriptor.getConfigKey()))
                throw invalid("config key mismatch for endpoint " + descriptor.getId() + ": expected "
                        + expected + " but was " + descriptor.getConfigKey());
        }
    }

    private static ActuatorEndpointDescriptor descriptor(String id, ActuatorEndpointLayer layer,
                                                         ActuatorSensitivity sensitivity, String description) {
        return new ActuatorEndpointDescriptor(id, layer, sensitivity, description,
                ActuatorConstants.endpointConfigKey(id));
    }

    private static NopException invalid(String detail) {
        return new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, detail);
    }
}
