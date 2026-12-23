package io.nop.db.migration.model;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.PreconditionOnFail;

/**
 * Common base of all migration preconditions.
 *
 * <p>The {@code id} and {@code type} properties are declared in {@code migration.xdf},
 * so they are owned by the generated {@code _gen} subclasses. This base must not
 * declare them again: a second field with the same JSON name produced duplicate-key
 * output and two independent values for the same logical property.</p>
 *
 * <p>The accessors below are abstract declarations only (no fields): every generated
 * precondition declares {@code id}, {@code onFail} and the union {@code type}, so the
 * tree walkers ({@code PreconditionTypes}, {@code MigrationModelValidator}) can work
 * on the base type without reflective property access.</p>
 */
public abstract class DbPreconditionModel extends AbstractComponentModel {

    /**
     * Declared by every generated precondition from {@code migration.xdf}; kept abstract
     * here so the generated {@code _DbMigrationModel} can key the precondition list by it.
     */
    public abstract String getId();

    public abstract void setId(String id);

    /**
     * Union discriminator. Null for programmatically built models; derived from the
     * model class by {@code PreconditionTypes} in that case.
     */
    public abstract String getType();

    public abstract void setType(String type);

    /**
     * Declared action for this node. Null means "not declared": the evaluator resolves
     * it to {@code HALT} (or to the nearest ancestor container's value) at runtime.
     */
    public abstract PreconditionOnFail getOnFail();

    public abstract void setOnFail(PreconditionOnFail onFail);
}
