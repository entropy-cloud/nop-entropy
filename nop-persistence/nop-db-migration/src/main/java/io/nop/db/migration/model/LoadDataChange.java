package io.nop.db.migration.model;

import io.nop.db.migration.model._gen._LoadDataChange;

public class LoadDataChange extends _LoadDataChange {

    /**
     * Runtime-only marker: this instance is the generated inverse of a forward
     * loadData change and therefore deletes the rows addressed by deleteKey.
     */
    private boolean compensation;

    public LoadDataChange() {

    }

    public boolean isCompensation() {
        return compensation;
    }

    public void setCompensation(boolean compensation) {
        this.compensation = compensation;
    }
}
