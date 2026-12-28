/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.spi.plain;

import io.nop.constraint.core.spi.IPropertyResolver;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Property resolver for plain Java objects: {@code Map} values are resolved by key lookup and Java
 * beans by their {@code getX}/{@code isX} accessors. A property that is neither a map key nor a
 * bean property cannot be resolved, which the engine maps to a missing value (distinct from null).
 */
public final class PlainObjectPropertyResolver implements IPropertyResolver {

    private static final PlainObjectPropertyResolver INSTANCE = new PlainObjectPropertyResolver();

    /** Guard object stored in the cache when a class carries no readable bean properties. */
    private static final Map<String, PropertyDescriptor> NO_PROPERTIES = Map.of();

    private static final ConcurrentHashMap<Class<?>, Map<String, PropertyDescriptor>> PROPERTY_CACHE =
            new ConcurrentHashMap<>();

    private PlainObjectPropertyResolver() {
    }

    public static PlainObjectPropertyResolver instance() {
        return INSTANCE;
    }

    @Override
    public boolean canResolve(Object target, String name) {
        if (target instanceof Map<?, ?>)
            return ((Map<?, ?>) target).containsKey(name);
        return beanProperty(target.getClass(), name) != null;
    }

    @Override
    public Object resolve(Object target, String name) {
        if (target instanceof Map<?, ?>)
            return ((Map<?, ?>) target).get(name);
        PropertyDescriptor descriptor = beanProperty(target.getClass(), name);
        if (descriptor == null || descriptor.getReadMethod() == null)
            return null;
        try {
            return descriptor.getReadMethod().invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to read bean property '" + name + "' on "
                    + target.getClass().getName(), e);
        }
    }

    private static PropertyDescriptor beanProperty(Class<?> type, String name) {
        Map<String, PropertyDescriptor> properties = PROPERTY_CACHE.computeIfAbsent(type, t -> {
            try {
                Map<String, PropertyDescriptor> result = new java.util.HashMap<>();
                for (PropertyDescriptor descriptor : Introspector.getBeanInfo(t).getPropertyDescriptors()) {
                    if (descriptor.getReadMethod() != null)
                        result.put(descriptor.getName(), descriptor);
                }
                return result.isEmpty() ? NO_PROPERTIES : result;
            } catch (IntrospectionException e) {
                throw new IllegalStateException("Cannot introspect bean properties of " + t.getName(), e);
            }
        });
        return properties.get(name);
    }
}
