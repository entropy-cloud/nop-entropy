package io.nop.devtools.recorder;

import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.lineage.LineageProducer;
import io.nop.devtools.recorder.lineage.LineageResult;
import io.nop.devtools.recorder.lineage.RecordedStep;
import io.nop.devtools.recorder.lineage.RecordingLineageResolver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestRecordingLineageResolver {
    private final Map<String, LineageEntityMeta> metas = new LinkedHashMap<>();

    private final LineageEntityMetaProvider provider = metas::get;

    private LineageEntityMeta entity(String name, String... pkCols) {
        LineageEntityMeta meta = new LineageEntityMeta(name);
        for (String pk : pkCols) {
            meta.column(pk, new LineageEntityMeta.ColumnMeta(pk, "Long", true, true));
        }
        metas.put(name, meta);
        return meta;
    }

    private RecordedStep step(int index, String protocol, String requestId) {
        return new RecordedStep(index, requestId, protocol, "op" + index, index, index);
    }

    private Map<String, Object> write(String entity, String op, Map<String, Object> after, Map<String, Object> before) {
        Map<String, Object> write = new LinkedHashMap<>();
        write.put("entity", entity);
        write.put("rowKey", entity + "#1");
        write.put("op", op);
        write.put("afterData", after);
        write.put("beforeData", before);
        return write;
    }

    @Test
    public void testNumericAutoIncrementPkProducerAndFkPropagation() {
        entity("io.nop.demo.Order", "orderId");
        LineageEntityMeta orderItem = entity("io.nop.demo.OrderItem", "itemId");
        orderItem.relation("orderId", "io.nop.demo.Order", "orderId");

        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> orderAfter = new LinkedHashMap<>();
        orderAfter.put("orderId", 1001L);
        orderAfter.put("status", 1);
        s0.setCommittedWrites(List.of(write("io.nop.demo.Order", "insert", orderAfter, null)));
        Map<String, Object> resp0 = new LinkedHashMap<>();
        resp0.put("data", Map.of("createOrder", Map.of("orderId", 1001L)));
        s0.setResponse(resp0);
        steps.add(s0);

        RecordedStep s1 = step(1, "graphql", "req-1");
        Map<String, Object> itemAfter = new LinkedHashMap<>();
        itemAfter.put("itemId", 2001L);
        itemAfter.put("orderId", 1001L);
        s1.setCommittedWrites(List.of(write("io.nop.demo.OrderItem", "insert", itemAfter, null)));
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("orderId", 1001L);
        s1.setRequest(req1);
        steps.add(s1);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);

        // 数字自增主键即使值为 1..N 语义也产出 producer；小整型 status（无 PK/FK 语义）不产出；
        // OrderItem 的 FK 列（有 FK 语义）也登记为产出源
        assertEquals(3, result.producers().size());
        LineageProducer orderProducer = result.producers().get(0);
        assertEquals("Order_orderId", orderProducer.varName());
        assertEquals("Long", orderProducer.stdDataType());
        assertTrue(orderProducer.responseJsonPaths().contains("data.createOrder.orderId"));

        // 步骤 1 请求中的 orderId 被替换为 @var 引用
        assertEquals("@var:Order_orderId", s1.request().get("orderId"));
        // 步骤 1 期望落库行：自 PK 变量化、外键沿关系精确映射
        Map<String, Object> expectedRow = result.expectedRows().get(1).get("io.nop.demo.OrderItem").get(0);
        assertEquals("@var:OrderItem_itemId", expectedRow.get("itemId"));
        assertEquals("@var:Order_orderId", expectedRow.get("orderId"));
        assertEquals("A", expectedRow.get("_chgType"));
    }

    @Test
    public void testUuidStringPkProducer() {
        entity("io.nop.demo.User", "userUuid");
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "rest", "req-0");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("userUuid", "7f9d2c4e-1a2b-3c4d-5e6f-708192a3b4c5");
        s0.setCommittedWrites(List.of(write("io.nop.demo.User", "insert", after, null)));
        steps.add(s0);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        assertEquals(1, result.producers().size());
        assertEquals("User_userUuid", result.producers().get(0).varName());
        assertEquals("@var:User_userUuid", result.expectedRows().get(0).get("io.nop.demo.User").get(0).get("userUuid"));
    }

    @Test
    public void testGenericValueNotReplaced() {
        entity("io.nop.demo.Config", "id");
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("id", 10001L);
        s0.setCommittedWrites(List.of(write("io.nop.demo.Config", "insert", after, null)));
        steps.add(s0);

        RecordedStep s1 = step(1, "graphql", "req-1");
        // 分页与金额字段即使值等于 producer 也不得替换；null/boolean 值不消费
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("pageSize", 10001);
        req1.put("amount", 10001L);
        req1.put("flag", true);
        req1.put("nullable", null);
        s1.setRequest(req1);
        steps.add(s1);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        Map<String, Object> replacedReq = s1.request();
        assertEquals(10001, replacedReq.get("pageSize"));
        assertEquals(10001L, replacedReq.get("amount"));
        assertEquals(true, replacedReq.get("flag"));
        assertNull(replacedReq.get("nullable"));
        assertEquals(0, result.ambiguityWarnings().size());
    }

    @Test
    public void testAmbiguityWarningKeepsLiteral() {
        entity("io.nop.demo.Order", "orderId");
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        // 同一步骤内两行产出相同值（同名 propName）：最近因果前置无法区分 → 歧义告警
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orderId", 5001L);
        Map<String, Object> after2 = new LinkedHashMap<>();
        after2.put("orderId", 5001L);
        s0.setCommittedWrites(List.of(
                write("io.nop.demo.Order", "insert", after, null),
                write("io.nop.demo.Order", "insert", after2, null)));
        steps.add(s0);

        RecordedStep s1 = step(1, "graphql", "req-1");
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("mysteryField", 5001L);
        s1.setRequest(req1);
        steps.add(s1);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        assertEquals(5001L, s1.request().get("mysteryField"));
        assertEquals(1, result.ambiguityWarnings().size());
        assertEquals("ambiguous-multi-producer", result.ambiguityWarnings().get(0).get("reason"));
        assertEquals(2, ((List<?>) result.ambiguityWarnings().get(0).get("candidateVarNames")).size());
    }

    @Test
    public void testCausalOrderEnforcedAndNameMatchWins() {
        entity("io.nop.demo.Order", "orderId");
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orderId", 7001L);
        s0.setCommittedWrites(List.of(write("io.nop.demo.Order", "insert", after, null)));
        steps.add(s0);

        // 步骤1 请求同名字段按 FK/实体属性精确匹配（优先级 1）映射到 step0 产出
        RecordedStep s1 = step(1, "graphql", "req-1");
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("orderId", 7001L);
        s1.setRequest(req1);
        Map<String, Object> after2 = new LinkedHashMap<>();
        after2.put("orderId", 7001L);
        s1.setCommittedWrites(List.of(write("io.nop.demo.Order", "insert", after2, null)));
        steps.add(s1);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        assertEquals("@var:Order_orderId", s1.request().get("orderId"));

        // 响应侧允许 <=：本步骤生成值可变量化（最近因果前置即本步骤产出 → 唯一编号变量）
        Map<String, Object> resp1 = new LinkedHashMap<>();
        resp1.put("orderId", 7001L);
        s1.setResponse(resp1);
        new RecordingLineageResolver().resolve(steps, provider);
        assertEquals("@var:Order_orderId_2", s1.response().get("orderId"));
    }

    @Test
    public void testExpectedRowAuditTimeAndDelVersionStarred() {
        entity("io.nop.demo.Order", "orderId");
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("orderId", 9001L);
        before.put("createTime", "2026-12-04T10:00:00");
        before.put("updateTime", "2026-12-04T10:00:00");
        before.put("delVersion", 2);
        before.put("remark", "keep");
        s0.setCommittedWrites(List.of(write("io.nop.demo.Order", "delete", null, before)));
        steps.add(s0);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        Map<String, Object> row = result.expectedRows().get(0).get("io.nop.demo.Order").get(0);
        assertEquals("*", row.get("createTime"));
        assertEquals("*", row.get("updateTime"));
        assertEquals("*", row.get("delVersion"));
        assertEquals("keep", row.get("remark"));
        assertEquals("D", row.get("_chgType"));
    }

    @Test
    public void testCompositePkRowsProduceIndependentProducers() {
        LineageEntityMeta meta = entity("io.nop.demo.Composite", "pkA", "pkB");
        metas.put("io.nop.demo.Composite", meta);
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("pkA", 11001L);
        after.put("pkB", 22002L);
        s0.setCommittedWrites(List.of(write("io.nop.demo.Composite", "insert", after, null)));
        steps.add(s0);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        assertEquals(2, result.producers().size());
        Map<String, Object> row = result.expectedRows().get(0).get("io.nop.demo.Composite").get(0);
        assertEquals("@var:Composite_pkA", row.get("pkA"));
        assertEquals("@var:Composite_pkB", row.get("pkB"));
    }

    @Test
    public void testExplicitVarProducer() {
        List<RecordedStep> steps = new ArrayList<>();
        RecordedStep s0 = step(0, "graphql", "req-0");
        Map<String, Object> explicitVar = new LinkedHashMap<>();
        explicitVar.put("name", "captcha");
        explicitVar.put("value", "a1b2c3d4e5");
        s0.setExplicitVars(List.of(explicitVar));
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("token", "a1b2c3d4e5");
        s0.setResponse(resp);
        steps.add(s0);

        LineageResult result = new RecordingLineageResolver().resolve(steps, provider);
        assertEquals(1, result.producers().size());
        assertEquals("explicit-var", result.producers().get(0).sourceKind());
        assertNotNull(result.producers().get(0).explicitVarName());
    }
}
