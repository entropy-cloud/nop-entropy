/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.equivalence;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Plan 2599 Phase 2 — harness smoke pin: the dual-path harness runs the same
 * declared pipeline end-to-end on both build paths (DataStream DSL vs compiled-model
 * IR launch) and both produce the identical committed sink output.
 */
class TestDualPathEquivalenceHarness {

    @BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private static final String MAP_FILTER_XML = DualPathEquivalenceHarness.streamXml(
            "name=\"harness-smoke\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
            "<transforms>"
                    + "<source id=\"s1\" bean=\"src\"/>"
                    + "<map id=\"m1\"><source>event + \"-m\"</source></map>"
                    + "<filter id=\"f1\"><source>!event.startsWith(\"drop\")</source></filter>"
                    + "<sink id=\"out\" bean=\"snk\"/>"
                    + "</transforms>"
                    + "<edges>"
                    + "<edge id=\"e1\" from=\"s1\" to=\"m1\"/>"
                    + "<edge id=\"e2\" from=\"m1\" to=\"f1\"/>"
                    + "<edge id=\"e3\" from=\"f1\" to=\"out\"/>"
                    + "</edges>");

    @Test
    void harnessRunsBothPathsOnIsolatedEnvironments() throws Exception {
        List<String> input = List.of("a", "drop-1", "b", "c", "drop-2");
        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("src", input)
                .registerSink("snk");

        DualPathEquivalenceHarness.DualPathResult result =
                harness.run("harness-smoke", MAP_FILTER_XML);

        List<Object> expected = List.of("a-m", "b-m", "c-m");
        result.assertOrderedEquals("snk", expected);
        // env isolation: each path ran on its own single-use environment
        assertNotNull(result.envA());
        assertNotNull(result.envB());
    }

    @Test
    void beanInstancesAreRebuiltPerPath() throws Exception {
        // A stateful counter bean: if the harness shared one instance across paths,
        // path B would see the accumulated state and the outputs would diverge.
        java.util.function.Supplier<Object> stateful = () -> {
            final int[] counter = {0};
            return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v + "#" + (++counter[0]);
        };
        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("src", List.of("x", "y"))
                .registerBean("mb", stateful)
                .registerSink("snk");
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"harness-bean-isolation\" version=\"1\"",
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\"/>"
                        + "<map id=\"m1\" bean=\"mb\"/>"
                        + "<sink id=\"out\" bean=\"snk\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"s1\" to=\"m1\"/>"
                        + "<edge id=\"e2\" from=\"m1\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.DualPathResult result = harness.run("bean-isolation", xml);
        result.assertOrderedEquals("snk", List.of("x#1", "y#2"));
    }

    @Test
    void unknownSinkNameFailsWithClearMessage() throws Exception {
        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("src", List.of("x"))
                .registerSink("snk");
        DualPathEquivalenceHarness.DualPathResult result =
                harness.run("unknown-sink", DualPathEquivalenceHarness.streamXml(
                        "name=\"unknown-sink\" version=\"1\"",
                        "<transforms><source id=\"s1\" bean=\"src\"/>"
                                + "<sink id=\"out\" bean=\"snk\"/></transforms>"
                                + "<edges><edge id=\"e1\" from=\"s1\" to=\"out\"/></edges>"));
        assertThrows(AssertionError.class, () -> result.pathA("nosuch"),
                "unregistered sink name must fail loudly, never silently return null");
    }
}
