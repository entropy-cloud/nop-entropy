/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.transformation;

import io.nop.stream.core.datastream.DataStream;
import io.nop.stream.core.datastream.DataStreamImpl;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6: unit tests for the {@link UnionTransformation} and the {@code DataStream.union}
 * API, plus the StreamGraph-level union branch (union node + one StreamEdge per input)
 * and the duplicate stream-id disambiguation for self-union topologies.
 */
public class TestUnionTransformation {

    @Test
    public void testUnionApiBuildsUnionTransformationWithAllInputs() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();

        DataStream<Integer> s1 = env.fromElements(1, 2);
        DataStream<Integer> s2 = env.fromElements(3, 4);

        DataStream<Integer> merged = s1.union(s2);

        Transformation<?> transform = ((DataStreamImpl<Integer>) merged).getTransformation();
        assertTrue(transform instanceof UnionTransformation,
                "union() must produce a UnionTransformation, got " + transform.getClass().getName());
        UnionTransformation<?> union = (UnionTransformation<?>) transform;
        assertEquals(2, union.getUnionInputs().size());
        assertEquals(2, union.getInputs().size());
        assertSame(((DataStreamImpl<Integer>) s1).getTransformation(), union.getUnionInputs().get(0));
        assertSame(((DataStreamImpl<Integer>) s2).getTransformation(), union.getUnionInputs().get(1));
    }

    @Test
    public void testUnionWithNoArgumentsFailsFast() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        // The varargs form accepts an empty array — must be rejected, not merged as zero.
        StreamException e = assertThrows(StreamException.class,
                () -> env.<Integer>fromElements(1).union(new DataStream[0]));
        assertEquals(NopStreamErrors.ERR_STREAM_INVALID_ARG.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testUnionWithNullElementFailsFast() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        StreamException e = assertThrows(StreamException.class,
                () -> env.<Integer>fromElements(1).union((DataStream<Integer>) null));
        assertEquals(NopStreamErrors.ERR_STREAM_INVALID_ARG.getErrorCode(), e.getErrorCode());
    }

    /**
     * WI6 S-E2: the union IR face — one union node with one incoming edge per
     * input (the compiler's unionTargets keeps every JobEdge; the zero-match bug
     * this pins is guarded there).
     */
    @Test
    public void testIrUnionNodeWithPerInputEdges() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();

        DataStream<Integer> merged = env.fromElements(1, 2).union(env.fromElements(3, 4));

        var ir = env.apiIr().ir();
        long unionNodes = ir.getOperators().stream()
                .filter(n -> "union".equals(n.getKind())).count();
        assertEquals(1, unionNodes, "exactly one union node expected");
        var unionId = ir.getOperators().stream()
                .filter(n -> "union".equals(n.getKind())).findFirst().orElseThrow().getId();
        long edgesIntoUnion = ir.getStreams().stream()
                .filter(st -> unionId.equals(st.getToOperator())).count();
        assertEquals(2, edgesIntoUnion, "union node must have one stream per input");
    }

    /**
     * WI6 S-E2: self-union keeps two distinct incoming streams on the union node
     * (the legacy face pinned distinct stream registry entries; the IR face pins
     * two edges into the union node — the compile keeps both JobEdges).
     */
    @Test
    public void testSelfUnionKeepsBothIncomingStreams() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        DataStream<Integer> single = env.fromElements(1, 2);

        DataStream<Integer> merged = single.union(single);

        var ir = env.apiIr().ir();
        var unionId = ir.getOperators().stream()
                .filter(n -> "union".equals(n.getKind())).findFirst().orElseThrow().getId();
        long edges = ir.getStreams().stream()
                .filter(st -> unionId.equals(st.getToOperator())).count();
        assertEquals(2, edges, "self-union must keep two distinct incoming streams");
    }
}
