/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * A metadata value with explicit three-value availability
 * ({@link MetaAvailability}). A value is only present when the availability is
 * {@code AVAILABLE}; callers must branch on availability, never treat a missing value as
 * a factual "none".
 */
public final class MetaValue<T> {
    private final MetaAvailability availability;
    private final T value;

    private MetaValue(MetaAvailability availability, T value) {
        this.availability = availability;
        this.value = value;
    }

    public static <T> MetaValue<T> of(T value) {
        if (value == null)
            throw new IllegalArgumentException("AVAILABLE meta value must not be null");
        return new MetaValue<>(MetaAvailability.AVAILABLE, value);
    }

    public static <T> MetaValue<T> notAvailable() {
        return new MetaValue<>(MetaAvailability.NOT_AVAILABLE, null);
    }

    public static <T> MetaValue<T> unknown() {
        return new MetaValue<>(MetaAvailability.UNKNOWN, null);
    }

    public MetaAvailability getAvailability() {
        return availability;
    }

    /**
     * @return the value; non-null only when {@link #getAvailability()} is
     * {@code AVAILABLE}.
     */
    public T getValue() {
        return value;
    }
}
