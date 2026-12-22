/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * Delegating {@link IJdbcTemplate} that records SQL texts instead of executing
 * them. It exists only so a transitional handler can obtain the statements a
 * legacy executor would have executed, without copying its SQL construction.
 */
final class CapturingJdbcTemplate implements InvocationHandler {
    private final IJdbcTemplate delegate;
    private final List<CapturedSql> captured;

    private CapturingJdbcTemplate(IJdbcTemplate delegate, List<CapturedSql> captured) {
        this.delegate = delegate;
        this.captured = captured;
    }

    static IJdbcTemplate wrap(IJdbcTemplate delegate, List<CapturedSql> captured) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                new CapturingJdbcTemplate(delegate, captured));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("executeUpdate".equals(name) && args != null && args.length == 1 && args[0] instanceof SQL) {
            capture((SQL) args[0], false);
            return 0L;
        }
        if ("executeMultiSql".equals(name) && args != null && args.length == 1 && args[0] instanceof SQL) {
            capture((SQL) args[0], true);
            return 0L;
        }
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private void capture(SQL sql, boolean multiStatement) {
        captured.add(new CapturedSql(sql.getText(), sql.getParams(), multiStatement));
    }
}
