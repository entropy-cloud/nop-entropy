/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dbtool.core.diff;

import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.orm.model.IColumnModel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic rename pairing between the columns of an entity's old and new
 * model versions, keyed by {@link IColumnModel#getPropId()} identity. No name
 * similarity heuristics: a column that cannot be paired falls back to
 * drop + add.
 *
 * <p>Entity-level gate: propId values are dense positional ids, so inserting
 * a column in the middle of an entity renumbers all subsequent propIds and
 * would systematically produce false renames. Pairing is therefore enabled
 * only when the old and new propId sets are equal (no column additions or
 * removals shifted the numbering); otherwise every candidate falls back to
 * add/drop and the {@code propIdSetChanged} flag is reported.
 */
public class ColumnRenamePairing {

    public static final String FLAG_PROP_ID_SET_CHANGED = "propIdSetChanged";
    public static final String FLAG_SUSPICIOUS_MASS_RENAME = "suspiciousMassRename";

    private ColumnRenamePairing() {
    }

    public static ColumnPairingResult pair(List<? extends IColumnModel> oldColumns,
                                           List<? extends IColumnModel> newColumns) {
        ColumnPairingResult result = new ColumnPairingResult();

        Map<String, IColumnModel> oldByCode = indexByCode(oldColumns);
        Map<String, IColumnModel> newByCode = indexByCode(newColumns);

        List<IColumnModel> dropped = new ArrayList<>();
        for (Map.Entry<String, IColumnModel> entry : oldByCode.entrySet()) {
            if (!newByCode.containsKey(entry.getKey())) {
                dropped.add(entry.getValue());
            } else if (isAltered(entry.getValue(), newByCode.get(entry.getKey()))) {
                result.getAltered().add(entry.getValue());
            }
        }

        List<IColumnModel> added = new ArrayList<>();
        for (Map.Entry<String, IColumnModel> entry : newByCode.entrySet()) {
            if (!oldByCode.containsKey(entry.getKey())) {
                added.add(entry.getValue());
            }
        }

        // Identity candidates: equal nonzero propId on both sides (unique per
        // side), different code, compatible type. Computed before the entity
        // gate so the mass-rename diagnostic sees raw candidate volume.
        Map<Integer, IColumnModel> oldById = uniqueIndexByPropId(oldColumns);
        Map<Integer, IColumnModel> newById = uniqueIndexByPropId(newColumns);
        List<RenamePair> candidates = new ArrayList<>();
        for (IColumnModel newCol : added) {
            IColumnModel oldCol = oldById.get(newCol.getPropId());
            if (oldCol == null) {
                continue;
            }
            if (oldCol.getPropId() == 0) {
                continue;
            }
            if (oldCol.getCode().equals(newCol.getCode())) {
                continue;
            }
            if (!isTypeCompatible(oldCol, newCol)) {
                continue;
            }
            candidates.add(new RenamePair(oldCol, newCol));
        }

        result.setPropIdSetChanged(!propIdSetsEqual(oldColumns, newColumns));
        if (result.isPropIdSetChanged()) {
            result.getDiagnostics().add(FLAG_PROP_ID_SET_CHANGED
                + ": propId sets differ between old and new model;疑似重编号，配对禁用，全部候选落 add/drop");
        } else {
            result.getRenames().addAll(candidates);
            List<IColumnModel> pairedOld = new ArrayList<>();
            List<IColumnModel> pairedNew = new ArrayList<>();
            for (RenamePair pair : candidates) {
                pairedOld.add(pair.getOldColumn());
                pairedNew.add(pair.getNewColumn());
            }
            dropped.removeAll(pairedOld);
            added.removeAll(pairedNew);
        }

        // publish only after rename removals so callers see the final
        // add/drop fallback sets
        result.setAdded(added);
        result.setDropped(dropped);

        int minCols = Math.min(oldColumns.size(), newColumns.size());
        int threshold = (minCols + 1) / 2;
        if (candidates.size() >= threshold && threshold > 0) {
            result.setSuspiciousMassRename(true);
            result.getDiagnostics().add(FLAG_SUSPICIOUS_MASS_RENAME
                + ": " + candidates.size() + " rename candidates >= ceil(min(" + oldColumns.size()
                + "," + newColumns.size() + ")/2), 人工复核该实体的全部候选");
        }

        return result;
    }

    private static Map<String, IColumnModel> indexByCode(List<? extends IColumnModel> columns) {
        Map<String, IColumnModel> map = new LinkedHashMap<>();
        for (IColumnModel col : columns) {
            map.put(col.getCode(), col);
        }
        return map;
    }

    /**
     * propId -> column, only when the propId occurs exactly once on that side.
     * Duplicated propIds are ambiguous and never paired.
     */
    private static Map<Integer, IColumnModel> uniqueIndexByPropId(List<? extends IColumnModel> columns) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        for (IColumnModel col : columns) {
            counts.merge(col.getPropId(), 1, Integer::sum);
        }
        Map<Integer, IColumnModel> map = new LinkedHashMap<>();
        for (IColumnModel col : columns) {
            if (col.getPropId() != 0 && counts.get(col.getPropId()) == 1) {
                map.put(col.getPropId(), col);
            }
        }
        return map;
    }

    private static boolean propIdSetsEqual(List<? extends IColumnModel> oldColumns,
                                           List<? extends IColumnModel> newColumns) {
        Set<Integer> oldIds = new HashSet<>();
        for (IColumnModel col : oldColumns) {
            // propId=0 means "no identity" (reverse-engineered models) and
            // must not disable the entity-level gate
            if (col.getPropId() != 0) {
                oldIds.add(col.getPropId());
            }
        }
        Set<Integer> newIds = new HashSet<>();
        for (IColumnModel col : newColumns) {
            if (col.getPropId() != 0) {
                newIds.add(col.getPropId());
            }
        }
        return oldIds.equals(newIds);
    }

    private static boolean isTypeCompatible(IColumnModel oldCol, IColumnModel newCol) {
        if (oldCol.getStdSqlType() == null || newCol.getStdSqlType() == null) {
            return false;
        }
        if (oldCol.getStdSqlType() != newCol.getStdSqlType()) {
            return false;
        }
        return precisionCompatible(oldCol.getPrecision(), newCol.getPrecision())
            && precisionCompatible(oldCol.getScale(), newCol.getScale());
    }

    /**
     * The new precision/scale must not shrink: null (unset) on the old side
     * accepts anything; a set old value requires an equal or larger new value.
     */
    private static boolean precisionCompatible(Integer oldValue, Integer newValue) {
        if (oldValue == null) {
            return true;
        }
        return newValue != null && newValue >= oldValue;
    }

    private static boolean isAltered(IColumnModel oldCol, IColumnModel newCol) {
        if (oldCol.getStdSqlType() != newCol.getStdSqlType()) {
            return true;
        }
        if (!valueEquals(oldCol.getPrecision(), newCol.getPrecision())
            || !valueEquals(oldCol.getScale(), newCol.getScale())) {
            return true;
        }
        return !StringHelper.equals(oldCol.getDefaultValue(), newCol.getDefaultValue())
            || oldCol.isMandatory() != newCol.isMandatory();
    }

    private static boolean valueEquals(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }
}
