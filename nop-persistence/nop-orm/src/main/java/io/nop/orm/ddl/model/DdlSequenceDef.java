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
 * WI15 plan 2677 / D4：最小 DDL 输入模型之序列定义。
 *
 * <p>纯数据。序列语法由方言 xlib 标签经 {@code IDialect} 序列方法渲染（设计 03 §二
 * 允许面），不手写序列语法。WI15 Phase 2 由基础 {@code ddl.xlib} 的
 * {@code CreateSequence}/{@code DropSequence} 标签消费。</p>
 */
public class DdlSequenceDef {
    private final String sequenceName;
    private final Long startWith;
    private final Integer increment;

    public DdlSequenceDef(String sequenceName) {
        this(sequenceName, null, null);
    }

    public DdlSequenceDef(String sequenceName, Long startWith, Integer increment) {
        this.sequenceName = sequenceName;
        this.startWith = startWith;
        this.increment = increment;
    }

    public String getSequenceName() {
        return sequenceName;
    }

    public Long getStartWith() {
        return startWith;
    }

    public Integer getIncrement() {
        return increment;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlSequenceDef))
            return false;
        DdlSequenceDef that = (DdlSequenceDef) o;
        return Objects.equals(sequenceName, that.sequenceName) && Objects.equals(startWith, that.startWith)
                && Objects.equals(increment, that.increment);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sequenceName, startWith, increment);
    }

    @Override
    public String toString() {
        return "DdlSequenceDef{" + "sequenceName='" + sequenceName + '\'' + '}';
    }
}
