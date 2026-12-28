/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.xlang.xmeta.IObjSchema;
import io.nop.xlang.xmeta.ISchema;

import java.util.Map;
import java.util.function.Function;

/**
 * Construction helpers wiring XMeta models into the WI3 constraint SPI: callers pass the resulting
 * schema resolver to {@code ConstraintValidationContext.Builder#schemaResolver(Function)} and the
 * property resolver to {@code Builder#propertyResolver(IPropertyResolver)}. All factories return
 * read-only adapters; none of them mutate the XMeta models.
 */
public final class XMetaConstraintSchemas {

    private XMetaConstraintSchemas() {
    }

    /**
     * Wraps an XMeta schema (an {@code ISchema} loaded from {@code .xmeta} or transformed from an
     * xdef) as a read-only {@link IConstraintSchema} facade.
     */
    public static XMetaConstraintSchema forSchema(ISchema schema) {
        return XMetaConstraintSchema.of(schema);
    }

    /**
     * Wraps an XMeta meta root ({@code IObjMeta} implements {@code IObjSchema}) as a read-only
     * {@link IConstraintSchema} facade with OBJ kind.
     */
    public static XMetaConstraintSchema forMeta(IObjSchema meta) {
        return XMetaConstraintSchema.ofObjSchema(meta);
    }

    /**
     * Wraps an XMeta object schema ({@code IObjMeta} implements {@code IObjSchema}) as a
     * {@link IPropertyResolver} for logical names, {@code mapToProp} aliases and computed
     * {@code <getter>} properties.
     */
    public static XMetaPropertyResolver forProps(IObjSchema schema) {
        return XMetaPropertyResolver.of(schema);
    }

    /**
     * Schema resolver over a fixed id-to-schema registry: returns the wrapped facade for a known
     * id, {@code null} for unknown ids (the engine turns that into a fail-fast UNKNOWN with a
     * {@code schema.unresolved} diagnostic).
     */
    public static Function<String, IConstraintSchema> schemaResolver(
            Map<String, ? extends IObjSchema> schemas) {
        if (schemas == null)
            throw new IllegalArgumentException("schemaResolver requires a non-null schema map");
        return id -> {
            IObjSchema schema = schemas.get(id);
            return schema == null ? null : wrap(schema);
        };
    }

    /**
     * Schema resolver over a loader function (e.g. {@code id -> SchemaLoader.loadXMeta(id)}):
     * non-null results are wrapped, {@code null} results pass through as unresolved.
     */
    public static Function<String, IConstraintSchema> schemaResolver(
            Function<String, ? extends IObjSchema> loader) {
        if (loader == null)
            throw new IllegalArgumentException("schemaResolver requires a non-null loader");
        return id -> {
            IObjSchema schema = loader.apply(id);
            return schema == null ? null : wrap(schema);
        };
    }

    private static XMetaConstraintSchema wrap(IObjSchema schema) {
        return schema instanceof ISchema ? XMetaConstraintSchema.of((ISchema) schema)
                : XMetaConstraintSchema.ofObjSchema(schema);
    }
}
