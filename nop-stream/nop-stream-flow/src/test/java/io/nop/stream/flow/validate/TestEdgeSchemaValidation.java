package io.nop.stream.flow.validate;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.flow.builder.InMemoryBeanFunctionResolver;
import io.nop.stream.flow.builder.StreamModelDslBuilder;
import io.nop.xlang.xdsl.DslModelParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 (graph-ir roadmap): adjacent edge schema compatibility is validated at
 * build time — 「有 schema 才校验」; incompatible schemas fail typed with the
 * edges/transform anchored; a dangling schema id fails fast; a pipeline without
 * schema declarations is untouched (all other corpus tests stay green).
 */
class TestEdgeSchemaValidation {

    private static final InMemoryBeanFunctionResolver BEANS = makeBeans();

    private static InMemoryBeanFunctionResolver makeBeans() {
        return new InMemoryBeanFunctionResolver()
                .register("srcFn", new io.nop.stream.core.common.functions.source.SourceFunction<Object>() {
                    @Override
                    public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<Object> ctx) {
                    }

                    @Override
                    public void cancel() {
                    }
                })
                .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>)
                        event -> { });
    }

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private static StreamModel parse(String xml) {
        XNode node = XNode.parse(xml);
        return (StreamModel) new DslModelParser().parseFromNode(node);
    }

    private static final String HEAD = """
            <stream xmlns:x="/nop/schema/xdsl.xdef" x:schema="/nop/schema/stream/stream.xdef" name="edge-schema" version="1">
              <schemas>
                <schema id="s1"><fields>
                  <field name="a" type="string"/><field name="b" type="bigint"/>
                </fields></schema>
                <schema id="s2"><fields>
                  <field name="a" type="string"/><field name="b" type="int"/>
                </fields></schema>
                <schema id="s3"><fields>
                  <field name="a" type="string"/>
                </fields></schema>
                <schema id="s4"><fields>
                  <field name="a" type="string"/><field name="b" type="bigint"/><field name="c" type="double"/>
                </fields></schema>
              </schemas>
              <transforms>
                <source id="src" bean="srcFn"/>
                <map id="m1"><source>return event;</source></map>
                <sink id="out" bean="sinkFn"/>
              </transforms>
              <edges>
                <edge id="e1" from="src" to="m1" schema="S_IN"/>
                <edge id="e2" from="m1" to="out" schema="S_OUT"/>
              </edges>
            </stream>
            """;

    private static String model(String inSchema, String outSchema) {
        return HEAD.replace("S_IN", inSchema).replace("S_OUT", outSchema);
    }

    @Test
    void incompatibleAdjacentSchemasFailTypedWithAnchor() {
        StreamModel m = parse(model("s1", "s2"));
        var e = assertThrows(StreamException.class,
                () -> StreamModelDslBuilder.of(m, BEANS).build());
        String msg = String.valueOf(e);
        assertTrue(msg.contains("e1") && msg.contains("e2") && msg.contains("m1"),
                "fail-fast must anchor the edge pair and the shared transform: " + msg);
    }

    @Test
    void missingDownstreamFieldFailsWithFieldName() {
        StreamModel m = parse(model("s4", "s3"));
        // s4 has b,c; s3 lacks b — the first missing field is named
        var e = assertThrows(StreamException.class,
                () -> StreamModelDslBuilder.of(m, BEANS).build());
        assertTrue(String.valueOf(e).contains("b"),
                "the missing field must be named in the error: " + e);
    }

    @Test
    void compatibleSchemasBuildCleanly() {
        StreamModel m = parse(model("s1", "s4"));
        // s1 ⊆ s4: every upstream field exists downstream with the same type —
        // extra downstream fields are allowed (the downstream projects/enriches)
        StreamModelDslBuilder.of(m, BEANS).build();
    }

    @Test
    void oneSidedDeclarationSkipsValidation() {
        // 「有 schema 才校验」: only one edge declares → no check, builds fine
        StreamModel m = parse(model("s1", "s2")
                .replace(" schema=\"s2\"", ""));
        StreamModelDslBuilder.of(m, BEANS).build();
    }

    @Test
    void danglingSchemaIdFailsFastWithEdgeAnchor() {
        StreamModel m = parse(model("s1", "nope"));
        var e = assertThrows(StreamException.class,
                () -> StreamModelDslBuilder.of(m, BEANS).build());
        assertTrue(String.valueOf(e).contains("e2") && String.valueOf(e).contains("nope"),
                "dangling schema ref must anchor the edge: " + e);
    }

    @Test
    void validatorDirectlyEnforcesTheSharedContract() {
        // the IR launch compiled-model entry calls exactly this validator —
        // the same fail-fast contract holds off the builder path
        StreamModel m = parse(model("s1", "s2"));
        var e = assertThrows(StreamException.class, () -> StreamEdgeSchemaValidator.validate(m));
        assertTrue(String.valueOf(e).contains("e1"), "anchored: " + e);
    }
}
