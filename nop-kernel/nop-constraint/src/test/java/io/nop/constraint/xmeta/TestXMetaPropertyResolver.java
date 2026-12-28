/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.unittest.BaseTestCase;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 {@link XMetaPropertyResolver}: logical names, {@code mapToProp} aliases and computed
 * {@code <getter>} properties against the live {@code /test/wi5-xmeta.xmeta} fixture; the
 * argument-accepting computed property is rejected explicitly (v1 policy).
 */
public class TestXMetaPropertyResolver extends BaseTestCase {

    private static final String PATH = "/test/wi5-xmeta.xmeta";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    /** Plain target bean matching the fixture property shapes. */
    public static class Target {
        private String name = "tom";

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    private static XMetaPropertyResolver resolver() {
        IObjMeta meta = SchemaLoader.loadXMeta(PATH);
        assertNotNull(meta);
        return XMetaConstraintSchemas.forProps(meta);
    }

    @Test
    public void testNullFactoryArgRejected() {
        assertThrows(IllegalArgumentException.class, () -> XMetaPropertyResolver.of(null));
        assertThrows(IllegalArgumentException.class, () -> XMetaConstraintSchemas.forProps(null));
    }

    @Test
    public void testCanResolveDeclaredPropsOnly() {
        XMetaPropertyResolver resolver = resolver();
        assertTrue(resolver.canResolve(new Target(), "name"));
        assertTrue(resolver.canResolve(new Target(), "displayName"));
        assertFalse(resolver.canResolve(new Target(), "nonexistent"));
        assertFalse(resolver.canResolve(new Target(), null));
    }

    @Test
    public void testResolveBeanProperty() {
        assertEquals("tom", resolver().resolve(new Target(), "name"));
    }

    @Test
    public void testResolveMapToPropAlias() {
        // userName is a mapToProp alias of name
        assertEquals("tom", resolver().resolve(new Target(), "userName"));
    }

    @Test
    public void testResolveComputedGetter() {
        assertEquals("tom-computed", resolver().resolve(new Target(), "displayName"));
    }

    @Test
    public void testArgGetterRejectedExplicitly() {
        XMetaPropertyResolver resolver = resolver();
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> resolver.resolve(new Target(), "withArgs"));
        assertTrue(e.getMessage().contains("withArgs"), e.getMessage());
        assertTrue(e.getMessage().contains("argument"), e.getMessage());
    }

    @Test
    public void testUnknownNameResolvesToNull() {
        // canResolve=false territory; resolve answers null (the engine maps it to missing)
        assertEquals(null, resolver().resolve(new Target(), "nonexistent"));
    }
}
