package io.nop.dbtool.core.diff;

import io.nop.orm.model.IColumnModel;

public class RenamePair {
    private final IColumnModel oldColumn;
    private final IColumnModel newColumn;

    public RenamePair(IColumnModel oldColumn, IColumnModel newColumn) {
        this.oldColumn = oldColumn;
        this.newColumn = newColumn;
    }

    public IColumnModel getOldColumn() {
        return oldColumn;
    }

    public IColumnModel getNewColumn() {
        return newColumn;
    }
}
