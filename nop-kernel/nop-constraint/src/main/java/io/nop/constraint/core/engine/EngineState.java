/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema;
import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.Disposition;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.core.proof.TraceIndex;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mutable per-validation state: diagnostics with dedup, limits bookkeeping (depth counter, one-shot
 * deadline, FAIL_FAST early stop) and lookup maps built once from the canonical model. No state is
 * shared across validations and nothing is stored in ThreadLocals, keeping the engine pure.
 */
final class EngineState {

    // Stable engine diagnostic codes (runtime only; compile errors use ConstraintCompileError).
    static final String CODE_CHECK = "nop.constraint.check";
    static final String CODE_ANY_OF = "nop.constraint.anyOf";
    static final String CODE_EXACTLY_ONE = "nop.constraint.exactlyOne";
    static final String CODE_NOT = "nop.constraint.not";
    static final String CODE_CASES = "nop.constraint.cases";
    static final String CODE_SIZE = "nop.constraint.size";
    static final String CODE_UNIQUE = "nop.constraint.unique";
    static final String CODE_UNIQUE_KEY_MISSING = "nop.constraint.unique.keyMissing";
    static final String CODE_SORTED = "nop.constraint.sorted";
    static final String CODE_SORTED_COMPARATOR = "nop.constraint.sorted.comparator";
    static final String CODE_DISTINCT = "nop.constraint.distinct";
    static final String CODE_COLLECTION_TYPE = "nop.constraint.collection.type";
    static final String CODE_OPAQUE_COMPILE = "nop.constraint.opaque.compile";
    static final String CODE_OPAQUE_EVAL = "nop.constraint.opaque.eval";
    static final String CODE_LIMIT_DEPTH = "nop.constraint.limit.depth";
    static final String CODE_LIMIT_TIMEOUT = "nop.constraint.limit.timeout";
    static final String CODE_SCHEMA_UNRESOLVED = "nop.constraint.schema.unresolved";
    static final String CODE_REF_MISSING = "nop.constraint.ref.missing";
    static final String CODE_FOCUS_TYPE = "nop.constraint.focus.type";
    static final String CODE_FACT_NO_RESOLVER = "nop.constraint.fact.noResolver";
    static final String CODE_FACT_UNKNOWN = "nop.constraint.fact.unknown";

    final ConstraintValidationContext ctx;
    final ConstraintModel model;
    final IConstraintSchema schema;
    // WI8 traceability: node -> obligationId map produced by the compiler; empty (never null)
    // for models assembled outside the compiler, in which case node-owned diagnostics keep a
    // null obligationId per the documented policy.
    final TraceIndex trace;
    final boolean asyncMode;
    final long deadlineNanos;

    private final List<ConstraintDiagnostic> diagnostics = new ArrayList<>();
    private final Set<String> dedupKeys = new HashSet<>();
    private final Map<String, ConstraintSet> sets = new LinkedHashMap<>();
    private final Map<String, ConstraintDerivedProperty> derivedByName = new HashMap<>();
    private final Set<String> activeDerived = new HashSet<>();
    private final Set<String> activeRefSets = new HashSet<>();

    private final int[] ruleCounts = new int[io.nop.constraint.model.RuleResult.values().length];

    private Object rootValue;
    private int depth;
    private int errorCount;
    private boolean stopped;
    private boolean timedOut;

    private EngineState(ConstraintModel model, ConstraintValidationContext ctx, boolean asyncMode,
                        IConstraintSchema schema) {
        this.model = model;
        this.ctx = ctx;
        this.asyncMode = asyncMode;
        this.schema = schema;
        this.trace = model.traceIndex();
        long timeoutMillis = ctx.limits().timeoutMillis();
        this.deadlineNanos = timeoutMillis > 0 ? System.nanoTime() + timeoutMillis * 1_000_000L : 0L;
        for (ConstraintSet set : model.constraintSets())
            sets.put(set.id(), set);
        for (ConstraintDerivedProperty derived : model.derivedProperties())
            derivedByName.put(derived.name(), derived);
    }

    /**
     * Creates engine state with the schema resolved once per validation: a null model schema
     * reference uses the plain-object schema; a non-null reference without a resolver is a fail-fast
     * configuration error signalled by {@link #schemaFailed()} plus the schema diagnostic.
     */
    static EngineState create(ConstraintModel model, ConstraintValidationContext ctx, boolean asyncMode) {
        IConstraintSchema schema;
        if (model.schema() == null) {
            schema = PlainObjectConstraintSchema.instance();
        } else if (ctx.schemaResolver() == null) {
            schema = null;
        } else {
            schema = ctx.schemaResolver().apply(model.schema());
        }
        EngineState state = new EngineState(model, ctx, asyncMode, schema);
        if (schema == null)
            state.addInfoDiagnostic(CODE_SCHEMA_UNRESOLVED, "Schema reference cannot be resolved",
                    Map.of("schema", String.valueOf(model.schema())));
        return state;
    }

    /**
     * The validated root value ({@code $root}); set once per validation before evaluation starts.
     */
    void setRootValue(Object rootValue) {
        this.rootValue = rootValue;
    }

    Object rootValue() {
        return rootValue;
    }

    boolean schemaFailed() {
        return schema == null;
    }

    IPropertyResolver propertyResolver() {
        return ctx.propertyResolver();
    }

    ConstraintSet findSet(String setId) {
        return sets.get(setId);
    }

    ConstraintDerivedProperty findDerived(String name) {
        return derivedByName.get(name);
    }

    boolean enterDerived(String name) {
        return activeDerived.add(name);
    }

    void exitDerived(String name) {
        activeDerived.remove(name);
    }

    boolean enterRefSet(String setId) {
        return activeRefSets.add(setId);
    }

    void exitRefSet(String setId) {
        activeRefSets.remove(setId);
    }

    void countRule(io.nop.constraint.model.RuleResult result) {
        ruleCounts[result.ordinal()]++;
    }

    String summary() {
        return "satisfied=" + ruleCounts[io.nop.constraint.model.RuleResult.SATISFIED.ordinal()]
                + ", violated=" + ruleCounts[io.nop.constraint.model.RuleResult.VIOLATED.ordinal()]
                + ", unknown=" + ruleCounts[io.nop.constraint.model.RuleResult.UNKNOWN.ordinal()]
                + ", notApplicable=" + ruleCounts[io.nop.constraint.model.RuleResult.NOT_APPLICABLE.ordinal()];
    }

    /**
     * Yield-point guard executed before every rule node, boolean-expression node and element
     * iteration. Returns false (and the caller must return UNKNOWN) when the FAIL_FAST error budget
     * is exhausted, the deadline has passed, or the depth limit is exceeded.
     */
    boolean beginNode() {
        if (stopped)
            return false;
        if (deadlineNanos > 0 && System.nanoTime() >= deadlineNanos) {
            if (!timedOut) {
                timedOut = true;
                addInfoDiagnostic(CODE_LIMIT_TIMEOUT, "Validation timeout exceeded",
                        Map.of("timeoutMillis", ctx.limits().timeoutMillis()));
            }
            return false;
        }
        depth++;
        if (depth > ctx.limits().maxDepth()) {
            depth--;
            addInfoDiagnostic(CODE_LIMIT_DEPTH, "Maximum evaluation depth exceeded",
                    Map.of("maxDepth", ctx.limits().maxDepth()));
            return false;
        }
        return true;
    }

    void endNode() {
        depth--;
    }

    /**
     * Element-level yield check for quantifier/ForEach/aggregate loops; true when iteration may
     * continue.
     */
    boolean canContinue() {
        return beginNode();
    }

    void elementDone() {
        endNode();
    }

    void markStopped() {
        stopped = true;
    }

    boolean isStopped() {
        return stopped;
    }

    /**
     * Adds an informational diagnostic (UNKNOWN causes, limit hits, ref errors). Deduplicated by the
     * same key but not counted against maxErrors.
     */
    void addInfoDiagnostic(String code, String message, Map<String, Object> params) {
        addDiagnostic(ConstraintModelsBridge.diagnostic(code, message, params, DataPath.NONE));
    }

    void addInfoDiagnostic(String code, String message, Map<String, Object> params, String dataPath) {
        addDiagnostic(ConstraintModelsBridge.diagnostic(code, message, params, DataPath.of(dataPath)));
    }

    private boolean addDiagnostic(ConstraintDiagnostic diagnostic) {
        String key = (diagnostic.obligationId() == null ? "\u0000" : "\u0001" + diagnostic.obligationId())
                + "\u0000" + diagnostic.dataPath().value() + "\u0000" + diagnostic.code();
        if (!dedupKeys.add(key))
            return false;
        diagnostics.add(diagnostic);
        return true;
    }

    /**
     * Sorts collected diagnostics by the deterministic order (severity descending, dataPath, code,
     * obligationId with the null bucket first) and freezes the list.
     */
    List<ConstraintDiagnostic> finishDiagnostics() {
        List<ConstraintDiagnostic> sorted = new ArrayList<>(diagnostics);
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.severity().ordinal(), b.severity().ordinal());
            if (cmp != 0)
                return cmp;
            cmp = a.dataPath().value().compareTo(b.dataPath().value());
            if (cmp != 0)
                return cmp;
            cmp = a.code().compareTo(b.code());
            if (cmp != 0)
                return cmp;
            String oa = a.obligationId();
            String ob = b.obligationId();
            if (oa == null && ob == null)
                return 0;
            if (oa == null)
                return -1;
            if (ob == null)
                return 1;
            return oa.compareTo(ob);
        });
        return List.copyOf(sorted);
    }

    SourceRef modelSource() {
        return model.source() == null ? SourceRef.NONE : model.source();
    }

    /**
     * Creates a violation diagnostic and counts it against the maxErrors budget (FAIL_FAST stops
     * once the budget is exhausted). Violations travel up with their rule outcomes; the final
     * dedup/sort pass at the root applies the deterministic order.
     */
    ConstraintDiagnostic violation(String code, String message, Map<String, Object> params, String dataPath,
                                   List<ConstraintDiagnostic> causes) {
        return violation(code, message, params, dataPath, causes, null);
    }

    /**
     * Node-aware violation creation (WI8): the obligationId of the owning rule node is resolved
     * from the model trace index. Engine-level diagnostics without an owning model node (limit
     * hits, schema resolution, missing refs — see {@link #addInfoDiagnostic}) legitimately keep a
     * null obligationId; this is a documented policy, not a silent skip.
     */
    ConstraintDiagnostic violation(String code, String message, Map<String, Object> params, String dataPath,
                                   List<ConstraintDiagnostic> causes, Object node) {
        return violation(code, message, params, dataPath, causes, node,
                ConstraintSeverity.ERROR, null);
    }

    /**
     * Violation creation with authored metadata (roadmap WI13): the diagnostic of a Check with
     * authored declarations carries the authored code/messageKey/severity/constraintId. A null
     * severity keeps the engine default ERROR; a null constraintId keeps the current fallback
     * behavior (no constraint id on the diagnostic).
     */
    ConstraintDiagnostic violation(String code, String messageKey, Map<String, Object> params,
                                   String dataPath, List<ConstraintDiagnostic> causes, Object node,
                                   ConstraintSeverity severity, String constraintId) {
        String obligationId = node == null ? null : trace.obligationIdOf(node);
        ConstraintDiagnostic diagnostic = ConstraintModelsBridge.diagnostic(code, messageKey, params,
                severity == null ? ConstraintSeverity.ERROR : severity,
                DataPath.of(dataPath), modelSource(), constraintId, obligationId,
                causes, Disposition.EVALUATED);
        errorCount++;
        if (ctx.collectionStrategy() == ConstraintValidationContext.CollectionStrategy.FAIL_FAST
                && errorCount >= ctx.limits().maxErrors())
            stopped = true;
        return diagnostic;
    }

    /**
     * Narrow assembly seam over the package-private canonical factories (see
     * {@code ConstraintModels}).
     */
    private static final class ConstraintModelsBridge {
        static ConstraintDiagnostic diagnostic(String code, String message, Map<String, Object> params,
                                               DataPath dataPath) {
            return io.nop.constraint.model.ConstraintModels.diagnosticOf(code, message, params,
                    ConstraintSeverity.ERROR, dataPath, SourceRef.NONE, null, null, List.of(),
                    Disposition.EVALUATED);
        }

        static ConstraintDiagnostic diagnostic(String code, String message, Map<String, Object> params,
                                               ConstraintSeverity severity, DataPath dataPath,
                                               SourceRef source, String constraintId, String obligationId,
                                               List<ConstraintDiagnostic> causes, Disposition disposition) {
            return io.nop.constraint.model.ConstraintModels.diagnosticOf(code, message, params, severity,
                    dataPath, source, constraintId, obligationId, causes, disposition);
        }
    }

}
