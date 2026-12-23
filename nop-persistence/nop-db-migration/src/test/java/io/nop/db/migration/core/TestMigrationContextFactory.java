/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.ApiConfigs;
import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCATION;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The context factory: querySpace normalization, dialect from the JDBC seam, locations
 * precheck (D9), option mapping and the zero-database-access guarantee of the parsing
 * phase.
 */
class TestMigrationContextFactory extends AbstractMigrationTestCase {

    private static final String STRICT_ONLY = "/nop/db-migration/location-modes/strict-only";
    private static final String LEGACY_ONLY = "/nop/db-migration/location-modes/legacy-only";
    private static final String STRICT_VALID = "/nop/db-migration/location-modes/strict-valid";

    private MigrationEntryConfig config;
    private MigrationContextFactory factory;

    @BeforeEach
    void setUpFactory() {
        config = new MigrationEntryConfig();
        factory = new MigrationContextFactory(config);
    }

    @Test
    void testDefaultsOfTheContext() {
        MigrationContext context = factory.create("default", jdbcTemplate);

        assertEquals("default", context.getQuerySpace());
        assertEquals("h2", context.getDialect().getName());
        assertSame(jdbcTemplate, context.getJdbcTemplate());
        assertEquals(ApiConfigs.CFG_APPLICATION_NAME.get(), context.getInstalledBy());
        assertTrue(context.isFailFast());
        assertEquals(MigrationParseMode.STRICT, context.getParseMode());
        assertEquals(SqlEscapeHatchPolicy.FORBID, context.getSqlEscapeHatchPolicy());
        assertFalse(context.isAllowDestructiveRollback());
        assertTrue(context.getMigrationPaths().isEmpty());
        assertTrue(context.getLocationModes().isEmpty());
        assertNull(context.getLockProvider(), "the lock provider is applied through the global config (D14)");
        assertNull(context.getLockWaitTimeoutMillis());
        assertNull(context.getLockLeaseTimeMillis());
        assertNull(context.getBaselineVersion(), "no configured baseline lower bound by default");
        assertFalse(context.isAllowExisting(), "the takeover guard is on by default");
    }

    @Test
    void testBaselineVersionIsCopiedIntoTheContext() {
        config.setBaselineVersion("V2.0.0__create_order");

        MigrationContext context = factory.create("default", jdbcTemplate);

        assertEquals("V2.0.0__create_order", context.getBaselineVersion());
    }

    @Test
    void testBlankQuerySpaceIsTheDefault() {
        assertEquals("default", factory.create("  ", jdbcTemplate).getQuerySpace());
        assertEquals("default", factory.create(null, jdbcTemplate).getQuerySpace());
    }

    @Test
    void testNullJdbcTemplateIsTyped() {
        NopException e = assertThrows(NopException.class, () -> factory.create("default", null));
        assertEquals(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING.getErrorCode(), e.getErrorCode());
        assertEquals("default", e.getParam(ARG_QUERY_SPACE));
    }

    @Test
    void testEnabledWithoutLocationsIsTyped() {
        config.setEnabled("true");

        NopException e = assertThrows(NopException.class, () -> factory.create("default", jdbcTemplate));
        assertEquals(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_LOCATIONS, e.getParam(ARG_CONFIG_KEY));
    }

    @Test
    void testMissingLocationIsTyped() {
        config.setEnabled("true");
        config.setLocations(List.of("/nop/db-migration/location-modes/does-not-exist"));

        NopException e = assertThrows(NopException.class, () -> factory.create("default", jdbcTemplate));
        assertEquals(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_LOCATIONS, e.getParam(ARG_CONFIG_KEY));
        assertEquals("/nop/db-migration/location-modes/does-not-exist", e.getParam(ARG_LOCATION));
        assertTrue(String.valueOf(e.getParams()).contains("does not exist"));
    }

    @Test
    void testFileLocationIsNotADirectory() {
        config.setEnabled("true");
        config.setLocations(List.of("/nop/db-migration/beans/default.beans.xml"));

        NopException e = assertThrows(NopException.class, () -> factory.create("default", jdbcTemplate));
        assertEquals(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("/nop/db-migration/beans/default.beans.xml", e.getParam(ARG_LOCATION));
        assertTrue(String.valueOf(e.getParams()).contains("not a directory"));
    }

    @Test
    void testRelativeLocationIsTyped() {
        config.setEnabled("true");
        config.setLocations(List.of("relative/path"));

        NopException e = assertThrows(NopException.class, () -> factory.create("default", jdbcTemplate));
        assertEquals("relative/path", e.getParam(ARG_LOCATION));
        assertTrue(String.valueOf(e.getParams()).contains("absolute"));
    }

    @Test
    void testDisabledEntryDoesNotRequireLocations() {
        MigrationContext context = factory.create("default", jdbcTemplate);
        assertTrue(context.getMigrationPaths().isEmpty());
    }

    @Test
    void testConfiguredLocationsArePassedToTheContext() {
        config.setEnabled("true");
        config.setLocations(List.of(LEGACY_ONLY, STRICT_VALID));

        MigrationContext context = factory.create("default", jdbcTemplate);
        assertEquals(List.of(LEGACY_ONLY, STRICT_VALID), context.getMigrationPaths());
    }

    @Test
    void testEntryOptionsAreMappedToTheContext() {
        config.setFailFast("false");
        config.setParseMode("legacy");
        config.setSqlEscapeHatch("allow");
        config.setAllowDestructiveRollback("true");
        config.setLockWaitTimeout("5s");
        config.setLockLeaseTime("10s");

        MigrationContext context = factory.create("default", jdbcTemplate);

        assertFalse(context.isFailFast());
        assertEquals(MigrationParseMode.LEGACY, context.getParseMode());
        assertEquals(SqlEscapeHatchPolicy.ALLOW, context.getSqlEscapeHatchPolicy());
        assertTrue(context.isAllowDestructiveRollback());
        assertEquals(5_000L, context.getLockWaitTimeoutMillis());
        assertEquals(10_000L, context.getLockLeaseTimeMillis());
    }

    @Test
    void testPerLocationModesAreResolved() {
        config.setEnabled("true");
        config.setLocations(List.of(LEGACY_ONLY, STRICT_VALID));
        config.setLocationModes(List.of(LEGACY_ONLY + "=legacy"));

        MigrationContext context = factory.create("default", jdbcTemplate);

        assertEquals(Map.of(LEGACY_ONLY, MigrationParseMode.LEGACY), context.getLocationModes());
        assertEquals(MigrationParseMode.LEGACY, context.getParseModeForLocation(LEGACY_ONLY));
        assertEquals(MigrationParseMode.STRICT, context.getParseModeForLocation(STRICT_VALID));
    }

    @Test
    void testLocationModeOfAnUnknownLocationIsTyped() {
        config.setEnabled("true");
        config.setLocations(List.of(STRICT_VALID));
        config.setLocationModes(List.of(STRICT_ONLY + "=legacy"));

        NopException e = assertThrows(NopException.class, () -> factory.create("default", jdbcTemplate));
        assertEquals(MigrationEntryConfig.CONFIG_LOCATION_MODES, e.getParam(ARG_CONFIG_KEY));
        assertEquals(STRICT_ONLY + "=legacy", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testQuerySpacesDefaultToDefault() {
        assertEquals(List.of("default"), factory.querySpaces());
    }

    @Test
    void testQuerySpacesAreNormalizedDeduplicatedAndSorted() {
        config.setQuerySpaces(Arrays.asList("zeta", " alpha ", "zeta", " ", null));
        assertEquals(List.of("alpha", "default", "zeta"), factory.querySpaces());
    }

    @Test
    void testInstalledByDefaultsToApplicationNameAndCanBeOverridden() {
        factory.setApplicationName(() -> "my-app");
        MigrationContext context = factory.create("default", jdbcTemplate);
        assertEquals("my-app", context.getInstalledBy());

        context.setInstalledBy("cli-user");
        assertEquals("cli-user", context.getInstalledBy());
    }

    @Test
    void testWithJdbcTemplateCopiesTheLocationModes() {
        config.setEnabled("true");
        config.setLocations(List.of(LEGACY_ONLY));
        config.setLocationModes(List.of(LEGACY_ONLY + "=legacy"));
        MigrationContext context = factory.create("default", jdbcTemplate);

        IJdbcTemplate otherJdbcTemplate = JdbcFactory.newJdbcTemplateFor(dataSource);
        MigrationContext copy = context.withJdbcTemplate(otherJdbcTemplate);

        assertSame(otherJdbcTemplate, copy.getJdbcTemplate());
        assertEquals(context.getLocationModes(), copy.getLocationModes());
        assertEquals(MigrationParseMode.LEGACY, copy.getParseModeForLocation(LEGACY_ONLY));
    }

    /**
     * D9/M: building the context resolves the dialect (metadata only), validates the VFS
     * locations and copies options. It must not open a database connection; a counting
     * DataSource proves it.
     */
    @Test
    void testBuildingTheContextOpensNoDatabaseConnection() {
        AtomicInteger connections = new AtomicInteger();
        DataSource counting = (DataSource) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().startsWith("getConnection")) {
                        connections.incrementAndGet();
                    }
                    try {
                        return method.invoke(dataSource, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        JdbcFactory jdbcFactory = new JdbcFactory();
        IJdbcTemplate noConnectionJdbcTemplate = jdbcFactory.newJdbcTemplate(
                jdbcFactory.newTransactionTemplate(counting, "h2"));

        config.setEnabled("true");
        config.setLocations(List.of(STRICT_VALID));
        MigrationContext context = factory.create("default", noConnectionJdbcTemplate);

        assertEquals(0, connections.get(), "configuration and precheck must not touch the database");
        assertEquals("h2", context.getDialect().getName());
    }

    // ------------------------------------------------------------------
    // ORM seam, capture policy and limits (Phase 2)
    // ------------------------------------------------------------------

    @Test
    void testOrmTemplateIsOptionalAndPassedThrough() {
        assertNull(factory.create("default", jdbcTemplate).getOrmTemplate());

        io.nop.orm.IOrmTemplate ormTemplate = (io.nop.orm.IOrmTemplate) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{io.nop.orm.IOrmTemplate.class},
                (proxy, method, args) -> null);
        MigrationContext context = factory.create("default", jdbcTemplate, ormTemplate);
        assertSame(ormTemplate, context.getOrmTemplate());
        assertSame(ormTemplate, context.withJdbcTemplate(jdbcTemplate).getOrmTemplate(),
                "the copy keeps the ORM runtime");
    }

    @Test
    void testTwoArgumentCreateStaysTheAssemblySeam() {
        io.nop.orm.IOrmTemplate ormTemplate = (io.nop.orm.IOrmTemplate) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{io.nop.orm.IOrmTemplate.class},
                (proxy, method, args) -> null);
        MigrationContextFactory overriding = new MigrationContextFactory(config) {
            @Override
            public MigrationContext create(String querySpace, IJdbcTemplate jdbc) {
                MigrationContext context = super.create(querySpace, jdbc);
                context.setInstalledBy("overridden");
                return context;
            }
        };
        MigrationContext context = overriding.create("default", jdbcTemplate, ormTemplate);
        assertEquals("overridden", context.getInstalledBy(),
                "the three-argument entry attaches the ORM to the overridden two-argument result");
        assertSame(ormTemplate, context.getOrmTemplate());
    }

    @Test
    void testCapturePolicyIsCopiedAndUnknownValueIsTyped() {
        assertEquals(BeforeImageCapturePolicy.DESTRUCTIVE,
                factory.create("default", jdbcTemplate).getCaptureBeforeImage());
        config.setCaptureBeforeImage("always");
        assertEquals(BeforeImageCapturePolicy.ALWAYS,
                factory.create("default", jdbcTemplate).getCaptureBeforeImage());

        config.setCaptureBeforeImage("sometimes");
        NopException error = assertThrows(NopException.class,
                () -> factory.create("default", jdbcTemplate));
        assertEquals(io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID
                .getErrorCode(), error.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_CAPTURE_BEFORE_IMAGE, error.getParam(ARG_CONFIG_KEY));
        assertEquals("sometimes", error.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testBeforeImageLimitsAreCopiedFromTheEntryConfig() {
        MigrationContext defaults = factory.create("default", jdbcTemplate);
        assertEquals(BeforeImageLimits.DEFAULT_MAX_ROWS, defaults.getBeforeImageLimits().getMaxRows());
        assertEquals(BeforeImageLimits.DEFAULT_MAX_BYTES, defaults.getBeforeImageLimits().getMaxBytes());
        assertEquals(dialect.getMaxStringSize(),
                defaults.getBeforeImageLimits().getClobCapacityBytes());

        config.setBeforeImageMaxRows("7");
        config.setBeforeImageMaxBytes("99");
        MigrationContext context = factory.create("default", jdbcTemplate);
        assertEquals(7, context.getBeforeImageLimits().getMaxRows());
        assertEquals(99, context.getBeforeImageLimits().getMaxBytes());
    }
}
