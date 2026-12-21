package io.nop.dbtool.core.diff;

import io.nop.commons.type.StdSqlType;
import io.nop.orm.model.OrmColumnModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pairing matrix for ColumnRenamePairing: 0/1/many renames, propId=0,
 * type mismatch, precision shrink, ambiguous propId, entity-level
 * propId-set gate (mid-entity insertion must produce zero renames) and
 * the suspiciousMassRename threshold.
 */
public class TestColumnRenamePairing {

    private OrmColumnModel col(String name, String code, int propId, StdSqlType type,
                               Integer precision, Integer scale) {
        OrmColumnModel col = new OrmColumnModel();
        col.setName(name);
        col.setCode(code);
        col.setPropId(propId);
        col.setStdSqlType(type);
        col.setPrecision(precision);
        col.setScale(scale);
        return col;
    }

    @Test
    void testNoDifferences() {
        List<OrmColumnModel> cols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("name", "NAME", 2, StdSqlType.VARCHAR, 100, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(cols, cols);
        assertTrue(result.getRenames().isEmpty());
        assertTrue(result.getAdded().isEmpty());
        assertTrue(result.getDropped().isEmpty());
        assertTrue(result.getAltered().isEmpty());
        assertFalse(result.isPropIdSetChanged());
        assertFalse(result.isSuspiciousMassRename());
    }

    @Test
    void testSingleRename() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("docStatus", "DOC_STATUS", 2, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("status", "STATUS", 2, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertEquals(1, result.getRenames().size());
        assertEquals("DOC_STATUS", result.getRenames().get(0).getOldColumn().getCode());
        assertEquals("STATUS", result.getRenames().get(0).getNewColumn().getCode());
        assertTrue(result.getAdded().isEmpty());
        assertTrue(result.getDropped().isEmpty());
        assertFalse(result.isPropIdSetChanged());
    }

    @Test
    void testSameCodeTypeChangeIsAlterNotRename() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("remark", "REMARK", 1, StdSqlType.VARCHAR, 100, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("remark", "REMARK", 1, StdSqlType.VARCHAR, 500, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(1, result.getAltered().size());
        assertEquals("REMARK", result.getAltered().get(0).getCode());
    }

    @Test
    void testPropIdZeroNeverPairs() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("oldName", "OLD_NAME", 0, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("newName", "NEW_NAME", 0, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(1, result.getDropped().size());
        assertEquals(1, result.getAdded().size());
    }

    @Test
    void testMissingPropIdOnReverseEngineeredModelNeverPairs() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("oldName", "OLD_NAME", 1, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("newName", "NEW_NAME", 0, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(1, result.getDropped().size());
        assertEquals(1, result.getAdded().size());
    }

    @Test
    void testTypeMismatchDoesNotPair() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("a", "COL_A", 1, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("b", "COL_B", 1, StdSqlType.VARCHAR, 10, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(1, result.getDropped().size());
        assertEquals(1, result.getAdded().size());
    }

    @Test
    void testPrecisionShrinkDoesNotPair() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("a", "COL_A", 1, StdSqlType.VARCHAR, 100, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("b", "COL_B", 1, StdSqlType.VARCHAR, 50, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(1, result.getDropped().size());
        assertEquals(1, result.getAdded().size());
    }

    @Test
    void testAmbiguousDuplicatePropIdDoesNotPair() {
        // same propId twice on each side -> ambiguous, all fall back to add/drop
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("a1", "COL_A1", 1, StdSqlType.INTEGER, null, null),
            col("a2", "COL_A2", 1, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("b1", "COL_B1", 1, StdSqlType.INTEGER, null, null),
            col("b2", "COL_B2", 1, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty());
        assertEquals(2, result.getDropped().size());
        assertEquals(2, result.getAdded().size());
    }

    @Test
    void testManyRenames() {
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("a", "COL_A", 2, StdSqlType.INTEGER, null, null),
            col("b", "COL_B", 3, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("x", "COL_X", 2, StdSqlType.INTEGER, null, null),
            col("y", "COL_Y", 3, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertEquals(2, result.getRenames().size());
        assertTrue(result.getAdded().isEmpty());
        assertTrue(result.getDropped().isEmpty());
        // 2 candidates >= ceil(min(3,3)/2)=2 -> mass-rename diagnostic
        assertTrue(result.isSuspiciousMassRename());
    }

    @Test
    void testMidEntityInsertionYieldsZeroRenames() {
        // Inserting a column in the middle shifts dense positional propIds:
        // the entity-level propId-set gate must disable pairing entirely.
        List<OrmColumnModel> oldCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("docStatus", "DOC_STATUS", 2, StdSqlType.INTEGER, null, null),
            col("amount", "AMOUNT", 3, StdSqlType.DOUBLE, null, null));
        List<OrmColumnModel> newCols = Arrays.asList(
            col("id", "ID", 1, StdSqlType.VARCHAR, 36, null),
            col("handlerId", "HANDLER_ID", 2, StdSqlType.INTEGER, null, null),
            col("docStatus", "DOC_STATUS", 3, StdSqlType.INTEGER, null, null),
            col("amount", "AMOUNT", 4, StdSqlType.DOUBLE, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertTrue(result.getRenames().isEmpty(), "mid-entity insertion must produce zero renames");
        assertTrue(result.isPropIdSetChanged());
        // DOC_STATUS still exists on both sides by code (only its propId
        // shifted), so the only code-level change is the inserted HANDLER_ID
        assertEquals(0, result.getDropped().size());
        assertEquals(1, result.getAdded().size());
        assertFalse(result.getDiagnostics().isEmpty());
    }

    @Test
    void testBelowMassRenameThreshold() {
        // 1 rename among 4 columns on each side: ceil(4/2)=2 > 1 -> no flag
        List<OrmColumnModel> oldCols = new ArrayList<>();
        oldCols.add(col("id", "ID", 1, StdSqlType.VARCHAR, 36, null));
        oldCols.add(col("a", "COL_A", 2, StdSqlType.INTEGER, null, null));
        oldCols.add(col("b", "COL_B", 3, StdSqlType.INTEGER, null, null));
        oldCols.add(col("c", "COL_C", 4, StdSqlType.INTEGER, null, null));
        List<OrmColumnModel> newCols = new ArrayList<>();
        newCols.add(col("id", "ID", 1, StdSqlType.VARCHAR, 36, null));
        newCols.add(col("x", "COL_X", 2, StdSqlType.INTEGER, null, null));
        newCols.add(col("b", "COL_B", 3, StdSqlType.INTEGER, null, null));
        newCols.add(col("c", "COL_C", 4, StdSqlType.INTEGER, null, null));
        ColumnPairingResult result = ColumnRenamePairing.pair(oldCols, newCols);
        assertEquals(1, result.getRenames().size());
        assertFalse(result.isSuspiciousMassRename());
    }
}
