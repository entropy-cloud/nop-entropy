/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.Collections;
import java.util.Set;

/**
 * Options for {@link ISchemaDiffProvider#diff}.
 *
 * <p>{@code aspects} names the model aspects to compare (for example {@code "columns"},
 * {@code "indexes"}, {@code "uniqueKeys"}). An empty set means "compare all aspects". An
 * unknown aspect name is a typed input failure, never silently ignored.</p>
 */
public class SchemaDiffOptions {
    /**
     * What to do when the diff detects a model difference that the migration model cannot
     * express (foreign key, sequence, standalone unique key).
     */
    public enum UnsupportedPolicy {
        /**
         * Fail typed on the first out-of-boundary difference. Default.
         */
        FAIL,
        /**
         * Collect out-of-boundary differences as explicit {@link SchemaDiffResult}
         * unsupported entries instead of failing. They stay visible; they are never
         * converted into escape-hatch changes.
         */
        REPORT
    }

    private final Set<String> aspects;
    private final UnsupportedPolicy unsupportedPolicy;

    public SchemaDiffOptions(Set<String> aspects, UnsupportedPolicy unsupportedPolicy) {
        this.aspects = aspects == null ? Collections.emptySet() : Set.copyOf(aspects);
        this.unsupportedPolicy = unsupportedPolicy == null ? UnsupportedPolicy.FAIL : unsupportedPolicy;
    }

    /**
     * Full-aspect comparison with {@link UnsupportedPolicy#FAIL}.
     */
    public static SchemaDiffOptions defaultOptions() {
        return new SchemaDiffOptions(Collections.emptySet(), UnsupportedPolicy.FAIL);
    }

    /**
     * @return aspect names to compare; empty means all aspects. Never {@code null}.
     */
    public Set<String> getAspects() {
        return aspects;
    }

    public UnsupportedPolicy getUnsupportedPolicy() {
        return unsupportedPolicy;
    }
}
