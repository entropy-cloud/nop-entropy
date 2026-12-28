/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.core.reflect.bean.BeanTool;
import io.nop.orm.model.IComputePropModel;
import io.nop.orm.model.IEntityAliasModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IEntityPropModel;

/**
 * {@link IPropertyResolver} over ORM entity-model properties (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 7): it resolves stored
 * column properties, alias properties (via the alias path) and computed properties against the
 * wrapped {@link IEntityModel}; it never defines types and never mutates the model. Coded to the
 * model interfaces, not to generated entity classes.
 *
 * <p>Declared derived properties from the {@code ConstraintModel} always take precedence over this
 * resolver (WI3 engine contract); the resolver is consulted only for undeclared names.</p>
 */
public final class OrmPropertyResolver implements IPropertyResolver {

    private final IEntityModel entityModel;

    private OrmPropertyResolver(IEntityModel entityModel) {
        this.entityModel = entityModel;
    }

    /**
     * Wraps an ORM entity model as a property resolver.
     *
     * @throws IllegalArgumentException when {@code entityModel} is null
     */
    public static OrmPropertyResolver of(IEntityModel entityModel) {
        if (entityModel == null)
            throw new IllegalArgumentException("OrmPropertyResolver.of requires a non-null IEntityModel");
        return new OrmPropertyResolver(entityModel);
    }

    @Override
    public boolean canResolve(Object target, String name) {
        return name != null && entityModel.getProp(name, true) != null;
    }

    @Override
    public Object resolve(Object target, String name) {
        IEntityPropModel prop = name == null ? null : entityModel.getProp(name, true);
        if (prop == null)
            return null;
        try {
            if (prop instanceof IComputePropModel)
                return ((IComputePropModel) prop).getValue(target);
            if (prop instanceof IEntityAliasModel) {
                String aliasPath = prop.getAliasPropPath();
                if (aliasPath != null && !aliasPath.isEmpty())
                    return BeanTool.getComplexProperty(target, aliasPath);
            }
            return BeanTool.getProperty(target, name);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to resolve property '" + name + "' on entity '"
                    + entityModel.getName() + "'", e);
        }
    }
}
