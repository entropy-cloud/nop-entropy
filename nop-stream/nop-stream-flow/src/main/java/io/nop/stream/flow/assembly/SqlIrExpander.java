package io.nop.stream.flow.assembly;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.windowing.StreamEmitMode;
import io.nop.stream.flow.builder.StreamModelDslBuilder;
import io.nop.stream.flow.spi.ISqlStreamCompiler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * WI9 (graph-ir roadmap): expand the SQL declaration surfaces ({@code <sql>} model
 * generator and {@code <sqlTransform>} fragment vertices) into ordinary
 * transforms/edges BEFORE normalize — the SQL compiler product is the XNode
 * declaration tree itself, so the IR path consumes it directly (the legacy XML-text
 * read-back path is gone). Splice semantics mirror the legacy builder exactly
 * (reserved entry stripped, fragment ids renamed with the vertex prefix, terminal
 * feeds the downstream edges); the model-level {@code <sql>} replaces the model
 * content (B4) as in the legacy expansion.
 *
 * <p>After expansion the model contains only ordinary transforms/edges — normalize
 * compiles it to IR like any DSL model, and the corpus fail-fast for sql surfaces
 * is retired for the launch path.
 */
public final class SqlIrExpander {

    private SqlIrExpander() {
    }

    /**
     * @return the expanded model node (same instance when no SQL surface exists)
     */
    public static XNode expand(XNode streamNode) {
        XNode sql = streamNode.childByTag("sql");
        if (sql == null) {
            List<XNode> declared = collectSqlTransforms(streamNode);
            if (declared.isEmpty()) {
                return streamNode;
            }
        }
        ISqlStreamCompiler compiler = provider();
        if (sql != null) {
            expandSqlModel(streamNode, sql, compiler);
        }
        // Plan 2648 (F-flow-02): scan the CURRENT tree AFTER the model-level <sql>
        // replacement. The pre-replacement nodes are detached by expandSqlModel
        // (B4: the generator's product replaces the declared content) — splicing
        // against them silently looked up upstream edges in the replaced tree and
        // threw "must have exactly one upstream edge, found 0" for every combined
        // declaration. Top-level-generator priority: only <sqlTransform> vertices
        // present in the post-replacement model (declared in the adopted product)
        // are expanded, mirroring the legacy builder's expandSqlModel →
        // expandSqlTransforms order.
        for (XNode v : collectSqlTransforms(streamNode)) {
            expandSqlTransformVertex(streamNode, v, compiler);
        }
        return streamNode;
    }

    /**
     * WI9 (BLK-03): declared {@code <sqlTransform>} vertices live inside the
     * {@code <transforms>} section — scan BOTH the transforms section and
     * (defensively) direct children of the CURRENT model tree.
     */
    private static List<XNode> collectSqlTransforms(XNode streamNode) {
        List<XNode> sqlTransforms = new ArrayList<>();
        if (streamNode.getChildren() == null) {
            return sqlTransforms;
        }
        for (XNode c : streamNode.getChildren()) {
            if ("sqlTransform".equals(c.getTagName())) {
                sqlTransforms.add(c);
            } else if ("transforms".equals(c.getTagName()) && c.getChildren() != null) {
                for (XNode t : c.getChildren()) {
                    if ("sqlTransform".equals(t.getTagName())) {
                        sqlTransforms.add(t);
                    }
                }
            }
        }
        return sqlTransforms;
    }

    private static ISqlStreamCompiler provider() {
        if (!BeanContainer.isInitialized()) {
            return null;
        }
        return BeanContainer.instance().tryGetBeanByType(ISqlStreamCompiler.class);
    }

    /** model-level {@code <sql>}: the compiled product replaces the model content (B4). */
    private static void expandSqlModel(XNode streamNode, XNode sql, ISqlStreamCompiler compiler) {
        requireCompiler(compiler);
        XNode product = compiler.compileSqlNode(
                childText(sql, "source"), schemaOf(sql), sql.attrText("sinkBean"),
                emitOf(sql), latenessOf(sql));

        // replace the model's declaration content with the product's (registry
        // sections first, then transforms/edges — the product order is preserved)
        List<String> replaced = List.of("schemas", "aggregators", "joins",
                "windowingStrategies", "transforms", "edges");
        for (String tag : replaced) {
            XNode host = streamNode.childByTag(tag);
            if (host != null) {
                streamNode.removeChild(host);
            }
            XNode adopted = adoptSection(product, tag);
            if (adopted != null) {
                streamNode.appendChild(adopted);
            }
        }
        streamNode.removeChild(sql);
    }

    /**
     * Adopt a product section into the host model: children are detached from the
     * product tree (a node may only have one parent) and re-rooted in a fresh node.
     */
    private static XNode adoptSection(XNode product, String tag) {
        XNode section = product.childByTag(tag);
        if (section == null) {
            return null;
        }
        XNode newNode = XNode.make(null, tag);
        for (XNode c : section.detachChildren()) {
            newNode.appendChild(c);
        }
        return newNode;
    }

    /** {@code <sqlTransform>} vertex: fragment splice (identical semantics to legacy). */
    private static void expandSqlTransformVertex(XNode streamNode, XNode v,
                                                 ISqlStreamCompiler compiler) {
        requireCompiler(compiler);
        String vid = v.attrText("id");
        // single upstream edge (plain FORWARD) — same contract as the legacy splice
        XNode edges = streamNode.childByTag("edges");
        XNode inEdge = null;
        int inCount = 0;
        if (edges != null && edges.getChildren() != null) {
            for (XNode e : edges.getChildren()) {
                if (vid.equals(e.attrText("to"))) {
                    inCount++;
                    inEdge = e;
                }
            }
        }
        if (inCount != 1 || inEdge == null) {
            throw invalid(v, "must have exactly one upstream edge, found " + inCount);
        }
        // FDP-7 (plan 2026-12-02 post-2597 Phase 3): the input-edge contract checks the
        // legacy builder enforces (StreamModelDslBuilder.validateSqlTransforms) — the
        // splice deletes this edge, so a declared HASH partitioning or outputTag would
        // be silently dropped, and a missing downstream edge would leave the product
        // unreachable. Typed reject on the expander face, same semantics.
        String partition = inEdge.attrText("partition");
        if (partition != null && !"FORWARD".equalsIgnoreCase(partition)) {
            throw invalid(v, "input edge must be partition=FORWARD (a HASH keyBy effect on"
                    + " a deleted edge would be silently dropped), found partition="
                    + partition);
        }
        if (inEdge.attrText("outputTag") != null) {
            throw invalid(v, "input edge must not declare outputTag (the tag channel"
                    + " declaration would be silently dropped by the splice)");
        }
        boolean hasOutgoing = false;
        if (edges.getChildren() != null) {
            for (XNode e : edges.getChildren()) {
                if (vid.equals(e.attrText("from"))) {
                    hasOutgoing = true;
                    break;
                }
            }
        }
        if (!hasOutgoing) {
            throw invalid(v, "has no outgoing edge: the fragment result would be"
                    + " unreachable (silently dropped from the topology)");
        }
        String upstream = inEdge.attrText("from");

        XNode fragment = compiler.compileTransformNode(childText(v, "source"),
                schemaOf(v), emitOf(v), latenessOf(v));
        String prefix = vid + "_";
        StreamModelDslBuilder.prepareSqlFragmentNode(fragment, upstream, prefix);

        // exit = the unique fragment terminal (no outgoing internal edge)
        Map<String, Boolean> isSource = new LinkedHashMap<>();
        XNode fEdges = fragment.childByTag("edges");
        if (fEdges != null && fEdges.getChildren() != null) {
            for (XNode e : fEdges.getChildren()) {
                isSource.put(e.attrText("from"), Boolean.TRUE);
            }
        }
        XNode fTransforms = fragment.childByTag("transforms");
        String exit = null;
        if (fTransforms != null && fTransforms.getChildren() != null) {
            for (XNode t : fTransforms.getChildren()) {
                String id = t.attrText("id");
                if (!isSource.containsKey(id)) {
                    if (exit != null) {
                        throw invalid(v, "fragment has multiple terminal transforms ("
                                + exit + ", " + id + "): the product must be a single chain");
                    }
                    exit = id;
                }
            }
        }
        if (exit == null) {
            throw invalid(v, "fragment has no terminal transform");
        }

        // splice transforms at the declaring vertex's position
        XNode transforms = streamNode.childByTag("transforms");
        int vIndex = transforms.getChildren().indexOf(v);
        transforms.removeChild(v);
        // detach first: a node may only have one parent
        List<XNode> fts = new ArrayList<>(fTransforms.detachChildren());
        for (int i = 0; i < fts.size(); i++) {
            transforms.insertChild(vIndex + i, fts.get(i));
        }

        // splice edges: the replaced input edge's position carries the fragment's
        // internal edges; every downstream edge retargets to the fragment terminal
        List<XNode> newEdges = new ArrayList<>();
        List<XNode> detachedFragmentEdges = fEdges == null ? List.of()
                : new ArrayList<>(fEdges.detachChildren());
        for (XNode e : edges.getChildren()) {
            if (vid.equals(e.attrText("to"))) {
                for (XNode fe : detachedFragmentEdges) {
                    newEdges.add(fe);
                }
            } else if (vid.equals(e.attrText("from"))) {
                e.setAttr("from", exit);
                newEdges.add(e);
            } else {
                newEdges.add(e);
            }
        }
        edges.detachChildren();
        for (XNode e : newEdges) {
            edges.appendChild(e);
        }

        // merge fragment registries (ids already renamed with the vertex prefix)
        for (String tag : new String[]{"schemas", "aggregators", "joins",
                "windowingStrategies"}) {
            XNode adopted = adoptSection(fragment, tag);
            if (adopted != null && adopted.getChildCount() > 0) {
                XNode host = streamNode.childByTag(tag);
                if (host == null) {
                    streamNode.appendChild(adopted);
                } else {
                    for (XNode c : adopted.detachChildren()) {
                        host.appendChild(c);
                    }
                }
            }
        }
    }

    private static void requireCompiler(ISqlStreamCompiler compiler) {
        if (compiler == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "the model declares a SQL surface but no "
                            + ISqlStreamCompiler.class.getName()
                            + " provider is registered; add io.github.entropy-cloud:nop-stream-sql "
                            + "to the classpath");
        }
    }

    private static StreamException invalid(XNode v, String detail) {
        return (StreamException) new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                "<sqlTransform id='" + v.attrText("id") + "'> " + detail);
    }

    private static String childText(XNode parent, String tag) {
        XNode child = parent.childByTag(tag);
        return child == null ? null : child.contentText();
    }

    private static Map<String, String> schemaOf(XNode parent) {
        Map<String, String> schema = new LinkedHashMap<>();
        XNode schemas = parent.childByTag("schemas");
        if (schemas != null && schemas.getChildren() != null) {
            for (XNode f : schemas.getChildren()) {
                if ("field".equals(f.getTagName())) {
                    schema.put(f.attrText("name"), f.attrText("type"));
                }
            }
        }
        return schema;
    }

    private static Map<String, Long> latenessOf(XNode parent) {
        Map<String, Long> lateness = new LinkedHashMap<>();
        XNode schemas = parent.childByTag("schemas");
        if (schemas != null && schemas.getChildren() != null) {
            for (XNode f : schemas.getChildren()) {
                if ("field".equals(f.getTagName()) && f.attrText("lateness") != null) {
                    // DA-F5a convention: numeric attribute parsing fails typed with the
                    // field name and raw value — never a bare NumberFormatException.
                    String raw = f.attrText("lateness");
                    try {
                        lateness.put(f.attrText("name"), Long.parseLong(raw.trim()));
                    } catch (NumberFormatException e) {
                        throw (StreamException) new StreamException(ERR_STREAM_INVALID_ARG, e)
                                .param(ARG_DETAIL, "<field name='" + f.attrText("name")
                                        + "'> lateness='" + raw + "' at " + f.getLocation()
                                        + " is not a valid long");
                    }
                }
            }
        }
        return lateness;
    }

    private static StreamEmitMode emitOf(XNode parent) {
        String emit = parent.attrText("emit");
        if (emit == null || emit.isEmpty()) {
            return StreamEmitMode.CLOSE;
        }
        return StreamEmitMode.valueOf(emit);
    }
}
