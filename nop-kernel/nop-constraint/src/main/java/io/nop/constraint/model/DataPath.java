/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Runtime data path of a diagnostic, for example {@code items[2].sku}.
 *
 * <p>This is the path into the validated data; it is deliberately distinct from {@link SourceRef},
 * which points into the model source text.</p>
 */
public record DataPath(String value) {

    public static final DataPath NONE = new DataPath("");

    public DataPath {
        Guard.notNull(value, "value");
    }

    public static DataPath of(String value) {
        return new DataPath(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
