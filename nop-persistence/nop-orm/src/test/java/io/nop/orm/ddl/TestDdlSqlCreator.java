/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import java.util.ArrayList;
import java.util.Collections;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.IFunctionModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.DaoErrors;
import io.nop.orm.AbstractJdbcTestCase;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;
import org.junit.jupiter.api.Test;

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
}
