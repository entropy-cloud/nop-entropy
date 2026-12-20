/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * Module-level actuator configuration (design §4.5). Endpoint switches are not repeated here:
 * they are derived from the endpoint registry via {@link ActuatorConstants#endpointConfigKey}.
 */
@Locale("zh-CN")
public interface ActuatorConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(ActuatorConfigs.class);

    @Description("Master switch. When false the runtime bean and every endpoint bean are absent.")
    IConfigReference<Boolean> CFG_ACTUATOR_ENABLED = varRef(s_loc, "nop.actuator.enabled",
            Boolean.class, false);

    @Description("Hard upper bound of a single actuator response in UTF-8 bytes.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_RESPONSE_BYTES = varRef(s_loc,
            "nop.actuator.max-response-bytes", Integer.class, 1048576);

    @Description("Default page size of list endpoints.")
    IConfigReference<Integer> CFG_ACTUATOR_DEFAULT_PAGE_SIZE = varRef(s_loc,
            "nop.actuator.default-page-size", Integer.class, 50);

    @Description("Maximum page size of list endpoints.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_PAGE_SIZE = varRef(s_loc,
            "nop.actuator.max-page-size", Integer.class, 200);

    @Description("Content limit of the model endpoint in bytes.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_MODEL_BYTES = varRef(s_loc,
            "nop.actuator.max-model-bytes", Integer.class, 1048576);

    @Description("Content limit of the dump endpoint in bytes.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_DUMP_BYTES = varRef(s_loc,
            "nop.actuator.max-dump-bytes", Integer.class, 524288);

    @Description("Maximum vfs tree depth.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_VFS_DEPTH = varRef(s_loc,
            "nop.actuator.max-vfs-depth", Integer.class, 3);

    @Description("Maximum number of vfs entries collected per request.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_VFS_ENTRIES = varRef(s_loc,
            "nop.actuator.max-vfs-entries", Integer.class, 1000);

    @Description("Maximum modelLineage depth.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_LINEAGE_DEPTH = varRef(s_loc,
            "nop.actuator.max-lineage-depth", Integer.class, 10);

    @Description("Maximum number of modelLineage nodes.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_LINEAGE_NODES = varRef(s_loc,
            "nop.actuator.max-lineage-nodes", Integer.class, 200);

    @Description("Maximum characters of a single config value.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH = varRef(s_loc,
            "nop.actuator.max-config-value-length", Integer.class, 4096);

    @Description("Maximum characters of a single SQL text.")
    IConfigReference<Integer> CFG_ACTUATOR_MAX_SQL_TEXT_LENGTH = varRef(s_loc,
            "nop.actuator.max-sql-text-length", Integer.class, 2048);

    @Description("Per-user per-endpoint permits per second.")
    IConfigReference<Integer> CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND = varRef(s_loc,
            "nop.actuator.rate-limit.permits-per-second", Integer.class, 5);

    @Description("Upper bound of rate limiter cache entries.")
    IConfigReference<Integer> CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS = varRef(s_loc,
            "nop.actuator.rate-limit.max-keys", Integer.class, 1000);

    @Description("Comma separated extra name segments appended to the redaction token set. Additive only.")
    IConfigReference<String> CFG_ACTUATOR_REDACT_EXTRA_NAME_TOKENS = varRef(s_loc,
            "nop.actuator.redact.extra-name-tokens", String.class, "");

    @Description("Allow the model endpoint to return model content.")
    IConfigReference<Boolean> CFG_ACTUATOR_MODEL_CONTENT_ENABLED = varRef(s_loc,
            "nop.actuator.endpoint.model.content-enabled", Boolean.class, false);

    @Description("Allow the beans endpoint to return merged bean XML.")
    IConfigReference<Boolean> CFG_ACTUATOR_BEANS_XML_ENABLED = varRef(s_loc,
            "nop.actuator.endpoint.beans.xml-enabled", Boolean.class, false);

    @Description("Allow the deltaOverrides endpoint to return per-layer raw content.")
    IConfigReference<Boolean> CFG_ACTUATOR_DELTA_OVERRIDES_CONTENT_ENABLED = varRef(s_loc,
            "nop.actuator.endpoint.delta-overrides.content-enabled", Boolean.class, false);

    @Description("Expose physical filesystem/jar paths in vfs/models/beans responses. Default off: "
            + "resolvedPath/location are returned as <classpath>/<jar> placeholders.")
    IConfigReference<Boolean> CFG_ACTUATOR_EXPOSE_RESOLVED_PATH = varRef(s_loc,
            "nop.actuator.expose-resolved-path", Boolean.class, false);
}
