/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Objects;

/**
 * Closed set of single-step navigation segments: {@code Property | Index | Key}.
 *
 * <p>{@code Seq} paths use {@link Index}; {@code Set} paths use the stable element key
 * ({@link Key}); {@code Map} paths use {@link Key} too
 * ({@code ai-dev/design/nop-constraint/02-model-semantics.md} section 1).</p>
 */
public sealed interface PathSegment permits PathSegment.Property, PathSegment.Index, PathSegment.Key {

    /**
     * Logical member access by property name.
     */
    final class Property implements PathSegment {

        private final String name;

        Property(String name) {
            this.name = Guard.notNull(name, "name");
        }

        static Property of(String name) {
            return new Property(name);
        }

        public String name() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Property && name.equals(((Property) o).name));
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "Property[" + name + "]";
        }
    }

    /**
     * Index access into an ordered sequence.
     */
    final class Index implements PathSegment {

        private final ValueExpr index;

        Index(ValueExpr index) {
            this.index = Guard.notNull(index, "index");
        }

        static Index of(ValueExpr index) {
            return new Index(index);
        }

        public ValueExpr index() {
            return index;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Index && index.equals(((Index) o).index));
        }

        @Override
        public int hashCode() {
            return index.hashCode();
        }

        @Override
        public String toString() {
            return "Index[" + index + "]";
        }
    }

    /**
     * Key access into a map or a set.
     */
    final class Key implements PathSegment {

        private final ValueExpr key;

        Key(ValueExpr key) {
            this.key = Guard.notNull(key, "key");
        }

        static Key of(ValueExpr key) {
            return new Key(key);
        }

        public ValueExpr key() {
            return key;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Key && key.equals(((Key) o).key));
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }

        @Override
        public String toString() {
            return "Key[" + key + "]";
        }
    }
}
