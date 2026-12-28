/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Simple type reference: a type name plus a dynamic marker.
 *
 * <p>{@link #DYNAMIC} allows runtime type checking, but proof returns {@code UNPROVABLE} for
 * dynamic subjects (design section 2.2). XMeta remains the only type owner; this value only
 * references a type by name.</p>
 */
public record TypeRef(String name, boolean dynamic) {

    public static final TypeRef DYNAMIC = new TypeRef("DYNAMIC", true);

    public TypeRef {
        Guard.notNull(name, "name");
    }

    public static TypeRef of(String name) {
        return new TypeRef(name, false);
    }
}
