/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.dialect;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H2 DDL/DML 事务性探针：把「H2 的 DDL 隐式提交」这一数据库事实固定成测试。
 *
 * <p>结论：H2 的 {@code supportDdlTransaction} 必须保持 false，且 H2 不能作为
 * 「DDL 失败零残留」的证据。H2 的 DML 是可回滚的，因此它只能用来证明事务接线
 * （true 路径 + DML），不能用来证明 DDL 事务。
 */
public class TestH2DdlTransactionProbe {

    static Connection newH2Connection() throws Exception {
        Class.forName("org.h2.Driver");
        return DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID());
    }

    static boolean tableExists(Connection conn, String tableName) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select count(*) from information_schema.tables where table_name = '"
                     + tableName.toUpperCase() + "'")) {
            assertTrue(rs.next(), "information_schema query must return a row");
            return rs.getInt(1) > 0;
        }
    }

    static int rowCount(Connection conn, String tableName) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select count(*) from " + tableName)) {
            assertTrue(rs.next(), "count query must return a row");
            return rs.getInt(1);
        }
    }

    @Test
    public void testDdlIsImplicitlyCommitted() throws Exception {
        try (Connection conn = newH2Connection()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("create table probe_ddl(id int)");
            }
            conn.rollback();

            assertTrue(tableExists(conn, "PROBE_DDL"),
                    "H2's DDL is implicitly committed: the table survives rollback, "
                            + "therefore H2 must keep supportDdlTransaction=false and can never "
                            + "serve as DDL zero-residue evidence");
        }
    }

    @Test
    public void testDmlIsTransactional() throws Exception {
        try (Connection conn = newH2Connection()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create table probe_dml(id int)");
            }

            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("insert into probe_dml values(1)");
            }
            conn.rollback();

            assertEquals(0, rowCount(conn, "probe_dml"),
                    "H2's DML is transactional: the row disappears after rollback, which is the "
                            + "premise for using H2 + explicit capability override + DML as the "
                            + "true-path wiring evidence");
        }
    }
}
