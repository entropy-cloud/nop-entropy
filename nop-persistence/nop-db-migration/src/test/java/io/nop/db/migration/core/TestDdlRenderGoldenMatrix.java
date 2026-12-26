/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI17 plan 2679 Phase 1（T1 渲染金样矩阵，plan D1）：
 * 11 种结构变更 × 15 生产方言 = 165 个格点的渲染金样矩阵。只渲染不执行：
 * 渲染入口是执行共用的 {@link MigrationRenderer}（xlib 链路 {@code DdlSqlCreator} →
 * {@code ddl_<dialect>.xlib} / 基础 {@code ddl.xlib}），方言一律经 {@link DialectManager}
 * 装载组合后模型，禁止反射伪造。
 *
 * <p>每格点恰好一个可观察出口：冻结的渲染 SQL（金样 {@code <dialect>/<change>.sql}）或
 * 类型化不支持错误（金样 {@code <dialect>/<change>.err}，记错误码 + capability 参数）。
 * 空语句集视为失败。{@code [未实测]} 方言（除 h2 外全部）仍渲染并冻结输出——金样是当前
 * 模板事实的精确快照，供 T3 取证后以 diff 审查每次真实翻转。</p>
 *
 * <p>防 churn（plan D1）：金样只允许经显式再生模式更新
 * {@code -Dnop.dbmigration.golden.update=true}；默认模式只断言比较、零写盘。再生模式幂等：
 * 模型与模板零变更时第二次再生写盘数为 0（本测试直接断言）。禁止手工编辑金样文件。</p>
 */
public class TestDdlRenderGoldenMatrix {

    /** 15 生产方言（TestDialectCapabilityConsistency MATRIX 的同一清单，排序稳定）。 */
    static final List<String> DIALECTS = List.of(
            "db2", "dm", "duckdb", "es", "h2", "h2gis", "mariadb", "mssql", "mysql",
            "mysql5.7", "oracle", "oracle-reverse", "postgis", "postgresql", "tdengine");

    /** 11 种结构变更（迁移模型现有结构类型，plan WI15 口径）。 */
    static final List<String> CHANGES = List.of(
            ChangeTypes.CREATE_TABLE, ChangeTypes.DROP_TABLE, ChangeTypes.RENAME_TABLE,
            ChangeTypes.RENAME_COLUMN, ChangeTypes.ADD_COLUMN, ChangeTypes.DROP_COLUMN,
            ChangeTypes.ALTER_COLUMN, ChangeTypes.CREATE_INDEX, ChangeTypes.DROP_INDEX,
            ChangeTypes.CREATE_VIEW, ChangeTypes.DROP_VIEW);

    /**
     * 多库结论纪律标注：仅 h2 经 WI15/WI16 真实执行实测；其余方言模板为通用形态或
     * 类型化不支持，标 [未实测]，金样冻结其当前输出。
     */
    static final Map<String, String> MEASURED_TAGS = new LinkedHashMap<>();

    static final String UPDATE_PROPERTY = "nop.dbmigration.golden.update";

    static final String GOLDEN_RELATIVE = "src/test/resources/golden/ddl-render";

    static {
        for (String dialect : DIALECTS) {
            MEASURED_TAGS.put(dialect, "h2".equals(dialect) ? "measured" : "未实测");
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

    // ------------------------------------------------------------------
    // change factories（与 TestAllChangeTypesMatrix 的构造同构，固定 id 保证跨方言文本可比）
    // ------------------------------------------------------------------

    static DbChangeModel changeFor(String changeType) {
        switch (changeType) {
            case ChangeTypes.CREATE_TABLE: {
                CreateTableChange change = new CreateTableChange();
                change.setId("gm-ct");
                change.setType(changeType);
                change.setName("gm_t");
                change.setColumns(List.of(column("id", StdSqlType.INTEGER, null, false, true)));
                return change;
            }
            case ChangeTypes.DROP_TABLE: {
                DropTableChange change = new DropTableChange();
                change.setId("gm-dt");
                change.setType(changeType);
                change.setName("gm_t");
                return change;
            }
            case ChangeTypes.RENAME_TABLE: {
                RenameTableChange change = new RenameTableChange();
                change.setId("gm-rt");
                change.setType(changeType);
                change.setOldTableName("gm_old");
                change.setNewTableName("gm_new");
                return change;
            }
            case ChangeTypes.RENAME_COLUMN: {
                RenameColumnChange change = new RenameColumnChange();
                change.setId("gm-rc");
                change.setType(changeType);
                change.setTableName("gm_t");
                change.setColumnName("old_col");
                change.setNewColumnName("new_col");
                return change;
            }
            case ChangeTypes.ADD_COLUMN: {
                AddColumnChange change = new AddColumnChange();
                change.setId("gm-ac");
                change.setType(changeType);
                change.setTableName("gm_t");
                change.setColumns(List.of(column("email", StdSqlType.VARCHAR, 50, true, false)));
                return change;
            }
            case ChangeTypes.DROP_COLUMN: {
                DropColumnChange change = new DropColumnChange();
                change.setId("gm-dc");
                change.setType(changeType);
                change.setTableName("gm_t");
                change.setColumnName("email");
                return change;
            }
            case ChangeTypes.ALTER_COLUMN: {
                AlterColumnChange change = new AlterColumnChange();
                change.setId("gm-alt");
                change.setType(changeType);
                change.setTableName("gm_t");
                change.setColumnName("name");
                change.setNewType(StdSqlType.VARCHAR);
                change.setNewSize(100);
                change.setNewNullable(false);
                return change;
            }
            case ChangeTypes.CREATE_INDEX: {
                CreateIndexChange change = new CreateIndexChange();
                change.setId("gm-ci");
                change.setType(changeType);
                change.setName("idx_gm_name");
                change.setTableName("gm_t");
                change.setColumnNames(new java.util.LinkedHashSet<>(List.of("name")));
                return change;
            }
            case ChangeTypes.DROP_INDEX: {
                DropIndexChange change = new DropIndexChange();
                change.setId("gm-di");
                change.setType(changeType);
                change.setName("idx_gm_name");
                change.setTableName("gm_t");
                return change;
            }
            case ChangeTypes.CREATE_VIEW: {
                // WI18 D3 (lead 裁定 2026-12-25)：T1 不扩 eql 格点——EQL 视图体不经 xlib
                // 渲染（经 ORM EQL 编译器执行，方言差异由 ORM 层承载），无 xlib 渲染面可
                // 冻结；本矩阵的 createView 格点冻结的是 LEGACY <selectSql> 形态，格点数
                // 维持 165。eql 的方言覆盖证据由 H2 行为金样 + T3 真库往返承载。
                CreateViewChange change = new CreateViewChange();
                change.setId("gm-cv");
                change.setType(changeType);
                change.setName("gm_v");
                change.setSelectSql("SELECT id FROM gm_t");
                return change;
            }
            case ChangeTypes.DROP_VIEW: {
                DropViewChange change = new DropViewChange();
                change.setId("gm-dv");
                change.setType(changeType);
                change.setName("gm_v");
                return change;
            }
            default:
                throw new IllegalArgumentException("not a structural change: " + changeType);
        }
    }

    private static ColumnDefinition column(String name, StdSqlType type, Integer size,
                                           boolean nullable, boolean primaryKey) {
        ColumnDefinition column = new ColumnDefinition();
        column.setName(name);
        column.setType(type);
        if (size != null) {
            column.setSize(size);
        }
        column.setNullable(nullable);
        column.setPrimaryKey(primaryKey);
        return column;
    }

    // ------------------------------------------------------------------
    // rendering：执行共用的 MigrationRenderer，方言经 DialectManager 装载
    // ------------------------------------------------------------------

    static MigrationRenderer rendererFor(IDialect dialect) {
        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return new MigrationRenderer(new MigrationEngine().getHandlerRegistry(), context, dialect);
    }

    /** 一个格点的确定性金样文本：SQL 逐条一行，或类型化错误的错误码 + 排序后的参数。 */
    static String renderGoldenText(String dialectName, String changeType) {
        IDialect dialect = DialectManager.instance().getDialect(dialectName);
        assertNotNull(dialect, dialectName + " must be loadable through DialectManager");
        MigrationRenderer renderer = rendererFor(dialect);
        try {
            List<MigrationStatement> statements = renderer.render(changeFor(changeType), "1.0.0", 0);
            assertNotNull(statements, "renderer must return a statement list, not null");
            assertFalse(statements.isEmpty(),
                    dialectName + "/" + changeType + " rendered an empty statement set: "
                            + "an unsupported combination must be a typed error, not silence");
            StringBuilder sb = new StringBuilder();
            for (MigrationStatement statement : statements) {
                assertFalse(statement.getKind() == MigrationStatementKind.EQL,
                        "structural changes must not produce EQL statements");
                sb.append(statement instanceof DdlStatement
                        ? ((DdlStatement) statement).getSql()
                        : statement.toString()).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            StringBuilder sb = new StringBuilder("TYPED_ERROR\n");
            if (e instanceof NopException) {
                NopException ne = (NopException) e;
                sb.append("errorCode=").append(ne.getErrorCode()).append('\n');
                Map<String, Object> params = new TreeMap<>();
                if (ne.getParams() != null) {
                    params.putAll(ne.getParams());
                }
                for (Map.Entry<String, Object> entry : params.entrySet()) {
                    sb.append("param.").append(entry.getKey()).append('=')
                            .append(entry.getValue()).append('\n');
                }
            } else {
                // the exception object is carried in full (class + message), so no detail is lost
                sb.append("errorCode=").append(e.getClass().getName()).append('\n')
                        .append("message=").append(String.valueOf(e)
                                .replace('\n', ' ')).append('\n');
            }
            return sb.toString();
        }
    }

    static boolean isTypedError(String goldenText) {
        return goldenText.contains("TYPED_ERROR");
    }

    /** 全矩阵 165 格点：path 相对 golden 根 → 文件内容（含 [未实测]/[measured] 标注头）。 */
    static Map<String, String> computeMatrix() {
        Map<String, String> matrix = new LinkedHashMap<>();
        for (String dialect : DIALECTS) {
            for (String changeType : CHANGES) {
                String body = renderGoldenText(dialect, changeType);
                String extension = isTypedError(body) ? ".err" : ".sql";
                StringBuilder file = new StringBuilder();
                file.append("-- dialect: ").append(dialect).append(" [")
                        .append(MEASURED_TAGS.get(dialect)).append("]\n");
                file.append("-- change: ").append(changeType).append('\n');
                file.append("-- frozen golden (WI17 T1); regenerate only with -D")
                        .append(UPDATE_PROPERTY).append("=true\n");
                file.append(body);
                matrix.put(dialect + "/" + changeType + extension, file.toString());
            }
        }
        return matrix;
    }

    static String goldenFileName(Map<String, String> matrix, String dialect, String changeType) {
        String prefix = dialect + "/" + changeType + ".";
        return matrix.keySet().stream().filter(key -> key.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "no golden entry for " + dialect + "/" + changeType));
    }

    // ------------------------------------------------------------------
    // golden root 定位（surefire working dir = 模块目录；仓根运行时下钻）
    // ------------------------------------------------------------------

    static Path goldenRoot() {
        Path cwd = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("src/test/resources"))) {
            return cwd.resolve(GOLDEN_RELATIVE);
        }
        return cwd.resolve("nop-persistence/nop-db-migration/" + GOLDEN_RELATIVE);
    }

    private static String readIfExists(Path path) throws IOException {
        return Files.exists(path) ? new String(Files.readAllBytes(path), StandardCharsets.UTF_8) : null;
    }

    /**
     * 将矩阵同步到 golden 根：writeDiff=true 时写差异文件（再生模式），否则只比较（默认模式）。
     * 返回写入的文件相对路径列表（默认模式恒为空）。
     */
    static List<String> syncMatrix(Map<String, String> matrix, Path root, boolean writeDiff)
            throws IOException {
        List<String> written = new ArrayList<>();
        for (Map.Entry<String, String> entry : matrix.entrySet()) {
            Path file = root.resolve(entry.getKey());
            String existing = readIfExists(file);
            if (entry.getValue().equals(existing)) {
                continue;
            }
            if (writeDiff) {
                Files.createDirectories(file.getParent());
                Files.write(file, entry.getValue().getBytes(StandardCharsets.UTF_8));
                written.add(entry.getKey());
            } else {
                fail("golden mismatch for " + entry.getKey()
                        + " (regenerate only with -D" + UPDATE_PROPERTY + "=true)\n--- golden\n"
                        + existing + "\n--- rendered\n" + entry.getValue());
            }
        }
        return written;
    }

    // ------------------------------------------------------------------
    // tests
    // ------------------------------------------------------------------

    /**
     * 核心矩阵：默认模式断言 165 格点全部与冻结金样一致（零写盘）；显式再生模式
     * {@code -Dnop.dbmigration.golden.update=true} 产出金样并断言第二次再生写盘数为 0（幂等）。
     * 两个分支都做真实断言，无环境条件化静默跳过。
     */
    @Test
    void testGoldenMatrix165GridPoints() throws IOException {
        Map<String, String> matrix = computeMatrix();
        assertEquals(DIALECTS.size() * CHANGES.size(), matrix.size(),
                "the matrix must cover every dialect x change grid point exactly once");

        boolean update = Boolean.getBoolean(UPDATE_PROPERTY);
        Path root = goldenRoot();
        if (update) {
            List<String> firstPass = syncMatrix(matrix, root, true);
            List<String> secondPass = syncMatrix(matrix, root, true);
            assertTrue(secondPass.isEmpty(),
                    "regeneration must be idempotent: second pass wrote " + secondPass);
            // 首轮写盘数只在金样滞后于模型时非空；两者均为 0 即「零变更零写盘」的幂等证据
            long fileCount;
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                fileCount = files.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".sql")
                                || path.getFileName().toString().endsWith(".err"))
                        .count();
            }
            assertEquals(matrix.size(), fileCount,
                    "the golden tree must hold exactly one file per grid point");
        } else {
            List<String> written = syncMatrix(matrix, root, false);
            assertTrue(written.isEmpty(), "the default mode must never write golden files");
        }
    }

    /**
     * 三态分布与负例下限（plan D1 / Phase 1 Exit）：类型化不支持格点必须断言错误码
     * （+capability 参数）——「不支持的组合是类型化错误而不是空语句」的直接证据；
     * 真实 DDL 格点必须非空文本。分布下限按模板事实口径：
     *
     * <ul>
     *   <li>每方言至少一个类型化不支持格点，<b>除</b>全覆盖方言集合 {@code h2/h2gis}
     *       （11/11 变更均有模板覆盖是当前模板事实；其能力位负例由
     *       {@code TestDialectCapabilityConsistency} 的 capability=true 方言 typed
     *       DIALECT_UNSUPPORTED 断言承担）——全覆盖事实显式登记而非伪造负例。</li>
     *   <li>无 xlib 覆盖方言（{@code db2/dm/es/tdengine/oracle-reverse/postgis}）整列
     *       11 格点全部为类型化错误（{@code parse-missing-resource}，基础模板也缺），
     *       与 {@code TestDialectCapabilityConsistency#xlibCoverageExists} 的覆盖判定
     *       交叉一致；其余方言至少一个真实 DDL 格点。</li>
     * </ul>
     */
    @Test
    void testEveryDialectHasAtLeastOneTypedUnsupportedGridPoint() {
        Map<String, String> matrix = computeMatrix();
        Map<String, Integer> errorsPerDialect = new TreeMap<>();
        Map<String, Integer> sqlPerDialect = new TreeMap<>();
        for (String dialect : DIALECTS) {
            int errors = 0;
            int sqls = 0;
            for (String changeType : CHANGES) {
                String text = matrix.get(goldenFileName(matrix, dialect, changeType));
                assertNotNull(text, dialect + "/" + changeType + " must have a golden entry");
                if (isTypedError(text)) {
                    errors++;
                    assertTrue(text.contains("errorCode="),
                            dialect + "/" + changeType + " typed error must record its error code");
                } else {
                    sqls++;
                    boolean hasStatement = text.lines()
                            .filter(line -> !line.startsWith("--"))
                            .anyMatch(line -> !line.isBlank());
                    assertTrue(hasStatement,
                            dialect + "/" + changeType + " non-error golden must contain DDL text");
                }
            }
            errorsPerDialect.put(dialect, errors);
            sqlPerDialect.put(dialect, sqls);
        }
        // 模板事实（2026-12-25 基线）：仅 h2/h2gis 对 11 种结构变更有全覆盖模板；
        // 新增方言模板覆盖后此集合必须复核（全覆盖事实显式登记，不伪造负例）
        for (String dialect : DIALECTS) {
            if (!Set.of("h2", "h2gis").contains(dialect)) {
                assertTrue(errorsPerDialect.get(dialect) >= 1,
                        dialect + " must expose at least one typed-unsupported grid point, distribution="
                                + errorsPerDialect);
            }
            boolean covered = TestDialectCapabilityConsistency.xlibCoverageExists(dialect);
            assertEquals(covered, sqlPerDialect.get(dialect) >= 1,
                    dialect + " xlib coverage (" + covered + ") must agree with its golden grid "
                            + "distribution sql=" + sqlPerDialect.get(dialect) + " err="
                            + errorsPerDialect.get(dialect));
            if (!covered) {
                assertEquals(CHANGES.size(), errorsPerDialect.get(dialect),
                        dialect + " has no xlib coverage: every grid point must be a typed error, "
                                + "distribution=" + errorsPerDialect);
            }
        }
    }

    /**
     * 资源面完整性：15 生产方言必须仍可枚举（与 TestDialectCapabilityConsistency 同口径），
     * 防新方言静默绕过金样矩阵。
     */
    @Test
    void testDialectResourceSetMatchesMatrixCoverage() {
        Collection<? extends IResource> resources = VirtualFileSystem.instance()
                .getAllResources("/nop/dao/dialect", ".dialect.xml");
        assertNotNull(resources, "VFS must expose /nop/dao/dialect");
        int production = 0;
        for (IResource resource : resources) {
            String name = resource.getName();
            name = name.substring(0, name.length() - ".dialect.xml".length());
            if (DIALECTS.contains(name)) {
                production++;
            }
        }
        assertEquals(DIALECTS.size(), production,
                "the production dialect set changed: update TestDdlRenderGoldenMatrix.DIALECTS");
    }
}
