/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The read-only result of {@code info} for one querySpace (plan D4, design 04 §7.2): one
 * derived display row per version key of "resolved set ∪ ledger", in version order.
 *
 * <p>Both outputs come from the same model: {@link #toText()} is the aligned table and
 * {@link #toJson()} the fixed-shape JSON array, so the CLI never formats a second
 * interpretation. The result carries no before-image content and no data value.</p>
 */
public final class MigrationInfoResult {

    private final String querySpace;
    private final List<MigrationInfoEntry> entries;

    public MigrationInfoResult(String querySpace, List<MigrationInfoEntry> entries) {
        this.querySpace = querySpace;
        this.entries = Collections.unmodifiableList(
                new ArrayList<>(entries == null ? List.of() : entries));
        checkUniqueVersions(this.entries);
    }

    private static void checkUniqueVersions(List<MigrationInfoEntry> entries) {
        Map<String, MigrationInfoEntry> seen = new LinkedHashMap<>();
        for (MigrationInfoEntry entry : entries) {
            if (seen.put(entry.getVersion(), entry) != null) {
                throw new IllegalStateException("the info derivation produced two rows for one "
                        + "version: " + entry.getVersion());
            }
        }
    }

    public String getQuerySpace() {
        return querySpace;
    }

    public List<MigrationInfoEntry> getEntries() {
        return entries;
    }

    public MigrationInfoEntry getEntry(String version) {
        for (MigrationInfoEntry entry : entries) {
            if (entry.getVersion().equals(version)) {
                return entry;
            }
        }
        return null;
    }

    public MigrationInfoState getState(String version) {
        MigrationInfoEntry entry = getEntry(version);
        return entry == null ? null : entry.getState();
    }

    /** The display states in entry order; one entry per version key. */
    public List<MigrationInfoState> getStates() {
        List<MigrationInfoState> states = new ArrayList<>(entries.size());
        for (MigrationInfoEntry entry : entries) {
            states.add(entry.getState());
        }
        return states;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * The aligned table of D4: one header line and one line per entry
     * (version / type / state / applied / installedOn / ms / flags / errorCode / actions).
     */
    public String toText() {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"version", "type", "state", "applied", "installedOn", "ms",
                "flags", "errorCode", "actions"});
        for (MigrationInfoEntry entry : entries) {
            rows.add(new String[]{
                    entry.getVersion(),
                    entry.getType().name(),
                    entry.getState().name(),
                    String.valueOf(entry.isApplied()),
                    entry.getInstalledOn() == null ? "-" : entry.getInstalledOn().toString(),
                    entry.getExecutionTime() == null ? "-" : String.valueOf(entry.getExecutionTime()),
                    entry.getFlags().isEmpty() ? "-" : String.join(",", entry.getFlags()),
                    entry.getErrorCode() == null ? "-" : entry.getErrorCode(),
                    entry.getRepairActions().isEmpty() ? "-" : actionsOf(entry)});
        }
        int[] widths = new int[rows.get(0).length];
        for (String[] row : rows) {
            for (int i = 0; i < row.length; i++) {
                widths[i] = Math.max(widths[i], row[i].length());
            }
        }
        StringBuilder text = new StringBuilder();
        for (int r = 0; r < rows.size(); r++) {
            if (r > 0) {
                text.append('\n');
            }
            String[] row = rows.get(r);
            for (int i = 0; i < row.length; i++) {
                if (i > 0) {
                    text.append("  ");
                }
                text.append(pad(row[i], widths[i]));
            }
        }
        return text.toString();
    }

    private static String pad(String value, int width) {
        StringBuilder padded = new StringBuilder(value);
        while (padded.length() < width) {
            padded.append(' ');
        }
        return padded.toString();
    }

    private static String actionsOf(MigrationInfoEntry entry) {
        List<String> names = new ArrayList<>(entry.getRepairActions().size());
        for (RepairOption.Kind action : entry.getRepairActions()) {
            names.add(action.name());
        }
        return String.join(",", names);
    }

    /** The fixed JSON shape of D4: the array of entry objects. */
    public String toJson() {
        return JsonTool.stringify(toJsonEntries());
    }

    public List<Map<String, Object>> toJsonEntries() {
        List<Map<String, Object>> json = new ArrayList<>(entries.size());
        for (MigrationInfoEntry entry : entries) {
            json.add(entry.toJsonMap());
        }
        return json;
    }

    @Override
    public String toString() {
        return "MigrationInfoResult{querySpace=" + querySpace + ", entries=" + entries.size() + '}';
    }
}
