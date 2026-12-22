/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEGACY_ELEMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D13: the engine scans each location with its own parse mode. The same legacy asset is
 * rejected in a strict location and accepted in a legacy one; unlisted locations use the
 * global mode.
 */
class TestMigrationPerLocationScan extends AbstractMigrationTestCase {

    private static final String STRICT_ONLY = "/nop/db-migration/location-modes/strict-only";
    private static final String LEGACY_ONLY = "/nop/db-migration/location-modes/legacy-only";
    private static final String STRICT_VALID = "/nop/db-migration/location-modes/strict-valid";

    private final MigrationEngine engine = new MigrationEngine();

    @Test
    void testSameLegacyAssetIsRejectedInAStrictLocation() {
        NopException e = assertThrows(NopException.class,
                () -> engine.resolveMigrations(context(List.of(STRICT_ONLY), MigrationParseMode.STRICT, Map.of())));
        assertEquals(ERR_DB_MIGRATION_LEGACY_ELEMENT.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testSameLegacyAssetPassesInALegacyLocation() {
        List<DbMigrationModel> migrations = engine.resolveMigrations(context(List.of(LEGACY_ONLY),
                MigrationParseMode.STRICT, Map.of(LEGACY_ONLY, MigrationParseMode.LEGACY)));

        assertEquals(1, migrations.size());
        assertFalse(migrations.get(0).getLegacyWarnings().isEmpty(),
                "the legacy compatibility warnings of the asset are recorded");
    }

    @Test
    void testUnlistedLocationUsesTheGlobalParseMode() {
        List<DbMigrationModel> migrations = engine.resolveMigrations(
                context(List.of(LEGACY_ONLY), MigrationParseMode.LEGACY, Map.of()));
        assertEquals(1, migrations.size());
    }

    @Test
    void testPerLocationModeOverridesTheGlobalMode() {
        assertThrows(NopException.class, () -> engine.resolveMigrations(context(List.of(LEGACY_ONLY),
                MigrationParseMode.LEGACY, Map.of(LEGACY_ONLY, MigrationParseMode.STRICT))),
                "an explicit strict location stays strict even when the global mode is legacy");
    }

    @Test
    void testMixedLocationsUseTheirOwnModeInOneCommand() {
        List<DbMigrationModel> migrations = engine.resolveMigrations(context(
                List.of(STRICT_VALID, LEGACY_ONLY), MigrationParseMode.STRICT,
                Map.of(LEGACY_ONLY, MigrationParseMode.LEGACY)));

        assertEquals(List.of("1.0.0", "1.0.1"), versions(migrations),
                "both locations are scanned in one command and merged/sorted");
        for (DbMigrationModel migration : migrations) {
            if ("1.0.0".equals(migration.getVersion())) {
                assertFalse(migration.getLegacyWarnings().isEmpty(),
                        "only the legacy location records legacy warnings");
            } else {
                assertTrue(migration.getLegacyWarnings().isEmpty(),
                        "the strict location never records legacy warnings");
            }
        }
    }

    @Test
    void testNoConfigurationMeansAllStrict() {
        NopException e = assertThrows(NopException.class, () -> engine.resolveMigrations(
                context(List.of(STRICT_VALID, LEGACY_ONLY), MigrationParseMode.STRICT, Map.of())));
        assertEquals(ERR_DB_MIGRATION_LEGACY_ELEMENT.getErrorCode(), e.getErrorCode());
    }

    private MigrationContext context(List<String> locations, MigrationParseMode parseMode,
                                     Map<String, MigrationParseMode> locationModes) {
        MigrationContext context = new MigrationContext();
        context.setMigrationPaths(locations);
        context.setParseMode(parseMode);
        context.setLocationModes(locationModes);
        return context;
    }

    private static List<String> versions(List<DbMigrationModel> migrations) {
        List<String> versions = new ArrayList<>();
        for (DbMigrationModel migration : migrations) {
            versions.add(migration.getVersion());
        }
        return versions;
    }
}
