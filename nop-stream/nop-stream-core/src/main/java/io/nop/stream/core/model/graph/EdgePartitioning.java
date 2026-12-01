/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

/**
 * 边分区策略。分区是边的属性（design §3.2）；HASH 分区必须携带 keyExpr。
 */
@DataBean
public class EdgePartitioning {

    /**
     * FORWARD / HASH / REBALANCE / BROADCAST。
     */
    private String type;

    /**
     * HASH 分区的 key 表达式源码（xpl，原样保留）。
     */
    private String keyExpr;

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getKeyExpr() {
        return keyExpr;
    }

    public void setKeyExpr(String keyExpr) {
        this.keyExpr = keyExpr;
    }
}
