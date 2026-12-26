/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.docker;

import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.core.AbstractRealDbMigrationMatrixTest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

/**
 * WI17 T3（plan 2679 D3）：SQL Server 真库矩阵（mcr mssql 2022-latest，与 nop-dao
 * {@code TestSQLServerDialect} 先例同镜像；:latest 仅允许保留在此，升级风险已登记）。
 *
 * <p>能力位期望（T2 矩阵锁定值）：alterColumnRequiresFullDefinition=true、
 * supportSequence=true。类型化不支持探针比其他方言多一格点：renameColumn（ddl_mssql.xlib
 * 类型化不支持，T1 金样 mssql/renameColumn.err）。
 */
@Tag("db-migration-docker")
class TestSqlServerRealDbMatrix extends AbstractRealDbMigrationMatrixTest {

    private static final MSSQLServerContainer CONTAINER =
            new MSSQLServerContainer(image("nop.test.docker.image.mssql",
                    "mcr.microsoft.com/mssql/server:2022-latest", "mcr.microsoft.com/mssql/server"))
                    .acceptLicense();

    @BeforeAll
    static void startContainer() {
        startRealDb(CONTAINER, "mssql");
    }

    @AfterAll
    static void stopContainer() {
        CONTAINER.stop();
    }

    @Override
    protected List<String> chainVersions() {
        // renameColumn 在 mssql 上类型化不支持：真库链只跑 9 个可执行变更
        return List.of("1.0.0", "1.0.2");
    }

    @Override
    protected List<String> chainPaths() {
        return List.of(CHAIN_DIR);
    }

    @Override
    protected int expectedExecutedChangeCount() {
        return 9;
    }

    @Override
    protected boolean expectedRequiresFullColumnDefinition() {
        return true;
    }

    @Override
    protected boolean expectedSupportsSequence() {
        // mssql.dialect.xml 显式 supportSequence="true"（T2 SEQUENCE_MATRIX 锁定）
        return true;
    }

    @Override
    protected java.util.LinkedHashMap<String, String> typedUnsupportedProbes() {
        java.util.LinkedHashMap<String, String> probes = new java.util.LinkedHashMap<>();
        probes.put("9.0.0", ChangeTypes.RENAME_TABLE);
        probes.put("9.0.1", ChangeTypes.RENAME_COLUMN);
        return probes;
    }

    @Override
    protected List<String> probePaths() {
        // mssql 不加载 chain-rename（renameColumn 类型化不支持）
        return List.of(CHAIN_DIR, TYPED_UNSUPPORTED_DIR, TYPED_UNSUPPORTED_MSSQL_DIR);
    }
}
