package io.nop.stream.flow.assembly;

import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.JobAssembly;
import io.nop.stream.core.assembly.OperatorProvider;
import io.nop.stream.core.assembly.StreamJobBuilder;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.flow.builder.SideOutputTapOperator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-D3: flow-level kind resolvers plug into {@link StreamJobBuilder} — the
 * sideOutput tap resolves with its tag and compiled XPL condition; an invalid
 * condition fails typed at assembly (No-Silent-No-Op).
 */
class TestFlowKindResolvers {

    private static StreamJobBuilder builder(GraphIRBuilder b) {
        AssemblyContext ctx = new AssemblyContext(
                new AssemblyContext.FunctionResolver() {
                    @Override
                    public Object resolve(String ref, Class<?> expectedType) {
                        throw new IllegalArgumentException("no binding for " + ref);
                    }
                });
        return new StreamJobBuilder(b.build(), ctx)
                .registerKindResolver("sideOutput",
                        FlowKindResolvers.flowResolvers().get("sideOutput"));
    }

    @Test
    void sideOutputNodeResolvesThroughTheFlowResolver() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("tap1", "sideOutput", n -> {
            n.getParams().put("tag", "alerts");
            n.getParams().put("condition", "event.value != null");
        });
        StreamJobBuilder builder = builder(b);
        JobAssembly assembly = builder.assemble();
        OperatorProvider provider = assembly.node("tap1").getProvider();
        assertNotNull(provider);
        Object operator = provider.setup(SubtaskCtx.anonymous());
        assertTrue(operator instanceof SideOutputTapOperator,
                "the resolved provider constructs the flow tap operator");
    }

    @Test
    void invalidSideOutputConditionFailsTypedAtAssembly() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("tap2", "sideOutput", n -> {
            n.getParams().put("tag", "alerts");
            n.getParams().put("condition", "this is not (valid xpl");
        });
        StreamException e = assertThrows(StreamException.class,
                () -> builder(b).assemble(),
                "an invalid condition expression fails typed at assembly");
        assertTrue(String.valueOf(e.getMessage()).contains("not a valid expression"));
    }
}
