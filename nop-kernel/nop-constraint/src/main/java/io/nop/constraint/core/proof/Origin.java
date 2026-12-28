/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.api.core.util.Guard;
import io.nop.constraint.model.SourceRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable origin chain entry of a diagnosable/provable node (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6).
 *
 * <p>Chain navigation: {@link #parent()} links a use site to its definition
 * ({@code REF_USE -> parent = REF_DEFINITION}); synthesized nodes link to the node they were
 * derived from ({@code GENERATED}). The chain is acyclic by construction: an entry can only be
 * built with an already-built parent.</p>
 */
public record Origin(OriginRole role, SourceRef source, String nodeId, Origin parent) {

    public Origin {
        Guard.notNull(role, "role");
        Guard.notEmpty(nodeId, "nodeId");
    }

    public static Origin of(OriginRole role, String nodeId) {
        return new Origin(role, null, nodeId, null);
    }

    public static Origin of(OriginRole role, SourceRef source, String nodeId) {
        return new Origin(role, source, nodeId, null);
    }

    /**
     * Returns a copy of this origin with the given parent chain entry.
     */
    public Origin withParent(Origin parent) {
        return new Origin(role, source, nodeId, parent);
    }

    /**
     * The root of the chain (the entry with no parent); this entry when it has no parent.
     */
    public Origin root() {
        Origin current = this;
        while (current.parent != null)
            current = current.parent;
        return current;
    }

    /**
     * The chain from this entry to its root, this entry first. The list is immutable.
     */
    public List<Origin> chain() {
        List<Origin> chain = new ArrayList<>();
        Origin current = this;
        while (current != null) {
            chain.add(current);
            current = current.parent;
        }
        return Collections.unmodifiableList(chain);
    }

    /**
     * True when this entry or any of its ancestors carries the given role.
     */
    public boolean hasRole(OriginRole role) {
        Origin current = this;
        while (current != null) {
            if (current.role == role)
                return true;
            current = current.parent;
        }
        return false;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof Origin other))
            return false;
        return role == other.role && Objects.equals(source, other.source)
                && nodeId.equals(other.nodeId) && Objects.equals(parent, other.parent);
    }

    @Override
    public int hashCode() {
        return Objects.hash(role, source, nodeId, parent);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("Origin[").append(role).append(", nodeId=").append(nodeId);
        if (source != null)
            sb.append(", source=").append(source);
        if (parent != null)
            sb.append(", parent=").append(parent.role).append(':').append(parent.nodeId);
        return sb.append(']').toString();
    }
}
