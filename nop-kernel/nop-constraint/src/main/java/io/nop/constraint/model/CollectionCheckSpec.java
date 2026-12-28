/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Closed set of collection-level check specs: {@code Size | Unique | Sorted | Distinct}.
 *
 * <p>{@code CollectionCheck} on a missing/null collection is {@code NOT_APPLICABLE}, on a
 * non-collection {@code UNKNOWN}. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 6.</p>
 */
public sealed interface CollectionCheckSpec permits CollectionCheckSpec.Size,
        CollectionCheckSpec.Unique, CollectionCheckSpec.Sorted, CollectionCheckSpec.Distinct {

    CollectionCheckKind kind();

    final class Size implements CollectionCheckSpec {

        private final Integer minSize;
        private final Integer maxSize;

        Size(Integer minSize, Integer maxSize) {
            this.minSize = minSize;
            this.maxSize = maxSize;
            if (minSize != null && maxSize != null && minSize > maxSize)
                throw new IllegalArgumentException("Size minSize must not be greater than maxSize: "
                        + minSize + " > " + maxSize);
        }

        static Size of(Integer minSize, Integer maxSize) {
            return new Size(minSize, maxSize);
        }

        public Integer minSize() {
            return minSize;
        }

        public Integer maxSize() {
            return maxSize;
        }

        @Override
        public CollectionCheckKind kind() {
            return CollectionCheckKind.SIZE;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Size))
                return false;
            Size other = (Size) o;
            return java.util.Objects.equals(minSize, other.minSize)
                    && java.util.Objects.equals(maxSize, other.maxSize);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(minSize, maxSize);
        }

        @Override
        public String toString() {
            return "Size[minSize=" + minSize + ", maxSize=" + maxSize + "]";
        }
    }

    final class Unique implements CollectionCheckSpec {

        private final UniqueSpec spec;

        Unique(UniqueSpec spec) {
            this.spec = Guard.notNull(spec, "spec");
        }

        static Unique of(UniqueSpec spec) {
            return new Unique(spec);
        }

        public UniqueSpec spec() {
            return spec;
        }

        @Override
        public CollectionCheckKind kind() {
            return CollectionCheckKind.UNIQUE;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Unique && spec.equals(((Unique) o).spec));
        }

        @Override
        public int hashCode() {
            return spec.hashCode();
        }

        @Override
        public String toString() {
            return "Unique[spec=" + spec + "]";
        }
    }

    final class Sorted implements CollectionCheckSpec {

        private final SortedSpec spec;

        Sorted(SortedSpec spec) {
            this.spec = Guard.notNull(spec, "spec");
        }

        static Sorted of(SortedSpec spec) {
            return new Sorted(spec);
        }

        public SortedSpec spec() {
            return spec;
        }

        @Override
        public CollectionCheckKind kind() {
            return CollectionCheckKind.SORTED;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Sorted && spec.equals(((Sorted) o).spec));
        }

        @Override
        public int hashCode() {
            return spec.hashCode();
        }

        @Override
        public String toString() {
            return "Sorted[spec=" + spec + "]";
        }
    }

    enum Distinct implements CollectionCheckSpec {
        INSTANCE;

        @Override
        public CollectionCheckKind kind() {
            return CollectionCheckKind.DISTINCT;
        }
    }
}
