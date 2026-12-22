package io.nop.db.migration.model;

import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Common base of all migration changes.
 *
 * <p>The {@code id} and {@code type} properties are declared in {@code migration.xdf}
 * (changeset uses {@code xdef:bean-sub-type-prop="type"}), so they are owned by the
 * generated {@code _gen} subclasses. This base must not declare them again: a second
 * field with the same JSON name used to produce duplicate-key output and two
 * independent values for the same logical property.
 */
public abstract class DbChangeModel extends AbstractComponentModel implements IDbChange {
}
