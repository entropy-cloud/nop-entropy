/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.proof.Origin;
import io.nop.constraint.core.proof.OriginRole;
import io.nop.constraint.model.SourceRef;

import java.util.Objects;

/**
 * Provenance of one projected DTO field (roadmap WI9 pinned decision): a side-map entry
 * {@code DTO field -> (fieldName, sourcePath)} — the provenance is deliberately NOT carried as
 * value-tree entries, which the constraint engine would misread as DTO fields.
 */
public record ProjectionProvenance(String fieldName, String sourcePath) {

    public ProjectionProvenance {
        if (fieldName == null || fieldName.isEmpty())
            throw new IllegalArgumentException("fieldName must not be empty");
        if (sourcePath == null)
            sourcePath = "";
    }

    /**
     * The traceability origin of this projection field: {@code Origin(PROJECTION, nodeId=<field>)}.
     */
    public Origin origin(SourceRef source) {
        return new Origin(OriginRole.PROJECTION, source == null ? SourceRef.NONE : source,
                fieldName, null);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProjectionProvenance other))
            return false;
        return fieldName.equals(other.fieldName) && sourcePath.equals(other.sourcePath);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fieldName, sourcePath);
    }

    @Override
    public String toString() {
        return "ProjectionProvenance[field=" + fieldName + ", sourcePath=" + sourcePath + "]";
    }
}
