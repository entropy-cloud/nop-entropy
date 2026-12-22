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
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D13: the {@code path=mode} contract of {@code nop.db.migration.location-modes}.
 */
class TestMigrationLocationModes {

    private static final List<String> LOCATIONS = List.of("/a", "/b", "/weird=dir");

    @Test
    void testEmptyEntries() {
        assertTrue(MigrationLocationModes.parse(null, LOCATIONS).isEmpty());
        assertTrue(MigrationLocationModes.parse(List.of(), LOCATIONS).isEmpty());
        assertTrue(MigrationLocationModes.parse(Arrays.asList("", "  ", null), LOCATIONS).isEmpty(),
                "blank entries are dropped");
    }

    @Test
    void testEntriesAreTrimmedAndSplitAtTheLastEquals() {
        Map<String, MigrationParseMode> modes = MigrationLocationModes.parse(
                List.of(" /a = legacy ", "/weird=dir=STRICT"), LOCATIONS);

        assertEquals(Map.of("/a", MigrationParseMode.LEGACY, "/weird=dir", MigrationParseMode.STRICT), modes);
    }

    @Test
    void testRepeatedLocationWithTheSameModeIsNormalized() {
        Map<String, MigrationParseMode> modes = MigrationLocationModes.parse(
                List.of("/a=legacy", "/a=LEGACY"), LOCATIONS);
        assertEquals(Map.of("/a", MigrationParseMode.LEGACY), modes);
    }

    @Test
    void testRepeatedLocationWithDifferentModesFails() {
        NopException e = assertThrows(NopException.class,
                () -> MigrationLocationModes.parse(List.of("/a=legacy", "/a=strict"), LOCATIONS));
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_LOCATION_MODES, e.getParam(ARG_CONFIG_KEY));
        assertEquals("/a=strict", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testUnknownLocationFails() {
        NopException e = assertThrows(NopException.class,
                () -> MigrationLocationModes.parse(List.of("/nope=legacy"), LOCATIONS));
        assertEquals(MigrationEntryConfig.CONFIG_LOCATION_MODES, e.getParam(ARG_CONFIG_KEY));
        assertEquals("/nope=legacy", e.getParam(ARG_CONFIG_VALUE));
        assertTrue(String.valueOf(e.getParams()).contains("/nope"), "the offending path is named");
    }

    @Test
    void testInvalidModeFails() {
        NopException e = assertThrows(NopException.class,
                () -> MigrationLocationModes.parse(List.of("/a=v2"), LOCATIONS));
        assertEquals(MigrationEntryConfig.CONFIG_LOCATION_MODES, e.getParam(ARG_CONFIG_KEY));
        assertEquals("/a=v2", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testMissingEqualsFails() {
        NopException e = assertThrows(NopException.class,
                () -> MigrationLocationModes.parse(List.of("/a"), LOCATIONS));
        assertEquals("/a", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testEmptyPathFails() {
        NopException e = assertThrows(NopException.class,
                () -> MigrationLocationModes.parse(List.of("=legacy"), LOCATIONS));
        assertEquals("=legacy", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testModeOfFallsBackToTheGlobalModeThenStrict() {
        Map<String, MigrationParseMode> modes = Map.of("/a", MigrationParseMode.LEGACY);

        assertEquals(MigrationParseMode.LEGACY, MigrationLocationModes.modeOf("/a", modes, MigrationParseMode.STRICT));
        assertEquals(MigrationParseMode.STRICT, MigrationLocationModes.modeOf("/b", modes, MigrationParseMode.STRICT));
        assertEquals(MigrationParseMode.LEGACY, MigrationLocationModes.modeOf("/b", modes, MigrationParseMode.LEGACY));
        assertEquals(MigrationParseMode.STRICT, MigrationLocationModes.modeOf("/b", modes, null));
        assertEquals(MigrationParseMode.LEGACY, MigrationLocationModes.modeOf("/a", null, MigrationParseMode.LEGACY));
    }
}
