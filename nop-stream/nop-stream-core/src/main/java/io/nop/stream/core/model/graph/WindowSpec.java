/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

import java.util.Map;
import java.util.TreeMap;

/**
 * 窗口声明：窗口注册表/strategy 引用内联展开后的全量 spec（design §3.2 归一化规则——
 * 无引用、无缺省、显式写全）。assigner/trigger 以声明形态（名称 + 参数）保留，
 * 不烧进算子工厂实例。
 *
 * <p>同名类消歧（RF-4 裁定，保留 3 份不合并——分层职责不同）：
 * {@code model.graph.WindowSpec}（本类）是图 IR 的<strong>声明形态</strong>
 * DataBean（type + config map，可 JSON 往返）；
 * {@code operators.WindowSpec} 是算子构建的<strong>类型化运行时形态</strong>
 * （assigner/trigger 实例 + 泛型键类型）；
 * {@code StreamSqlCompiler.WindowSpec}（nop-stream-sql 嵌套类）是 SQL 编译期
 * 局部 DTO（kind/table/timeColumn + 毫秒字段）。三者互不替代。
 */
@DataBean
public class WindowSpec {

    /**
     * 窗口类型：TUMBLE / HOP / SESSION / CUMULATE / GLOBAL。
     */
    private String type;

    private Map<String, Object> config = new TreeMap<>();

    /**
     * 发射模式：CLOSE / UPDATE。
     */
    private String emit;

    /**
     * allowedLateness（毫秒）。
     */
    private Long allowedLatenessMs;

    /**
     * 水位线策略声明（periodic / punctuated + 参数）。
     */
    private Map<String, Object> watermark = new TreeMap<>();

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Map<String, Object> getConfig() {
        return config;
    }

    public void setConfig(Map<String, Object> config) {
        this.config = config == null ? null : new TreeMap<>(config);
    }

    public String getEmit() {
        return emit;
    }

    public void setEmit(String emit) {
        this.emit = emit;
    }

    public Long getAllowedLatenessMs() {
        return allowedLatenessMs;
    }

    public void setAllowedLatenessMs(Long allowedLatenessMs) {
        this.allowedLatenessMs = allowedLatenessMs;
    }

    public Map<String, Object> getWatermark() {
        return watermark;
    }

    public void setWatermark(Map<String, Object> watermark) {
        this.watermark = watermark == null ? null : new TreeMap<>(watermark);
    }
}
