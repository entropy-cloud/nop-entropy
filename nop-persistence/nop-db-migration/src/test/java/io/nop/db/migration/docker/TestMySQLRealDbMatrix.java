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
import org.testcontainers.mysql.MySQLContainer;

/**
 * WI17 T3（plan 2679 D3）：MySQL 8.0.36 真库矩阵（官方镜像，minor 锁定；与 nop-dao
 * {@code TestMySQLDialect} 的 {@code jdbc:tc:mysql:8.0} 版本系一致）。
 *
 * <p>能力位期望（T2 矩阵锁定值）：alterColumnRequiresFullDefinition=true、
 * supportSequence=false（xlib 基础模板无 CreateSequence 标签）。
 */
@Tag("db-migration-docker")
class TestMySQLRealDbMatrix extends AbstractRealDbMigrationMatrixTest {

    /** 默认官方镜像；本机镜像源覆盖用 -Dnop.test.docker.image.mysql（非门控旋钮）。 */
    private static final MySQLContainer CONTAINER =
            new MySQLContainer(image("nop.test.docker.image.mysql", "mysql:8.0.36", "mysql"));

    @BeforeAll
    static void startContainer() {
        startRealDb(CONTAINER, "mysql");
    }

    @AfterAll
    static void stopContainer() {
        CONTAINER.stop();
    }

    @Override
    protected boolean expectedRequiresFullColumnDefinition() {
        return true;
    }

    @Override
    protected boolean expectedSupportsSequence() {
        return false;
    }
}
