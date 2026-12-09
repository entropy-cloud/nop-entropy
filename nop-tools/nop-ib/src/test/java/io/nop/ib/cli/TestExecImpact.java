package io.nop.ib.cli;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The outcome classifier that turns per-module reports into the run-level
 * fast-path / maven-delegation / fallback fact the telemetry records.
 */
class TestExecImpact {

    private static Map<String, Object> mod(String name, String kind) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("module", name);
        if (kind != null)
            m.put("kind", kind);
        return m;
    }

    @Test
    void allForkModulesIsFastPath() {
        Map<String, Object> s = ExecImpact.summarize(
                List.of(mod("a", "junit-fork"), mod("b", "cached-up-to-date")), false);
        assertEquals("fast-path", s.get("outcome"));
        assertEquals(1L, ((Number) s.get("modulesFast")).longValue());
        assertEquals(1L, ((Number) s.get("modulesNoWork")).longValue());
        assertEquals(0L, ((Number) s.get("modulesDelegated")).longValue());
    }

    @Test
    void mavenKindModuleMakesTheRunADelegation() {
        Map<String, Object> s = ExecImpact.summarize(
                List.of(mod("a", "junit-fork"), mod("b", "maven-module(model-stale)")), false);
        assertEquals("maven-delegation", s.get("outcome"));
        assertEquals(1L, ((Number) s.get("modulesFast")).longValue());
        assertEquals(1L, ((Number) s.get("modulesDelegated")).longValue());
        assertEquals(List.of("b"), s.get("delegatedModules"));
    }

    @Test
    void mavenRebuiltCompileModuleIsADelegation() {
        Map<String, Object> rebuilt = mod("c", null);
        rebuilt.put("mavenRebuilt", List.of("c"));
        Map<String, Object> s = ExecImpact.summarize(
                List.of(mod("a", "junit-fork"), rebuilt), false);
        assertEquals("maven-delegation", s.get("outcome"));
    }

    @Test
    void runFallbackForcesFallbackOutcome() {
        // even if the per-module reports look fast, a plan-level fallback wins
        Map<String, Object> s = ExecImpact.summarize(
                List.of(mod("a", "junit-fork")), true);
        assertEquals("fallback", s.get("outcome"));
    }

    @Test
    void skippedModulesAreNoWorkNotFastPath() {
        Map<String, Object> s = ExecImpact.summarize(
                List.of(mod("a", "skipped"), mod("b", "junit-fork")), false);
        assertEquals(1L, ((Number) s.get("modulesNoWork")).longValue());
        assertEquals(1L, ((Number) s.get("modulesFast")).longValue());
    }
}
