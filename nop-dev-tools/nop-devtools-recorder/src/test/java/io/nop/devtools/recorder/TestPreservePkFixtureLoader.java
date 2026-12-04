package io.nop.devtools.recorder;

import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.replay.PreservePkFixtureLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestPreservePkFixtureLoader {
    @TempDir
    File tempDir;

    private File writeFixtureDir(String entityCsv, List<String> headers, List<Map<String, Object>> rows,
                                 int loadOrder) throws Exception {
        File fixtureDir = new File(tempDir, "fixture" + System.nanoTime());
        File csv = new File(fixtureDir, "snapshots/init/" + entityCsv + ".csv");
        csv.getParentFile().mkdirs();
        io.nop.core.resource.record.csv.CsvHelper.writeCsv(
                new io.nop.core.resource.impl.FileResource(csv),
                org.apache.commons.csv.CSVFormat.DEFAULT, headers, rows);

        List<Map<String, Object>> tables = new ArrayList<>();
        Map<String, Object> tableEntry = new LinkedHashMap<>();
        tableEntry.put("table", entityCsv);
        tableEntry.put("layer", "payload");
        tableEntry.put("loadOrder", loadOrder);
        tableEntry.put("rowCount", rows.size());
        tableEntry.put("csv", "snapshots/init/" + entityCsv + ".csv");
        tableEntry.put("sha256", io.nop.autotest.bundle.FixtureBundleExporter.sha256(csv));
        tableEntry.put("maskedColumns", List.of());
        tables.add(tableEntry);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", "init");
        snapshot.put("tables", tables);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("formatVersion", 1);
        manifest.put("bundleName", "test");
        manifest.put("snapshots", List.of(snapshot));
        File manifestFile = new File(fixtureDir, "manifest.json5");
        manifestFile.getParentFile().mkdirs();
        io.nop.commons.util.FileHelper.writeText(manifestFile,
                io.nop.core.lang.json.JsonTool.serialize(manifest, true), null);
        return fixtureDir;
    }

    @Test
    public void testStdDataTypeConversionAndPkPreserved() throws Exception {
        LineageEntityMeta meta = new LineageEntityMeta("Order");
        meta.column("orderId", new LineageEntityMeta.ColumnMeta("orderId", "Long", true, true));
        meta.column("version", new LineageEntityMeta.ColumnMeta("version", "Integer", false, false));
        LineageEntityMetaProvider provider = name -> "Order".equals(name) ? meta : null;

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("orderId", "9001");
        row.put("version", "2");
        row.put("remark", "preset");
        rows.add(row);
        File fixtureDir = writeFixtureDir("Order", List.of("orderId", "version", "remark"), rows, 1);

        List<Map<String, Object>> inserted = new ArrayList<>();
        PreservePkFixtureLoader.LoadResult result = new PreservePkFixtureLoader(provider)
                .load(fixtureDir, (entity, r) -> inserted.add(r));

        assertEquals(1, inserted.size());
        // 按 stdDataType 转换为原生 Long，PK/VERSION 原样保留
        assertEquals(9001L, inserted.get(0).get("orderId"));
        assertEquals(2L, inserted.get(0).get("version"));
        assertEquals("preset", inserted.get(0).get("remark"));
        assertEquals(9001L, result.maxNumericPkByEntity.get("Order"));
        assertEquals("orderId", result.numericPkColumnByEntity.get("Order"));
    }

    @Test
    public void testSelfForeignKeyTopologicalOrder() throws Exception {
        LineageEntityMeta meta = new LineageEntityMeta("TreeNode");
        meta.column("nodeId", new LineageEntityMeta.ColumnMeta("nodeId", "Long", true, true));
        meta.column("parentId", new LineageEntityMeta.ColumnMeta("parentId", "Long", false, false));
        meta.relation("parentId", "TreeNode", "nodeId");
        LineageEntityMetaProvider provider = name -> "TreeNode".equals(name) ? meta : null;

        // CSV 顺序故意子行在前、父行在后
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> child = new LinkedHashMap<>();
        child.put("nodeId", "2");
        child.put("parentId", "1");
        rows.add(child);
        Map<String, Object> parent = new LinkedHashMap<>();
        parent.put("nodeId", "1");
        parent.put("parentId", null);
        rows.add(parent);
        File fixtureDir = writeFixtureDir("TreeNode", List.of("nodeId", "parentId"), rows, 1);

        List<Map<String, Object>> inserted = new ArrayList<>();
        new PreservePkFixtureLoader(provider).load(fixtureDir, (entity, r) -> inserted.add(r));

        assertEquals(2, inserted.size());
        assertEquals(1L, inserted.get(0).get("nodeId"));
        assertEquals(2L, inserted.get(1).get("nodeId"));
    }

    @Test
    public void testCompositePkRowsKeptInOrder() throws Exception {
        LineageEntityMeta meta = new LineageEntityMeta("CompKey");
        meta.column("pkA", new LineageEntityMeta.ColumnMeta("pkA", "Long", true, true));
        meta.column("pkB", new LineageEntityMeta.ColumnMeta("pkB", "Long", true, true));
        LineageEntityMetaProvider provider = name -> "CompKey".equals(name) ? meta : null;

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> row1 = new LinkedHashMap<>();
        row1.put("pkA", "1");
        row1.put("pkB", "100");
        rows.add(row1);
        Map<String, Object> row2 = new LinkedHashMap<>();
        row2.put("pkA", "1");
        row2.put("pkB", "101");
        rows.add(row2);
        File fixtureDir = writeFixtureDir("CompKey", List.of("pkA", "pkB"), rows, 1);

        List<Map<String, Object>> inserted = new ArrayList<>();
        PreservePkFixtureLoader.LoadResult result = new PreservePkFixtureLoader(provider)
                .load(fixtureDir, (entity, r) -> inserted.add(r));
        assertEquals(2, inserted.size());
        assertEquals(100L, inserted.get(0).get("pkB"));
        assertEquals(101L, inserted.get(1).get("pkB"));
        assertTrue(result.maxNumericPkByEntity.isEmpty() || result.maxNumericPkByEntity.containsKey("CompKey"));
    }
}
