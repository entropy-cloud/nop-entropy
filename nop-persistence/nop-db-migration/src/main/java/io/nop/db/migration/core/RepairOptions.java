package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The repair options generated for one residual ledger row (plan D6). One option per kind;
 * a later generation stage replaces an earlier option of the same kind instead of appending a
 * duplicate. The string form is what the blocking error carries as a parameter.
 */
public final class RepairOptions {

    private final Map<RepairOption.Kind, RepairOption> options = new LinkedHashMap<>();

    public void put(RepairOption option) {
        options.put(option.getKind(), option);
    }

    public RepairOption get(RepairOption.Kind kind) {
        return options.get(kind);
    }

    public boolean has(RepairOption.Kind kind) {
        return options.containsKey(kind);
    }

    /**
     * Removes every option. Used when the decision table proves that no repair is
     * needed (R14a: the rollback is complete and will be finalized as
     * {@code ROLLED_BACK}).
     */
    public void clear() {
        options.clear();
    }

    /**
     * The options in the fixed declaration order of {@link RepairOption.Kind}, so the error
     * text and the tests are deterministic.
     */
    public List<RepairOption> all() {
        List<RepairOption> ordered = new ArrayList<>();
        for (RepairOption.Kind kind : RepairOption.Kind.values()) {
            RepairOption option = options.get(kind);
            if (option != null) {
                ordered.add(option);
            }
        }
        return ordered;
    }

    public String toParam() {
        StringBuilder text = new StringBuilder();
        for (RepairOption option : all()) {
            if (text.length() > 0) {
                text.append("; ");
            }
            text.append(option);
        }
        return text.toString();
    }

    @Override
    public String toString() {
        return toParam();
    }
}
