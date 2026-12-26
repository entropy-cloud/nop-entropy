/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl.model;

import java.util.Objects;

/**
 * WI15 plan 2677 / D4：最小 DDL 输入模型之视图定义。
 *
 * <p>纯数据。视图名为逻辑名，视图体为编译后的 SQL 文本参数（本 WI 仅接受已校验的
 * SQL 文本；EQL 编译归 WI18）。WI15 Phase 2 由基础 {@code ddl.xlib} 的
 * {@code CreateView}/{@code DropView} 标签消费。</p>
 */
public class DdlViewDef {
    private final String viewName;
    private final String body;
    private final String comment;

    public DdlViewDef(String viewName, String body) {
        this(viewName, body, null);
    }

    public DdlViewDef(String viewName, String body, String comment) {
        this.viewName = viewName;
        this.body = body;
        this.comment = comment;
    }

    public String getViewName() {
        return viewName;
    }

    public String getBody() {
        return body;
    }

    public String getComment() {
        return comment;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlViewDef))
            return false;
        DdlViewDef that = (DdlViewDef) o;
        return Objects.equals(viewName, that.viewName) && Objects.equals(body, that.body)
                && Objects.equals(comment, that.comment);
    }

    @Override
    public int hashCode() {
        return Objects.hash(viewName, body, comment);
    }

    @Override
    public String toString() {
        return "DdlViewDef{" + "viewName='" + viewName + '\'' + '}';
    }
}
