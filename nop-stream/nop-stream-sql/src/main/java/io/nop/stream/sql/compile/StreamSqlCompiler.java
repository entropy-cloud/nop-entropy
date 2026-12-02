/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.sql.compile;

import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.xml.XNode;
import io.nop.orm.eql.ast.EqlASTNode;
import io.nop.orm.eql.ast.SqlAggregateFunction;
import io.nop.orm.eql.ast.SqlAllProjection;
import io.nop.orm.eql.ast.SqlAndExpr;
import io.nop.orm.eql.ast.SqlBinaryExpr;
import io.nop.orm.eql.ast.SqlColumnName;
import io.nop.orm.eql.ast.SqlExpr;
import io.nop.orm.eql.ast.SqlExprProjection;
import io.nop.orm.eql.ast.SqlFrom;
import io.nop.orm.eql.ast.SqlGroupBy;
import io.nop.orm.eql.ast.SqlGroupByItem;
import io.nop.orm.eql.ast.SqlJoinTableSource;
import io.nop.orm.eql.ast.SqlNotExpr;
import io.nop.orm.eql.ast.SqlIsNullExpr;
import io.nop.orm.eql.ast.SqlBetweenExpr;
import io.nop.orm.eql.ast.SqlInValuesExpr;
import io.nop.orm.eql.ast.SqlProgram;
import io.nop.orm.eql.ast.SqlProjection;
import io.nop.orm.eql.ast.SqlQuerySelect;
import io.nop.orm.eql.ast.SqlSelect;
import io.nop.orm.eql.ast.SqlSelectWithCte;
import io.nop.orm.eql.ast.SqlSingleTableSource;
import io.nop.orm.eql.ast.SqlSubqueryTableSource;
import io.nop.orm.eql.ast.SqlTableSource;
import io.nop.orm.eql.ast.SqlHopTableSource;
import io.nop.orm.eql.ast.SqlSessionTableSource;
import io.nop.orm.eql.ast.SqlTumbleTableSource;
import io.nop.orm.eql.ast.SqlUnaryExpr;
import io.nop.orm.eql.ast.SqlOrExpr;
import io.nop.orm.eql.ast.SqlUnionSelect;
import io.nop.orm.eql.ast.SqlWhere;
import io.nop.orm.eql.enums.SqlJoinType;
import io.nop.orm.eql.enums.SqlOperator;
import io.nop.orm.eql.enums.SqlUnionType;
import io.nop.orm.eql.parse.EqlASTParser;
import io.nop.orm.eql.parse.EqlParseHelper;
import io.nop.stream.sql.eval.SqlRowAggregateOps;
import io.nop.stream.sql.eval.SqlRowAggregateSpec;

import io.nop.stream.core.windowing.StreamEmitMode;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * WI17: compiles the stream SQL v1 subset (sql-subset-and-semantics.md §4b) from an
 * EQL AST into a complete stream-model XML consumable by the existing xdef validation
 * and {@code StreamModelDslBuilder}. Entry point is the shared {@link EqlASTParser}
 * (D7); FROM table name = source bean name (r2 B2 — the application registers a
 * {@code SourceFunction} bean per table name); the compiled row carrier is a
 * {@code Map} keyed by the SELECT output names (r2 M3 v1 contract).
 *
 * <h3>Aggregation dispatch (r2 B3)</h3>
 * <ul>
 *   <li>TUMBLE present → keyBy(groupKeys) + window(duration) + aggregate over the
 *       synthesized composite aggregator entry ({@code fnId=sql-row-agg}, r2 B1).</li>
 *   <li>No TUMBLE, GROUP BY → continuous pipeline map(record→accumulator-row) + keyBy
 *       + reduce(merge) + map(row) — last-value-wins final-value semantics (D1); the
 *       emitted xpl bodies dispatch to {@link SqlRowAggregateOps}, never
 *       re-implementing accumulation.</li>
 *   <li>Global aggregation (no GROUP BY) → fail-fast.</li>
 * </ul>
 *
 * <h3>Fail-fast matrix (r2 M4; HAVING + DISTINCT aggregates superseded by WI17,
 * plan 2342)</h3>
 * Every unsupported construct fails fast — default-reject with
 * {@code nop.err.stream.invalid-arg} (CTE/WITH, SELECT DISTINCT, INTERSECT/EXCEPT,
 * parenthesized/LATERAL selects, SELECT * , global aggregation, non-equi join,
 * GROUP BY without aggregate, TUMBLE+join, aggregate+join, multi-statement,
 * non-managed schema types, HAVING without GROUP BY or on a join), ORDER BY / LIMIT
 * with the pinned {@code nop.err.eql.dialect-not-support-feature}. HAVING and
 * DISTINCT aggregates are supported since WI17 (aggregate-then-filter paths and the
 * DistinctAggregateWrapper). UNION is bag union (no dedup); UNION DISTINCT fails
 * fast. No AST walk branch silently drops a construct.
 */
public final class StreamSqlCompiler {

    /**
     * Managed type name closed set (D7 §1.3) — anything else fails fast.
     */
    private static final Set<String> MANAGED_TYPES = Set.of(
            "string", "int", "bigint", "smallint", "tinyint", "float", "double", "boolean", "bytes");

    private static final String SCHEMA_ID = "sqlschema0";
    private static final String STRATEGY_ID = "ws";
    private static final String AGGREGATOR_ID = "aggr";
    private static final String JOIN_SPEC_ID = "jspec";

    private StreamSqlCompiler() {
    }

    /**
     * Compiles one SQL query into a complete stream-model XML string (transforms,
     * edges, registries, and the sink derived from {@code sinkBean} — the product is
     * self-consistent and executable, r2 B4).
     *
     * @param sql      the SQL text (one statement)
     * @param schema   the SQL-side self-carried schema: column name → managed type name
     *                 (D7 §1.3); may be null/empty (no schema declared)
     * @param sinkBean the bean name of the sink the product appends (never blank)
     * @return the model XML text
     */
    public static String compile(SourceLocation loc, String sql, Map<String, String> schema,
                                 String sinkBean) {
        return compile(loc, sql, schema, sinkBean, StreamEmitMode.CLOSE);
    }

    /**
     * WI37 (D11 release): compiles with the declared two-tier emit mode.
     * {@code UPDATE} is only legal on the windowed-aggregate (TUMBLE) path — the
     * plain-pipeline (including plain-TUMBLE), continuous-aggregate and join paths
     * fail fast instead of silently dropping the declaration.
     */
    public static String compile(SourceLocation loc, String sql, Map<String, String> schema,
                                 String sinkBean, StreamEmitMode emit) {
        return compile(loc, sql, schema, sinkBean, emit, java.util.Collections.emptyMap());
    }

    /**
     * WI25/Q1: compiles with the declared per-field lateness. Only the TUMBLE time
     * column's lateness is honored (it maps to the product strategy's allowedLateness
     * — the D9 pipeline consumes it with zero runtime change); a lateness on any other
     * column, a negative value, or a lateness declared on a path that produces no
     * window strategy fails fast.
     */
    public static String compile(SourceLocation loc, String sql, Map<String, String> schema,
                                 String sinkBean, StreamEmitMode emit,
                                 Map<String, Long> fieldLateness) {
        return compileNode(loc, sql, schema, sinkBean, emit, fieldLateness).xml();
    }

    /**
     * WI9 (graph-ir roadmap): node-form compilation — the compiler product is the
     * XNode declaration tree itself; no XML-text round trip. The legacy String form
     * delegates to this method (test-facing convenience only).
     */
    public static XNode compileNode(SourceLocation loc, String sql, Map<String, String> schema,
                                    String sinkBean, StreamEmitMode emit,
                                    Map<String, Long> fieldLateness) {
        if (sql == null || sql.trim().isEmpty()) {
            throw CompileErrors.invalidArg("SQL text is blank");
        }
        if (sinkBean == null || sinkBean.trim().isEmpty()) {
            throw CompileErrors.invalidArg("sinkBean is required: the compiled model appends "
                    + "a <sink> declaration and edge so the product is self-consistent");
        }
        SqlProgram program = new EqlASTParser().parseFromText(loc, sql);
        if (program == null || program.getStatements() == null
                || program.getStatements().isEmpty()) {
            throw CompileErrors.invalidArg("SQL text parses to no statement: '" + sql + "'");
        }
        if (program.getStatements().size() > 1) {
            throw CompileErrors.invalidArg("multi-statement SQL is outside the stream SQL v1 subset");
        }
        validateSchema(schema);

        XNode stream = XNode.make(loc, "stream");
        stream.setAttr("x:schema", "/nop/schema/stream/stream.xdef");
        stream.setAttr("xmlns:x", "/nop/schema/xdsl.xdef");
        stream.setAttr("name", "sql-compiled");
        stream.setAttr("version", 1);

        CompileContext ctx = new CompileContext(schema);
        ctx.emit = emit == null ? StreamEmitMode.CLOSE : emit;
        ctx.fieldLateness = fieldLateness == null ? java.util.Collections.emptyMap() : fieldLateness;
        for (Map.Entry<String, Long> e : ctx.fieldLateness.entrySet()) {
            if (e.getValue() == null || e.getValue() < 0) {
                throw CompileErrors.invalidArg("lateness must be a non-negative millisecond "
                        + "value, but field '" + e.getKey() + "' declared: " + e.getValue());
            }
        }
        List<XNode> transforms = new ArrayList<>();
        List<XNode> edges = new ArrayList<>();
        String lastId = compileStatement(program.getStatements().get(0),
                ctx, transforms, edges, "s");

        appendSink(lastId, sinkBean, transforms, edges);

        if (!ctx.schemaFields.isEmpty()) {
            stream.appendChild(buildSchemasNode(loc, ctx));
        }
        if (!ctx.aggregatorEntries.isEmpty()) {
            XNode aggs = XNode.make(loc, "aggregators");
            ctx.aggregatorEntries.forEach(aggs::appendChild);
            stream.appendChild(aggs);
        }
        if (!ctx.joinSpecs.isEmpty()) {
            XNode joins = XNode.make(loc, "joins");
            ctx.joinSpecs.forEach(joins::appendChild);
            stream.appendChild(joins);
        }
        if (!ctx.strategies.isEmpty()) {
            XNode strategies = XNode.make(loc, "windowingStrategies");
            ctx.strategies.forEach(strategies::appendChild);
            stream.appendChild(strategies);
        }
        XNode transformsNode = XNode.make(loc, "transforms");
        transforms.forEach(transformsNode::appendChild);
        stream.appendChild(transformsNode);
        XNode edgesNode = XNode.make(loc, "edges");
        edges.forEach(edgesNode::appendChild);
        stream.appendChild(edgesNode);

        return stream;
    }

    /**
     * U2 (deferred-unlock): TRANSFORM FRAGMENT variant of {@link #compile} for the
     * {@code <sqlTransform>} vertex. Same parse/validate/dispatch pipeline, but:
     * no sink is appended, the FROM-table source vertex keeps the reserved id
     * {@link ISqlStreamCompiler#TRANSFORM_ENTRY_ID} (stripped and rewired by the
     * builder), and multi-source shapes (JOIN, UNION) fail fast — the fragment has
     * exactly one entry. The product is a complete xdef-valid {@code <stream>} model
     * XML so the builder reuses the standard DSL parse/validation path.
     */
    public static String compileTransform(SourceLocation loc, String sql,
                                          Map<String, String> schema, StreamEmitMode emit,
                                          Map<String, Long> fieldLateness) {
        return compileTransformNode(loc, sql, schema, emit, fieldLateness).xml();
    }

    /**
     * WI9: node-form fragment compilation (see {@link #compileNode}) — the product
     * XNode feeds the expand/splice paths directly (no XML-text round trip).
     */
    public static XNode compileTransformNode(SourceLocation loc, String sql,
                                             Map<String, String> schema, StreamEmitMode emit,
                                             Map<String, Long> fieldLateness) {
        if (sql == null || sql.trim().isEmpty()) {
            throw CompileErrors.invalidArg("SQL text is blank");
        }
        SqlProgram program = new EqlASTParser().parseFromText(loc, sql);
        if (program == null || program.getStatements() == null
                || program.getStatements().isEmpty()) {
            throw CompileErrors.invalidArg("SQL text parses to no statement: '" + sql + "'");
        }
        if (program.getStatements().size() > 1) {
            throw CompileErrors.invalidArg("multi-statement SQL is outside the stream SQL v1 subset");
        }
        if (program.getStatements().get(0) instanceof SqlUnionSelect) {
            throw CompileErrors.invalidArg("UNION produces a two-source fragment: a "
                    + "<sqlTransform> fragment has exactly one entry, so UNION is "
                    + "outside the transform-level SQL surface (fail-fast, no silent "
                    + "merge; use <union> on the graph level instead)");
        }
        validateSchema(schema);

        XNode stream = XNode.make(loc, "stream");
        stream.setAttr("x:schema", "/nop/schema/stream/stream.xdef");
        stream.setAttr("xmlns:x", "/nop/schema/xdsl.xdef");
        stream.setAttr("name", "sql-transform-fragment");
        stream.setAttr("version", 1);

        CompileContext ctx = new CompileContext(schema);
        ctx.emit = emit == null ? StreamEmitMode.CLOSE : emit;
        ctx.fieldLateness = fieldLateness == null ? java.util.Collections.emptyMap() : fieldLateness;
        ctx.transformFragment = true;
        for (Map.Entry<String, Long> e : ctx.fieldLateness.entrySet()) {
            if (e.getValue() == null || e.getValue() < 0) {
                throw CompileErrors.invalidArg("lateness must be a non-negative millisecond "
                        + "value, but field '" + e.getKey() + "' declared: " + e.getValue());
            }
        }
        List<XNode> transforms = new ArrayList<>();
        List<XNode> edges = new ArrayList<>();
        compileStatement(program.getStatements().get(0), ctx, transforms, edges, "s");

        // registry + transform/edge assembly identical to compile() minus appendSink
        if (!ctx.schemaFields.isEmpty()) {
            stream.appendChild(buildSchemasNode(loc, ctx));
        }
        if (!ctx.aggregatorEntries.isEmpty()) {
            XNode aggs = XNode.make(loc, "aggregators");
            ctx.aggregatorEntries.forEach(aggs::appendChild);
            stream.appendChild(aggs);
        }
        if (!ctx.joinSpecs.isEmpty()) {
            XNode joins = XNode.make(loc, "joins");
            ctx.joinSpecs.forEach(joins::appendChild);
            stream.appendChild(joins);
        }
        if (!ctx.strategies.isEmpty()) {
            XNode strategies = XNode.make(loc, "windowingStrategies");
            ctx.strategies.forEach(strategies::appendChild);
            stream.appendChild(strategies);
        }
        XNode transformsNode = XNode.make(loc, "transforms");
        transforms.forEach(transformsNode::appendChild);
        stream.appendChild(transformsNode);
        XNode edgesNode = XNode.make(loc, "edges");
        edges.forEach(edgesNode::appendChild);
        stream.appendChild(edgesNode);

        return stream;
    }

    // ----------------------------------------------------------------
    // statement dispatch
    // ----------------------------------------------------------------

    private static String compileStatement(io.nop.orm.eql.ast.SqlStatement stmt,
                                           CompileContext ctx,
                                           List<XNode> transforms, List<XNode> edges,
                                           String idPrefix) {
        if (stmt instanceof SqlSelectWithCte) {
            // WI32: CTE requires proper inline expansion (substituting the CTE body's
            // table source for the CTE reference) — removing the fail-fast alone
            // produces a product that references the CTE alias instead of the
            // underlying table, failing at runtime. Reverting to fail-fast with
            // doc anchor; proper expansion design needed before re-release.
            throw CompileErrors.invalidArg("WITH/CTE requires inline expansion design "
                    + "(see sql-subset-and-semantics.md §4a#7) — outside the stream SQL v1 subset");
        }
        if (stmt instanceof SqlUnionSelect) {
            return compileUnion((SqlUnionSelect) stmt, ctx, transforms, edges, idPrefix);
        }
        if (stmt instanceof SqlQuerySelect) {
            return compileQuery((SqlQuerySelect) stmt, ctx, transforms, edges, idPrefix);
        }
        throw CompileErrors.invalidArg("statement type " + stmt.getClass().getSimpleName()
                + " is outside the stream SQL v1 subset");
    }

    private static String compileUnion(SqlUnionSelect union, CompileContext ctx,
                                       List<XNode> transforms, List<XNode> edges,
                                       String idPrefix) {
        // UNION semantics (r2 B3/Goals): UNION = bag union, no dedup. UNION DISTINCT
        // fails fast; INTERSECT/EXCEPT are outside the v1 subset entirely.
        if (union.getUnionType() != SqlUnionType.UNION_ALL) {
            throw CompileErrors.invalidArg("union type " + union.getUnionType()
                    + " is outside the stream SQL v1 subset (only UNION ALL — bag union, no dedup)");
        }
        String leftLast = compileStatement(union.getLeft(), ctx, transforms, edges, idPrefix + "0");
        String rightLast = compileStatement(union.getRight(), ctx, transforms, edges, idPrefix + "1");
        String unionId = idPrefix + "u";
        transforms.add(mk(loc(union), "union", "id", unionId));
        edges.add(edge(loc(union), idPrefix + "e0", leftLast, unionId));
        edges.add(edge(loc(union), idPrefix + "e1", rightLast, unionId));
        return unionId;
    }

    // ----------------------------------------------------------------
    // single query
    // ----------------------------------------------------------------

    private static String compileQuery(SqlQuerySelect select, CompileContext ctx,
                                       List<XNode> transforms, List<XNode> edges,
                                       String idPrefix) {
        if (select.getDistinct()) {
            throw CompileErrors.invalidArg("SELECT DISTINCT is outside the stream SQL v1 subset");
        }
        // WI17 (plan 2342): HAVING is supported on the GROUP BY + aggregate path only.
        // Join and plain (no GROUP BY) paths would silently drop HAVING (violating the
        // "no AST walk branch silently drops a construct" contract), so they fail fast
        // here before dispatch.
        if (select.getHaving() != null) {
            SqlTableSource src = select.getFrom() != null
                    && !select.getFrom().getTableSources().isEmpty()
                    ? select.getFrom().getTableSources().get(0) : null;
            if (src instanceof SqlJoinTableSource) {
                throw CompileErrors.invalidArg("HAVING on a join query is outside the "
                        + "stream SQL v1 subset (join + aggregate + HAVING)");
            }
            if (select.getGroupBy() == null || select.getGroupBy().getItems().isEmpty()) {
                throw CompileErrors.invalidArg("HAVING requires GROUP BY in the stream "
                        + "SQL v1 subset (global aggregation + HAVING is excluded)");
            }
        }
        if (select.getWindowClause() != null) {
            throw CompileErrors.invalidArg("WINDOW clause (analysis window) is outside the "
                    + "stream SQL v1 subset; OVER expressions fail fast the same way");
        }
        if (select.getForUpdate()) {
            throw CompileErrors.invalidArg("FOR UPDATE is outside the stream SQL v1 subset");
        }
        if (select.getOrderBy() != null) {
            throw CompileErrors.dialectNotSupport("ORDER BY (see sql-subset-and-semantics.md §4a#1)");
        }
        if (select.getLimit() != null) {
            throw CompileErrors.dialectNotSupport("LIMIT (see sql-subset-and-semantics.md §4a#1)");
        }
        SqlFrom from = select.getFrom();
        if (from == null || from.getTableSources() == null
                || from.getTableSources().size() != 1) {
            throw CompileErrors.invalidArg("exactly one FROM table source is required");
        }
        SqlTableSource table = from.getTableSources().get(0);
        if (table instanceof SqlJoinTableSource) {
            if (ctx.transformFragment) {
                throw CompileErrors.invalidArg("JOIN produces a two-source fragment: a "
                        + "<sqlTransform> fragment has exactly one entry, so join "
                        + "queries are outside the transform-level SQL surface "
                        + "(fail-fast; use <joins> on the graph level instead)");
            }
            return compileJoinQuery(select, (SqlJoinTableSource) table, ctx, transforms, edges,
                    idPrefix);
        }
        if (table instanceof SqlSubqueryTableSource) {
            throw CompileErrors.invalidArg("parenthesized/LATERAL subquery table source is "
                    + "outside the stream SQL v1 subset");
        }
        if (!(table instanceof SqlSingleTableSource)
                && !(table instanceof SqlTumbleTableSource)
                && !(table instanceof SqlHopTableSource)
                && !(table instanceof SqlSessionTableSource)) {
            throw CompileErrors.invalidArg("table source type " + table.getClass().getSimpleName()
                    + " is outside the stream SQL v1 subset");
        }

        // WHERE is scanned first: aggregates are never allowed in WHERE (strict SQL) —
        // the filter printer has no aggregate resolver, so aggregates fail fast there.
        String filterId = null;
        if (select.getWhere() != null) {
            String filter = printWhere(select.getWhere().getExpr());
            filterId = idPrefix + "flt";
            XNode filterNode = mk(loc(select.getWhere()), "filter", "id", filterId);
            filterNode.appendChild(textNode(loc(select.getWhere()), "source",
                    filter));
            transforms.add(filterNode);
        }

        AggregateScan scan = scanProjections(select);
        WindowSpec window = windowSpecOf(table);

        if (scan.aggregates.isEmpty()) {
            if (select.getGroupBy() != null) {
                // GROUP BY without any aggregate would need dedup — not expressible in v1
                throw CompileErrors.invalidArg("GROUP BY requires at least one aggregate "
                        + "in the stream SQL v1 subset");
            }
            // WI26: HOP/SESSION have no plain-pipeline carrier (no window strategy, no
            // aggregate) — reject instead of silently ignoring the window declaration.
            if (window != null && !"tumbling".equals(window.kind)) {
                throw CompileErrors.invalidArg(window.kind + " window table source is only "
                        + "supported for windowed aggregate (GROUP BY) queries");
            }
            return compilePlainPipeline(select, table, filterId, scan, ctx, transforms, edges,
                    idPrefix);
        }

        // aggregation path (single table source only). WI28: global aggregation
        // (no GROUP BY) compiles through the continuous-aggregate path with a single
        // synthetic key — keyBy(constant) routes every record to one reduce instance,
        // which IS the single-parallelism reduction (D1 last-value-wins terminal
        // semantics, emitted per record).
        if (select.getGroupBy() == null) {
            if (window != null) {
                // WI28 audit B1: window TVF + global aggregation stays a typed
                // rejection (the HEAD behavior); falling through would NPE on the
                // null GROUP BY inside buildGroupedAggregate.
                throw CompileErrors.invalidArg("global aggregation over a window table "
                        + "source requires GROUP BY (windowed global aggregation is "
                        + "outside the stream SQL v1 subset)");
            }
            GroupedAggregate global = buildGroupedAggregate(select, scan, table, null, true);
            return compileContinuousAggregate(select, (SqlSingleTableSource) table, filterId,
                    global, ctx, transforms, edges, idPrefix);
        }
        GroupedAggregate grouped = buildGroupedAggregate(select, scan, table, window, false);
        return window != null
                ? compileWindowedAggregate(select, window, filterId, grouped, ctx, transforms,
                        edges, idPrefix)
                : compileContinuousAggregate(select, (SqlSingleTableSource) table, filterId,
                        grouped, ctx, transforms, edges, idPrefix);
    }

    /**
     * WI26: unified pseudo-table window spec (tumbling/sliding/session). Null for a
     * plain single-table source. Applies the WI25 lateness carrier rule and the
     * repository ruling slide &lt;= size (aligned with the Flink SQL HOP convention —
     * the engine's validateSliding does not enforce it).
     */
    static WindowSpec windowSpecOf(SqlTableSource table) {
        if (table instanceof SqlTumbleTableSource) {
            SqlTumbleTableSource t = (SqlTumbleTableSource) table;
            return new WindowSpec("tumbling", t.getTableName(), t.getTimeColumn(),
                    EqlParseHelper.intervalDurationMillis(t.getInterval()), 0L, 0L, t);
        }
        if (table instanceof SqlHopTableSource) {
            SqlHopTableSource h = (SqlHopTableSource) table;
            long size = EqlParseHelper.intervalDurationMillis(h.getSizeInterval());
            long slide = EqlParseHelper.intervalDurationMillis(h.getSlideInterval());
            if (slide > size) {
                throw CompileErrors.invalidArg("HOP slide (" + slide + "ms) must not exceed "
                        + "the window size (" + size + "ms)");
            }
            return new WindowSpec("sliding", h.getTableName(), h.getTimeColumn(), size, slide,
                    0L, h);
        }
        if (table instanceof SqlSessionTableSource) {
            SqlSessionTableSource sess = (SqlSessionTableSource) table;
            long gap = EqlParseHelper.intervalDurationMillis(sess.getGapInterval());
            return new WindowSpec("session", sess.getTableName(), sess.getTimeColumn(),
                    0L, 0L, gap, sess);
        }
        return null;
    }

    /**
     * WI26: unified window declaration carried from the pseudo-table source.
     * 同名类消歧（RF-4）：本类是 SQL 编译期局部 DTO；声明形态见
     * {@code io.nop.stream.core.model.graph.WindowSpec}，运行时构建形态见
     * {@code io.nop.stream.core.operators.WindowSpec}。
     */
    static class WindowSpec {
        final String kind;
        final String tableName;
        final String timeColumn;
        final long sizeMillis;
        final long slideMillis;
        final long gapMillis;
        final SqlTableSource source;

        WindowSpec(String kind, String tableName, String timeColumn, long sizeMillis,
                   long slideMillis, long gapMillis, SqlTableSource source) {
            this.kind = kind;
            this.tableName = tableName;
            this.timeColumn = timeColumn;
            this.sizeMillis = sizeMillis;
            this.slideMillis = slideMillis;
            this.gapMillis = gapMillis;
            this.source = source;
        }

        String windowFnId() {
            switch (kind) {
                case "tumbling":
                    return "tumbling-event-time";
                case "sliding":
                    return "sliding-event-time";
                case "session":
                    return "session-event-time";
                default:
                    throw CompileErrors.invalidArg("unknown window kind " + kind);
            }
        }
    }

    // ----------------------------------------------------------------
    // plain (non-aggregate) pipeline
    // ----------------------------------------------------------------

    private static String compilePlainPipeline(SqlQuerySelect select, SqlTableSource table,
                                               String filterId, AggregateScan scan,
                                               CompileContext ctx, List<XNode> transforms,
                                               List<XNode> edges, String idPrefix) {
        // WI37: plain pipelines (with or without a TUMBLE source) produce no window
        // strategy, so an emit declaration would be silently dropped — reject it.
        ctx.failFastOnEmitUpdate(loc(select), "plain pipeline");
        // WI25: same no-silent rule for lateness declarations.
        ctx.failFastOnFieldLateness(loc(select), "plain pipeline");
        SqlTumbleTableSource tumble = table instanceof SqlTumbleTableSource
                ? (SqlTumbleTableSource) table : null;
        String tableName = tumble != null ? tumble.getTableName()
                : ((SqlSingleTableSource) table).getTableName().getName();
        String srcId = ctx.transformFragment
                ? io.nop.stream.flow.spi.ISqlStreamCompiler.TRANSFORM_ENTRY_ID
                : idPrefix + "src";
        transforms.add(sourceNode(loc(table), srcId, tableName));

        String prev = srcId;
        if (tumble != null) {
            // MIN-5 (wi17 audit): plain-TUMBLE pipelines validate the interval too —
            // non-positive / calendar-unit INTERVALs must fail fast even without a
            // window node (same contract as the aggregate path)
            io.nop.orm.eql.parse.EqlParseHelper.intervalDurationMillis(tumble.getInterval());
            String tswId = idPrefix + "tsw";
            transforms.add(timestampsNode(tumble, tswId));
            edges.add(edge(loc(tumble), idPrefix + "e0", prev, tswId));
            prev = tswId;
        }
        if (filterId != null) {
            edges.add(edge(loc(select), idPrefix + "e1", prev, filterId));
            prev = filterId;
        }
        String projId = idPrefix + "proj";
        transforms.add(projectionNode(select, scan, null, idPrefix + "e2", projId,
                singleInputResolver()));
        edges.add(edge(loc(select), idPrefix + "e3", prev, projId));
        return projId;
    }

    // ----------------------------------------------------------------
    // windowed aggregate (TUMBLE)
    // ----------------------------------------------------------------

    private static String compileWindowedAggregate(SqlQuerySelect select, WindowSpec window,
                                                   String filterId, GroupedAggregate grouped,
                                                   CompileContext ctx, List<XNode> transforms,
                                                   List<XNode> edges, String idPrefix) {
        String srcId = ctx.transformFragment
                ? io.nop.stream.flow.spi.ISqlStreamCompiler.TRANSFORM_ENTRY_ID
                : idPrefix + "src";
        transforms.add(sourceNode(loc(window.source), srcId, window.tableName));
        String tswId = idPrefix + "tsw";
        transforms.add(timestampsNode(loc(window.source), tswId, window.timeColumn));
        edges.add(edge(loc(window.source), idPrefix + "e0", srcId, tswId));

        String prev = tswId;
        if (filterId != null) {
            edges.add(edge(loc(select), idPrefix + "e1", prev, filterId));
            prev = filterId;
        }
        String keyId = idPrefix + "key";
        transforms.add(mk(loc(select), "keyBy", "id", keyId, "keyExpr",
                keyExprText(grouped.keyXplExprs)));
        edges.add(edge(loc(select), idPrefix + "e2", prev, keyId));

        // WI25/Q1: honor the time column's lateness (mapped to the product strategy's
        // allowedLateness — the D9 pipeline consumes it); non-time-column declarations
        // fail fast instead of silently changing nothing.
        Long timeColumnLateness = ctx.fieldLateness.get(window.timeColumn);
        if (timeColumnLateness == null && !ctx.fieldLateness.isEmpty()) {
            throw CompileErrors.invalidArg("lateness is only supported on the pseudo-table "
                    + "time column '" + window.timeColumn + "', declared on: "
                    + ctx.fieldLateness.keySet());
        }
        String strategyId = ctx.nextStrategy(STRATEGY_ID, window, timeColumnLateness == null
                ? 0L : timeColumnLateness);
        String winId = idPrefix + "win";
        transforms.add(mk(loc(select), "window", "id", winId, "strategyRef", strategyId));
        edges.add(edge(loc(select), idPrefix + "e3", keyId, winId));

        String aggregatorId = ctx.nextAggregator(AGGREGATOR_ID, grouped.spec,
                !ctx.schemaFields.isEmpty());
        String aggId = idPrefix + "agg";
        transforms.add(mk(loc(select), "aggregate", "id", aggId, "aggregatorRef", aggregatorId));
        edges.add(edge(loc(select), idPrefix + "e4", winId, aggId));

        String havingId = insertHavingFilter(select, grouped, aggId, transforms, edges, idPrefix);
        String projId = idPrefix + "proj";
        transforms.add(projectionNode(select, grouped.scan, grouped, idPrefix + "e5", projId,
                aggregatedRowResolver(grouped)));
        edges.add(edge(loc(select), idPrefix + "e6", havingId, projId));
        return projId;
    }

    // ----------------------------------------------------------------
    // continuous aggregate (no TUMBLE, GROUP BY) — r2 B3
    // ----------------------------------------------------------------

    private static String compileContinuousAggregate(SqlQuerySelect select,
                                                     SqlSingleTableSource base,
                                                     String filterId, GroupedAggregate grouped,
                                                     CompileContext ctx, List<XNode> transforms,
                                                     List<XNode> edges, String idPrefix) {
        // WI37: continuous aggregates emit on every record already; the emit tier has
        // no close semantic here — reject UPDATE instead of silently ignoring it.
        ctx.failFastOnEmitUpdate(loc(select), "continuous aggregate");
        ctx.failFastOnFieldLateness(loc(select), "continuous aggregate");
        String srcId = ctx.transformFragment
                ? io.nop.stream.flow.spi.ISqlStreamCompiler.TRANSFORM_ENTRY_ID
                : idPrefix + "src";
        transforms.add(sourceNode(loc(base), srcId, base.getTableName().getName()));
        String prev = srcId;
        if (filterId != null) {
            edges.add(edge(loc(select), idPrefix + "e1", prev, filterId));
            prev = filterId;
        }
        // map(record → accumulator row): the emitted body dispatches to the composite
        // function — the xpl never re-implements accumulation semantics.
        String beginId = idPrefix + "beg";
        XNode begin = mk(loc(select), "map", "id", beginId);
        begin.appendChild(textNode(loc(select), "source",
                "import " + SqlRowAggregateOps.class.getName() + "; return "
                        + SqlRowAggregateOps.class.getSimpleName() + ".begin("
                        + xlangString(grouped.spec.toJson()) + ", event);"));
        transforms.add(begin);
        edges.add(edge(loc(select), idPrefix + "e2", prev, beginId));

        // keyBy on the accumulator row head (group keys are stored first)
        String keyId = idPrefix + "key";
        transforms.add(mk(loc(select), "keyBy", "id", keyId, "keyExpr",
                rowHeadKeyExpr(grouped.keyCount())));
        edges.add(edge(loc(select), idPrefix + "e3", beginId, keyId));

        String redId = idPrefix + "red";
        XNode reduce = mk(loc(select), "reduce", "id", redId);
        reduce.appendChild(textNode(loc(select), "source",
                "import " + SqlRowAggregateOps.class.getName() + "; return "
                        + SqlRowAggregateOps.class.getSimpleName() + ".merge("
                        + xlangString(grouped.spec.toJson()) + ", a, b);"));
        transforms.add(reduce);
        edges.add(edge(loc(select), idPrefix + "e4", keyId, redId));

        String rowId = idPrefix + "row";
        XNode row = mk(loc(select), "map", "id", rowId);
        row.appendChild(textNode(loc(select), "source",
                "import " + SqlRowAggregateOps.class.getName() + "; return "
                        + SqlRowAggregateOps.class.getSimpleName() + ".toRow("
                        + xlangString(grouped.spec.toJson()) + ", event);"));
        transforms.add(row);
        edges.add(edge(loc(select), idPrefix + "e5", redId, rowId));

        String havingId = insertHavingFilter(select, grouped, rowId, transforms, edges, idPrefix);
        String projId = idPrefix + "proj";
        transforms.add(projectionNode(select, grouped.scan, grouped, idPrefix + "e6", projId,
                aggregatedRowResolver(grouped)));
        edges.add(edge(loc(select), idPrefix + "e7", havingId, projId));
        return projId;
    }

    // ----------------------------------------------------------------
    // join (r2 M3)
    // ----------------------------------------------------------------

    private static String compileJoinQuery(SqlQuerySelect select, SqlJoinTableSource join,
                                           CompileContext ctx, List<XNode> transforms,
                                           List<XNode> edges, String idPrefix) {
        // WI37: join products carry a joinSpec, not a windowing strategy — an emit
        // declaration has no carrier and would be silently dropped — reject it.
        ctx.failFastOnEmitUpdate(loc(select), "join");
        ctx.failFastOnFieldLateness(loc(select), "join");
        if (hasAggregate(select.getProjections())) {
            throw CompileErrors.invalidArg("aggregate over a join is outside the stream SQL v1 subset");
        }
        if (select.getGroupBy() != null) {
            throw CompileErrors.invalidArg("GROUP BY over a join is outside the stream SQL v1 subset");
        }
        SideRef left = requireJoinSide(join.getLeft(), "left");
        SideRef right = requireJoinSide(join.getRight(), "right");
        if (left.tumble || right.tumble) {
            throw CompileErrors.invalidArg("TUMBLE over a join is outside the stream SQL v1 subset");
        }

        JoinKeys keys = decomposeOnCondition(join, left, right);
        String joinType = joinTypeName(join.getJoinType());

        String leftId = idPrefix + "lsrc";
        String rightId = idPrefix + "rsrc";
        String joinId = idPrefix + "join";
        transforms.add(sourceNode(loc(left.source), leftId, left.tableName));
        transforms.add(sourceNode(loc(right.source), rightId, right.tableName));

        String specId = ctx.nextJoinSpec(JOIN_SPEC_ID, joinType, keys.leftKeyExprs,
                keys.rightKeyExprs);
        transforms.add(mk(join.getLocation(), "join", "id", joinId, "joinRef", specId));
        edges.add(edge(loc(join), idPrefix + "e0", leftId, joinId));
        edges.add(edge(loc(join), idPrefix + "e1", rightId, joinId));

        String prev = joinId;
        if (select.getWhere() != null) {
            // AR-4(b) fix (2026-12-01 audit): pass the RESOLVED join sides —
            // the previous dummy scopes (__none_l__/__none_r__) rejected every
            // column reference in a JOIN WHERE.
            String filter = joinWhere(select, left, right);
            String filterId = idPrefix + "flt";
            XNode filterNode = mk(loc(select.getWhere()), "filter", "id", filterId);
            filterNode.appendChild(textNode(loc(select.getWhere()), "source",
                    filter));
            transforms.add(filterNode);
            edges.add(edge(loc(select), idPrefix + "e2", prev, filterId));
            prev = filterId;
        }
        String projId = idPrefix + "proj";
        transforms.add(projectionNode(select, scanNoAggregate(select), null, idPrefix + "e3",
                projId, joinProjectionResolver(left, right)));
        edges.add(edge(loc(select), idPrefix + "e4", prev, projId));
        return projId;
    }

    private static String joinWhere(SqlQuerySelect select, SideRef left, SideRef right) {
        SqlScalarXplPrinter printer = new SqlScalarXplPrinter(
                joinProjectionResolver(left, right), null);
        String body = printer.print(select.getWhere().getExpr());
        return assembleScalarBody(printer, body);
    }

    private static SideRef requireJoinSide(SqlTableSource source, String side) {
        if (source instanceof SqlSingleTableSource) {
            SqlSingleTableSource s = (SqlSingleTableSource) source;
            return new SideRef(scopeName(s.getAlias(), s.getTableName().getName()),
                    s.getTableName().getName(), false, s);
        }
        if (source instanceof SqlTumbleTableSource) {
            SqlTumbleTableSource t = (SqlTumbleTableSource) source;
            return new SideRef(scopeName(t.getAlias(), t.getTableName()), t.getTableName(), true, t);
        }
        throw CompileErrors.invalidArg("join " + side + " side must be a plain table source, got "
                + source.getClass().getSimpleName());
    }

    private static String scopeName(io.nop.orm.eql.ast.SqlAlias alias, String fallback) {
        return alias != null && alias.getAlias() != null ? alias.getAlias() : fallback;
    }

    /**
     * r2 M3: decomposes the ON condition into conjunct equi-pairs. Every conjunct must
     * be an equality of two qualified column references, one per side — non-equi or
     * same-side conjuncts fail fast (4a#2 non-equi join exclusion).
     */
    private static JoinKeys decomposeOnCondition(SqlJoinTableSource join, SideRef left,
                                                 SideRef right) {
        List<String> leftKeys = new ArrayList<>();
        List<String> rightKeys = new ArrayList<>();
        for (SqlExpr conjunct : conjuncts(join.getCondition())) {
            if (!(conjunct instanceof SqlBinaryExpr)) {
                throw CompileErrors.invalidArg("join ON conjunct must be an equality of two "
                        + "qualified columns (non-equi join is outside the v1 subset)");
            }
            SqlBinaryExpr bin = (SqlBinaryExpr) conjunct;
            if (bin.getOperator() != SqlOperator.EQ) {
                throw CompileErrors.invalidArg("join ON supports equi-join only, got operator "
                        + bin.getOperator());
            }
            // each operand resolves to (side, keyExpr); assignment follows the scopes,
            // so ON l.k = r.k and ON r.k = l.k both produce the correct per-side keys —
            // identical key TEXTS across sides are legal (self-join on the same column)
            SideKey a = sideColumnRef(bin.getLeft(), left, right);
            SideKey b = sideColumnRef(bin.getRight(), left, right);
            if (a == null || b == null || a.isLeft == b.isLeft) {
                throw CompileErrors.invalidArg("join ON supports qualified column equality only: "
                        + "one operand must belong to the left scope '" + left.scope
                        + "' and the other to the right scope '" + right.scope + "'");
            }
            SideKey lk = a.isLeft ? a : b;
            SideKey rk = a.isLeft ? b : a;
            leftKeys.add(lk.expr);
            rightKeys.add(rk.expr);
        }
        if (leftKeys.isEmpty()) {
            throw CompileErrors.invalidArg("join ON condition is missing (equi-join keys required)");
        }
        return new JoinKeys(String.join(",", leftKeys), String.join(",", rightKeys));
    }

    private static class SideKey {
        final boolean isLeft;
        final String expr;

        SideKey(boolean isLeft, String expr) {
            this.isLeft = isLeft;
            this.expr = expr;
        }
    }

    /**
     * Resolves an ON operand to its side and xpl key-expr text, or null when the
     * operand is not a column of either scope.
     */
    private static SideKey sideColumnRef(SqlExpr expr, SideRef left, SideRef right) {
        if (!(expr instanceof SqlColumnName))
            return null;
        SqlColumnName col = (SqlColumnName) expr;
        String owner = qualifier(col);
        if (owner == null)
            return null;
        String exprText = "event['" + lastSegment(col) + "']";
        if (owner.equalsIgnoreCase(left.scope))
            return new SideKey(true, exprText);
        if (owner.equalsIgnoreCase(right.scope))
            return new SideKey(false, exprText);
        return null;
    }

    private static List<SqlExpr> conjuncts(SqlExpr expr) {
        List<SqlExpr> list = new ArrayList<>();
        collectConjuncts(expr, list);
        return list;
    }

    private static void collectConjuncts(SqlExpr expr, List<SqlExpr> list) {
        if (expr instanceof SqlAndExpr) {
            SqlAndExpr and = (SqlAndExpr) expr;
            collectConjuncts(and.getLeft(), list);
            collectConjuncts(and.getRight(), list);
        } else if (expr != null) {
            list.add(expr);
        }
    }

    private static String joinTypeName(SqlJoinType joinType) {
        switch (joinType) {
            case JOIN:
                return "INNER";
            case LEFT_JOIN:
                return "LEFT";
            case RIGHT_JOIN:
                return "RIGHT";
            case FULL_JOIN:
                return "FULL";
            // WI1 BUG-10: 文法放开 cross join 后枚举新增值。stream 侧对 joinType 只做
            // 透传登记（不修跨语法语义），不能让新增枚举值落回 default 抛错路径
            case CROSS_JOIN:
                return "CROSS";
            default:
                throw CompileErrors.invalidArg("unsupported join type " + joinType);
        }
    }

    // ----------------------------------------------------------------
    // aggregate scanning / grouping
    // ----------------------------------------------------------------

    private static class AggregateScan {
        final Map<SqlAggregateFunction, Integer> aggregates = new IdentityHashMap<>();
        final List<String> outputNames = new ArrayList<>();
        final List<SqlExpr> outputExprs = new ArrayList<>();
    }

    private static class GroupedAggregate {
        final AggregateScan scan;
        final List<String> keyXplExprs = new ArrayList<>();
        final List<String> keySqlTexts = new ArrayList<>();
        final Map<SqlAggregateFunction, Integer> aggregateSlots = new IdentityHashMap<>();
        SqlRowAggregateSpec spec;
        long durationMillis = -1;

        GroupedAggregate(AggregateScan scan) {
            this.scan = scan;
        }

        int keyCount() {
            return keyXplExprs.size();
        }
    }

    private static AggregateScan scanNoAggregate(SqlQuerySelect select) {
        AggregateScan scan = new AggregateScan();
        collectProjections(select, scan);
        return scan;
    }

    private static AggregateScan scanProjections(SqlQuerySelect select) {
        AggregateScan scan = new AggregateScan();
        collectProjections(select, scan);
        // WI17 (plan 2342): DISTINCT aggregates are now supported (supersede 4a#6).
        // HAVING-only aggregates must also get slots so the printer's aggregateRef
        // resolves them — canonical HAVING form references aggregates not in SELECT.
        if (select.getHaving() != null && select.getHaving().getExpr() != null) {
            collectAggregates(select.getHaving().getExpr(), scan.aggregates);
        }
        return scan;
    }

    private static void collectProjections(SqlQuerySelect select, AggregateScan scan) {
        if (select.getProjections() == null || select.getProjections().isEmpty()) {
            throw CompileErrors.invalidArg("SELECT requires an explicit projection list "
                    + "(SELECT * is outside the stream SQL v1 subset)");
        }
        for (SqlProjection p : select.getProjections()) {
            if (p instanceof SqlAllProjection) {
                throw CompileErrors.invalidArg("SELECT * is outside the stream SQL v1 subset: "
                        + "declare the projection list explicitly");
            }
            if (!(p instanceof SqlExprProjection)) {
                throw CompileErrors.invalidArg("projection type " + p.getClass().getSimpleName()
                        + " is outside the stream SQL v1 subset");
            }
            SqlExprProjection proj = (SqlExprProjection) p;
            scan.outputExprs.add(proj.getExpr());
            scan.outputNames.add(outputName(proj));
            collectAggregates(proj.getExpr(), scan.aggregates);
        }
    }

    private static String outputName(SqlExprProjection proj) {
        if (proj.getAlias() != null && proj.getAlias().getAlias() != null) {
            return proj.getAlias().getAlias();
        }
        if (proj.getExpr() instanceof SqlColumnName) {
            return lastSegment((SqlColumnName) proj.getExpr());
        }
        return proj.getExpr().toSqlString().trim();
    }

    private static void collectAggregates(SqlExpr expr, Map<SqlAggregateFunction, Integer> out) {
        if (expr == null)
            return;
        if (expr instanceof SqlAggregateFunction) {
            out.putIfAbsent((SqlAggregateFunction) expr, out.size());
            return;
        }
        if (expr instanceof SqlAndExpr) {
            collectAggregates(((SqlAndExpr) expr).getLeft(), out);
            collectAggregates(((SqlAndExpr) expr).getRight(), out);
        } else if (expr instanceof SqlOrExpr) {
            collectAggregates(((SqlOrExpr) expr).getLeft(), out);
            collectAggregates(((SqlOrExpr) expr).getRight(), out);
        } else if (expr instanceof SqlNotExpr) {
            collectAggregates(((SqlNotExpr) expr).getExpr(), out);
        } else if (expr instanceof SqlUnaryExpr) {
            collectAggregates(((SqlUnaryExpr) expr).getExpr(), out);
        } else if (expr instanceof SqlIsNullExpr) {
            collectAggregates(((SqlIsNullExpr) expr).getExpr(), out);
        } else if (expr instanceof SqlBetweenExpr) {
            SqlBetweenExpr bet = (SqlBetweenExpr) expr;
            collectAggregates(bet.getTest(), out);
            collectAggregates(bet.getBegin(), out);
            collectAggregates(bet.getEnd(), out);
        } else if (expr instanceof SqlInValuesExpr) {
            SqlInValuesExpr in = (SqlInValuesExpr) expr;
            collectAggregates(in.getExpr(), out);
            if (in.getValues() != null)
                in.getValues().forEach(v -> collectAggregates(v, out));
        } else if (expr instanceof SqlBinaryExpr) {
            SqlBinaryExpr bin = (SqlBinaryExpr) expr;
            collectAggregates(bin.getLeft(), out);
            collectAggregates(bin.getRight(), out);
        }
        // leaf scalar nodes (columns/literals) carry no aggregates — nothing to do
    }

    private static boolean hasAggregate(List<SqlProjection> projections) {
        if (projections == null)
            return false;
        for (SqlProjection p : projections) {
            if (p instanceof SqlExprProjection
                    && containsAggregate(((SqlExprProjection) p).getExpr())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAggregate(SqlExpr expr) {
        IdentityHashMap<SqlAggregateFunction, Integer> out = new IdentityHashMap<>();
        collectAggregates(expr, out);
        return !out.isEmpty();
    }

    private static GroupedAggregate buildGroupedAggregate(SqlQuerySelect select,
                                                          AggregateScan scan,
                                                          SqlTableSource table,
                                                          WindowSpec window, boolean globalAgg) {
        GroupedAggregate grouped = new GroupedAggregate(scan);
        // WI28: global aggregation — a single synthetic key (constant true) routes
        // every record through one keyed reduce instance; HAVING stays excluded (§4b).
        if (globalAgg) {
            if (select.getHaving() != null) {
                throw CompileErrors.invalidArg("HAVING over a global aggregation (no "
                        + "GROUP BY) is outside the stream SQL v1 subset");
            }
            grouped.keySqlTexts.add("true");
            grouped.keyXplExprs.add("return true;");
        }
        SqlGroupBy groupBy = select.getGroupBy();
        if (!globalAgg && (groupBy.getItems() == null || groupBy.getItems().isEmpty())) {
            throw CompileErrors.invalidArg("GROUP BY requires at least one key expression");
        }
        if (!globalAgg) for (SqlGroupByItem item : groupBy.getItems()) {
            String text = item.getExpr().toSqlString().trim();
            // WI26: window column naming contract holds in GROUP BY too (see the
            // aggregatedRowResolver counterpart)
            String lastSeg = item.getExpr() instanceof SqlColumnName
                    ? lastSegment((SqlColumnName) item.getExpr()) : null;
            if ((lastSeg != null && "window_start".equalsIgnoreCase(lastSeg))
                    || "window_end".equalsIgnoreCase(lastSeg)) {
                throw CompileErrors.invalidArg("window column '" + text
                        + "' is not yet exposed in the aggregate output (planned as FU-E2; "
                        + "the reserved names are window_start/window_end)");
            }
            grouped.keySqlTexts.add(text);
            // REG-1 fix: the keyBy keyExpr is compiled at runtime via
            // compileSimpleExpr (IrStreamLauncher.compileKeySelector), which rejects
            // `let`/`import` statements — so the printer's __eN temps are inlined
            // into a self-contained pure expression instead of being drained as
            // let-bindings (the WHERE/HAVING assembly contract).
            SqlScalarXplPrinter keyPrinter = new SqlScalarXplPrinter(singleInputResolver(), null);
            grouped.keyXplExprs.add(
                    keyPrinter.drainBindingsInline(keyPrinter.print(item.getExpr())));
        }
        if (window != null) {
            // WI26: unified pseudo-table window spec (size for tumbling/hop, gap for
            // session — the durationMillis field carries the strategy duration)
            grouped.durationMillis = "session".equals(window.kind) ? window.gapMillis
                    : window.sizeMillis;
        }

        List<SqlRowAggregateSpec.AggCall> calls = new ArrayList<>();
        List<SqlAggregateFunction> aggs = new ArrayList<>(scan.aggregates.keySet());
        aggs.sort((x, y) -> Integer.compare(scan.aggregates.get(x), scan.aggregates.get(y)));
        for (SqlAggregateFunction agg : aggs) {
            grouped.aggregateSlots.put(agg, grouped.aggregateSlots.size());
            String argText = (agg.getArgs() == null || agg.getArgs().isEmpty())
                    ? null : agg.getArgs().get(0).toSqlString().trim();
            calls.add(new SqlRowAggregateSpec.AggCall(agg.getName().toLowerCase(), argText,
                    agg.getSelectAll(), agg.getDistinct()));
        }
        grouped.spec = new SqlRowAggregateSpec(new ArrayList<>(grouped.keySqlTexts), calls);
        return grouped;
    }

    // ----------------------------------------------------------------
    // resolvers / projection
    // ----------------------------------------------------------------

    private static SqlScalarXplPrinter.ColumnResolver singleInputResolver() {
        return col -> "event['" + lastSegment(col) + "']";
    }

    private static SqlScalarXplPrinter.ColumnResolver joinProjectionResolver(SideRef left,
                                                                             SideRef right) {
        return col -> {
            String owner = qualifier(col);
            if (owner == null) {
                throw CompileErrors.invalidArg("column reference '" + col.getName()
                        + "' over a join must be qualified with the table alias");
            }
            if (owner.equalsIgnoreCase(left.scope))
                return "event.left['" + lastSegment(col) + "']";
            if (owner.equalsIgnoreCase(right.scope))
                return "event.right['" + lastSegment(col) + "']";
            throw CompileErrors.invalidArg("unknown join scope qualifier '" + owner + "'");
        };
    }

    private static SqlScalarXplPrinter.ColumnResolver aggregatedRowResolver(
            GroupedAggregate grouped) {
        return col -> {
            String text = col.toSqlString().trim();
            // WI26: the window column naming contract (window_start/window_end, aligned
            // with Feldera/Flink) — the aggregate row does not carry them yet; any
            // clause referencing them gets a typed pointer to FU-E2, never a silent
            // unknown-column error.
            String last = lastSegment(col);
            if ("window_start".equalsIgnoreCase(last) || "window_end".equalsIgnoreCase(last)) {
                throw CompileErrors.invalidArg("window column '" + text
                        + "' is not yet exposed in the aggregate output (planned as FU-E2; "
                        + "the reserved names are window_start/window_end)");
            }
            for (int i = 0; i < grouped.keySqlTexts.size(); i++) {
                if (grouped.keySqlTexts.get(i).equalsIgnoreCase(text)) {
                    return "event[" + i + "]";
                }
            }
            throw CompileErrors.invalidArg("column '" + text
                    + "' must appear in GROUP BY or inside an aggregate");
        };
    }

    private static SqlScalarXplPrinter.AggregateRef aggregateRef(GroupedAggregate grouped) {
        return agg -> {
            Integer slot = grouped.aggregateSlots.get(agg);
            if (slot == null)
                return null;
            return "event[" + (grouped.keyCount() + slot) + "]";
        };
    }

    /**
     * WI17 (plan 2342): prints the HAVING condition against the aggregate result row.
     * Uses the aggregateRef resolver so aggregate function calls map to their
     * event[N] slot references (unlike WHERE which has no aggregate resolver).
     */
    private static String printHaving(SqlExpr having, GroupedAggregate grouped) {
        SqlScalarXplPrinter printer = new SqlScalarXplPrinter(
                aggregatedRowResolver(grouped), aggregateRef(grouped));
        String body = printer.print(having);
        // AR-4(a)/(c) fix: the filter body owns imports AND let-bindings, and
        // assembles the return statement itself — the call sites append ';' only.
        return assembleScalarBody(printer, body);
    }

    /**
     * WI17: inserts a HAVING filter node (after the aggregate) and returns the new
     * "previous" node id for edge wiring. The filter evaluates the HAVING condition
     * against the aggregate result row (event[N] references).
     */
    private static String insertHavingFilter(SqlQuerySelect select, GroupedAggregate grouped,
                                             String aggId, List<XNode> transforms,
                                             List<XNode> edges, String idPrefix) {
        if (select.getHaving() == null) {
            return aggId;
        }
        String havingExpr = printHaving(select.getHaving().getExpr(), grouped);
        String havingId = idPrefix + "having";
        XNode havingNode = mk(loc(select.getHaving()), "filter", "id", havingId);
        havingNode.appendChild(textNode(loc(select.getHaving()), "source",
                havingExpr));
        transforms.add(havingNode);
        edges.add(edge(loc(select), idPrefix + "eh", aggId, havingId));
        return havingId;
    }

    private static String printWhere(SqlExpr where) {
        SqlScalarXplPrinter printer = new SqlScalarXplPrinter(singleInputResolver(), null);
        String body = printer.print(where);
        // AR-4(a)/(c) fix: see printHaving — single assembly point.
        return assembleScalarBody(printer, body);
    }

    /** WI29: hoists printer-required imports to the top of the xpl body. */
    /**
     * AR-4(a)/(c) fix (2026-12-01 audit): assembles a scalar filter body as
     * imports + let-bindings + `return (<body>);`. Previously printWhere/
     * printHaving returned `import ...;\n<expr>` and call sites wrapped it as
     * `return <that>;` producing the illegal XLang `return import ...;` for any
     * WHERE/HAVING containing CAST/CASE/UDF.
     */
    private static String assembleScalarBody(SqlScalarXplPrinter printer, String body) {
        StringBuilder sb = new StringBuilder(128);
        for (String imp : printer.getRequiredImports()) {
            sb.append("import ").append(imp).append(";\n");
        }
        sb.append(printer.drainBindings());
        sb.append("return (").append(body).append(");");
        return sb.toString();
    }

    private static String prependImports(SqlScalarXplPrinter printer, String body) {
        if (printer.getRequiredImports().isEmpty())
            return body;
        StringBuilder sb = new StringBuilder();
        for (String imp : printer.getRequiredImports()) {
            sb.append("import ").append(imp).append(";\n");
        }
        sb.append(body);
        return sb.toString();
    }

    private static XNode projectionNode(SqlQuerySelect select, AggregateScan scan,
                                        GroupedAggregate grouped, String edgeId, String projId,
                                        SqlScalarXplPrinter.ColumnResolver columns) {
        SqlScalarXplPrinter printer = new SqlScalarXplPrinter(columns,
                grouped == null ? null : aggregateRef(grouped));
        // print first — CAST branches collect requiredImports during printing; the
        // xpl import statements must be hoisted to the top of the body (R: 静态调用
        // 需 import 前置，SqlRowAggregateOps 先例)
        StringBuilder letPart = new StringBuilder(128);
        letPart.append("let __r = {");
        for (int i = 0; i < scan.outputExprs.size(); i++) {
            if (i > 0)
                letPart.append(", ");
            letPart.append(xlangString(scan.outputNames.get(i))).append(": ")
                    .append(printer.print(scan.outputExprs.get(i)));
        }
        letPart.append("}; return __r;");
        StringBuilder body = new StringBuilder(128);
        for (String imp : printer.getRequiredImports()) {
            body.append("import ").append(imp).append(";\n");
        }
        // AR-4(c): projections with nested 3VL operands also accumulate temp
        // let-bindings — they must be emitted or the generated code references
        // undefined locals.
        body.append(printer.drainBindings());
        body.append(letPart);
        XNode map = mk(loc(select), "map", "id", projId);
        map.appendChild(textNode(loc(select), "source", body.toString()));
        return map;
    }

    // ----------------------------------------------------------------
    // node builders
    // ----------------------------------------------------------------


    private static XNode mk(SourceLocation loc, String tag, Object... kv) {
        XNode node = XNode.make(loc, tag);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            node.setAttr((String) kv[i], kv[i + 1]);
        }
        return node;
    }

    private static XNode sourceNode(SourceLocation loc, String id, String beanName) {
        return mk(loc, "source", "id", id, "bean", beanName);
    }

    private static XNode timestampsNode(SqlTumbleTableSource tumble, String id) {
        return timestampsNode(loc(tumble), id, tumble.getTimeColumn());
    }

    /** WI26: generic pseudo-table timestamps node (per-event watermark on the time column). */
    private static XNode timestampsNode(io.nop.api.core.util.SourceLocation loc, String id,
                                        String timeColumn) {
        XNode node = mk(loc, "timestampsAndWatermarks", "id", id);
        node.appendChild(textNode(loc, "timestampAssigner",
                "return event['" + timeColumn + "'];"));
        node.appendChild(textNode(loc, "watermarkGenerator",
                "import io.nop.stream.core.streamrecord.watermark.Watermark;"
                        + " output.emitWatermark(new Watermark(eventTimestamp));"));
        return node;
    }

    private static void appendSink(String lastId, String sinkBean, List<XNode> transforms,
                                   List<XNode> edges) {
        String sinkId = "out";
        transforms.add(mk(null, "sink", "id", sinkId, "bean", sinkBean));
        edges.add(edge(null, "e_out", lastId, sinkId));
    }

    private static XNode edge(SourceLocation loc, String id, String from, String to) {
        return mk(loc, "edge", "id", id, "from", from, "to", to);
    }

    private static XNode textNode(SourceLocation loc, String tag, String text) {
        XNode node = XNode.make(loc, tag);
        node.content(loc, text);
        return node;
    }

    private static SourceLocation loc(Object node) {
        if (node instanceof EqlASTNode) {
            return ((EqlASTNode) node).getLocation();
        }
        return null;
    }

    private static String keyExprText(List<String> keyExprs) {
        if (keyExprs.size() == 1) {
            return keyExprs.get(0);
        }
        return "[" + String.join(", ", keyExprs) + "]";
    }

    /**
     * keyBy over the accumulator row: the composite accumulator is
     * {@code Object[]{ Object[] keys, Object[] subAccs }}, so the partition key reads
     * the keys-array slots — the stored key object is stable across merges (first-seen
     * wins), which the reduce state lookup requires.
     */
    private static String rowHeadKeyExpr(int keyCount) {
        if (keyCount == 1) {
            return "event[0][0]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < keyCount; i++) {
            if (i > 0)
                sb.append(", ");
            sb.append("event[0][").append(i).append(']');
        }
        return sb.append(']').toString();
    }

    private static String xlangString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\')
                sb.append('\\');
            sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    private static String lastSegment(SqlColumnName col) {
        // the grammar stores the qualifier in owner (SqlQualifiedName); name is the
        // last segment already
        return col.getName();
    }

    private static String qualifier(SqlColumnName col) {
        io.nop.orm.eql.ast.SqlQualifiedName owner = col.getOwner();
        if (owner == null)
            return null;
        StringBuilder sb = new StringBuilder();
        for (io.nop.orm.eql.ast.SqlQualifiedName q = owner; q != null; q = q.getNext()) {
            if (sb.length() > 0)
                sb.append('.');
            sb.append(q.getName());
        }
        return sb.toString();
    }

    private static void validateSchema(Map<String, String> schema) {
        if (schema == null)
            return;
        for (Map.Entry<String, String> e : schema.entrySet()) {
            if (!MANAGED_TYPES.contains(e.getValue())) {
                throw CompileErrors.invalidArg("schema column '" + e.getKey() + "' declares type '"
                        + e.getValue() + "' which is outside the D7 managed type closed set "
                        + MANAGED_TYPES);
            }
        }
    }

    private static XNode buildSchemasNode(SourceLocation loc, CompileContext ctx) {
        XNode schemas = XNode.make(loc, "schemas");
        XNode schema = mk(loc, "schema", "id", SCHEMA_ID);
        XNode fields = XNode.make(loc, "fields");
        for (Map.Entry<String, String> e : ctx.schemaFields.entrySet()) {
            fields.appendChild(mk(loc, "field", "name", e.getKey(), "type", e.getValue()));
        }
        schema.appendChild(fields);
        schemas.appendChild(schema);
        return schemas;
    }

    // ----------------------------------------------------------------
    // context
    // ----------------------------------------------------------------

    private static class CompileContext {
        final Map<String, String> schemaFields;
        final List<XNode> strategies = new ArrayList<>();
        final List<XNode> aggregatorEntries = new ArrayList<>();
        final List<XNode> joinSpecs = new ArrayList<>();
        int strategySeq;
        int aggregatorSeq;
        int joinSpecSeq;

        /**
         * WI37 (D11 release): the declared two-tier emit mode; UPDATE is written to
         * the product strategy on the windowed-aggregate path only.
         */
        StreamEmitMode emit = StreamEmitMode.CLOSE;

        /**
         * WI25/Q1: declared field lateness (millis) by column name; empty = no
         * declaration. Only the TUMBLE time column's value reaches the product.
         */
        Map<String, Long> fieldLateness = java.util.Collections.emptyMap();

        /**
         * U2 (deferred-unlock): fragment mode for {@code <sqlTransform>} — the
         * FROM-table source vertex is emitted with the reserved entry id instead of
         * {@code idPrefix + "src"}, and multi-source shapes fail fast.
         */
        boolean transformFragment;

        /**
         * WI25 no-silent guard: lateness has no carrier on paths that produce no
         * window strategy — reject the declaration instead of dropping it.
         */
        void failFastOnFieldLateness(SourceLocation loc, String path) {
            if (!fieldLateness.isEmpty()) {
                throw CompileErrors.invalidArg("lateness is only supported for windowed "
                        + "aggregate (pseudo-table GROUP BY) queries, not for the " + path + " path");
            }
        }

        CompileContext(Map<String, String> schemaFields) {
            this.schemaFields = schemaFields == null ? new LinkedHashMap<>() : schemaFields;
        }

        String nextStrategy(String base, WindowSpec window, long allowedLateness) {
            String id = base + (strategySeq++);
            long duration = "session".equals(window.kind) ? window.gapMillis
                    : window.sizeMillis;
            XNode strategy = mk(null, "strategy", "strategyId", id,
                    "windowFnId", window.windowFnId(), "duration", duration + "ms");
            if (window.slideMillis > 0) {
                // WI26: HOP slide — consumed by the sliding-event-time assigner branch
                strategy.setAttr("slide", window.slideMillis + "ms");
            }
            if (emit == StreamEmitMode.UPDATE) {
                // WI37/D11: only reached from the windowed-aggregate path — the other
                // paths fail fast on UPDATE before a strategy would be produced.
                strategy.setAttr("emit", "UPDATE");
            }
            if (allowedLateness > 0) {
                // WI25/Q1: only reached from the windowed-aggregate path — the time
                // column's lateness maps onto the D9 released allowedLateness pipeline.
                strategy.setAttr("allowedLateness", allowedLateness);
            }
            strategies.add(strategy);
            return id;
        }

        /**
         * WI37 no-silent guard: UPDATE is only legal on the windowed-aggregate path;
         * every other path (plain pipeline incl. plain-TUMBLE, continuous aggregate,
         * join) must reject the declaration instead of dropping it.
         */
        void failFastOnEmitUpdate(SourceLocation loc, String path) {
            if (emit == StreamEmitMode.UPDATE) {
                throw CompileErrors.invalidArg("emit=update is only supported for windowed "
                        + "aggregate (pseudo-table GROUP BY) queries, not for the " + path + " path");
            }
        }

        String nextAggregator(String base, SqlRowAggregateSpec spec, boolean withSchema) {
            String id = base + (aggregatorSeq++);
            XNode entry = mk(null, "aggregator", "aggregatorId", id, "fnId", SqlRowAggregateSpec.FN_ID, "expr", spec.toJson());
            if (withSchema) {
                entry.setAttr("schemaId", SCHEMA_ID);
            }
            aggregatorEntries.add(entry);
            return id;
        }

        String nextJoinSpec(String base, String joinType, String leftKeys, String rightKeys) {
            String id = base + (joinSpecSeq++);
            joinSpecs.add(mk(null, "joinSpec", "joinId", id, "joinType", joinType, "leftKeyExprs", leftKeys, "rightKeyExprs", rightKeys));
            return id;
        }
    }

    private static class SideRef {
        final String scope;
        final String tableName;
        final boolean tumble;
        final SqlTableSource source;

        SideRef(String scope, String tableName, boolean tumble, SqlTableSource source) {
            this.scope = scope;
            this.tableName = tableName;
            this.tumble = tumble;
            this.source = source;
        }
    }

    private static class JoinKeys {
        final String leftKeyExprs;
        final String rightKeyExprs;

        JoinKeys(String leftKeyExprs, String rightKeyExprs) {
            this.leftKeyExprs = leftKeyExprs;
            this.rightKeyExprs = rightKeyExprs;
        }
    }
}
