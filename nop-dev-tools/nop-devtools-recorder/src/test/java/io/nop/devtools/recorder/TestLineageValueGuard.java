package io.nop.devtools.recorder;

import io.nop.devtools.recorder.lineage.LineageValueGuard;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestLineageValueGuard {
    @Test
    public void testRejectNullBooleanEmpty() {
        assertFalse(LineageValueGuard.isEligibleProducerValue(null, true));
        assertFalse(LineageValueGuard.isEligibleProducerValue(Boolean.TRUE, true));
        assertFalse(LineageValueGuard.isEligibleProducerValue("", true));
        assertFalse(LineageValueGuard.isEligibleProducerValue(Boolean.FALSE, false));
    }

    @Test
    public void testRejectSmallIntegersWithoutPkFkSemantics() {
        assertFalse(LineageValueGuard.isEligibleProducerValue(1, false));
        assertFalse(LineageValueGuard.isEligibleProducerValue(100, false));
        assertFalse(LineageValueGuard.isEligibleProducerValue(-1, false));
        assertFalse(LineageValueGuard.isEligibleProducerValue("42", false));
        // 有 PK/FK 语义时允许（数字自增主键值可为 1..N）
        assertTrue(LineageValueGuard.isEligibleProducerValue(1L, true));
        assertTrue(LineageValueGuard.isEligibleProducerValue(42L, true));
    }

    @Test
    public void testLargeNumbersAlwaysEligible() {
        assertTrue(LineageValueGuard.isEligibleProducerValue(1001L, false));
        assertTrue(LineageValueGuard.isEligibleProducerValue(1700000000000L, false));
    }

    @Test
    public void testForbiddenConsumerFields() {
        assertTrue(LineageValueGuard.isForbiddenConsumerField("pageNo"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("pageSize"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("limit"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("offset"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("amountTotal"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("qty"));
        assertTrue(LineageValueGuard.isForbiddenConsumerField("price"));
        assertFalse(LineageValueGuard.isForbiddenConsumerField("orderId"));
        assertFalse(LineageValueGuard.isForbiddenConsumerField("remark"));
    }

    @Test
    public void testNameMatchScore() {
        io.nop.devtools.recorder.lineage.LineageProducer producer = new io.nop.devtools.recorder.lineage.LineageProducer(
                "Order_orderId", 1001L, 0, "Long", "orm-insert",
                "io.nop.demo.Order", "orderId", "orderId", 1, null);
        assertEquals(100, LineageValueGuard.nameMatchScore("orderId", producer));
        assertEquals(80, LineageValueGuard.nameMatchScore("newOrderId", producer));
        assertEquals(0, LineageValueGuard.nameMatchScore("status", producer));
    }

    @Test
    public void testValuesEqualAcrossNumericTypes() {
        assertTrue(LineageValueGuard.valuesEqual(1001L, 1001));
        assertTrue(LineageValueGuard.valuesEqual(1001L, "1001"));
        assertTrue(LineageValueGuard.valuesEqual("1001", 1001));
        assertFalse(LineageValueGuard.valuesEqual(1001L, 1002L));
        assertFalse(LineageValueGuard.valuesEqual(null, 1001L));
        assertTrue(LineageValueGuard.valuesEqual("abc", "abc"));
    }
}
