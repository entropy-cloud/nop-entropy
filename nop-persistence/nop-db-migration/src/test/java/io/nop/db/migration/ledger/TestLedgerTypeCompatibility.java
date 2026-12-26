/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.commons.type.StdSqlType;
import org.junit.jupiter.api.Test;

import static io.nop.db.migration.ledger.MigrationLedgerBootstrap.isCompatibleType;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI17 T3 修正项（plan 2679 Phase 3 执行记录）：{@code isCompatibleType} 的显式等价类
 * 匹配。样例取自四真库 docker 矩阵的「模型类型 → 引擎自建 DDL → 方言元数据回读」实测
 * 映射（postgres/mysql/oracle-free/mssql），在 H2 上以纯枚举断言，不依赖容器。
 *
 * <ul>
 * <li>文本族：模型 CLOB → 真库 TEXT/LONGTEXT → 回读 VARCHAR（postgres/mysql/oracle）；</li>
 * <li>布尔族：模型 BOOLEAN → 真库 BIT/TINYINT/CHAR(1)（mssql 把 BIT 回读为 CHAR，
 * mysql 报告的 BIT 方言元数据未映射 → actual null）；</li>
 * <li>整数族：模型 INTEGER/BIGINT → mssql 回读 NUMERIC；</li>
 * <li>时间族（既有）：TIMESTAMP ↔ DATETIME（H2）。</li>
 * </ul>
 * 漂移检测保留：跨族（DATE vs INTEGER、CLOB vs INTEGER）仍判不兼容。
 */
class TestLedgerTypeCompatibility {

    @Test
    void testExactMatchStillWins() {
        assertTrue(isCompatibleType(StdSqlType.VARCHAR, StdSqlType.VARCHAR));
        assertTrue(isCompatibleType(StdSqlType.INTEGER, StdSqlType.INTEGER));
    }

    @Test
    void testTextFamilyToleratesClobReadBackAsVarchar() {
        // postgres/mysql/oracle-free 实测：error_message 建为 TEXT/LONGTEXT，回读 VARCHAR
        assertTrue(isCompatibleType(StdSqlType.CLOB, StdSqlType.VARCHAR));
        assertTrue(isCompatibleType(StdSqlType.VARCHAR, StdSqlType.CLOB));
        assertTrue(isCompatibleType(StdSqlType.CLOB, StdSqlType.CHAR));
    }

    @Test
    void testBooleanFamilyToleratesBitTinyintAndCharMaterialization() {
        // mssql 实测：baseline/fake 建为 BIT，回读 CHAR
        assertTrue(isCompatibleType(StdSqlType.BOOLEAN, StdSqlType.CHAR));
        assertTrue(isCompatibleType(StdSqlType.BOOLEAN, StdSqlType.TINYINT));
        assertTrue(isCompatibleType(StdSqlType.TINYINT, StdSqlType.BOOLEAN));
    }

    @Test
    void testIntegerFamilyToleratesNumericReadBack() {
        // mssql 实测：attempt/execution_time 建为 INT/BIGINT，回读 NUMERIC
        assertTrue(isCompatibleType(StdSqlType.INTEGER, StdSqlType.NUMERIC));
        assertTrue(isCompatibleType(StdSqlType.BIGINT, StdSqlType.NUMERIC));
        assertTrue(isCompatibleType(StdSqlType.INTEGER, StdSqlType.DECIMAL));
    }

    @Test
    void testUnknownReadBackTypeIsToleratedButExistenceCheckRemains() {
        // mysql/postgres 实测：BOOLEAN 的 native 形态（BIT/bool）方言元数据未映射 → actual null
        assertTrue(isCompatibleType(StdSqlType.BOOLEAN, null));
        assertTrue(isCompatibleType(StdSqlType.CLOB, null));
    }

    @Test
    void testCrossFamilyStillReportsMismatch() {
        assertFalse(isCompatibleType(StdSqlType.DATE, StdSqlType.INTEGER));
        assertFalse(isCompatibleType(StdSqlType.CLOB, StdSqlType.INTEGER));
        assertFalse(isCompatibleType(StdSqlType.INTEGER, StdSqlType.VARCHAR));
        assertFalse(isCompatibleType(StdSqlType.TIMESTAMP, StdSqlType.CLOB));
    }

    @Test
    void testTimestampFamilyStillTolerated() {
        // 既有 H2 语义：TIMESTAMP 列回读为 DATETIME
        assertTrue(isCompatibleType(StdSqlType.TIMESTAMP, StdSqlType.DATETIME));
        assertTrue(isCompatibleType(StdSqlType.DATETIME, StdSqlType.TIMESTAMP));
    }
}
