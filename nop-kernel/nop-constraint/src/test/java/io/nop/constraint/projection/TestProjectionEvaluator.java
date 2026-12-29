/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.model.dsl.ConstraintParamDsl;
import io.nop.constraint.model.dsl.ProjectionDslModel;
import io.nop.constraint.model.dsl.ProjectionFieldDsl;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI9 projection evaluator tests: purity of evaluation (pure/deterministic/read-only), params,
 * navigation/arithmetic correctness and explicit failure on non-pure expressions.
 */
public class TestProjectionEvaluator {

    /** A mutable nested bean used to assert deep read-only behavior. */
    public static class MutablePerson {
        private String name = "alice";
        private String nick = "al";

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getNick() {
            return nick;
        }

        public void setNick(String nick) {
            this.nick = nick;
        }
    }

    private ProjectionModel model(Map<String, String> fields, Map<String, String> params) {
        ProjectionDslModel dsl = new ProjectionDslModel();
        dsl.setSourceType("app.Order");
        dsl.setTargetType("app.OrderSummary");
        for (Map.Entry<String, String> entry : params.entrySet()) {
            ConstraintParamDsl param = new ConstraintParamDsl();
            param.setName(entry.getKey());
            param.setType("decimal");
            param.setDefaultValue(entry.getValue());
            dsl.getParams().add(param);
        }
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            ProjectionFieldDsl field = new ProjectionFieldDsl();
            field.setName(entry.getKey());
            field.setExpr(entry.getValue());
            dsl.getFields().add(field);
        }
        return new ProjectionModelCompiler().compile(dsl);
    }

    private Map<String, Object> source() {
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("city", "shanghai");
        Map<String, Object> customer = new LinkedHashMap<>();
        customer.put("name", "alice");
        customer.put("address", address);
        List<String> tags = new ArrayList<>();
        tags.add("vip");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("customer", customer);
        source.put("tags", tags);
        source.put("price", 100);
        source.put("qty", 2);
        return source;
    }

    @Test
    public void testNavigationAndArithmeticCorrectness() {
        ProjectionModel model = model(Map.of(
                "customerName", "customer.name",
                "city", "customer.address.city",
                "total", "price * qty"), Map.of());
        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);
        ProjectionResult result = evaluator.evaluate(source());

        assertEquals("alice", result.values().get("customerName"));
        assertEquals("shanghai", result.values().get("city"));
        assertEquals(0, new java.math.BigDecimal("200")
                .compareTo((java.math.BigDecimal) result.values().get("total")));
    }

    @Test
    public void testDeterminismSameInputSameResult() {
        ProjectionModel model = model(Map.of("total", "price * qty", "discounted",
                "price * qty - discountRate"), Map.of("discountRate", "10"));
        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);
        ProjectionResult first = evaluator.evaluate(source());
        ProjectionResult second = evaluator.evaluate(source());
        assertEquals(first, second, "same input must produce equal results, provenance included");

        // a param-participating field computed twice with explicit params is stable as well
        ProjectionResult third = evaluator.evaluate(source(), Map.of("discountRate", 20));
        ProjectionResult fourth = evaluator.evaluate(source(), Map.of("discountRate", 20));
        assertEquals(third, fourth);
    }

    @Test
    public void testParamsOverrideDefaultsDeterministically() {
        ProjectionModel model = model(Map.of("discounted", "price * qty - discountRate"),
                Map.of("discountRate", "10"));
        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);

        Object withDefault = evaluator.evaluate(source()).values().get("discounted");
        Object withExplicit = evaluator.evaluate(source(), Map.of("discountRate", 30))
                .values().get("discounted");
        assertEquals(0, new java.math.BigDecimal("190").compareTo((java.math.BigDecimal) withDefault));
        assertEquals(0, new java.math.BigDecimal("170").compareTo((java.math.BigDecimal) withExplicit));
    }

    @Test
    public void testEvaluationIsReadOnlyIncludingNestedObjects() {
        MutablePerson person = new MutablePerson();
        Map<String, Object> customer = new LinkedHashMap<>();
        customer.put("person", person);
        List<String> tags = new ArrayList<>();
        tags.add("vip");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("customer", customer);
        source.put("tags", tags);
        source.put("price", 100);
        source.put("qty", 2);

        ProjectionModel model = model(Map.of(
                "nick", "customer.person.nick",
                "tagCount", "price + qty"), Map.of());
        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);

        String nameBefore = person.getName();
        String nickBefore = person.getNick();
        List<String> tagsBefore = new ArrayList<>(tags);
        Map<String, Object> customerBefore = new LinkedHashMap<>(customer);

        evaluator.evaluate(source);

        assertEquals(nameBefore, person.getName(), "nested bean field must stay untouched");
        assertEquals(nickBefore, person.getNick(), "nested bean field must stay untouched");
        assertEquals(tagsBefore, tags, "nested list must stay untouched");
        assertEquals(customerBefore, customer, "nested map must stay untouched");
    }

    @Test
    public void testProvenanceSideMapCarriesFieldNameAndSourcePath() {
        ProjectionModel model = model(Map.of(
                "city", "customer.address.city",
                "total", "price * qty"), Map.of());
        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);
        ProjectionResult result = evaluator.evaluate(source());

        // side-map keyed by DTO field name, NOT value-tree entries
        assertEquals(2, result.provenance().size());
        assertEquals(new ProjectionProvenance("city", "customer.address.city"),
                result.provenance().get("city"));
        assertEquals(new ProjectionProvenance("total", "price,qty"),
                result.provenance().get("total"));
    }

    @Test
    public void testNonPureExpressionFailsExplicitly() {
        // a non-whitelisted function call stays legal authoring input but is non-pure
        ProjectionModel model = model(Map.of("stamp", "Now()"), Map.of());
        org.junit.jupiter.api.Assertions.assertFalse(model.fields().get(0).isPure());

        ProjectionEvaluator evaluator = new ProjectionEvaluator(model);
        ProjectionEvalException exception = assertThrows(ProjectionEvalException.class,
                () -> evaluator.evaluate(source()));
        assertTrue(exception.getMessage().contains("stamp"),
                () -> "English failure message must name the field: " + exception.getMessage());
        assertTrue(exception.getMessage().contains("Now()"),
                () -> "English failure message must name the expression: " + exception.getMessage());
    }

    @Test
    public void testUnknownFunctionCallIsNonPure() {
        ProjectionModel model = model(Map.of("rank", "lookupRank(customer)"), Map.of());
        org.junit.jupiter.api.Assertions.assertFalse(model.fields().get(0).isPure());
        assertNotNull(model.fields().get(0).exprSource());
    }
}
