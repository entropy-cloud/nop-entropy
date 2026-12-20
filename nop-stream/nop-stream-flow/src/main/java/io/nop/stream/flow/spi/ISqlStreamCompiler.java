/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.spi;

import io.nop.stream.core.windowing.StreamEmitMode;

import java.util.Map;

/**
 * WI17 (plan 25 r2 B4): the model-level SQL compilation SPI. The {@code <sql>} element
 * is a model GENERATOR, not a transform: the flow builder looks the provider up by
 * type in the {@code BeanContainer} at build time, hands it the declared SQL text,
 * self-carried schema and sink bean, and replaces the parent model's content with the
 * returned stream-model XML (parsed back through {@code DslModelParser}). The
 * nop-stream-sql module supplies the implementation over the shared EQL parser
 * (D13 (a)); flow-only applications have no provider — declaring {@code <sql>} then
 * fails fast with a message naming the missing dependency.
 *
 * <p>The returned XML must be a complete, self-consistent {@code <stream>} model
 * (transforms, edges, registries, and the sink derived from {@code sinkBean}) that
 * passes stream.xdef validation and builds — the Anti-Hollow contract verified by the
 * sql-side wiring tests.
 */
public interface ISqlStreamCompiler {

    /**
     * U2 (deferred-unlock): reserved id of the FROM-table source vertex in a
     * {@link #compileTransform} product. The builder strips this vertex and splices
     * the fragment's first operator onto the declaring {@code <sqlTransform>} vertex's
     * upstream; a product without exactly one source vertex carrying this id is
     * rejected at build time.
     */
    String TRANSFORM_ENTRY_ID = "sqlTransformEntry";

    /**
     * U2: compiles one SQL query into a TRANSFORM FRAGMENT for the
     * {@code <sqlTransform>} vertex. The product is a complete, xdef-valid
     * {@code <stream>} model XML (same shape as {@link #compileSql}) WITHOUT a sink:
     * the FROM-table source vertex keeps the reserved id {@link #TRANSFORM_ENTRY_ID}
     * and is stripped by the builder, whose upstream edge replaces it. Join queries
     * and UNION (two or more sources) fail fast — multi-entry splicing is not
     * supported. Emit/lateness semantics are identical to {@link #compileSql}.
     *
     * @param sql      the SQL text declared by the {@code <sqlTransform><source>} body
     * @param schema   the SQL-side self-carried schema (column name → D7 managed type
     *                 name); never null, may be empty
     * @param emit     the declared {@code emit} attribute (UPDATE only legal on the
     *                 windowed-aggregate path, same rule as {@link #compileSql})
     * @param fieldLateness the declared {@code <field lateness>} values in millis;
     *                      only the TUMBLE time column's value is honored
     * @return the fragment model XNode
     * @throws io.nop.stream.core.exceptions.StreamException on any compile failure
     */
    io.nop.core.lang.xml.XNode compileTransformNode(String sql, Map<String, String> schema,
                                                    StreamEmitMode emit,
                                                    Map<String, Long> fieldLateness);

    /**
     * WI9: node-form model compilation — the PRIMARY SPI surface (see
     * {@link #compileTransformNode}).
     */
    io.nop.core.lang.xml.XNode compileSqlNode(String sql, Map<String, String> schema,
                                              String sinkBean, StreamEmitMode emit,
                                              Map<String, Long> fieldLateness);

    /**
     * WI37 convenience overload: CLOSE emit without per-field lateness — the
     * XML-text form of {@link #compileSqlNode}.
     */
    default String compileSql(String sql, Map<String, String> schema, String sinkBean) {
        return compileSqlNode(sql, schema, sinkBean, StreamEmitMode.CLOSE, java.util.Collections.emptyMap()).xml();
    }

    /**
     * WI37 convenience overload: emit without per-field lateness — the XML-text
     * form of {@link #compileSqlNode}.
     */
    default String compileSql(String sql, Map<String, String> schema, String sinkBean, StreamEmitMode emit) {
        return compileSqlNode(sql, schema, sinkBean, emit, java.util.Collections.emptyMap()).xml();
    }

    /**
     * Plan 2648 (F-flow-05) SPI-compat restoration: the pre-WI9 String-returning
     * overload. Restored as a default method delegating to
     * {@link #compileTransformNode} so existing third-party implementations (source
     * and binary) keep compiling and running — the WI9 face removed the abstract
     * method and added abstract replacements, a breaking change for the SPI.
     *
     * @deprecated implement/override {@link #compileTransformNode}; this String
     * form is a compatibility face, not a second canonical product.
     */
    @Deprecated
    default String compileTransform(String sql, Map<String, String> schema, StreamEmitMode emit,
                                    Map<String, Long> fieldLateness) {
        return compileTransformNode(sql, schema, emit, fieldLateness).xml();
    }

    /**
     * Plan 2648 (F-flow-05) SPI-compat restoration: the pre-WI9 String-returning
     * 5-arg overload. Default-delegates to {@link #compileSqlNode} (see
     * {@link #compileTransform} for the compatibility rationale).
     *
     * @deprecated implement/override {@link #compileSqlNode}; this String form is a
     * compatibility face, not a second canonical product.
     */
    @Deprecated
    default String compileSql(String sql, Map<String, String> schema, String sinkBean,
                              StreamEmitMode emit, Map<String, Long> fieldLateness) {
        return compileSqlNode(sql, schema, sinkBean, emit, fieldLateness).xml();
    }
}
