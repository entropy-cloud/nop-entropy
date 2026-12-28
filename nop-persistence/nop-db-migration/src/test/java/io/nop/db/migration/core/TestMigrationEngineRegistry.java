/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.DbChangeModel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural and behavioural pins of the single handler registry (D1/F15):
 * one concurrent table, no second executor dispatch, duplicate registration is
 * not last-wins.
 */
public class TestMigrationEngineRegistry {

    private static IMigrationChangeHandler probeHandler(String changeType) {
        return new IMigrationChangeHandler() {
            @Override
            public String getChangeType() {
                return changeType;
            }

            @Override
            public Class<DbChangeModel> getChangeModelClass() {
                return DbChangeModel.class;
            }

            @Override
            public ChangeDeclarations getDeclarations() {
                return new ChangeDeclarations(GuardKind.NONE, ReplayClass.MANUAL, Atomicity.MULTI_STATEMENT,
                        Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE);
            }

            @Override
            public void validate(DbChangeModel change, MigrationRenderContext context) {
            }

            @Override
            public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
                return RenderOutcome.dialectFiltered("probe");
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, IMigrationChangeHandler> handlersOf(MigrationEngine engine) throws Exception {
        Field registryField = MigrationEngine.class.getDeclaredField("handlerRegistry");
        registryField.setAccessible(true);
        MigrationHandlerRegistry registry = (MigrationHandlerRegistry) registryField.get(engine);
        Field handlersField = MigrationHandlerRegistry.class.getDeclaredField("handlers");
        handlersField.setAccessible(true);
        return (Map<String, IMigrationChangeHandler>) handlersField.get(registry);
    }

    @Test
    public void testConcurrentRegisterHandlerAllVisible() throws Exception {
        MigrationEngine engine = new MigrationEngine();
        int threads = 8;
        int perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        engine.registerHandler(probeHandler("change_" + tid + "_" + i));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        Map<String, IMigrationChangeHandler> handlers = handlersOf(engine);
        int defaultHandlerCount = 21; // all change types are registered from day one (D1/F11)
        assertEquals(threads * perThread, handlers.size() - defaultHandlerCount,
                "concurrent registration must not lose updates");
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < perThread; i++) {
                assertTrue(handlers.containsKey("change_" + t + "_" + i));
            }
        }
    }

    @Test
    public void testDuplicateRegistrationFailsInsteadOfLastWins() {
        MigrationEngine engine = new MigrationEngine();
        NopException error = assertThrows(NopException.class,
                () -> engine.registerHandler(probeHandler("createTable")));
        assertEquals("nop.err.db-migration.duplicate-change-handler", error.getErrorCode());
    }

    @Test
    public void testSingleConcurrentRegistryAndNoSecondDispatchTable() throws Exception {
        MigrationEngine engine = new MigrationEngine();

        Field registryField = MigrationEngine.class.getDeclaredField("handlerRegistry");
        registryField.setAccessible(true);
        assertTrue(Modifier.isFinal(registryField.getModifiers()), "handlerRegistry must be final");
        assertEquals(MigrationHandlerRegistry.class, registryField.getType());

        Field handlersField = MigrationHandlerRegistry.class.getDeclaredField("handlers");
        handlersField.setAccessible(true);
        assertEquals(ConcurrentHashMap.class,
                handlersField.get(engine.getHandlerRegistry()).getClass(),
                "the single handler table must be a ConcurrentHashMap");
        assertTrue(Modifier.isFinal(handlersField.getModifiers()),
                "the single handler table must be final");

        assertThrows(NoSuchFieldException.class, () -> MigrationEngine.class.getDeclaredField("changeExecutors"),
                "the second executor table must be gone");
        assertThrows(NoSuchFieldException.class, () -> MigrationEngine.class.getDeclaredField("dbTypeFilterExecutor"),
                "dbTypeFilter must not have its own executor table");
        assertThrows(NoSuchFieldException.class, () -> MigrationEngine.class.getDeclaredField("executor"),
                "the dead MigrationExecutor table must be gone");
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("io.nop.db.migration.core.MigrationExecutor"),
                "MigrationExecutor must be deleted");
    }
}
