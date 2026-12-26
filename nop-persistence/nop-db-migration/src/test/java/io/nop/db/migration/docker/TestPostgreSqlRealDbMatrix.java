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
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * WI17 T3（plan 2679 D3）：PostgreSQL 16.3-alpine 真库矩阵（官方镜像，minor 锁定）。
 *
 * <p>能力位期望（T2 矩阵锁定值）：alterColumnRequiresFullDefinition=false、
 * supportSequence=true。DDL 事务性双路径取证归 Phase 4，本类只跑当前取值（false）下的
 * 行为面。
 */
@Tag("db-migration-docker")
class TestPostgreSqlRealDbMatrix extends AbstractRealDbMigrationMatrixTest {

    private static final PostgreSQLContainer CONTAINER =
            new PostgreSQLContainer(image("nop.test.docker.image.postgresql", "postgres:16.3-alpine", "postgres"));

    @BeforeAll
    static void startContainer() {
        startRealDb(CONTAINER, "postgresql");
    }

    @AfterAll
    static void stopContainer() {
        CONTAINER.stop();
    }

    @Override
    protected boolean expectedRequiresFullColumnDefinition() {
        return false;
    }

    @Override
    protected boolean expectedSupportsSequence() {
        return true;
    }
}
