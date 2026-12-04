/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.metrics;

import io.nop.api.core.beans.LongRangeBean;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.exceptions.JdbcException;
import io.nop.dao.txn.ITransactionMetrics;

public interface IDaoMetrics extends ITransactionMetrics {


    /**
     * Counter: nop.dao.connections.obtained
     */
    void onObtainConnection();

    /**
     * Counter: nop.dao.query.executions
     */
    Object beginQuery(SQL sql, LongRangeBean range);

    void endQuery(SQL sql, Object meter, long readCount, Exception error);

    /**
     * Counter: nop.dao.query.execute-updates
     */
    Object beginExecuteUpdate(SQL sql);

    void endExecuteUpdate(SQL sql, Object meter, long updateCount, Exception error);

    /**
     * Counter: nop.dao.query.batch-updates
     */
    Object beginBatchUpdate(String sql);

    void endBatchUpdate(String sql, Object meter, long batchCount, Exception error);

    /**
     * plan 2598 Phase 1：查询缓存命中观测回调（源码/二进制向后兼容的默认空实现）。
     * JdbcTemplateImpl.executeQuery 命中查询缓存分支调用，装饰链实现可据此做
     * ORM vs JDBC 交叉对账。缺省实现零分配快速返回。
     */
    default void onQueryCacheHit(SQL sql, LongRangeBean range, long rowCount) {
    }
}