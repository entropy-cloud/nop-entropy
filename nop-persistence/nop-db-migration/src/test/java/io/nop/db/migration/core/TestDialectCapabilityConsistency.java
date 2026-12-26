/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.DaoErrors;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.model.DialectFeatures;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlSequenceDef;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI17 plan 2679 Phase 2 全能力位一致性矩阵（T2，roadmap WI17 出口；原 WI16 plan 2678 Phase 4
 * 单能力位子集泛化为显式清单矩阵，plan 2679 D2）。
 *
 * <p>清单（{@link #CAPABILITY_LIST}）= 渲染器/执行器实际消费的能力位（Phase 0 盘点口径）：</p>
 * <ul>
 *   <li>{@code supportDdlTransaction} — Java 消费点：{@code MigrationRecoveryGate.java:217}、
 *       {@code MigrationTransactionCoordinator.java:152}（{@code IDialect.isSupportDdlTransaction()}）。</li>
 *   <li>{@code alterColumnRequiresFullDefinition} — Java 消费点：{@code render/AlterColumnHandler.java:160}
 *       （{@code getFeatures().getAlterColumnRequiresFullDefinition()}）。</li>
 *   <li>{@code supportSequence} — xlib 字符串消费点：{@code nop-orm xlib/ddl/ddl.xlib:545,562}
 *       （{@code dialect.isSupportSequence()}，CreateSequence/DropSequence 类型化不支持守卫；
 *       非 Java 调用，证据由 {@link #testXlibInventoryEntriesHaveLiveTemplateEvidence()} 锁定）。</li>
 * </ul>
 *
 * <p>清单漏位机制（plan D2，审查发现 3）：{@link #testInventoryListMatchesJavaConsumerSourceScan}
 * 以 {@code TestZeroBareJdbcSourceScan} 形态扫描本模块 {@code src/main/java} 全部 {@code isSupport*}
 * 调用与 {@code DialectFeatures} 访问点，与清单 diff——新增消费点不进清单即红，清单死位同样红。
 * 红证明由 {@link #testInventoryGapFixtureTurnsScanRed} 在 fixture 上验证（生产源码树永不被改写）。</p>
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

    /**
     * T2 能力位清单常量：渲染器/执行器消费的每个能力位。新增消费点时只改本清单，不改测试结构。
     */
    static final Set<String> CAPABILITY_LIST = Set.of(
            "supportDdlTransaction",
            "alterColumnRequiresFullDefinition",
            "supportSequence");

    /**
     * 消费点证据（接线验证：清单中每个能力位都有消费点，无死位）。
     */
    static final Map<String, String> CONSUMER_EVIDENCE = Map.of(
            "supportDdlTransaction",
            "core/MigrationRecoveryGate.java:217 + core/MigrationTransactionCoordinator.java:152",
            "alterColumnRequiresFullDefinition",
            "render/AlterColumnHandler.java:160",
            "supportSequence",
            "xlib ddl.xlib:545,562 (dialect.isSupportSequence, 非 Java 调用)");

    /**
     * 清单中只能以 xlib 字符串引用取证的能力位（Java 扫描不可见，证据由 xlib 源文测试锁定）。
     */
    static final Set<String> XLIB_ONLY_CONSUMED = Set.of("supportSequence");

    /** {@code isSupportXxx(...)} 调用 → 能力位 {@code supportXxx}。 */
    static final Pattern IS_SUPPORT_CALL = Pattern.compile("\\.\\s*isSupport([A-Z]\\w*)\\s*\\(");
    /** {@code getFeatures().getXxx()} 访问点 → 属性 {@code xxx}。 */
    static final Pattern FEATURES_ACCESSOR =
            Pattern.compile("getFeatures\\(\\)\\s*\\.\\s*get([A-Z]\\w*)\\(\\)");

    /**
     * 扩展矩阵：{@code supportDdlTransaction}（15 生产方言 + default 合并基线）。
     * 隐式提交族永不翻转；mssql 经 T3 真库双路径五判据取证翻转为 true（plan 2679 Phase 4，
     * 2026-12-25）；postgresql 判据 2 未成立（守卫存在性探针在 unit 事务内 abort pg 事务）
     * 维持 false。
     */
    static final Map<String, Boolean> DDL_TXN_MATRIX = new LinkedHashMap<>();

    /**
     * 扩展矩阵：{@code supportSequence} 合并取值。显式声明 10 文件 + 经 x:extends 继承 6 文件
     * （db2/es←default=false；duckdb/postgis←postgres 族=true；h2gis←h2=true；
     * oracle-reverse←oracle=true）。mysql5.7 显式 false（不靠继承）。
     */
    static final Map<String, Boolean> SEQUENCE_MATRIX = new LinkedHashMap<>();

    /**
     * {@code supportSequence} 裁定为继承（原文不重复声明）的方言。
     */
    static final Set<String> SEQUENCE_INHERITED = Set.of(
            "db2", "duckdb", "es", "h2gis", "oracle-reverse", "postgis");

    static {
        for (String name : new String[]{"mariadb", "mssql", "mysql", "mysql5.7", "oracle",
                "oracle-reverse"}) {
            MATRIX.put(name, Boolean.TRUE);
        }
        for (String name : new String[]{"db2", "dm", "duckdb", "es", "h2", "h2gis",
                "postgis", "postgresql", "tdengine"}) {
            MATRIX.put(name, Boolean.FALSE);
        }
        for (String name : MATRIX.keySet()) {
            DDL_TXN_MATRIX.put(name, Boolean.FALSE);
        }
        // Phase 4 翻转裁定（plan 2679）：mssql 五判据全过；postgresql 判据 2 未成立
        DDL_TXN_MATRIX.put("mssql", Boolean.TRUE);
        DDL_TXN_MATRIX.put("default", Boolean.FALSE);

        for (String name : new String[]{"dm", "duckdb", "h2", "h2gis", "mariadb", "mssql",
                "oracle", "oracle-reverse", "postgis", "postgresql"}) {
            SEQUENCE_MATRIX.put(name, Boolean.TRUE);
        }
        for (String name : new String[]{"db2", "default", "es", "mysql", "mysql5.7",
                "tdengine"}) {
            SEQUENCE_MATRIX.put(name, Boolean.FALSE);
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

    // ------------------------------------------------------------------
    // T2 清单漏位源码扫描（TestZeroBareJdbcSourceScan 形态，plan D2 审查发现 3）
    // ------------------------------------------------------------------

    /** 把 {@code isSupportXxx}/getter 名映射为能力位/属性名（首字母小写）。 */
    static String decapitalize(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * 扫描一个源码树中的能力位消费点：{@code isSupport*} 调用 + {@code getFeatures().get*()}
     * 访问点。注释与字符串字面量先经 {@code TestZeroBareJdbcSourceScan#mask} 屏蔽
     * （javadoc 里提到 {@code isSupportDdlTransaction} 不算消费点）。
     * {@code BeforeImageValues.isSupported}（StdSqlType 判定，非方言能力位，Phase 0 裁定）被排除。
     */
    static Set<String> scanConsumedCapabilities(Path sourceRoot) throws IOException {
        Set<String> consumed = new TreeSet<>();
        List<Path> files;
        try (Stream<Path> stream = Files.walk(sourceRoot)) {
            files = stream.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }
        assertFalse(files.isEmpty(), "capability scan must see java files under " + sourceRoot);
        for (Path file : files) {
            String masked = TestZeroBareJdbcSourceScan.mask(
                    Files.readString(file, StandardCharsets.UTF_8));
            Matcher call = IS_SUPPORT_CALL.matcher(masked);
            while (call.find()) {
                String capability = decapitalize("support" + call.group(1));
                if (!"supported".equals(capability)) {
                    consumed.add(capability);
                }
            }
            Matcher accessor = FEATURES_ACCESSOR.matcher(masked);
            while (accessor.find()) {
                consumed.add(decapitalize(accessor.group(1)));
            }
        }
        return consumed;
    }

    static Path migrationMainSourceRoot() {
        return TestZeroBareJdbcSourceScan.realSourceRoot();
    }

    static Path scanFixtureRoot() {
        return TestZeroBareJdbcSourceScan.moduleRoot()
                .resolve(Paths.get("src", "test", "resources", "capability-scan-violation"))
                .toAbsolutePath().normalize();
    }

    /**
     * 清单漏位门禁：Java 消费点集合 ∪ xlib-only 消费集合 == 清单常量。缺位（新增消费点未进
     * 清单）或多出死位（清单里有但 Java/xlib 均无消费）任一方向不一致即红——不是静默放行。
     */
    @Test
    void testInventoryListMatchesJavaConsumerSourceScan() throws IOException {
        Set<String> javaConsumed = scanConsumedCapabilities(migrationMainSourceRoot());
        assertTrue(javaConsumed.contains("supportDdlTransaction"),
                "the scan must find the MigrationRecoveryGate/MigrationTransactionCoordinator consumer");
        assertTrue(javaConsumed.contains("alterColumnRequiresFullDefinition"),
                "the scan must find the AlterColumnHandler features accessor");

        Set<String> expected = new TreeSet<>(CAPABILITY_LIST);
        expected.removeAll(XLIB_ONLY_CONSUMED);
        assertEquals(expected, javaConsumed,
                "capability inventory and Java consumers diverged: a new isSupport*/features "
                        + "consumer must be added to CAPABILITY_LIST (or a stale entry removed)");
    }

    /**
     * 红证明（fixture，生产源码树不被改写）：扫描 fixture 目录必须把清单外消费点
     * {@code isSupportSavePoint()} 识别为缺口；把它并入消费集合后与清单 diff 不再相等。
     */
    @Test
    void testInventoryGapFixtureTurnsScanRed() throws IOException {
        Path fixtureRoot = scanFixtureRoot();
        assertTrue(Files.isDirectory(fixtureRoot), fixtureRoot.toString());
        Set<String> fixtureConsumed = scanConsumedCapabilities(fixtureRoot);
        assertTrue(fixtureConsumed.contains("supportSavePoint"),
                "the fixture must contain an out-of-inventory isSupport* consumer: " + fixtureConsumed);

        Set<String> merged = new TreeSet<>();
        merged.addAll(scanConsumedCapabilities(migrationMainSourceRoot()));
        merged.addAll(fixtureConsumed);
        Set<String> expected = new TreeSet<>(CAPABILITY_LIST);
        expected.removeAll(XLIB_ONLY_CONSUMED);
        assertNotEquals(expected, merged,
                "an out-of-inventory consumer must break the inventory diff (no silent pass)");
    }

    /**
     * xlib-only 清单位不得腐烂成死位：ddl.xlib 基础模板必须真实消费
     * {@code dialect.isSupportSequence()}（CreateSequence/DropSequence 类型化不支持守卫）。
     */
    @Test
    void testXlibInventoryEntriesHaveLiveTemplateEvidence() throws IOException {
        IResource xlib = VirtualFileSystem.instance().getResource("/nop/orm/xlib/ddl/ddl.xlib");
        assertTrue(xlib.exists(), "ddl.xlib must exist on the VFS");
        String source = xlib.readText();
        Matcher matcher = Pattern.compile("dialect\\.isSupportSequence\\(\\)").matcher(source);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        assertTrue(count >= 2,
                "supportSequence is inventoried as xlib-consumed; ddl.xlib references="
                        + count + " (Phase 0: lines 545/562)");
        assertTrue(source.contains("<CreateSequence"), "CreateSequence guard must exist");
        assertTrue(source.contains("<DropSequence"), "DropSequence guard must exist");
    }

    // ------------------------------------------------------------------
    // T2 全能力位 × 全方言声明面矩阵
    // ------------------------------------------------------------------

    /**
     * 原文层：扩展矩阵两个能力位的声明形态必须与裁定一致——{@code supportDdlTransaction}
     * 15 生产方言全部显式取值（隐式提交族永不翻转；mssql=true 为 T3 真库五判据裁定，
     * postgresql=false 判据 2 未成立）；{@code supportSequence}
     * 显式声明的文件取值与矩阵一致，继承的 6 个文件必须确实不声明（原文缺位 ≠ 显式 true 的
     * 静默等价）。mixin 片段不得声明任一清单位。
     */
    @Test
    void testExtendedMatrixRawXmlDeclarationForm() {
        Map<String, IResource> resources = enumerateDialectResources();
        for (String name : MATRIX.keySet()) {
            XNode features = XNodeParser.instance().parseFromResource(resources.get(name))
                    .childByTag("features");
            assertNotNull(features, name + " must declare <features>");

            assertTrue(features.hasAttr("supportDdlTransaction"),
                    name + " must explicitly declare supportDdlTransaction (never rely on inheritance)");
            assertEquals(DDL_TXN_MATRIX.get(name).toString(), features.attrText("supportDdlTransaction"),
                    name + " explicit supportDdlTransaction must equal the adjudicated T3 matrix");

            if (SEQUENCE_INHERITED.contains(name)) {
                assertFalse(features.hasAttr("supportSequence"),
                        name + " is adjudicated to inherit supportSequence: it must not re-declare");
            } else {
                assertTrue(features.hasAttr("supportSequence"),
                        name + " must explicitly declare supportSequence");
                assertEquals(SEQUENCE_MATRIX.get(name).toString(), features.attrText("supportSequence"),
                        name + " explicit supportSequence must equal the T2 matrix");
            }
        }

        // default 合并基线：扩展位都显式写值，不靠继承
        XNode defaultFeatures = XNodeParser.instance()
                .parseFromResource(resources.get("default")).childByTag("features");
        assertNotNull(defaultFeatures, "default.dialect.xml must declare <features>");
        assertTrue(defaultFeatures.hasAttr("supportDdlTransaction")
                        && defaultFeatures.hasAttr("supportSequence"),
                "default.dialect.xml must explicitly declare both extended capability bits");

        // mixin 片段：声明任一清单位都会污染全部子方言
        for (String mixin : new String[]{"geo-support", "window-expr-support"}) {
            XNode features = XNodeParser.instance().parseFromResource(resources.get(mixin))
                    .childByTag("features");
            if (features != null) {
                for (String capability : CAPABILITY_LIST) {
                    assertFalse(features.hasAttr(capability),
                            mixin + " is a mixin fragment: it must not declare " + capability);
                }
            }
        }
    }

    /**
     * 合并模型层：扩展矩阵逐方言 == 合并后 {@code DialectFeatures} 取值（含继承语义：
     * duckdb/h2gis/oracle-reverse/postgis 从父方言取 true，db2/es 从 default 取 false，
     * mysql5.7 显式 false）。mysql5.7 的 {@code alterColumnRequiresFullDefinition} 继承语义
     * （原文不声明 → 合并 true）由既有行为分流矩阵与 nop-dao 原文层测试双重锁定。
     */
    @Test
    void testExtendedMatrixMatchesMergedModelValues() {
        for (String name : MATRIX.keySet()) {
            DialectFeatures features = DialectManager.instance().getDialect(name)
                    .getDialectModel().getFeatures();
            assertEquals(DDL_TXN_MATRIX.get(name), features.getSupportDdlTransaction(),
                    name + " merged supportDdlTransaction must match the adjudicated T3 matrix");
            assertEquals(SEQUENCE_MATRIX.get(name), features.getSupportSequence(),
                    name + " merged supportSequence must match the T2 matrix");
        }
    }

    // ------------------------------------------------------------------
    // T2 行为分流一致性（每能力位 true/false 各至少一格点正例+负例）
    // ------------------------------------------------------------------

    /**
     * {@code alterColumnRequiresFullDefinition} 的逐方言 true/false 分流由
     * {@link #testCapabilityMatrixMatchesHandlerBehaviorForEveryLoadableDialect} 在矩阵枚举中
     * 覆盖（true ≥6 方言响亮失败 / false ≥9 方言放行）。
     *
     * <p>{@code supportDdlTransaction}：生产取值以扩展矩阵为准（mssql=true，其余 false），
     * true 路径行为分流用
     * 显式能力位覆盖探针证明分流存在——覆盖只改该位查询，消费点
     * {@code MigrationTransactionCoordinator.isDdlTransactionSupported()} 的决策随之翻转
     * （不伪造生产取值）；引擎级 true/false 双路径（事务/检查点、失败注入零残留）已由
     * {@code TestMigrationDdlTransactionMatrix} 在 H2 上交付，本测试不重复。</p>
     */
    @Test
    void testDdlTransactionBehaviorSplitFollowsExplicitOverride() {
        IDialect h2 = DialectManager.instance().getDialect("h2");
        IDialect overridden = MigrationTransactionTestSupport.withDdlTransactionSupport(h2, true);

        assertFalse(MigrationTransactionCoordinator
                        .create(coordinatorContext(h2, h2)).isDdlTransactionSupported(),
                "production h2 must take the checkpoint path (capability=false)");
        assertTrue(MigrationTransactionCoordinator
                        .create(coordinatorContext(overridden, overridden)).isDdlTransactionSupported(),
                "an explicit capability override must flip the coordinator's unit-transaction decision");
    }

    private MigrationContext coordinatorContext(IDialect seamDialect, IDialect contextDialect) {
        ITransactionTemplate txnTemplate = (ITransactionTemplate) Proxy.newProxyInstance(
                ITransactionTemplate.class.getClassLoader(),
                new Class<?>[]{ITransactionTemplate.class},
                (proxy, method, args) -> null);
        IJdbcTemplate jdbc = MigrationTransactionTestSupport.jdbcSeam(
                null, txnTemplate, querySpace -> seamDialect);
        MigrationContext context = new MigrationContext();
        context.setQuerySpace("default");
        context.setJdbcTemplate(jdbc);
        context.setDialect(contextDialect);
        return context;
    }

    /**
     * {@code supportSequence}：xlib 渲染层的 true/false 分流——true 方言（h2）经
     * {@code DdlSqlCreator#createSequence} 渲染出非空序列 DDL；false 方言（mysql/mysql5.7）
     * 得到类型化 {@code ERR_SQL_FEATURE_NOT_SUPPORTED}（ddl.xlib 守卫），绝不渲染猜测 SQL。
     */
    @Test
    void testSequenceBehaviorSplitAtXlibRenderLayer() {
        String createSql = DdlSqlCreator.forDialect("h2")
                .createSequence(new DdlSequenceDef("seq_t2_probe"));
        assertFalse(createSql == null || createSql.isBlank(),
                "a supportSequence=true dialect must render sequence DDL");
        assertTrue(createSql.toLowerCase().contains("seq_t2_probe"),
                "the rendered sequence DDL must reference the sequence name: " + createSql);

        for (String falseDialect : new String[]{"mysql", "mysql5.7"}) {
            NopException error = assertThrows(NopException.class,
                    () -> DdlSqlCreator.forDialect(falseDialect)
                            .createSequence(new DdlSequenceDef("seq_t2_probe")),
                    falseDialect + " supportSequence=false must fail loudly at the xlib guard");
            assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(),
                    error.getErrorCode());
        }
    }
}
