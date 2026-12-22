/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1: every lock template segment renders for every <em>actually loadable</em> dialect.
 *
 * <p>The dialect set is discovered from the dialect resources and loaded through
 * {@link DialectManager#getDialect(String)}; fragments that are not standalone dialects are
 * excluded explicitly with the reason recorded in {@link #EXCLUDED_FRAGMENTS}, and the two
 * loadable dialects without any {@code sqlDataTypes} mapping (no column type can be rendered)
 * are recorded in {@link #EXCLUDED_WITHOUT_TYPE_MAPPING}. Only H2 is executed against a real
 * database in WI4 - every other loadable dialect is render-only until the WI17 real-database
 * matrix.</p>
 */
class TestMigrationLockSqlTemplates extends AbstractMigrationTestCase {

    private static final String DIALECT_DIR = "/nop/dao/dialect";
    private static final String DIALECT_SUFFIX = ".dialect.xml";

    /**
     * Dialect files that are mixins, not standalone dialects: they declare fragments only
     * (common defaults / geometry handlers / window functions) and the xdef mandatory nodes
     * are absent, so {@link DialectManager#getDialect(String)} can not instantiate them.
     * They are never a migration target on their own.
     */
    private static final Map<String, String> EXCLUDED_FRAGMENTS = new LinkedHashMap<>();

    /**
     * Loadable dialects that declare no {@code sqlDataTypes} mapping at all, so
     * {@code IDialect.stdToNativeSqlType} can not render any column type: the guard-table DDL
     * (and the ORM DDL of the ledger) is impossible on them. This is a pre-existing platform
     * dialect gap outside WI4 - the dialect files live in nop-dao, which this plan must not
     * modify. Recorded explicitly instead of silently dropped; the real-database matrix
     * (WI17) must revisit it if these dialects become migration targets.
     */
    private static final Map<String, String> EXCLUDED_WITHOUT_TYPE_MAPPING = new LinkedHashMap<>();

    static {
        EXCLUDED_FRAGMENTS.put("default",
                "base fragment: the common dialect defaults, not a standalone dialect (no driver)");
        EXCLUDED_FRAGMENTS.put("geo-support",
                "mixin fragment: only declares geometry handlers, no standalone dialect");
        EXCLUDED_FRAGMENTS.put("window-expr-support",
                "mixin fragment: only declares window functions, no standalone dialect");

        EXCLUDED_WITHOUT_TYPE_MAPPING.put("db2",
                "the dialect declares no sqlDataTypes: IDialect.stdToNativeSqlType rejects every std type");
        EXCLUDED_WITHOUT_TYPE_MAPPING.put("es",
                "search-engine stub: no sqlDataTypes and no relational DDL target");
    }

    @Test
    void testEveryLoadableDialectRendersEverySegment() {
        List<String> loadable = new ArrayList<>();
        Map<String, String> excluded = new LinkedHashMap<>();
        Map<String, String> renderFailures = new LinkedHashMap<>();

        for (String name : dialectNames()) {
            IDialect dialect;
            try {
                dialect = DialectManager.instance().getDialect(name);
            } catch (Exception e) {
                String reason = e.getClass().getSimpleName() + ": " + rootMessage(e);
                if (!EXCLUDED_FRAGMENTS.containsKey(name)) {
                    throw new AssertionError("unexpectedly unloadable dialect " + name + " (" + reason + ")", e);
                }
                excluded.put(name, reason);
                continue;
            }
            loadable.add(name);
            try {
                assertRenders(dialect, name);
            } catch (Exception e) {
                if (!EXCLUDED_WITHOUT_TYPE_MAPPING.containsKey(name)) {
                    renderFailures.put(name, e.getClass().getSimpleName() + ": " + rootMessage(e));
                }
            }
        }

        assertEquals(EXCLUDED_FRAGMENTS.keySet(), excluded.keySet(),
                "the excluded fragment set must be exactly the recorded mixins; excluded=" + excluded);
        assertTrue(loadable.contains("h2"), "h2 must always be loadable: " + loadable);
        assertTrue(loadable.size() > 10, "expected the full dialect set, got: " + loadable);
        assertEquals(new LinkedHashMap<>(), renderFailures, "every loadable dialect must render");
        List<String> noTypeMapping = new ArrayList<>(loadable);
        noTypeMapping.retainAll(EXCLUDED_WITHOUT_TYPE_MAPPING.keySet());
        assertEquals(new ArrayList<>(EXCLUDED_WITHOUT_TYPE_MAPPING.keySet()), noTypeMapping,
                "the type-mapping exclusion set must be exactly the recorded dialects");

        // Render-only (not executed against a database in WI4): everything except h2.
        List<String> renderOnly = new ArrayList<>(loadable);
        renderOnly.remove("h2");
        renderOnly.removeAll(EXCLUDED_WITHOUT_TYPE_MAPPING.keySet());
        assertFalse(renderOnly.isEmpty(), "WI17 owns the real-database matrix for: " + renderOnly);
    }

    @Test
    void testNoSegmentUsesIfNotExists() {
        IDialect dialect = DialectManager.instance().getDialect("h2");
        LockSqlTemplates templates = new LockSqlTemplates(dialect, GuardTableLockGuard.GUARD_TABLE_NAME);
        for (String sql : segments(templates)) {
            assertFalse(sql.toUpperCase(Locale.ROOT).contains("IF NOT EXISTS"), sql);
        }
    }

    @Test
    void testDialectOverrideIsSelectedByFileExistence() {
        assertEquals("/nop/db-migration/xlib/lock_h2.xlib",
                LockSqlTemplates.resolveLibPath("h2", path -> path.endsWith("lock_h2.xlib")));
        assertEquals("/nop/db-migration/xlib/lock_postgresql.xlib",
                LockSqlTemplates.resolveLibPath("postgresql.custom", path -> path.endsWith("lock_postgresql.xlib")),
                "a sub-dialect falls back to its base dialect file");
        assertEquals(LockSqlTemplates.BASE_LIB_PATH,
                LockSqlTemplates.resolveLibPath("h2", path -> false),
                "no override means the base template");
    }

    @Test
    void testDialectOverrideFileIsApplied() {
        // src/test/resources/_vfs/nop/db-migration/xlib/lock_es.xlib extends the base and
        // overrides ReleaseLockRow; es is never used for real execution.
        IDialect es = DialectManager.instance().getDialect("es");
        LockSqlTemplates templates = new LockSqlTemplates(es, GuardTableLockGuard.GUARD_TABLE_NAME);
        assertEquals("/nop/db-migration/xlib/lock_es.xlib", templates.getLibPath());
        assertTrue(templates.releaseRow().contains("t1-es-override"), templates.releaseRow());

        IDialect h2 = DialectManager.instance().getDialect("h2");
        assertFalse(new LockSqlTemplates(h2, GuardTableLockGuard.GUARD_TABLE_NAME)
                .releaseRow().contains("t1-es-override"), "the override must be dialect-specific");
    }

    private void assertRenders(IDialect dialect, String name) {
        LockSqlTemplates templates = new LockSqlTemplates(dialect, GuardTableLockGuard.GUARD_TABLE_NAME);
        for (String sql : segments(templates)) {
            assertFalse(sql.trim().isEmpty(), name + " rendered an empty segment");
            assertFalse(sql.contains("${"), name + " left an unresolved expression: " + sql);
            assertFalse(sql.toUpperCase(Locale.ROOT).contains("IF NOT EXISTS"), name + ": " + sql);
        }

        String create = templates.createTable();
        assertTrue(create.contains(dialect.normalizeTableName(GuardTableLockGuard.GUARD_TABLE_NAME)),
                name + " must normalize the table name: " + create);
        for (String column : List.of("lock_name", "owner", "lease_expire_at", "version",
                "lock_reason", "create_time", "update_time")) {
            assertTrue(create.contains(dialect.normalizeColumnName(column)),
                    name + " must normalize column " + column + ": " + create);
        }

        assertTrue(templates.insertRow().contains("CURRENT_TIMESTAMP"), name);
        assertTrue(templates.preemptRow().contains("CURRENT_TIMESTAMP"), name);
        assertTrue(templates.renewRow().contains("CURRENT_TIMESTAMP"), name);
    }

    private List<String> segments(LockSqlTemplates templates) {
        return List.of(templates.createTable(), templates.insertRow(), templates.readRow(),
                templates.preemptRow(), templates.renewRow(), templates.releaseRow());
    }

    private List<String> dialectNames() {
        Collection<? extends IResource> resources = VirtualFileSystem.instance()
                .getAllResources(DIALECT_DIR, DIALECT_SUFFIX);
        List<String> names = new ArrayList<>();
        for (IResource resource : resources) {
            String fileName = resource.getName();
            if (!fileName.endsWith(DIALECT_SUFFIX)) {
                continue;
            }
            names.add(fileName.substring(0, fileName.length() - DIALECT_SUFFIX.length()));
        }
        assertFalse(names.isEmpty(), "no dialect resources found under " + DIALECT_DIR);
        return names;
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null) {
            cur = cur.getCause();
        }
        return String.valueOf(cur.getMessage());
    }
}
