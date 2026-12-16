package io.nop.ib.cli;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Execution-impact facts for one run — the field set an ib-effectiveness audit
 * greps for. Answers <em>how much of this run did ib own, and how much did Maven?</em>
 *
 * <p>Three run-level outcomes (mutually exclusive):
 * <ul>
 *   <li><b>fast-path</b> — every planned module's products came from ib itself
 *       (incremental javac, fork JUnit, cache hit). Only these prove ib is earning
 *       its keep.</li>
 *   <li><b>maven-delegation</b> — Maven ran, but inside an ib run: compile modules
 *       Maven rebuilt on the fast path ({@code mavenRebuilt}), a model-stale module
 *       test, or surefire inside the ib test path. Instrinsically slower than the
 *       pure fast path but the invocation is still ib's.</li>
 *   <li><b>fallback</b> — the run as a whole lost the fast path and delegated to
 *       Maven ({@code plan.requiresMavenFallback()} for compile/test/check) or was a
 *       {@code mvn} passthrough. These are where ib is <em>not</em> effective.</li>
 * </ul>
 *
 * <p>The classification lives here rather than inside {@link RunLog} so the schema
 * (the exact JSON keys an audit greps) is pinned by a unit test.
 */
final class ExecImpact {

    /** {@link #outcomeOf(Map)} value: ib produced the result itself. */
    static final String OUTCOME_FAST = "fast-path";
    /** {@link #outcomeOf(Map)} value: real Maven ran, but inside the ib run. */
    static final String OUTCOME_DELEGATED = "maven-delegation";
    /** {@link #outcomeOf(Map)} value: the whole run fell back to Maven. */
    static final String OUTCOME_FALLBACK = "fallback";

    private ExecImpact() {
    }

    /**
     * Per-stage outcome from the run-level result map (compile: {@code compile}
     * sub-map from {@link io.nop.ib.compile.IncrementalCompileExecutor.CompileOutcome#toMap()};
     * test/check: the nested {@code test} map from the report). A stage map carries
     * {@code mavenRebuilt} (compile) or {@code kind} (per-module test report); see
     * {@link #outcomeOf(String, List)} for the list form.
     *
     * @return one of {@link #OUTCOME_FAST}, {@link #OUTCOME_DELEGATED}.
     */
    static String outcomeOf(Map<String, Object> stage) {
        if (stage != null) {
            Object rebuilt = stage.get("mavenRebuilt");
            if (rebuilt instanceof Collection<?> c && !c.isEmpty())
                return OUTCOME_DELEGATED;
            if (rebuilt instanceof String s && !s.isBlank())
                return OUTCOME_DELEGATED;
            Object kind = stage.get("kind");
            if (kind != null && String.valueOf(kind).startsWith("maven"))
                return OUTCOME_DELEGATED;
        }
        return OUTCOME_FAST;
    }

    /**
     * Aggregates the per-module report maps (what {@link RunLog#module} receives)
     * into counts. A module is delegated when {@code mavenRebuilt} is non-empty
     * (compile) or its test {@code kind} starts with {@code maven-} (test); a
     * {@code skipped}/cached module counts under {@code modulesNoWork}.
     *
     * @param modules      per-module report maps, may be null
     * @param runFallback  whether {@code plan.requiresMavenFallback()} held for
     *                     the run (compile/test/check) or this was an {@code mvn}
     *                     passthrough — forces {@code outcome=fallback}
     */
    static Map<String, Object> summarize(List<Map<String, Object>> modules, boolean runFallback) {
        int fast = 0, delegated = 0, noWork = 0;
        Set<String> fastModules = new LinkedHashSet<>();
        Set<String> delegatedModules = new LinkedHashSet<>();
        if (modules != null) {
            for (Map<String, Object> m : modules) {
                String mod = String.valueOf(m.getOrDefault("module", "?"));
                Object rebuilt = m.get("mavenRebuilt");
                boolean mavenRebuilt = (rebuilt instanceof Collection<?> c && !c.isEmpty())
                        || (rebuilt instanceof String s && !s.isBlank());
                Object kindObj = m.get("kind");
                String kind = kindObj == null ? "" : String.valueOf(kindObj);
                if (mavenRebuilt || kind.startsWith("maven")) {
                    delegated++;
                    delegatedModules.add(mod);
                } else if ("skipped".equals(kind) || kind.startsWith("cached-")) {
                    noWork++;
                } else {
                    fast++;
                    fastModules.add(mod);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("outcome", runFallback ? OUTCOME_FALLBACK
                : (delegated > 0 ? OUTCOME_DELEGATED : OUTCOME_FAST));
        out.put("modulesFast", fast);
        out.put("modulesDelegated", delegated);
        out.put("modulesNoWork", noWork);
        out.put("fastModules", new ArrayList<>(fastModules));
        out.put("delegatedModules", new ArrayList<>(delegatedModules));
        return out;
    }

    /** Helper for callers that already have the per-stage outcome string. */
    static Map<String, Object> summarize(String stageOutcome, List<String> delegatedModules) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("outcome", stageOutcome);
        out.put("modulesFast", 0);
        out.put("modulesDelegated", delegatedModules == null ? 0 : delegatedModules.size());
        out.put("modulesNoWork", 0);
        out.put("fastModules", new ArrayList<>());
        out.put("delegatedModules", delegatedModules == null ? new ArrayList<>() : new ArrayList<>(delegatedModules));
        return out;
    }
}
