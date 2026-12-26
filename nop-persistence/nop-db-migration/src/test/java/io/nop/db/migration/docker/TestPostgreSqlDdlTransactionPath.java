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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * WI17 Phase 4（plan 2679 D6）：PostgreSQL 16.3-alpine 真库上
 * {@code supportDdlTransaction} 双路径取证（官方镜像，minor 锁定，与 T3 矩阵同镜像）。
 *
 * <p>PostgreSQL DDL 可回滚是官方文档行为（03 §八候选裁定），本类以显式能力位覆盖跑
 * true/false 两路，配合失败注入断言零残留 / 残留可检测，为五判据逐条对照提供实测证据。</p>
 */
@Tag("db-migration-docker")
class TestPostgreSqlDdlTransactionPath extends AbstractRealDbDdlTransactionPathTest {

    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer(
            DockerImageName.parse(
                    System.getProperty("nop.test.docker.image.postgresql", "postgres:16.3-alpine"))
                    .asCompatibleSubstituteFor("postgres"));

    @BeforeAll
    static void startContainer() {
        startRealDb(CONTAINER, "postgresql");
    }

    @AfterAll
    static void stopContainer() {
        CONTAINER.stop();
    }

    @Override
    protected boolean expectedProductionDdlTransactionSupport() {
        // 判据 2 未成立（守卫存在性探针在 REQUIRES_NEW unit 事务内 abort pg 事务，
        // 零残留证据为空洞）：维持 false（Phase 4 五判据对照裁定，2026-12-25）
        return false;
    }

    @Override
    protected boolean guardProbeAbortsUnitTransaction() {
        return true;
    }
}
