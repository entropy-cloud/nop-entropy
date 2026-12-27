/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dbtool.core.discovery.jdbc;

import io.nop.core.initialize.CoreInitialization;
import io.nop.dbtool.core.DataBaseMeta;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2686 Phase 1 fact-check harness (NOT a regression test of the discovery itself).
 *
 * <p>Records the actual aspect coverage of {@link JdbcMetaDiscovery} under the plan D2
 * switch set (includeRelations=false, includeIndexes=true, includeUniqueKeys=false,
 * ignoreUnknownType=false) against an H2 database seeded with uppercase DDL:
 * tables / columns / types / nullability / indexes / comments, a PK-less table, a
 * lowercase round-trip table, and a VIEW. Findings are recorded in
 * {@code ai-dev/analysis/2026-12/2026-12-27-2686-from-db-discovery-aspect-coverage.md}.
 *
 * <p>Rerun: {@code ~/nop-ib/bin/ib-run test --paths <this file> --json} (from the repo
 * root), or plain surefire {@code -Dtest=TestW2686DiscoveryAspectCoverage} in
 * nop-dbtool-core.
 */
class TestW2686DiscoveryAspectCoverage {

    private static Connection connection;

    @BeforeAll
    static void init() throws SQLException {
        CoreInitialization.initialize();
        connection = DriverManager.getConnection(
                "jdbc:h2:mem:w2686;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @AfterAll
    static void destroy() throws SQLException {
        if (connection != null)
            connection.close();
        CoreInitialization.destroy();
    }

    static void seed(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            // idempotent seed: same in-memory DB is shared across tests
            st.execute("DROP VIEW IF EXISTS V_ORDER");
            st.execute("DROP TABLE IF EXISTS T_ORDER");
            st.execute("DROP TABLE IF EXISTS NO_PK_T");
            st.execute("DROP TABLE IF EXISTS \"low_tab\"");
            st.execute("CREATE TABLE T_ORDER ("
                    + "ID BIGINT NOT NULL, "
                    + "ORDER_CODE VARCHAR(50) NOT NULL, "
                    // NOTE: DECIMAL is NOT in the H2 dialect's native type mapping
                    // (data-type-not-supported); NUMERIC is the supported spelling
                    + "AMOUNT NUMERIC(12,2), "
                    + "CREATED_TS TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                    + "REMARK CLOB, "
                    + "CONSTRAINT PK_T_ORDER PRIMARY KEY (ID))");
            st.execute("CREATE TABLE NO_PK_T (CODE VARCHAR(10), NAME VARCHAR(50))");
            st.execute("CREATE INDEX IDX_ORDER_CODE ON T_ORDER(ORDER_CODE)");
            st.execute("CREATE UNIQUE INDEX UDX_ORDER_AMT ON T_ORDER(AMOUNT)");
            st.execute("COMMENT ON TABLE T_ORDER IS 'order master'");
            st.execute("COMMENT ON COLUMN T_ORDER.ORDER_CODE IS 'biz code'");
            // lowercase round-trip probe: quoted lowercase identifiers in H2
            st.execute("CREATE TABLE \"low_tab\" (\"code_col\" VARCHAR(10))");
            st.execute("CREATE INDEX \"idx_low\" ON \"low_tab\"(\"code_col\")");
            st.execute("CREATE VIEW V_ORDER AS SELECT ID, ORDER_CODE FROM T_ORDER");
        }
    }

    /**
     * D2 switch set discovery with schemaPattern pinned to PUBLIC. Records and asserts
     * per-aspect coverage.
     */
    @Test
    void testAspectCoverageUnderD2Switches() throws SQLException {
        seed(connection);

        JdbcMetaDiscovery discovery = JdbcMetaDiscovery.forConnection(connection)
                .includeRelations(false)
                .includeIndexes(true)
                .includeUniqueKeys(false)
                .ignoreUnknownType(false);
        DataBaseMeta meta = discovery.discover(null, "PUBLIC", null);
        OrmModel model = meta.getOrmModel();

        List<OrmEntityModel> entities = model.getEntities();
        record("entityCount(PUBLIC)", entities.size());

        OrmEntityModel order = meta.getTable("T_ORDER");
        assertTrue(order != null, "T_ORDER discovered");
        record("table.tableName", order.getTableName());
        record("table.entityName", order.getName());
        record("table.className", order.getClassName());
        record("table.displayName(CommentAsDisplayName)", order.getDisplayName());
        record("table.comment", order.getComment());
        record("table.dbSchema", order.getDbSchema());

        // --- VIEW pollution under pinned PUBLIC schemaPattern ---
        OrmEntityModel view = meta.getTable("V_ORDER");
        assertTrue(view != null, "VIEW V_ORDER IS mixed in even with schemaPattern=PUBLIC");
        record("view.tableViewFlag", view.isTableView());

        // --- column aspect: name derivation, type mapping, nullable, comment ---
        OrmColumnModel code = order.getColumn("orderCode");
        assertTrue(code != null, "ORDER_CODE -> prop orderCode");
        record("col.code", code.getCode());
        record("col.propName", code.getName());
        record("col.stdSqlType", String.valueOf(code.getStdSqlType()));
        record("col.sqlType(raw)", code.getSqlType());
        record("col.precision", code.getPrecision());
        record("col.scale", code.getScale());
        record("col.mandatory(NOT NULL)", code.isMandatory());
        record("col.displayName(comment)", code.getDisplayName());
        record("col.comment", code.getComment());
        OrmColumnModel amount = order.getColumn("amount");
        record("col.nullable.mandatory", amount.isMandatory());
        OrmColumnModel remark = order.getColumn("remark");
        record("col.CLOB.stdSqlType", String.valueOf(remark.getStdSqlType()));
        OrmColumnModel created = order.getColumn("createdTs");
        record("col.TIMESTAMP.stdSqlType", String.valueOf(created.getStdSqlType()));
        record("col.default-value", created.getDefaultValue());

        // --- PK aspect ---
        record("cols.all", order.getColumns().stream().map(c -> c.getName() + "/" + c.getCode()
                + "/pk=" + c.isPrimary()).toList());
        // reserved short name: colCodeToPropName maps ID/id to "id_" (PROP_ID_)
        OrmColumnModel id = order.getColumn("id_");
        assertTrue(id.isPrimary(), "declared PK column marked primary");
        record("pk.name", order.getDbPkName());

        // --- silent PK synthesis on PK-less table (JdbcMetaDiscovery ~:412-414) ---
        OrmEntityModel noPk = meta.getTable("NO_PK_T");
        OrmColumnModel firstCol = noPk.getColumn("code");
        assertTrue(firstCol.isPrimary(),
                "PK-less table: first column silently promoted to primary key");
        record("pk-silent.firstColumn", firstCol.getCode());
        record("reserved-id.propName", id.getName());

        // --- index aspect (includeUniqueKeys=false) ---
        OrmIndexModel idx = order.getIndex("IDX_ORDER_CODE");
        assertTrue(idx != null, "plain index discovered");
        record("index.name", idx.getName());
        record("index.unique", idx.getUnique());
        record("index.columnName(prop)", idx.getColumns().get(0).getName());
        OrmIndexModel udx = order.getIndex("UDX_ORDER_AMT");
        assertTrue(udx != null,
                "unique index still lands in indexes even with includeUniqueKeys=false");
        record("unique-index.unique-flag", udx.getUnique());
        assertFalse(noPk.getIndexes() != null && !noPk.getIndexes().isEmpty(),
                "no index on NO_PK_T");

        // --- lowercase round-trip probe ---
        OrmEntityModel lowTab = meta.getTable("LOW_TAB");
        OrmEntityModel lowTabExact = meta.getTable("low_tab");
        record("lowercase.tableKey.upper", lowTab == null ? "null" : lowTab.getTableName());
        record("lowercase.tableKey.exact", lowTabExact == null ? "null" : lowTabExact.getTableName());
        OrmIndexModel lowIdx = (lowTab != null && lowTab.getIndexes() != null
                && !lowTab.getIndexes().isEmpty()) ? lowTab.getIndexes().get(0) : null;
        record("lowercase.indexName", lowIdx == null ? "null" : lowIdx.getName());
        if (lowTab != null) {
            record("lowercase.colCount", lowTab.getColumns() == null ? "null"
                    : lowTab.getColumns().size());
            record("lowercase.colNames", lowTab.getColumns() == null ? "null"
                    : lowTab.getColumns().stream().map(OrmColumnModel::getCode).toList());
        }
    }

    /**
     * Pins the H2 catalog/schemaPattern arguments. schemaPattern=null pulls in
     * INFORMATION_SCHEMA tables; "PUBLIC" does not; an unknown schema yields an empty
     * database (empty-baseline detection = PUBLIC table count 0).
     */
    @Test
    void testSchemaPatternPinning() throws SQLException {
        seed(connection);

        DataBaseMeta nullSchema = JdbcMetaDiscovery.forConnection(connection)
                .includeRelations(false)
                .includeIndexes(true)
                .includeUniqueKeys(false)
                .discover(null, null, null);
        record("tables(schemaPattern=null)", nullSchema.getTables().size());
        assertTrue(nullSchema.getTables().keySet().stream()
                        .anyMatch(t -> t.toUpperCase().contains("CONSTANTS") || t.toUpperCase().contains("INFORMATION")),
                "schemaPattern=null pollutes with system tables");

        DataBaseMeta publicSchema = JdbcMetaDiscovery.forConnection(connection)
                .includeRelations(false)
                .includeIndexes(true)
                .includeUniqueKeys(false)
                .discover(null, "PUBLIC", null);
        record("tables(schemaPattern=PUBLIC)", publicSchema.getTables().size());
        assertEquals(4, publicSchema.getTables().size(), "2 tables + 1 view + 1 lowercase table");

        DataBaseMeta otherSchema = JdbcMetaDiscovery.forConnection(connection)
                .includeRelations(false)
                .includeIndexes(true)
                .includeUniqueKeys(false)
                .discover(null, "NO_SUCH_SCHEMA", null);
        record("tables(schemaPattern=NO_SUCH_SCHEMA)", otherSchema.getTables().size());
        assertEquals(0, otherSchema.getTables().size());
    }

    static void record(Object key, Object value) {
        String line = "[2686-P1] " + key + " = " + value;
        System.out.println(line);
        // junit-fork only captures stdout on failure: also persist to _tmp for the green path
        try {
            java.nio.file.Path out = java.nio.file.Paths
                    .get(System.getProperty("user.dir"), "_tmp", "w2686-aspect-coverage.txt");
            java.nio.file.Files.createDirectories(out.getParent());
            java.nio.file.Files.writeString(out, line + "\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            // best effort evidence capture only
        }
    }
}
