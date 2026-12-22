/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.dbmigration;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * The H2 JDBC seam of the Phase 6 container tests: one private in-memory database per
 * container, plus the reset used to give every entry leg a fresh database state.
 *
 * <p>It is declared in the test beans file so the production entry beans receive it by
 * type exactly like they receive the platform template in an application.</p>
 */
public class TestJdbcSupport {

    private final HikariDataSource dataSource;
    private final IJdbcTemplate jdbcTemplate;

    public TestJdbcSupport() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:wi9_phase6_" + UUID.randomUUID().toString().replace('-', '_')
                + ";DB_CLOSE_DELAY=-1");
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setMaximumPoolSize(4);

        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource);
        jdbcTemplate = factory.newJdbcTemplate(transactionTemplate);
    }

    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }

    public HikariDataSource getDataSource() {
        return dataSource;
    }

    /**
     * Gives the next entry leg a fresh database state (the plan allows the same H2 with
     * {@code DROP ALL OBJECTS} before each run).
     */
    public void reset() {
        execute("DROP ALL OBJECTS");
    }

    public boolean tableExists(String tableName) {
        return jdbcTemplate.existsTable("default", tableName);
    }

    private void execute(String sql) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("test database reset failed: " + sql, e);
        }
    }

    /**
     * Bean destroy method.
     */
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
