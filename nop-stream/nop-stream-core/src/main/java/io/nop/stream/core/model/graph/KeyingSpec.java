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
 * keying 声明：keyBy 摊平后的节点级键语义。keyExpr 原样保留（xpl 源码引用，不解引）。
 */
@DataBean
public class KeyingSpec {

    /**
     * key 表达式源码（xpl）。
     */
    private String keyExpr;

    /**
     * keyBy maxParallelism（键组上限）。
     */
    private int maxParallelism = -1;

    public String getKeyExpr() {
        return keyExpr;
    }

    public void setKeyExpr(String keyExpr) {
        this.keyExpr = keyExpr;
    }

    public int getMaxParallelism() {
        return maxParallelism;
    }

    public void setMaxParallelism(int maxParallelism) {
        this.maxParallelism = maxParallelism;
    }
}
