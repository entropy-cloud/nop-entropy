/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Location of a model element in its source text: file, line, column and optional attr/node id.
 *
 * <p>Distinct from {@link DataPath}, which points into the validated data.</p>
 */
public record SourceRef(String sourcePath, int line, int col, String attr, String nodeId) {

    public static final SourceRef NONE = new SourceRef("", 0, 0, null, null);

    public SourceRef {
        Guard.notNull(sourcePath, "sourcePath");
    }

    public static SourceRef of(String sourcePath, int line, int col) {
        return new SourceRef(sourcePath, line, col, null, null);
    }

    public static SourceRef of(String sourcePath, int line, int col, String attr, String nodeId) {
        return new SourceRef(sourcePath, line, col, attr, nodeId);
    }
}
