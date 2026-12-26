/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 plan 2678 Phase 4 能力一致性测试（T2 子集，roadmap WI16 出口「能力一致性测试通过」）：
 * 枚举渲染器消费的能力位 {@code alterColumnRequiresFullDefinition}，断言每个可加载生产方言的
 * 合并模型取值与 plan D2 证据矩阵一致，且取值与 {@code AlterColumnHandler} 行为分流逐方言一致
 * （true → 缺 newType 的按面变更类型化响亮失败；false → 放行渲染）。
 *
 * <p>正例（h2=false 放行）与负例（mysql=true 响亮失败）在此全覆盖于同一枚举循环；
 * 未配置即 false 的保守缺省负例由 nop-dao
 * {@code TestDialectAlterColumnFullDefinitionCapability#testUnconfiguredFeatureNormalizesToFalse}
 * 锁定；raw XML 显式取值（含 mysql5.7 继承裁定与 default 基线、两个 mixin 片段不声明）亦由该
 * nop-dao 测试在 XML 原文层锁定，本测试不重复。方言实例一律经 {@link DialectManager} 装载，
 * 禁止反射 setter 伪造能力位。</p>
 */
public class TestDialectCapabilityConsistency {

    static final String DIALECT_DIR = "/nop/dao/dialect";
    static final String DIALECT_SUFFIX = ".dialect.xml";

    /**
     * plan 2678 D2 证据矩阵（15 生产方言 + default 合并基线）。mysql5.7 原文不重复声明，
     * 经 x:extends 继承 mysql 的 true（Current Baseline #4 / Phase 2 裁定）。
     */
    static final Map<String, Boolean> MATRIX = new LinkedHashMap<>();

    /**
     * 组合片段不声明该能力位，且缺 driverClassName 不可装载：不进入行为分流枚举。
     */
    static final Set<String> NON_PRODUCTION = Set.of("default", "geo-support", "window-expr-support");

    static {
        for (String name : new String[]{"mariadb", "mssql", "mysql", "mysql5.7", "oracle",
                "oracle-reverse"}) {
            MATRIX.put(name, Boolean.TRUE);
        }
        for (String name : new String[]{"db2", "dm", "duckdb", "es", "h2", "h2gis",
                "postgis", "postgresql", "tdengine"}) {
            MATRIX.put(name, Boolean.FALSE);
        }
    }

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    /** 枚举 VFS 方言资源名（15 生产方言 + default + 2 mixin），排序去重。 */
    static Map<String, IResource> enumerateDialectResources() {
        Collection<? extends IResource> resources = VirtualFileSystem.instance()
                .getAllResources(DIALECT_DIR, DIALECT_SUFFIX);
        assertNotNull(resources, "VFS must expose " + DIALECT_DIR + "*" + DIALECT_SUFFIX);
        Map<String, IResource> byName = new TreeMap<>();
        for (IResource resource : resources) {
            String path = resource.getPath();
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            String name = fileName.substring(0, fileName.length() - DIALECT_SUFFIX.length());
            byName.putIfAbsent(name, resource);
        }
        return byName;
    }

    /** 与 {@code DdlSqlCreator.getDmlLibPath} 同口径的 xlib 覆盖判定。 */
    static boolean xlibCoverageExists(String dialectName) {
        String path = "/nop/orm/xlib/ddl/ddl_" + dialectName + ".xlib";
        if (VirtualFileSystem.instance().getResource(path).exists()) {
            return true;
        }
        int dot = dialectName.indexOf('.');
        if (dot > 0) {
            String basePath = "/nop/orm/xlib/ddl/ddl_" + dialectName.substring(0, dot) + ".xlib";
            return VirtualFileSystem.instance().getResource(basePath).exists();
        }
        return false;
    }

    private MigrationRenderer rendererFor(IDialect dialect) {
        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return new MigrationRenderer(new MigrationEngine().getHandlerRegistry(), context, dialect);
    }

    private AlterColumnChange alterColumnNullableOnly(String id) {
        AlterColumnChange change = new AlterColumnChange();
        change.setId(id);
        change.setType("alterColumn");
        change.setTableName("t_cons");
        change.setColumnName("c");
        change.setNewNullable(false);
        return change;
    }

    /**
     * 资源面完整性：枚举到的方言资源必须恰为 15 生产方言 + default + 2 mixin，
     * 防新方言未登记进 D2 矩阵就静默绕过一致性检查。
     */
    @Test
    void testDialectResourceSetMatchesMatrixCoverage() {
        Map<String, IResource> resources = enumerateDialectResources();
        assertEquals(MATRIX.size() + NON_PRODUCTION.size(), resources.size(),
                "dialect resource set changed: " + resources.keySet());
        for (String name : MATRIX.keySet()) {
            assertTrue(resources.containsKey(name), name + ".dialect.xml must exist");
        }
        // mixin 片段不得声明该能力位（写值会污染全部子方言，plan D2 取值表）
        for (String mixin : new String[]{"geo-support", "window-expr-support"}) {
            XNode root = XNodeParser.instance().parseFromResource(resources.get(mixin));
            XNode features = root.childByTag("features");
            if (features != null) {
                assertFalse(features.hasAttr("alterColumnRequiresFullDefinition"),
                        mixin + " is a mixin fragment: it must not declare the capability");
            }
        }
    }

    /**
     * 核心一致性：对每个可加载生产方言，合并模型取值必须等于 D2 矩阵，
     * 且 handler 行为分流与该取值逐方言一致——
     * true → 缺 newType 的按面变更类型化 {@code DIALECT_UNSUPPORTED}（响亮失败）；
     * false → 放行渲染出 DDL 语句。正例 + 负例在枚举中同时覆盖。
     */
    @Test
    void testCapabilityMatrixMatchesHandlerBehaviorForEveryLoadableDialect() {
        int trueDialects = 0;
        int falseDialects = 0;
        for (Map.Entry<String, Boolean> entry : MATRIX.entrySet()) {
            String name = entry.getKey();
            IDialect dialect = DialectManager.instance().getDialect(name);
            assertNotNull(dialect, name + " must be loadable through DialectManager");

            Boolean actual = dialect.getDialectModel().getFeatures()
                    .getAlterColumnRequiresFullDefinition();
            assertEquals(entry.getValue(), actual,
                    name + " merged alterColumnRequiresFullDefinition must match the D2 matrix");

            if (Boolean.TRUE.equals(actual)) {
                trueDialects++;
                NopException error = assertThrows(NopException.class, () -> {
                    rendererFor(dialect).render(alterColumnNullableOnly("ac-cons-" + name),
                            "1.0.0", 0);
                }, name + " capability=true must fail loudly on a partial column change");
                assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(),
                        error.getErrorCode(), name + " must fail with the typed capability error");
                assertEquals("alterColumn", error.getParam("capability"),
                        name + " typed failure must name the capability");
            } else {
                falseDialects++;
                // false = 放行到 xlib 层（plan D2 已知风险：未覆盖方言不拦截，与旧前缀集合行为一致）：
                // 有 ddl_{dialect}.xlib 覆盖的方言渲染出 DDL；无覆盖文件的方言在 xlib 层响亮失败。
                // 两种出口都必须可观察——绝不静默返回空语句或跳过。
                boolean xlibCovered = xlibCoverageExists(name);
                if (xlibCovered) {
                    // 部分方言的整列定义模板需要类型；false 侧正例用完整定义变更验证「不被拦截」，
                    // 仅 nullability 的按面变更正例由 TestDialectCapabilityRenderWiring 在 h2 覆盖
                    AlterColumnChange fullDefinition = alterColumnNullableOnly("ac-cons-" + name);
                    fullDefinition.setNewType(StdSqlType.VARCHAR);
                    java.util.List<MigrationStatement> statements = rendererFor(dialect)
                            .render(fullDefinition, "1.0.0", 0);
                    assertFalse(statements.isEmpty(),
                            name + " capability=false must render the partial column change");
                    assertTrue(statements.stream().allMatch(s -> s.getKind() == MigrationStatementKind.DDL),
                            name + " rendered statements must be DDL");
                } else {
                    assertThrows(Exception.class, () -> {
                        rendererFor(dialect).render(alterColumnNullableOnly("ac-cons-" + name),
                                "1.0.0", 0);
                    }, name + " capability=false without xlib coverage must fail loudly, "
                            + "not render another dialect's SQL or skip silently");
                }
            }
        }
        // 矩阵两侧都必须真实命中，防止枚举退化为单侧平凡通过
        assertTrue(trueDialects >= 6, "the true side of the matrix must be exercised");
        assertTrue(falseDialects >= 9, "the false side of the matrix must be exercised");
    }
}
