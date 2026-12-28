/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.core.context.IEvalContext;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.xlang.api.XLang;
import io.nop.xlang.xmeta.IObjPropMeta;
import io.nop.xlang.xmeta.IObjSchema;
import io.nop.xlang.xmeta.utils.ObjMetaPropHelper;

/**
 * {@link IPropertyResolver} over XMeta object-schema properties (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 6): it resolves logical
 * property names, {@code mapToProp} aliases and computed {@code <getter>} properties against the
 * wrapped {@link IObjSchema}; it never defines types and never mutates the model.
 *
 * <p><b>v1 computed-property policy:</b> a computed property that declares arguments
 * ({@code <arg>} children on the prop) is rejected with an explicit exception. Argument-accepting
 * computed properties cannot be addressed by a plain logical name, so silently skipping them would
 * hide a modelling error; fail loudly instead.</p>
 *
 * <p>Simple computed getters are invoked through the standard XMeta mechanism
 * ({@link ObjMetaPropHelper#getPropValue(Object, IObjPropMeta, IEvalContext)}) with a fresh
 * evaluation scope per call, so resolver calls are side-effect free with respect to shared scope
 * state.</p>
 */
public final class XMetaPropertyResolver implements IPropertyResolver {

    /**
     * Evaluation context handing out one fresh scope per getter invocation; the constraint engine
     * has no scope of its own to lend.
     */
    private static final IEvalContext FRESH_SCOPE_CONTEXT = new IEvalContext() {
        @Override
        public IEvalScope getEvalScope() {
            return XLang.newEvalScope();
        }
    };

    private final IObjSchema schema;

    private XMetaPropertyResolver(IObjSchema schema) {
        this.schema = schema;
    }

    /**
     * Wraps an XMeta object schema as a property resolver.
     *
     * @throws IllegalArgumentException when {@code schema} is null
     */
    public static XMetaPropertyResolver of(IObjSchema schema) {
        if (schema == null)
            throw new IllegalArgumentException("XMetaPropertyResolver.of requires a non-null IObjSchema");
        return new XMetaPropertyResolver(schema);
    }

    @Override
    public boolean canResolve(Object target, String name) {
        return name != null && schema.getProp(name) != null;
    }

    @Override
    public Object resolve(Object target, String name) {
        IObjPropMeta propMeta = name == null ? null : schema.getProp(name);
        if (propMeta == null)
            return null;
        if (propMeta.getArgs() != null && !propMeta.getArgs().isEmpty())
            throw new IllegalStateException("Computed property '" + name + "' on schema '"
                    + schema.getClassName() + "' declares arguments; argument-accepting computed"
                    + " properties are rejected by the constraint property resolver (v1 policy)");
        return ObjMetaPropHelper.getPropValue(target, propMeta, FRESH_SCOPE_CONTEXT);
    }
}
