/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiler-produced traceability index carried on a canonical {@code ConstraintModel}: maps each
 * diagnosable/provable model node to its stable {@code obligationId} and {@link Origin} chain.
 *
 * <p>Nodes are keyed by identity (the engine reaches the very instances stored in the model), so
 * structurally equal nodes at different model positions keep distinct ids. The index is immutable
 * and read-only; ids are assigned by deterministic ordered traversal
 * ({@link TraceIndexBuilder}), never by hash iteration order. Reachable from the model alone via
 * {@code ConstraintModel.traceIndex()}, because {@code ConstraintEngine.validate(value, model,
 * context)} has no other handle.</p>
 */
public final class TraceIndex {

    /**
     * Trace entry of one model node: the stable semantic id and the origin chain.
     */
    public record Entry(String obligationId, Origin origin) {

        public Entry {
            if (obligationId == null || obligationId.isEmpty())
                throw new IllegalArgumentException("obligationId must not be empty");
            if (origin == null)
                throw new IllegalArgumentException("origin must not be null");
        }
    }

    private static final TraceIndex EMPTY = new TraceIndex(Map.of());

    private final Map<Object, Entry> byNode;

    private TraceIndex(Map<Object, Entry> byNode) {
        Map<Object, Entry> copy = new IdentityHashMap<>();
        copy.putAll(byNode);
        this.byNode = Collections.unmodifiableMap(copy);
    }

    /**
     * The empty index: used by models assembled outside the compiler (engine-only test fixtures);
     * lookups return null per the documented null policy.
     */
    public static TraceIndex empty() {
        return EMPTY;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * The stable obligation id of a model node; null when the node was not traced. Null is a
     * documented policy, not a silent skip: nodes without ids (compiler-assembled models absent,
     * engine-level diagnostics without an owning node) keep null and every producer documents the
     * scenario.
     */
    public String obligationIdOf(Object node) {
        if (node == null)
            return null;
        Entry entry = byNode.get(node);
        return entry == null ? null : entry.obligationId();
    }

    /**
     * The origin chain entry of a model node; null under the same policy as
     * {@link #obligationIdOf(Object)}.
     */
    public Origin originOf(Object node) {
        if (node == null)
            return null;
        Entry entry = byNode.get(node);
        return entry == null ? null : entry.origin();
    }

    /**
     * True when no node is traced.
     */
    public boolean isEmpty() {
        return byNode.isEmpty();
    }

    /**
     * Every assigned obligation id in deterministic (sorted) order; a fresh list per call.
     */
    public List<String> obligationIds() {
        List<String> ids = new ArrayList<>();
        for (Entry entry : byNode.values())
            ids.add(entry.obligationId());
        Collections.sort(ids);
        return ids;
    }

    /**
     * Mutable assembly side of {@link TraceIndex}; used only by the compiler
     * ({@link TraceIndexBuilder}).
     */
    public static final class Builder {

        private final Map<Object, Entry> byNode = new IdentityHashMap<>();

        /**
         * Registers one node. Later registrations of the same node are rejected: each node gets
         * exactly one id.
         */
        public void add(Object node, String obligationId, Origin origin) {
            if (node == null)
                throw new IllegalArgumentException("node must not be null");
            if (byNode.containsKey(node))
                throw new IllegalStateException(
                        "Model node was traced twice: " + origin + " / " + obligationId);
            byNode.put(node, new Entry(obligationId, origin));
        }

        public TraceIndex build() {
            return new TraceIndex(byNode);
        }
    }

    @Override
    public boolean equals(Object o) {
        return this == o;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }

    @Override
    public String toString() {
        List<String> ids = obligationIds();
        return "TraceIndex[nodes=" + ids.size() + ", ids=" + ids + "]";
    }
}
