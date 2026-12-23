package io.nop.db.migration.model;

import java.util.List;

/**
 * A precondition node that groups child preconditions ({@code and} / {@code or} /
 * {@code not}). The arity rules (2+ children for and/or, exactly 1 for not, and the
 * single-child exemption of the synthesized root {@code and}) are validated by
 * {@code MigrationModelValidator}, not by the xdef list body.
 */
public interface IPreconditionContainer {

    /**
     * Declared children in document order. Never null for parsed models: the generated
     * list property starts as an empty list.
     */
    List<DbPreconditionModel> getPreconditions();
}
