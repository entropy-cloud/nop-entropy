/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ordering contract of multi-querySpace commands (D9): lexicographic order, one querySpace
 * at a time, non-overlapping lock intervals. The full execution driver (two querySpaces
 * migrating concurrently against isolated H2 ledgers) is covered by
 * {@link TestMigrationQuerySpaceIsolation}; this test proves the pure helper it uses.
 */
class TestMigrationQuerySpaceOrder {

    @Test
    void testQuerySpacesAreNormalizedDeduplicatedAndSorted() {
        List<String> ordered = MigrationQuerySpaceOrder.ordered(
                Arrays.asList("zeta", "alpha", "beta", "alpha", null, "  "));

        assertEquals(List.of("alpha", "beta", "default", "zeta"), ordered,
                "null/blank is the default querySpace and duplicates are collapsed");
    }

    @Test
    void testEmptyInputHasNoQuerySpace() {
        assertTrue(MigrationQuerySpaceOrder.ordered(null).isEmpty());
        assertTrue(MigrationQuerySpaceOrder.ordered(List.of()).isEmpty());
    }

    @Test
    void testLockIntervalsDoNotOverlapAndRunInLexicographicOrder() {
        AtomicReference<String> current = new AtomicReference<>();
        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, null, () -> current.get());

        List<String> results = MigrationQuerySpaceOrder.runInOrder(
                List.of("charlie", "alpha", "bravo"),
                querySpace -> lock,
                querySpace -> {
                    current.set(querySpace);
                    return "done:" + querySpace;
                });

        assertEquals(List.of("done:alpha", "done:bravo", "done:charlie"), results,
                "commands run in lexicographic order, not input order");
        assertEquals(List.of("alpha", "bravo", "charlie"), lock.releaseProbes,
                "each release sees the work of its own querySpace: the work ran inside the lock");

        assertEquals(List.of("acquire", "release", "acquire", "release", "acquire", "release"),
                lock.actions(), "a querySpace is fully acquired and released before the next starts");

        List<String> resources = new ArrayList<>();
        for (RecordingMigrationLock.Event event : lock.events()) {
            resources.add(event.resourceId);
        }
        assertEquals(List.of(
                "db-migration/alpha", "db-migration/alpha",
                "db-migration/bravo", "db-migration/bravo",
                "db-migration/charlie", "db-migration/charlie"), resources);
    }

    @Test
    void testFailureReleasesItsLockAndStopsBeforeTheNextQuerySpace() {
        RecordingMigrationLock lock = new RecordingMigrationLock(MigrationLockProvider.RESOURCE_LOCK);
        IllegalStateException failure = new IllegalStateException("boom");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> MigrationQuerySpaceOrder.runInOrder(
                        List.of("bravo", "alpha", "charlie"),
                        querySpace -> lock,
                        querySpace -> {
                            if ("bravo".equals(querySpace)) {
                                throw failure;
                            }
                            return querySpace;
                        }));

        assertSame(failure, thrown, "the failure is propagated unchanged");
        assertEquals(List.of("acquire", "release", "acquire", "release"), lock.actions(),
                "the failing querySpace releases its lock and no later querySpace is started");
        assertEquals("db-migration/bravo", lock.events().get(3).resourceId);
    }

    @Test
    void testFailFastStopsAfterTheFirstFailure() {
        RecordingMigrationLock lock = new RecordingMigrationLock(MigrationLockProvider.RESOURCE_LOCK);
        IllegalStateException failure = new IllegalStateException("boom");

        MigrationQuerySpaceOrder.BatchResult<String> batch = MigrationQuerySpaceOrder.runInOrder(
                List.of("charlie", "alpha", "bravo"),
                querySpace -> lock,
                querySpace -> {
                    if ("bravo".equals(querySpace)) {
                        throw failure;
                    }
                    return querySpace;
                },
                true);

        assertEquals(List.of("alpha", "bravo"), batch.getOutcomes().stream()
                .map(MigrationQuerySpaceOrder.Outcome::getQuerySpace).collect(Collectors.toList()));
        assertEquals(List.of("alpha"), batch.getResults(),
                "the failing querySpace has no result and charlie was not started");
        assertTrue(batch.hasFailure());
        assertEquals("bravo", batch.getFirstFailure().getQuerySpace());
        assertSame(failure, batch.getFirstFailure().getFailure(), "the failure is collected unchanged");
        assertEquals(List.of("acquire", "release", "acquire", "release"), lock.actions());
    }

    @Test
    void testNonFailFastContinuesAndCollectsEveryOutcome() {
        RecordingMigrationLock lock = new RecordingMigrationLock(MigrationLockProvider.RESOURCE_LOCK);
        IllegalStateException failure = new IllegalStateException("boom");

        MigrationQuerySpaceOrder.BatchResult<String> batch = MigrationQuerySpaceOrder.runInOrder(
                List.of("charlie", "alpha", "bravo"),
                querySpace -> lock,
                querySpace -> {
                    if ("bravo".equals(querySpace)) {
                        throw failure;
                    }
                    return querySpace;
                },
                false);

        assertEquals(List.of("alpha", "bravo", "charlie"), batch.getOutcomes().stream()
                .map(MigrationQuerySpaceOrder.Outcome::getQuerySpace).collect(Collectors.toList()),
                "outcomes stay in lexicographic execution order");
        assertEquals(List.of("alpha", "charlie"), batch.getResults());
        assertTrue(batch.hasFailure());
        assertEquals(List.of("acquire", "release", "acquire", "release", "acquire", "release"), lock.actions(),
                "every querySpace is still acquired and released before the next one");
    }
}
