/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema;
import io.nop.constraint.core.spi.plain.PlainObjectPropertyResolver;
import io.nop.core.context.IEvalContext;
import io.nop.core.context.IServiceContext;
import io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema;
import io.nop.constraint.core.spi.plain.PlainObjectPropertyResolver;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Explicit per-call validation context (design
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 8). The engine is pure: it
 * reads this context and returns a result; there is no ThreadLocal and no hidden state. An
 * unmodifiable snapshot is taken at construction.
 *
 * <p>Carries the schema resolution function required by WI3: {@code ConstraintModel.schema} is a
 * String reference, and the engine resolves it through {@link Builder#schemaResolver(Function)}.
 * When the model has no schema reference the plain-object schema is used; when the reference is
 * non-null but no resolver is configured the validation fail-fasts to UNKNOWN with a diagnostic.</p>
 */
public final class ConstraintValidationContext {

    public enum CollectionStrategy {
        COLLECT_ALL, FAIL_FAST
    }

    public enum UnknownPolicy {
        INDETERMINATE, FAIL_CLOSED
    }

    /**
     * Engine-side evaluation limits. {@code maxDepth} guards object-graph cycles (exceeding it maps
     * to UNKNOWN); {@code maxErrors} with {@code FAIL_FAST} stops diagnostic collection early;
     * {@code timeoutMillis <= 0} disables the engine timeout. The timeout is checked only at engine
     * yield points (before each rule/boolean-expression node and before each element iteration of a
     * quantifier, ForEach or aggregate); it constrains engine-internal work only — XLang execution
     * inside opaque expressions and the resolver's own timeout behaviour are trust boundaries
     * outside this budget.
     */
    public static final class Limits {
        private final int maxErrors;
        private final int maxDepth;
        private final long timeoutMillis;

        private Limits(int maxErrors, int maxDepth, long timeoutMillis) {
            if (maxErrors <= 0)
                throw new IllegalArgumentException("maxErrors must be positive: " + maxErrors);
            if (maxDepth <= 0)
                throw new IllegalArgumentException("maxDepth must be positive: " + maxDepth);
            this.maxErrors = maxErrors;
            this.maxDepth = maxDepth;
            this.timeoutMillis = timeoutMillis;
        }

        public int maxErrors() {
            return maxErrors;
        }

        public int maxDepth() {
            return maxDepth;
        }

        public long timeoutMillis() {
            return timeoutMillis;
        }

        public static Limits of(int maxErrors, int maxDepth, long timeoutMillis) {
            return new Limits(maxErrors, maxDepth, timeoutMillis);
        }

        @Override
        public String toString() {
            return "Limits[maxErrors=" + maxErrors + ", maxDepth=" + maxDepth
                    + ", timeoutMillis=" + timeoutMillis + "]";
        }
    }

    private static final Limits DEFAULT_LIMITS = new Limits(Integer.MAX_VALUE, 64, 0);

    private final Map<String, Object> params;
    private final Locale locale;
    private final IFactResolver facts;
    private final Function<String, IConstraintSchema> schemaResolver;
    private final IPropertyResolver propertyResolver;
    private final CollectionStrategy collectionStrategy;
    private final UnknownPolicy unknownPolicy;
    private final Limits limits;
    private final IServiceContext serviceContext;
    private final IEvalContext evalContext;

    private ConstraintValidationContext(Builder builder) {
        this.params = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(builder.params));
        this.locale = builder.locale;
        this.facts = builder.facts;
        this.schemaResolver = builder.schemaResolver;
        this.propertyResolver = builder.propertyResolver;
        this.collectionStrategy = builder.collectionStrategy;
        this.unknownPolicy = builder.unknownPolicy;
        this.limits = builder.limits;
        this.serviceContext = builder.serviceContext;
        this.evalContext = builder.evalContext;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<String, Object> params() {
        return params;
    }

    public Locale locale() {
        return locale;
    }

    public IFactResolver facts() {
        return facts;
    }

    public Function<String, IConstraintSchema> schemaResolver() {
        return schemaResolver;
    }

    public IPropertyResolver propertyResolver() {
        return propertyResolver;
    }

    public CollectionStrategy collectionStrategy() {
        return collectionStrategy;
    }

    public UnknownPolicy unknownPolicy() {
        return unknownPolicy;
    }

    public Limits limits() {
        return limits;
    }

    public IServiceContext serviceContext() {
        return serviceContext;
    }

    public IEvalContext evalContext() {
        return evalContext;
    }

    public static final class Builder {
        private Map<String, Object> params = new LinkedHashMap<>();
        private Locale locale = Locale.ROOT;
        private IFactResolver facts;
        private Function<String, IConstraintSchema> schemaResolver;
        private IPropertyResolver propertyResolver = PlainObjectPropertyResolver
                .instance();
        private CollectionStrategy collectionStrategy = CollectionStrategy.COLLECT_ALL;
        private UnknownPolicy unknownPolicy = UnknownPolicy.INDETERMINATE;
        private Limits limits = DEFAULT_LIMITS;
        private IServiceContext serviceContext;
        private IEvalContext evalContext;

        private Builder() {
        }

        public Builder params(Map<String, Object> params) {
            this.params = params == null ? new LinkedHashMap<>() : new LinkedHashMap<>(params);
            return this;
        }

        public Builder param(String name, Object value) {
            this.params.put(name, value);
            return this;
        }

        public Builder locale(Locale locale) {
            this.locale = locale == null ? Locale.ROOT : locale;
            return this;
        }

        public Builder facts(IFactResolver facts) {
            this.facts = facts;
            return this;
        }

        public Builder schemaResolver(Function<String, IConstraintSchema> schemaResolver) {
            this.schemaResolver = schemaResolver;
            return this;
        }

        public Builder propertyResolver(IPropertyResolver propertyResolver) {
            this.propertyResolver = propertyResolver == null ? PlainObjectPropertyResolver.instance()
                : propertyResolver;
            return this;
        }

        public Builder collectionStrategy(CollectionStrategy collectionStrategy) {
            this.collectionStrategy = collectionStrategy == null ? CollectionStrategy.COLLECT_ALL
                    : collectionStrategy;
            return this;
        }

        public Builder unknownPolicy(UnknownPolicy unknownPolicy) {
            this.unknownPolicy = unknownPolicy == null ? UnknownPolicy.INDETERMINATE : unknownPolicy;
            return this;
        }

        public Builder limits(Limits limits) {
            this.limits = limits == null ? DEFAULT_LIMITS : limits;
            return this;
        }

        public Builder serviceContext(IServiceContext serviceContext) {
            this.serviceContext = serviceContext;
            return this;
        }

        public Builder evalContext(IEvalContext evalContext) {
            this.evalContext = evalContext;
            return this;
        }

        public ConstraintValidationContext build() {
            return new ConstraintValidationContext(this);
        }
    }
}
