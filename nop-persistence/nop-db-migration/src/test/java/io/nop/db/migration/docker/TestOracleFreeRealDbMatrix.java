/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.docker;

import io.nop.db.migration.core.AbstractRealDbMigrationMatrixTest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.testcontainers.oracle.OracleContainer;

/**
 * WI17 T3（plan 2679 D3 裁定）：Oracle 真库矩阵统一采用 {@code gvenzl/oracle-free}
 * 23.5-slim（规避 Oracle 官方镜像的许可与体积问题；与 nop-dao {@code TestOracleDialect}
 * 的 {@code jdbc:tc:oracle:} 口径不同，该差异按 D3 仅记录不修改）。披露义务（Phase 5）：
 * oracle-free ≠ 生产 Oracle（版本系/EE 特性差异），证据外延受限。
 *
 * <p>能力位期望（T2 矩阵锁定值）：alterColumnRequiresFullDefinition=false、
 * supportSequence=true、alterColumnRequiresFullDefinition=true（oracle 族显式取值）。
 */
@Tag("db-migration-docker")
class TestOracleFreeRealDbMatrix extends AbstractRealDbMigrationMatrixTest {

    private static final OracleContainer CONTAINER =
            new OracleContainer(image("nop.test.docker.image.oracle", "gvenzl/oracle-free:23.5-slim",
                    "gvenzl/oracle-free"));

    @BeforeAll
    static void startContainer() {
        startRealDb(CONTAINER, "oracle");
    }

    @AfterAll
    static void stopContainer() {
        CONTAINER.stop();
    }

    @Override
    protected boolean expectedRequiresFullColumnDefinition() {
        // oracle.dialect.xml 显式 true（同 mysql/mssql/mariadb 族）
        return true;
    }

    @Override
    protected boolean expectedSupportsSequence() {
        return true;
    }
}
