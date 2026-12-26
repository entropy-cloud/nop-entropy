/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.docker;

import io.nop.db.migration.core.AbstractRealDbDdlTransactionPathTest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * WI17 Phase 4（plan 2679 D6）：SQL Server 2022 真库上 {@code supportDdlTransaction}
 * 双路径取证（mcr 2022-latest，与 T3 矩阵同镜像；:latest 仅允许保留在此）。
 *
 * <p>SQL Server DDL 在显式事务中可回滚是 MS Learn 文档行为（03 §八候选裁定），本类以
 * 显式能力位覆盖跑 true/false 两路，配合失败注入断言零残留 / 残留可检测，为五判据
 * 逐条对照提供实测证据。</p>
 */
@Tag("db-migration-docker")
class TestSqlServerDdlTransactionPath extends AbstractRealDbDdlTransactionPathTest {

    private static final MSSQLServerContainer CONTAINER = new MSSQLServerContainer(
            DockerImageName.parse(System.getProperty("nop.test.docker.image.mssql",
                    "mcr.microsoft.com/mssql/server:2022-latest"))
                    .asCompatibleSubstituteFor("mcr.microsoft.com/mssql/server"))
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
    protected boolean expectedProductionDdlTransactionSupport() {
        // Phase 4 翻转裁定（五判据全过，T3 实测 2026-12-25）后与 mssql.dialect.xml 同步为 true
        return true;
    }
}
