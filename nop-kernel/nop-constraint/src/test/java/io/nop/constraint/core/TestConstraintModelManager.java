/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.ConstraintModel;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConstraintModelManager} cache semantics (roadmap WI2): the compiled plan is cached per
 * resource path + last-modified timestamp (cache hits return the SAME instance, which makes the
 * hit observable), an explicit {@code invalidate} drops the entry, and a resource timestamp bump
 * invalidates the entry so the model is recompiled.
 */
public class TestConstraintModelManager extends BaseTestCase {

    private static final String PATH = "/nop/constraint/test/parity.constraint.xml";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testSecondCompileHitsCache() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        assertEquals(0, manager.cachedCount());

        ConstraintModel first = manager.compile(PATH);
        assertEquals(1, manager.cachedCount());

        ConstraintModel second = manager.compile(PATH);
        // observable cache hit: the very same instance, not a recompilation
        assertSame(first, second);
        assertEquals(1, manager.cachedCount());
    }

    @Test
    public void testExplicitInvalidateRecompiles() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        ConstraintModel first = manager.compile(PATH);
        manager.invalidate(PATH);
        assertEquals(0, manager.cachedCount());
        ConstraintModel second = manager.compile(PATH);
        assertNotSame(first, second);
        assertEquals(first, second);
    }

    @Test
    public void testResourceModificationInvalidatesCache() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        ConstraintModel first = manager.compile(PATH);
        assertEquals(1, manager.cachedCount());

        IResource resource = VirtualFileSystem.instance().getResource(PATH);
        assertTrue(resource.exists());
        long previous = resource.lastModified();
        resource.setLastModified(previous + 60_000L);
        try {
            // no explicit invalidate: the timestamp bump alone must force a recompile
            ConstraintModel second = manager.compile(PATH);
            assertNotSame(first, second);
            assertEquals(first, second);
            assertEquals(1, manager.cachedCount());
        } finally {
            resource.setLastModified(previous);
        }
    }

    @Test
    public void testUnknownResourceIsRejected() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        assertThrows(Exception.class, () -> manager.compile("/nop/constraint/test/does-not-exist.constraint.xml"));
        assertFalse(manager.cachedCount() > 0);
    }

    @Test
    public void testInvalidateAllClearsCache() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        manager.compile(PATH);
        assertEquals(1, manager.cachedCount());
        manager.invalidateAll();
        assertEquals(0, manager.cachedCount());
    }
}
