/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One validated SQL script and the execution units parsed from it. {@code effectiveSql}
 * has the same length and line structure as the input; when comment stripping is
 * requested, comment characters outside quoted regions are replaced by spaces.
 *
 * <p>A unit is either an ordinary split statement or the whole opaque text selected by
 * {@code splitStatements=false}. The opaque flag is deliberately part of the execution
 * contract: an opaque JDBC failure can never be classified as a clean zero-prefix
 * failure.</p>
 */
public final class SqlScript {
    private final String effectiveSql;
    private final List<Unit> units;

    public SqlScript(String effectiveSql, List<Unit> units) {
        this.effectiveSql = effectiveSql;
        this.units = Collections.unmodifiableList(new ArrayList<>(units));
    }

    public String getEffectiveSql() {
        return effectiveSql;
    }

    public List<Unit> getUnits() {
        return units;
    }

    public static final class Unit {
        private final String sql;
        private final int line;
        private final int startOffset;
        private final boolean opaque;

        public Unit(String sql, int line, int startOffset, boolean opaque) {
            this.sql = sql;
            this.line = line;
            this.startOffset = startOffset;
            this.opaque = opaque;
        }

        public String getSql() {
            return sql;
        }

        /** 1-based line of the first executable token (whitespace/comments skipped). */
        public int getLine() {
            return line;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public boolean isOpaque() {
            return opaque;
        }
    }
}
