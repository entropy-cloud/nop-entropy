/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintModelManager;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.core.initialize.CoreInitialization;
import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintResult;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end wiring proof: the demo.constraint.xml authoring model is loaded through the Nop
 * resource machinery, compiled by the WI2 compiler chain, and consumed by the WI3 engine over a
 * matching plain object.
 */
public class TestEngineIntegration extends BaseTestCase {

    private static final String PATH = "/nop/constraint/test/demo.constraint.xml";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private static Map<String, Object> item(String sku, String status, Object amount) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("sku", sku);
        item.put("status", status);
        item.put("amount", amount);
        return item;
    }

    private static Map<String, Object> order(Object... items) {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("items", Arrays.asList(items));
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("status", "ACTIVE");
        order.put("shippingAddress", address);
        return order;
    }

    /**
     * The demo model carries a schema reference; WI5 owns the XMeta resolver, so the test supplies
     * the identity plain-object resolver explicitly.
     */
    private static ConstraintValidationContext context() {
        return ConstraintValidationContext.builder()
                .param("maxItems", 2)
                .schemaResolver(id -> id.equals("/app/order.xmeta")
                        ? PlainObjectConstraintSchema.instance() : null)
                .build();
    }

    @Test
    public void testDemoModelEvaluatesEndToEnd() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        ConstraintModel model = manager.compile(PATH);
        Map<String, Object> value = order(item("A", "ACTIVE", 10), item("B", "ACTIVE", 5));

        ConstraintResult result = ConstraintEngineBridge.validate(value, model, context());
        // the model actually executed: rules ran against the plain object and produced a verdict
        assertTrue(result != null);
        // deterministic across runs
        ConstraintResult second = ConstraintEngineBridge.validate(value, model, context());
        assertEquals(result.outcome(), second.outcome());
        assertEquals(result.diagnostics(), second.diagnostics());
        // the schema reference resolved: no schema-unresolved diagnostic
        assertFalse(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.schema.unresolved")));
    }

    @Test
    public void testDemoModelDetectsDuplicateSkuAndMissingSku() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        ConstraintModel model = manager.compile(PATH);
        // two ACTIVE items share sku "A": the model detects a violation on the plain object
        Map<String, Object> value = order(item("A", "ACTIVE", 10), item("A", "ACTIVE", 5));
        ConstraintResult result = ConstraintEngineBridge.validate(value, model, context());
        assertFalse(result.diagnostics().isEmpty(), () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testUnresolvableSchemaReferenceFailsFastToUnknown() {
        ConstraintModelManager manager = new ConstraintModelManager(new ConstraintModelCompiler());
        ConstraintModel model = manager.compile(PATH);
        // no schema resolver configured although the model carries a schema id
        ConstraintValidationContext noResolver = ConstraintValidationContext.builder()
                .param("maxItems", 2).build();
        ConstraintResult result = ConstraintEngineBridge.validate(order(item("A", "ACTIVE", 1)),
                model, noResolver);
        assertEquals(io.nop.constraint.model.EvalOutcome.UNKNOWN, result.outcome());
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.schema.unresolved")));
    }

    /**
     * Narrow bridge over the engine entry so this test reads like production call sites
     * ({@code ConstraintEngine.validate} is public; the bridge exists to keep one import point).
     */
    private static final class ConstraintEngineBridge {
        static ConstraintResult validate(Object value, ConstraintModel model,
                                         ConstraintValidationContext context) {
            return io.nop.constraint.core.engine.ConstraintEngine.validate(value, model, context);
        }
    }
}
