package io.nop.dbtool.core.diff;

import io.nop.orm.model.IColumnModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of {@link ColumnRenamePairing#pair(List, List)}: deterministic
 * rename/add/drop/alter classification plus report flags.
 */
public class ColumnPairingResult {

    private final List<RenamePair> renames = new ArrayList<>();
    private final List<IColumnModel> added = new ArrayList<>();
    private final List<IColumnModel> dropped = new ArrayList<>();
    private final List<IColumnModel> altered = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();

    private boolean propIdSetChanged;
    private boolean suspiciousMassRename;

    public List<RenamePair> getRenames() {
        return renames;
    }

    public List<IColumnModel> getAdded() {
        return added;
    }

    public void setAdded(List<IColumnModel> added) {
        this.added.clear();
        this.added.addAll(added);
    }

    public List<IColumnModel> getDropped() {
        return dropped;
    }

    public void setDropped(List<IColumnModel> dropped) {
        this.dropped.clear();
        this.dropped.addAll(dropped);
    }

    public List<IColumnModel> getAltered() {
        return altered;
    }

    public List<String> getDiagnostics() {
        return diagnostics;
    }

    public boolean isPropIdSetChanged() {
        return propIdSetChanged;
    }

    public void setPropIdSetChanged(boolean propIdSetChanged) {
        this.propIdSetChanged = propIdSetChanged;
    }

    public boolean isSuspiciousMassRename() {
        return suspiciousMassRename;
    }

    public void setSuspiciousMassRename(boolean suspiciousMassRename) {
        this.suspiciousMassRename = suspiciousMassRename;
    }
}
