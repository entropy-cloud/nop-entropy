/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.MigrationParseMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;

/**
 * Parsing and resolution of {@code nop.db.migration.location-modes} (D13): one
 * {@code path=mode} entry per location, {@code mode} being {@code strict} or
 * {@code legacy}, case-insensitive.
 *
 * <p>Rules:</p>
 * <ul>
 *   <li>an entry is split at the <em>last</em> {@code =}, so a path may contain {@code =};</li>
 *   <li>blank entries are dropped; the path and the mode are trimmed;</li>
 *   <li>the path must be one of the configured locations;</li>
 *   <li>an unknown mode, an empty path or a missing {@code =} is a typed failure carrying
 *       the key and the entry;</li>
 *   <li>a repeated path with the same mode is normalized; with a different mode it is a
 *       typed failure (the two entries contradict each other).</li>
 * </ul>
 *
 * <p>A location that is not listed uses the global {@code nop.db.migration.parse-mode}
 * (default {@code strict}).</p>
 */
public final class MigrationLocationModes {

    private MigrationLocationModes() {
    }

    /**
     * Parses the explicit entries. The returned map only contains explicitly configured
     * locations; {@link #modeOf} applies the global default to the others.
     */
    public static Map<String, MigrationParseMode> parse(List<String> entries, List<String> locations) {
        if (entries == null || entries.isEmpty()) {
            return Collections.emptyMap();
        }
        List<String> known = locations == null ? Collections.emptyList() : locations;
        Map<String, MigrationParseMode> modes = new LinkedHashMap<>();
        for (String raw : entries) {
            if (raw == null) {
                continue;
            }
            String entry = raw.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int pos = entry.lastIndexOf('=');
            if (pos < 0) {
                throw invalid(entry, "expected path=mode");
            }
            String path = entry.substring(0, pos).trim();
            String modeText = entry.substring(pos + 1).trim();
            if (path.isEmpty()) {
                throw invalid(entry, "the location path is empty");
            }
            MigrationParseMode mode = parseMode(entry, modeText);
            if (!known.contains(path)) {
                throw invalid(entry, "the location [" + path + "] is not listed in "
                        + MigrationEntryConfig.CONFIG_LOCATIONS + "; known locations: " + known);
            }
            MigrationParseMode previous = modes.get(path);
            if (previous != null && previous != mode) {
                throw invalid(entry, "the location [" + path + "] already has mode [" + previous
                        + "]; repeated entries must agree");
            }
            modes.put(path, mode);
        }
        return Collections.unmodifiableMap(modes);
    }

    /**
     * The mode of one location: its explicit entry, otherwise the global parse mode,
     * otherwise {@link MigrationParseMode#STRICT}.
     */
    public static MigrationParseMode modeOf(String location, Map<String, MigrationParseMode> modes,
                                            MigrationParseMode defaultMode) {
        MigrationParseMode mode = modes == null ? null : modes.get(location);
        if (mode != null) {
            return mode;
        }
        return defaultMode == null ? MigrationParseMode.STRICT : defaultMode;
    }

    private static MigrationParseMode parseMode(String entry, String modeText) {
        String normalized = modeText.toUpperCase(Locale.ROOT);
        for (MigrationParseMode mode : MigrationParseMode.values()) {
            if (mode.name().equals(normalized)) {
                return mode;
            }
        }
        List<String> allowed = new ArrayList<>();
        for (MigrationParseMode mode : MigrationParseMode.values()) {
            allowed.add(mode.name().toLowerCase(Locale.ROOT));
        }
        throw invalid(entry, "unknown mode [" + modeText + "]; expected one of " + allowed);
    }

    private static NopException invalid(String entry, String detail) {
        return new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, MigrationEntryConfig.CONFIG_LOCATION_MODES)
                .param(ARG_CONFIG_VALUE, entry)
                .param(ARG_DETAIL, detail);
    }
}
