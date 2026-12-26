/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.IFunctionModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.DaoErrors;
import io.nop.orm.ddl.model.DdlColumnDef;
import io.nop.orm.ddl.model.DdlIndexDef;
import io.nop.orm.ddl.model.DdlTableDef;
import io.nop.orm.ddl.model.DdlUniqueKeyDef;
import io.nop.orm.ddl.model.DdlViewDef;
import io.nop.orm.ddl.model.DdlSequenceDef;
import io.nop.orm.ddl.model.DdlForeignKeyDef;
import io.nop.orm.AbstractJdbcTestCase;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmUniqueKeyModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestDdlSqlCreator extends AbstractJdbcTestCase {

    @Test
    public void testGenCreateTables() {
        IResource resource = VirtualFileSystem.instance().getResource("/nop/test/orm/app.orm.xml");
        OrmModel ormModel = (OrmModel) DslModelHelper.loadDslModel(resource);
        String sql = DdlSqlCreator.forDialect("mysql").createTables(ormModel.getEntityModelsInTopoOrder(), true);
        System.out.println(sql);

        sql = DdlSqlCreator.forDialect("h2").createTables(ormModel.getEntities(), true);

        jdbcTemplate.executeMultiSql(new SQL(sql));
    }

    /**
     * R1.9 / 平台工单-2.5：createTables 必须物化 model 中的 index（含 unique=true）。
     * 此前 create 路径只输出 CreateTable，index 块一概丢失（deploy 与运行时自动建表同病）。
     */
    @Test
    public void testCreateTablesMaterializesIndexes() {
        IResource resource = VirtualFileSystem.instance().getResource("/nop/test/orm/app.orm.xml");
        OrmModel ormModel = (OrmModel) DslModelHelper.loadDslModel(resource);

        // 为测试注入一个带 unique=true 与普通 index 的实体（若测试模型本身无 index 块）
        boolean hasIndex = ormModel.getEntityModels().stream().anyMatch(e -> !((io.nop.orm.model.OrmEntityModel) e).getIndexes().isEmpty());
        OrmEntityModel target = ormModel.getEntityModels().stream()
                .map(e -> (OrmEntityModel) e)
                .filter(e -> !e.getIndexes().isEmpty()).findFirst()
                .orElseGet(() -> {
                    OrmEntityModel e = (OrmEntityModel) ormModel.getEntityModels().iterator().next();
                    OrmIndexModel idx = new OrmIndexModel();
                    idx.setName("IDX_TEST_R19_UNIQUE");
                    idx.setUnique(true);
                    OrmColumnModel col = e.getColumns().iterator().next();
                    io.nop.orm.model.OrmIndexColumnModel colModel = new io.nop.orm.model.OrmIndexColumnModel();
                    colModel.setName(col.getName());
                    idx.setColumns(new ArrayList<>(Collections.singletonList(colModel)));
                    e.getIndexes().add(idx);
                    return e;
                });
        org.junit.jupiter.api.Assertions.assertTrue(
                target.getIndexes().stream().anyMatch(i -> Boolean.TRUE.equals(i.getUnique())) || !target.getIndexes().isEmpty(),
                "test premise: at least one index present");

        String sql = DdlSqlCreator.forDialect("mysql").createTables(ormModel.getEntityModelsInTopoOrder(), true);
        org.junit.jupiter.api.Assertions.assertTrue(
                sql.contains("create index") || sql.contains("create unique index"),
                "index DDL must be materialized by createTables: " + sql);
    }

    @Test
    public void testReflection() {
        IClassModel classModel = ReflectionManager.instance().getClassModel(DdlSqlCreator.class);
        IFunctionModel fn = classModel.getMethodsByName("createTables").getUniqueMethod(2);
        assertNotNull(fn);
    }

    /**
     * 2678 WI16 Phase 1 / D1③：类型化缺省值经方言字面量方法渲染（原
     * nop-db-migration 已删除死代码 renderDefaultValue 的等价语义金样，
     * 落在 live xlib 渲染路径上）。
     */
    @Test
    public void testTypedDefaultsRenderThroughDialectLiterals() {
        IDialect dialect = DialectManager.instance().getDialect("h2");

        java.util.List<DdlColumnDef> cols = new ArrayList<>();
        cols.add(new DdlColumnDef("id", StdSqlType.VARCHAR, 32, 0, false, null, false, null, null, null));
        cols.add(new DdlColumnDef("c_s", StdSqlType.VARCHAR, 100, 0, true, "abc", false, null, null, null));
        cols.add(new DdlColumnDef("c_n", StdSqlType.INTEGER, null, 0, true, 42, false, null, null, null));
        cols.add(new DdlColumnDef("c_b", StdSqlType.BOOLEAN, null, 0, true, Boolean.TRUE, false, null, null, null));
        cols.add(new DdlColumnDef("c_d", StdSqlType.DATE, null, 0, true,
                java.time.LocalDate.of(2020, 1, 2), false, null, null, null));
        cols.add(new DdlColumnDef("c_dt", StdSqlType.DATETIME, null, 0, true,
                java.time.LocalDateTime.of(2020, 1, 2, 3, 4, 5), false, null, null, null));
        DdlTableDef table = new DdlTableDef("my_default_probe", null, null, false, cols,
                Collections.singletonList("id"), Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList());

        String sql = DdlSqlCreator.forDialect("h2").createTable(table, false);
        assertTrue(sql.contains(dialect.getStringLiteral("abc")), "string default literal: " + sql);
        assertTrue(sql.contains(dialect.getValueLiteral(42)), "numeric default literal: " + sql);
        assertTrue(sql.contains(dialect.getBooleanValueLiteral(true)), "boolean default literal: " + sql);
        assertTrue(sql.contains(dialect.getDateLiteral(java.time.LocalDate.of(2020, 1, 2))),
                "date default literal: " + sql);
        assertTrue(sql.contains(dialect.getDateTimeLiteral(java.time.LocalDateTime.of(2020, 1, 2, 3, 4, 5))),
                "datetime default literal: " + sql);

        jdbcTemplate.executeMultiSql(new SQL(sql));
    }

    /**
     * WI2 D7：RenameTable 在已实测方言（h2）上渲染真实 SQL，并可被 H2 执行。
     */
    @Test
    public void testRenameTableRendersAndExecutesOnH2() {
        jdbcTemplate.executeUpdate(SQL.begin().sql("create table rename_probe (id int)").end());

        String sql = DdlSqlCreator.forDialect("h2")
                .renameTable("rename_probe", "rename_probe_v1");
        assertEquals("alter table RENAME_PROBE rename to RENAME_PROBE_V1", sql);

        jdbcTemplate.executeUpdate(SQL.begin().append(sql).end());
        assertTrue(jdbcTemplate.existsTable("default", "rename_probe_v1"));
        assertFalse(jdbcTemplate.existsTable("default", "rename_probe"));
    }

    /**
     * WI2 D7：无方言覆盖时类型化失败，绝不渲染猜测 SQL 或回落到其他方言模板。
     */
    @Test
    public void testRenameTableIsTypedUnsupportedWithoutDialectOverride() {
        NopException e = assertThrows(NopException.class,
                () -> DdlSqlCreator.forDialect("mysql").renameTable("rename_probe", "rename_probe_v1"));
        assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(), e.getErrorCode());
    }

    // ==================== WI15 plan 2677 Phase 4 修正项 ====================

    /**
     * Phase 4 修正：comment-only 列更新经 legacy {@code modifyColumn(IColumnModel, IColumnModel)}
     * 入口必须产出非空 DDL（h2 {@code ModifyColumn} 的独立 {@code COMMENT ON COLUMN} 语句），
     * 且可在 H2 内存库执行——此前该入口对 comment-only 更新返回空串，comment 变更被静默丢弃。
     */
    @Test
    public void testCommentOnlyModifyColumnProducesNonEmptyExecutableDdlOnH2() {
        OrmColumnModel pk = new OrmColumnModel();
        pk.setName("sid");
        pk.setCode("SID");
        pk.setPropId(1);
        pk.setPrimary(true);
        pk.setStdSqlType(StdSqlType.INTEGER);
        OrmColumnModel col = new OrmColumnModel();
        col.setName("name");
        col.setCode("NAME");
        col.setPropId(2);
        col.setStdSqlType(StdSqlType.VARCHAR);
        col.setPrecision(100);

        OrmEntityModel entity = new OrmEntityModel();
        entity.setName("test.ddl.CommentProbe");
        entity.setTableName("COMMENT_PROBE");
        entity.setColumns(new ArrayList<>(Arrays.asList(pk, col)));
        OrmModel model = new OrmModel();
        model.setEntities(new ArrayList<>(Collections.singletonList(entity)));
        model.init();

        OrmColumnModel oldCol = col.cloneInstance();
        assertFalse(oldCol.getComment() != null, "old column must have no comment");
        col.setComment("注释探测");

        String sql = DdlSqlCreator.forDialect("h2").modifyColumn(col, oldCol);
        assertNotNull(sql);
        assertFalse(sql.isEmpty(), "comment-only update must not produce empty DDL");
        assertTrue(sql.contains("COMMENT ON COLUMN"), "comment change must render COMMENT ON COLUMN: " + sql);

        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("create table COMMENT_PROBE (SID int not null primary key, NAME varchar(100))").end());
        jdbcTemplate.executeUpdate(SQL.begin().append(sql).end());
    }

    // ==================== WI15 plan 2677 Phase 1 ====================

    private static OrmModel loadTestOrmModel() {
        IResource resource = VirtualFileSystem.instance().getResource("/nop/test/orm/app.orm.xml");
        return (OrmModel) DslModelHelper.loadDslModel(resource);
    }

    /**
     * D2/D6：旧 IEntityModel 入口内部委托输入模型入口——对同一 ORM 模型，两类入口输出
     * 逐字节一致（一致性金样）。
     */
    @Test
    public void testEntityEntryAndInputModelEntryProduceIdenticalDdl() {
        OrmModel ormModel = loadTestOrmModel();
        for (String dialectName : new String[]{"h2", "mysql"}) {
            DdlSqlCreator creator = DdlSqlCreator.forDialect(dialectName);
            for (IEntityModel entity : ormModel.getEntityModels()) {
                DdlTableDef def = DdlTableDef.of(entity);

                assertEquals(creator.createTable(entity), creator.createTable(def),
                        "createTable mismatch on " + entity.getName() + " / " + dialectName);
                assertEquals(creator.dropTable(entity, true), creator.dropTable(def, true),
                        "dropTable mismatch on " + entity.getName() + " / " + dialectName);
                assertEquals(creator.dropTable(entity, false), creator.dropTable(def, false),
                        "dropTable(ifExists=false) mismatch on " + entity.getName());

                OrmColumnModel col = (OrmColumnModel) entity.getColumns().iterator().next();
                DdlColumnDef colDef = def.getColumnByCode(col.getCode(), false);
                assertEquals(creator.addColumn(col), creator.addColumn(def, colDef),
                        "addColumn mismatch on " + entity.getName() + "." + col.getCode());
                assertEquals(creator.dropColumn(col), creator.dropColumn(def, colDef),
                        "dropColumn mismatch on " + entity.getName() + "." + col.getCode());
                assertEquals(creator.modifyColumn(col, col), creator.modifyColumn(def, colDef, colDef),
                        "modifyColumn mismatch on " + entity.getName() + "." + col.getCode());
            }
        }
    }

    /**
     * D2/D6：唯一键/索引入口与分片重载（physicalTableName 重定向）的一致性金样。
     */
    @Test
    public void testKeyIndexAndShardEntriesConsistent() {
        OrmModel ormModel = loadTestOrmModel();
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        for (IEntityModel entity : ormModel.getEntityModels()) {
            DdlTableDef def = DdlTableDef.of(entity);

            assertEquals(creator.createTable(entity, false, "SHARD_2"), creator.createTable(def, false, "SHARD_2"),
                    "createTable(shard) mismatch on " + entity.getName());
            assertTrue(creator.createTable(def, false, "SHARD_2").contains("SHARD_2"),
                    "physical table name must redirect CreateTable");

            OrmColumnModel col = (OrmColumnModel) entity.getColumns().iterator().next();
            DdlColumnDef colDef = def.getColumnByCode(col.getCode(), false);
            assertEquals(creator.addColumn(col, "SHARD_3"), creator.addColumn(def, colDef, "SHARD_3"),
                    "addColumn(shard) mismatch on " + entity.getName());
            assertTrue(creator.addColumn(def, colDef, "SHARD_3").contains("SHARD_3"),
                    "physical table name must redirect AddColumn");

            for (OrmUniqueKeyModel uk : ((OrmEntityModel) entity).getUniqueKeys()) {
                DdlUniqueKeyDef ukDef = findUniqueKeyDef(def, uk);
                if (ukDef == null)
                    continue;
                assertEquals(creator.addUniqueKey(entity, uk), creator.addUniqueKey(def, ukDef),
                        "addUniqueKey mismatch on " + entity.getName() + "." + uk.getName());
                assertEquals(creator.dropUniqueKey(entity, uk), creator.dropUniqueKey(def, ukDef),
                        "dropUniqueKey mismatch on " + entity.getName() + "." + uk.getName());
            }
            for (OrmIndexModel ix : ((OrmEntityModel) entity).getIndexes()) {
                DdlIndexDef ixDef = findIndexDef(def, ix);
                if (ixDef == null)
                    continue;
                assertEquals(creator.addIndex(entity, ix), creator.addIndex(def, ixDef),
                        "addIndex mismatch on " + entity.getName() + "." + ix.getName());
                assertEquals(creator.dropIndex(entity, ix), creator.dropIndex(def, ixDef),
                        "dropIndex mismatch on " + entity.getName() + "." + ix.getName());
            }
        }
    }

    private static DdlUniqueKeyDef findUniqueKeyDef(DdlTableDef def, OrmUniqueKeyModel uk) {
        for (DdlUniqueKeyDef candidate : def.getUniqueKeys()) {
            if (candidate.getName() != null && candidate.getName().equals(uk.getName()))
                return candidate;
        }
        return null;
    }

    private static DdlIndexDef findIndexDef(DdlTableDef def, OrmIndexModel ix) {
        for (DdlIndexDef candidate : def.getIndexes()) {
            if (candidate.getName() != null && candidate.getName().equals(ix.getName()))
                return candidate;
        }
        return null;
    }

    /**
     * 设计 03 §4.2 确定性门禁：同一输入模型渲染两次字节相等（含无序输入的规范顺序化）。
     */
    @Test
    public void testInputModelRenderingIsDeterministic() {
        DdlTableDef table = buildSampleTable();
        Function<DdlTableDef, String> render = def -> DdlSqlCreator.forDialect("h2").createTable(def, false);
        String first = render.apply(table);
        String second = render.apply(table);
        assertEquals(first, second, "same input model must render byte-identical DDL");

        String mysqlFirst = DdlSqlCreator.forDialect("mysql").createTable(table, false);
        String mysqlSecond = DdlSqlCreator.forDialect("mysql").createTable(table, false);
        assertEquals(mysqlFirst, mysqlSecond);

        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        assertEquals(creator.addIndex(table, table.getIndexes().get(0)),
                creator.addIndex(table, table.getIndexes().get(0)));
    }

    /**
     * 设计 03 §4.2 规范顺序：索引/唯一键/外键按逻辑名排序——乱序输入渲染出稳定顺序。
     */
    @Test
    public void testCanonicalOrderingOfKeysAndIndexes() {
        DdlTableDef table = buildSampleTable();
        assertEquals("IDX_A", table.getIndexes().get(0).getName());
        assertEquals("IDX_Z", table.getIndexes().get(1).getName());

        String sql = DdlSqlCreator.forDialect("h2").addIndex(table, table.getIndexes().get(0));
        assertTrue(sql.contains("IDX_A"), "sorted index must be resolvable: " + sql);
        assertTrue(sql.contains("My_Sample_Table".toUpperCase()) || sql.toLowerCase().contains("my_sample_table"),
                "index DDL must reference table: " + sql);
    }

    private static DdlTableDef buildSampleTable() {
        java.util.List<DdlColumnDef> cols = new ArrayList<>();
        cols.add(new DdlColumnDef("id", StdSqlType.VARCHAR, 32, 0, false, null, false, null, null, null));
        cols.add(new DdlColumnDef("name", StdSqlType.VARCHAR, 100, 0, true, "sample", false, "名称", null, null));
        cols.add(new DdlColumnDef("amount", StdSqlType.DECIMAL, 20, 4, true, null, false, null, null, null));

        java.util.List<String> pk = Collections.singletonList("id");
        java.util.List<DdlUniqueKeyDef> keys = new ArrayList<>();
        keys.add(new DdlUniqueKeyDef("UK_Z", "UK_Z", null, Collections.singletonList("name")));
        keys.add(new DdlUniqueKeyDef("UK_A", "UK_A", null, Collections.singletonList("name")));
        java.util.List<DdlIndexDef> idxs = new ArrayList<>();
        idxs.add(DdlIndexDef.ofColumns("IDX_Z", false, Collections.singletonList("name")));
        idxs.add(DdlIndexDef.ofColumns("IDX_A", true, Collections.singletonList("name")));
        return new DdlTableDef("My_Sample_Table", "样例表", "样例表注释", false, cols, pk, keys,
                Collections.emptyList(), idxs);
    }

    /**
     * D2/Exit「无静默跳过」：无方言覆盖且方言不支持的能力抛类型化
     * {@code ERR_SQL_FEATURE_NOT_SUPPORTED}，绝不渲染空语句或猜测 SQL。
     * WI15 Phase 2 后基础 {@code ddl.xlib} 已承接视图/外键标签，残余类型化负例集中在
     * 序列（方言能力位 {@code supportSequence=false}，如 mysql）。
     */
    @Test
    public void testMissingCapabilityTagsFailTyped() {
        // mysql 声明 supportSequence=false（mysql.dialect.xml），序列入口必须类型化失败
        DdlSqlCreator creator = DdlSqlCreator.forDialect("mysql");
        assertTypedUnsupported(() -> creator.createSequence(new DdlSequenceDef("seq_probe")));
        assertTypedUnsupported(() -> creator.dropSequence("seq_probe"));
    }

    // ==================== WI15 plan 2677 Phase 2 ====================

    /**
     * H2 实测（D4 纪律）：视图外壳标签渲染出的 SQL 在 H2 内存库真实执行。
     * EQL 编译归 WI18——此处视图体是已校验 SQL 文本。
     */
    @Test
    public void testViewTagsRenderAndExecuteOnH2() {
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        jdbcTemplate.executeUpdate(SQL.begin().sql("create table view_probe (id int)").end());

        String createSql = creator.createView(new DdlViewDef("v_probe", "select id from view_probe"));
        assertEquals("create view V_PROBE as select id from view_probe", createSql);
        jdbcTemplate.executeMultiSql(new SQL(createSql));
        assertTrue(jdbcTemplate.existsTable("default", "V_PROBE"));

        String dropSql = creator.dropView("v_probe", false);
        assertEquals("drop view V_PROBE", dropSql);
        jdbcTemplate.executeMultiSql(new SQL(dropSql));

        String dropIfSql = creator.dropView("v_probe", true);
        assertEquals("drop view if exists V_PROBE", dropIfSql);
        jdbcTemplate.executeMultiSql(new SQL(dropIfSql));
    }

    /**
     * H2 实测（D4 纪律）：序列标签经 {@code IDialect} 序列方法渲染，可执行。
     */
    @Test
    public void testSequenceTagsRenderAndExecuteOnH2() {
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");

        String createSql = creator.createSequence(new DdlSequenceDef("seq_probe", 100L, 5));
        assertEquals("create sequence SEQ_PROBE start with 100 increment by 5", createSql.trim());
        jdbcTemplate.executeMultiSql(new SQL(createSql));

        String dropSql = creator.dropSequence("seq_probe");
        assertEquals("drop sequence SEQ_PROBE", dropSql.trim());
        jdbcTemplate.executeMultiSql(new SQL(dropSql));
    }

    /**
     * H2 实测（D4 纪律）：外键标签渲染出的 SQL 在 H2 内存库真实执行（含分片重定向）。
     */
    @Test
    public void testForeignKeyTagsRenderAndExecuteOnH2() {
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        jdbcTemplate.executeMultiSql(new SQL(
                "create table fk_ref (id varchar(32) primary key)"));

        DdlTableDef table = buildSampleTable();
        DdlForeignKeyDef fk = new DdlForeignKeyDef("FK_PROBE",
                Collections.singletonList("name"), "fk_ref", Collections.singletonList("id"));

        String addSql = creator.addForeignKey(table, fk);
        assertEquals(
                "alter table MY_SAMPLE_TABLE add constraint FK_PROBE foreign key (NAME) references FK_REF (ID)",
                addSql);
        // 建表带被引用列后真实执行外键 DDL
        jdbcTemplate.executeMultiSql(new SQL(creator.createTable(table)));
        jdbcTemplate.executeMultiSql(new SQL(addSql));

        String dropSql = creator.dropForeignKey(table, "FK_PROBE");
        assertEquals("alter table MY_SAMPLE_TABLE drop constraint FK_PROBE", dropSql);
        jdbcTemplate.executeMultiSql(new SQL(dropSql));

        // 分片重定向：physicalTableName 优先于模型表名（plan 2320 语义）
        String shardSql = creator.addForeignKey(table, fk, "SHARD_4");
        assertTrue(shardSql.startsWith("alter table SHARD_4 "), "physical table name must redirect AddForeignKey: " + shardSql);
        String shardDropSql = creator.dropForeignKey(table, "FK_PROBE", "SHARD_4");
        assertEquals("alter table SHARD_4 drop constraint FK_PROBE", shardDropSql);
    }

    /**
     * F2 裁定金样：同一键定义经 {@code createTable} 内联（{@code TableUniqueConstraints}）
     * 与独立 {@code AddUniqueKey}/{@code DropUniqueKey} 标签两路渲染，约束片段
     * （constraint 名 + 列列表，同一 xlib 方言事实源）一致。
     */
    @Test
    public void testUniqueKeyInlineAndStandaloneConsistency() {
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        DdlTableDef table = buildSampleTable();
        // 内联路：真实建表（内联唯一键随 createTable 落库）
        jdbcTemplate.executeMultiSql(new SQL(creator.createTable(table)));
        String createSql = creator.createTable(table);
        for (DdlUniqueKeyDef uk : table.getUniqueKeys()) {
            // 独立路：AddUniqueKey 输出中的约束片段
            String addSql = creator.addUniqueKey(table, uk);
            String inlineFragment = extractInlineUniqueFragment(createSql, uk.getConstraint());
            String standaloneFragment = extractStandaloneUniqueFragment(addSql, uk.getConstraint());
            assertNotNull(inlineFragment, "inline unique key " + uk.getConstraint() + " missing in createTable: " + createSql);
            assertEquals(standaloneFragment, inlineFragment,
                    "same key definition must produce identical constraint fragment on both paths");
            // 两路均可被 H2 执行：内联已建，独立路先 drop 再 add
            jdbcTemplate.executeMultiSql(new SQL(creator.dropUniqueKey(table, uk)));
            jdbcTemplate.executeMultiSql(new SQL(addSql));
        }
    }

    private static String extractInlineUniqueFragment(String createSql, String constraint) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("constraint " + java.util.regex.Pattern.quote(constraint) + " unique \\(([^)]*)\\)")
                .matcher(createSql);
        return m.find() ? "constraint " + constraint + " unique (" + m.group(1) + ")" : null;
    }

    private static String extractStandaloneUniqueFragment(String addSql, String constraint) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("add constraint " + java.util.regex.Pattern.quote(constraint) + "\\s+unique \\(([^)]*)\\)")
                .matcher(addSql);
        return m.find() ? "constraint " + constraint + " unique (" + m.group(1) + ")" : null;
    }

    /**
     * 渲染金样矩阵：每个新标签 × 每个可加载方言，断言渲染出非空 SQL（H2 为预期文本 +
     * 执行实测）或类型化不支持；不允许空语句。
     * 其余方言的输出为基础通用形态，标 [未实测]（多库结论纪律，真库矩阵归 WI17）。
     */
    @Test
    public void testNewTagsRenderOnAllLoadableDialectsNeverEmpty() {
        DdlTableDef table = buildSampleTable();
        DdlForeignKeyDef fk = new DdlForeignKeyDef("FK_probe",
                Collections.singletonList("name"), "ref_table", Collections.singletonList("id"));
        DdlViewDef view = new DdlViewDef("v_probe", "select 1");

        for (String dialectName : new String[]{"h2", "h2gis", "mysql", "mariadb", "oracle",
                "postgresql", "mssql", "duckdb"}) {
            DdlSqlCreator creator = DdlSqlCreator.forDialect(dialectName);
            // [未实测] 除 h2 外均未在真库执行；只断言渲染非空或类型化失败
            assertRendersNonBlankOrTypedUnsupported(dialectName, "CreateView", () -> creator.createView(view));
            assertRendersNonBlankOrTypedUnsupported(dialectName, "DropView", () -> creator.dropView("v_probe", true));
            assertRendersNonBlankOrTypedUnsupported(dialectName, "AddForeignKey",
                    () -> creator.addForeignKey(table, fk));
            assertRendersNonBlankOrTypedUnsupported(dialectName, "DropForeignKey",
                    () -> creator.dropForeignKey(table, "FK_probe"));
            assertRendersNonBlankOrTypedUnsupported(dialectName, "CreateSequence",
                    () -> creator.createSequence(new DdlSequenceDef("seq_probe")));
            assertRendersNonBlankOrTypedUnsupported(dialectName, "DropSequence",
                    () -> creator.dropSequence("seq_probe"));
            // RenameTable（D4：复用 WI2 最小实现）：无覆盖且不继承 h2 覆盖的方言
            // 保持基础模板类型化不支持；h2gis 经 ddl_h2gis.xlib 继承 h2 的实测覆盖，可渲染
            if (!dialectName.equals("h2") && !dialectName.equals("h2gis")) {
                assertTypedUnsupported(() -> creator.renameTable("t", "t2"));
            }
        }
    }

    private static void assertRendersNonBlankOrTypedUnsupported(String dialectName, String tag, java.util.function.Supplier<String> action) {
        try {
            String sql = action.get();
            assertTrue(sql != null && !sql.isBlank(),
                    "tag " + tag + " must not render empty statement on " + dialectName);
        } catch (NopException e) {
            assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(), e.getErrorCode(),
                    "tag " + tag + " on " + dialectName + " must fail typed, got: " + e);
        }
    }

    private static void assertTypedUnsupported(Runnable action) {
        NopException e = assertThrows(NopException.class, action::run);
        assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(), e.getErrorCode(),
                "missing capability must fail typed, got: " + e);
    }

    /**
     * H2 实测（D4 纪律）：输入模型入口渲染的建表 SQL 可在 H2 内存库真实执行。
     */
    @Test
    public void testInputModelCreateTableExecutesOnH2() {
        DdlTableDef table = buildSampleTable();
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        String sql = creator.createTable(table, false);
        jdbcTemplate.executeMultiSql(new SQL(sql));
        assertTrue(jdbcTemplate.existsTable("default", "MY_SAMPLE_TABLE"));

        String idxSql = creator.addIndex(table, table.getIndexes().get(0));
        jdbcTemplate.executeMultiSql(new SQL(idxSql));
    }

    /**
     * WI15 plan 2677 Phase 4 修正（lead 裁定 a）：comment-only 列更新经
     * {@code modifyColumn} 入口（legacy {@code modifyColumn(IColumnModel, IColumnModel)}
     * 内部委托的同一入口/标签）必须产出非空 DDL（独立 {@code COMMENT ON} 语句，
     * 与迁移侧 addComment 语义一致），且可在 H2 真实执行——不再静默丢弃。
     */
    @Test
    public void testCommentOnlyModifyColumnRendersAndExecutesOnH2() {
        DdlTableDef table = buildSampleTable();
        DdlSqlCreator creator = DdlSqlCreator.forDialect("h2");
        jdbcTemplate.executeMultiSql(new SQL(creator.createTable(table, false)));

        DdlColumnDef oldCol = table.getColumnByCode("name", false);
        DdlColumnDef newCol = new DdlColumnDef(oldCol.getCode(), oldCol.getStdSqlType(),
                oldCol.getPrecision(), oldCol.getScale(), oldCol.isNullable(),
                oldCol.getDefaultValue(), oldCol.isAutoIncrement(), "新名称注释",
                oldCol.getDisplayName(), oldCol.getOwnerEntityModel());

        String sql = creator.modifyColumn(table, newCol, oldCol);
        assertFalse(sql.isBlank(), "comment-only modifyColumn must not render empty SQL");
        assertTrue(sql.contains("COMMENT ON COLUMN"), sql);

        jdbcTemplate.executeMultiSql(new SQL(sql));

        // 无 comment 变更时保持拆分形态现状：渲染为空（无方面变化）不被本修正改变
        String unchanged = creator.modifyColumn(table, oldCol, oldCol);
        assertEquals("", unchanged);
    }
}
