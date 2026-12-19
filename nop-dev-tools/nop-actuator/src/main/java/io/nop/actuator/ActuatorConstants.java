/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Module identity constants and the single derivation point for endpoint config keys.
 */
public interface ActuatorConstants {
    String MODULE_ID = "nop/actuator";

    String MODULE_NAME = "nop-actuator";

    String BIZ_MODEL_NAME = "NopActuator";

    String ROLE_ADMIN = "admin";

    String ROLE_NOP_ADMIN = "nop-admin";

    List<String> ADMIN_ROLES = Collections.unmodifiableList(Arrays.asList(ROLE_ADMIN, ROLE_NOP_ADMIN));

    String CONFIG_PREFIX = "nop.actuator.";

    String ENDPOINT_CONFIG_PREFIX = CONFIG_PREFIX + "endpoint.";

    String ENABLED_SUFFIX = ".enabled";

    /**
     * Layer kinds reported by {@code ActuatorPathHelper.classify} and by the layer ref model type.
     */
    String LAYER_KIND_BASE = "base";
    String LAYER_KIND_DELTA = "delta";
    String LAYER_KIND_TENANT = "tenant";
    String LAYER_KIND_IN_MEMORY = "in-memory";
    String LAYER_KIND_UNKNOWN = "unknown";

    /**
     * English short warning codes carried in {@code NopActuatorResultMeta.warnings}.
     */
    String WARN_LIMIT_CLAMPED = "limit-clamped";
    String WARN_ARGS_TRUNCATED = "args-truncated";
    String WARN_MALFORMED_OPERATION_NAME = "malformed-operation-name";
    String WARN_DELTA_LAYER_INFO_UNSUPPORTED = "delta-layer-info-unsupported";
    String WARN_CLASSPATH_PROPERTY_EMPTY = "classpath-property-empty";

    /**
     * Converts a lowerCamelCase endpoint id to kebab-case: {@code graphqlSchema -> graphql-schema}.
     */
    static String toKebabCase(String name) {
        if (name == null || name.isEmpty())
            return name;

        StringBuilder sb = new StringBuilder(name.length() + 4);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) {
                    char prev = name.charAt(i - 1);
                    boolean boundary = Character.isLowerCase(prev) || Character.isDigit(prev)
                            || (Character.isUpperCase(prev) && i + 1 < name.length()
                            && Character.isLowerCase(name.charAt(i + 1)));
                    if (boundary)
                        sb.append('-');
                }
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * The one and only derivation of an endpoint switch key.
     */
    static String endpointConfigKey(String endpointId) {
        return ENDPOINT_CONFIG_PREFIX + toKebabCase(endpointId) + ENABLED_SUFFIX;
    }

    static boolean isAdminRole(String role) {
        return ROLE_ADMIN.equals(role) || ROLE_NOP_ADMIN.equals(role);
    }
}
