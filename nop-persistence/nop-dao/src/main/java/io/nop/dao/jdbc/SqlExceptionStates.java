/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.jdbc;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Inspects every SQL exception reachable from a thrown failure without losing
 * the secondary batch chain. Callers can use this to decide whether a JDBC
 * failure is provably a rejection rather than a partially committed command.
 */
public final class SqlExceptionStates {
    private SqlExceptionStates() {
    }

    /**
     * Returns true only when at least one SQL exception exists and every one has
     * a nonblank five-character SQLState whose class is in the allowed set.
     */
    public static boolean allSqlExceptionsInClasses(Throwable failure, Set<String> allowedStateClasses) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Throwable> pending = new ArrayList<>();
        pending.add(failure);
        boolean foundSql = false;
        while (!pending.isEmpty()) {
            Throwable current = pending.remove(pending.size() - 1);
            if (current == null || !seen.add(current)) {
                continue;
            }
            if (current instanceof SQLException) {
                foundSql = true;
                String state = ((SQLException) current).getSQLState();
                if (!isCompleteSqlState(state)
                        || !allowedStateClasses.contains(state.substring(0, 2))) {
                    return false;
                }
                SQLException next = ((SQLException) current).getNextException();
                if (next != null) {
                    pending.add(next);
                }
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
        }
        return foundSql;
    }
    private static boolean isCompleteSqlState(String state) {
        if (state == null || state.length() != 5) {
            return false;
        }
        for (int i = 0; i < state.length(); i++) {
            char ch = state.charAt(i);
            if (!((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9'))) {
                return false;
            }
        }
        return true;
    }
}
