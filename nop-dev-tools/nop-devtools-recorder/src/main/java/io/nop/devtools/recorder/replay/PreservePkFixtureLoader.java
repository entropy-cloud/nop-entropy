package io.nop.devtools.recorder.replay;

import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.lineage.LineageValueGuard;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * preserve-pk 夹具装载器（plan 2598 Phase 4 / 设计 §7.3 双模式装载契约）：
 * 原样保留 PK 与 VERSION/DEL_VERSION、按 stdDataType 转换 CSV 值、
 * 同表自外键行父先行后拓扑排序。行写入经注入的 {@link RowSink}（ORM 装配由宿主提供）。
 */
public class PreservePkFixtureLoader {

    /** 行写入通道：宿主提供 ORM 事务分组实现；测试可用纯 JDBC。 */
    public interface RowSink {
        void insert(String entity, Map<String, Object> row) throws Exception;
    }

    public static class LoadResult {
        /** entity → 已装载的最大数值主键（用于序列推进），无数值主键则无条目 */
        public final Map<String, Long> maxNumericPkByEntity = new LinkedHashMap<>();
        /** entity → 主键列名（单主键表） */
        public final Map<String, String> numericPkColumnByEntity = new LinkedHashMap<>();
        public int rowCount;
    }

    private final LineageEntityMetaProvider metaProvider;

    public PreservePkFixtureLoader(LineageEntityMetaProvider metaProvider) {
        this.metaProvider = metaProvider;
    }

    public LoadResult load(File fixtureDir, RowSink sink) throws Exception {
        io.nop.autotest.bundle.FixtureBundleManifest manifest =
                io.nop.autotest.bundle.FixtureBundleManifest.read(fixtureDir);
        LoadResult result = new LoadResult();

        if (manifest.getSnapshots() == null)
            return result;
        List<io.nop.autotest.bundle.FixtureBundleTableEntry> entries = new ArrayList<>();
        for (io.nop.autotest.bundle.FixtureBundleSnapshotEntry snapshot : manifest.getSnapshots()) {
            if (snapshot.getTables() != null)
                entries.addAll(snapshot.getTables());
        }
        entries.sort(java.util.Comparator.comparingInt(
                io.nop.autotest.bundle.FixtureBundleTableEntry::getLoadOrder));

        for (io.nop.autotest.bundle.FixtureBundleTableEntry entry : entries) {
            List<Map<String, Object>> rows = readCsv(fixtureDir, entry);
            if (rows == null || rows.isEmpty())
                continue;
            LineageEntityMeta meta = metaProvider == null ? null : metaProvider.meta(entry.getTable());
            List<Map<String, Object>> converted = convertRows(entry.getTable(), rows, meta);
            List<Map<String, Object>> ordered = topoSortBySelfFk(entry.getTable(), converted, meta);
            for (Map<String, Object> row : ordered)
                sink.insert(entry.getTable(), row);
            result.rowCount += ordered.size();
            recordNumericPk(entry.getTable(), meta, ordered, result);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readCsv(File fixtureDir,
                                              io.nop.autotest.bundle.FixtureBundleTableEntry entry) {
        File csvFile = new File(fixtureDir, entry.getCsv());
        return io.nop.core.resource.record.csv.CsvHelper.readCsv(
                new io.nop.core.resource.impl.FileResource(csvFile));
    }

    private List<Map<String, Object>> convertRows(String entity, List<Map<String, Object>> rows,
                                                  LineageEntityMeta meta) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> raw : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : raw.entrySet()) {
                LineageEntityMeta.ColumnMeta colMeta = meta == null ? null : meta.column(entry.getKey());
                row.put(entry.getKey(), convertValue(entry.getValue(),
                        colMeta == null ? null : colMeta.stdDataType()));
            }
            out.add(row);
        }
        return out;
    }

    /** CSV 字符串值按 stdDataType 转换为原生类型。 */
    Object convertValue(Object value, String stdDataType) {
        if (!(value instanceof String str))
            return value;
        if (str.isEmpty())
            return null;
        String type = stdDataType == null ? "" : stdDataType;
        try {
            if (type.equalsIgnoreCase("Long") || type.equalsIgnoreCase("INTEGER")
                    || type.equalsIgnoreCase("INT"))
                return Long.parseLong(str.trim());
            if (type.equalsIgnoreCase("Double") || type.equalsIgnoreCase("FLOAT"))
                return Double.parseDouble(str.trim());
            if (type.equalsIgnoreCase("Boolean") || type.equalsIgnoreCase("BOOLEAN"))
                return Boolean.parseBoolean(str.trim());
        } catch (NumberFormatException e) {
            // 元数据与内容漂移时保底按字符串落库
        }
        return str;
    }

    /**
     * 同表自外键行拓扑排序：父行（其 PK 被其他行的自外键引用）先于子行。
     * 无自外键或循环依赖退化为原始顺序（保留写入语义，交由 DB 约束显式报错）。
     */
    List<Map<String, Object>> topoSortBySelfFk(String entity, List<Map<String, Object>> rows,
                                               LineageEntityMeta meta) {
        if (meta == null || rows.size() <= 1)
            return rows;
        List<String> selfFkColumns = new ArrayList<>();
        for (Map.Entry<String, LineageEntityMeta.FkMeta> entry : meta.relations().entrySet()) {
            if (entity.equals(entry.getValue().targetEntity()))
                selfFkColumns.add(entry.getKey());
        }
        if (selfFkColumns.isEmpty())
            return rows;

        // 键：单主键值（复合主键自外键场景退化按第一列匹配，依赖 DB 约束兜底）
        List<String> pkColumns = meta.pkColumns();
        if (pkColumns.isEmpty())
            return rows;
        String pkCol = pkColumns.get(0);
        Map<Object, Map<String, Object>> byPk = new LinkedHashMap<>();
        for (Map<String, Object> row : rows)
            byPk.put(row.get(pkCol), row);

        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        List<Map<String, Object>> pending = new ArrayList<>(rows);
        while (!pending.isEmpty()) {
            boolean progressed = false;
            for (int i = 0; i < pending.size(); ) {
                Map<String, Object> row = pending.get(i);
                if (allParentsPresent(row, selfFkColumns, pkCol, out)) {
                    out.add(row);
                    pending.remove(i);
                    progressed = true;
                } else {
                    i++;
                }
            }
            if (!progressed) {
                out.addAll(pending);
                break;
            }
        }
        return out;
    }

    private boolean allParentsPresent(Map<String, Object> row, List<String> selfFkColumns,
                                      String pkCol, List<Map<String, Object>> out) {
        for (String fk : selfFkColumns) {
            Object parentPk = row.get(fk);
            if (parentPk == null || LineageValueGuard.valuesEqual(parentPk, row.get(pkCol)))
                continue;
            if (!containsRow(out, pkCol, parentPk))
                return false;
        }
        return true;
    }

    private boolean containsRow(List<Map<String, Object>> out, String pkCol, Object pk) {
        for (Map<String, Object> row : out) {
            if (LineageValueGuard.valuesEqual(row.get(pkCol), pk))
                return true;
        }
        return false;
    }

    private void recordNumericPk(String entity, LineageEntityMeta meta, List<Map<String, Object>> rows,
                                 LoadResult result) {
        if (meta == null || rows.isEmpty())
            return;
        for (String pkCol : meta.pkColumns()) {
            LineageEntityMeta.ColumnMeta colMeta = meta.column(pkCol);
            if (colMeta == null)
                continue;
            String type = colMeta.stdDataType();
            if (type == null || !(type.equalsIgnoreCase("Long") || type.equalsIgnoreCase("INTEGER")))
                continue;
            long max = Long.MIN_VALUE;
            for (Map<String, Object> row : rows) {
                Object value = row.get(pkCol);
                if (value instanceof Number number)
                    max = Math.max(max, number.longValue());
            }
            if (max != Long.MIN_VALUE) {
                result.maxNumericPkByEntity.put(entity, max);
                result.numericPkColumnByEntity.put(entity, pkCol);
            }
            break;
        }
    }

}
