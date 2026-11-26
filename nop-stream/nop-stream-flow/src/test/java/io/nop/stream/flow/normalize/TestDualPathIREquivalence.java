package io.nop.stream.flow.normalize;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.model.graph.EdgePartitioning;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * WI3 双编译通路互钉（plan 2591 Phase 3 Blocker 修复项）：同一作业的 DSL 声明写法
 * 与程序化 IR 构建写法（design §3.7——DataStream API 降级为 IR 构建器的目标形态）
 * canonical JSON 逐字节相同。DSL → normalize → IR 与 代码 → GraphIRBuilder → IR
 * 是同一语义的两个生产者，产物必须一致——否则指纹（WI4）与差分（WI6）没有共同判据。
 */
class TestDualPathIREquivalence {

    @BeforeAll
    static void initCore() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    /** fraud 风格作业：source → keyBy → window → aggregate → sink（keyBy 顶点形态）。 */
    private static final String DSL_FORM = """
            <stream name="txn" version="0" parallelism="1" watermarkInterval="200">
              <windowingStrategies>
                <strategy strategyId="tumble60" windowFnId="TUMBLE" duration="60s"
                          allowedLateness="0" accumulationMode="DISCARDING" emit="CLOSE"/>
              </windowingStrategies>
              <transforms>
                <source id="src" parallelism="2">
                  <source><![CDATA[ctx.emit(txn)]]></source>
                </source>
                <keyBy id="kb" keyExpr="txn.userId"/>
                <window id="win" strategyRef="tumble60"/>
                <aggregate id="agg" aggregatorRef="sumAmt"/>
                <sink id="out" consistencyCapability="IDEMPOTENT">
                  <source><![CDATA[upsert(event)]]></source>
                </sink>
              </transforms>
              <aggregators>
                <aggregator aggregatorId="sumAmt" fnId="sum" expr="txn.amount"/>
              </aggregators>
              <edges>
                <edge id="e1" from="src" to="kb" partition="FORWARD"/>
                <edge id="e2" from="kb" to="win" partition="FORWARD"/>
                <edge id="e3" from="win" to="agg" partition="FORWARD"/>
                <edge id="e4" from="agg" to="out" partition="FORWARD"/>
              </edges>
            </stream>
            """;

    @Test
    void dslAndProgrammaticFormsProduceIdenticalIR() {
        GraphIR fromDsl = StreamModelNormalizer.normalize(parse(DSL_FORM));

        // keyBy 顶点摊平后：e1 变为 src→win HASH 边（keyExpr=txn.userId）
        GraphIR fromBuilder = new GraphIRBuilder()
                .source("src", s -> {
                    s.setParallelism(2);
                    s.getParams().put("source", "ctx.emit(txn)");
                    s.getParams().put("consistencyCapability", "AT_LEAST_ONCE");
                    s.getParams().put("rateLimitRowsPerSecond", 0L);
                    s.getParams().put("rateLimitBytesPerSecond", 0L);
                    s.getParams().put("maxParallelism", 0);
                    s.setShardable(false);
                    s.getOutputs().add("e1");
                })
                .operator("win", "window", n -> {
                    n.setParallelism(1);
                    n.getInputs().add("e1");
                    n.setInput("e1");
                    n.getOutputs().add("e3");
                    n.setWindow(new io.nop.stream.core.model.graph.WindowSpec());
                    n.getWindow().setType("TUMBLE");
                    n.getWindow().getConfig().put("duration", "60s");
                    n.getWindow().getConfig().put("accumulationMode", "DISCARDING");
                    n.getWindow().setAllowedLatenessMs(0L);
                    n.getWindow().setEmit("CLOSE");
                })
                .operator("agg", "aggregate", n -> {
                    n.setParallelism(1);
                    n.getParams().put("fnId", "sum");
                    n.getParams().put("expr", "txn.amount");
                    n.setInput("e3");
                    n.getOutputs().add("e4");
                })
                .sink("out", s -> {
                    s.getParams().put("source", "upsert(event)");
                    s.getParams().put("consistencyCapability", "IDEMPOTENT");
                    s.getParams().put("maxParallelism", 0);
                    s.setParallelism(1);
                    s.setCommitProtocol("idempotent");
                    s.setInput("e4");
                })
                .stream("e1", "src", "win", s -> {
                    EdgePartitioning p = new EdgePartitioning();
                    p.setType("HASH");
                    p.setKeyExpr("txn.userId");
                    s.setPartitioning(p);
                })
                .stream("e3", "win", "agg", s -> { })
                .stream("e4", "agg", "out", s -> { })
                .build();

        assertEquals(fromBuilder.toCanonicalJson(), fromDsl.toCanonicalJson(),
                "DSL normalize and programmatic GraphIRBuilder must produce byte-identical IR "
                        + "for the same job semantics");
    }

    private XNode parse(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }
}
