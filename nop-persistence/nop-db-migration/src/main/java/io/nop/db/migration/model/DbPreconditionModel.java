package io.nop.db.migration.model;

import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Common base of all migration preconditions.
 *
 * <p>The {@code id} and {@code type} properties are declared in {@code migration.xdf},
 * so they are owned by the generated {@code _gen} subclasses. This base must not
 * declare them again: a second field with the same JSON name produced duplicate-key
 * output and two independent values for the same logical property.
 */
public abstract class DbPreconditionModel extends AbstractComponentModel {

    /**
     * Declared by every generated precondition from {@code migration.xdf}; kept abstract
     * here so the generated {@code _DbMigrationModel} can key the precondition list by it.
     */
    public abstract String getId();

    public abstract void setId(String id);

}
