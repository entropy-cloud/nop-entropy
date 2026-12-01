package io.nop.stream.flow.validate;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.flow.builder.StreamSchemaRegistry;
import io.nop.stream.flow.model.StreamEdgeModel;
import io.nop.stream.flow.model.StreamModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * WI7 (graph-ir roadmap): edge-declared schema compatibility at build time.
 *
 * <p>Pairing rules (E3 R1 Major-2 adjudication):
 * <ul>
 *   <li>Works on the ORIGINAL DECLARED edges (pre-normalize) — keyBy flattening's
 *       derived edges do not exist on this face and never participate.</li>
 *   <li>Per transform, every (incoming, outgoing) edge pair is checked — full
 *       cross product, so multi-input vertices (union/join) check every input.</li>
 *   <li>「有 schema 才校验」: a pair is checked only when BOTH edges declare a
 *       {@code schema} reference; any un-declared side skips silently.</li>
 *   <li>Side-output channels ({@code outputTag} edges) are excluded from pairing —
 *       a tagged channel carries different data than the main stream.</li>
 *   <li>Self-loops (from == to) are skipped.</li>
 * </ul>
 *
 * <p>A declared schema id that the {@code <schemas>} registry does not know fails
 * fast with the edge id anchored (E3 R1 Minor-3) — never a silent skip. The
 * validation runs at the DSL build face (builder path and the IR launch path's
 * compiled-model entry); the attribute does not enter the GraphIR execution face
 * (no fingerprint impact, see stream.xdef edge comment for the evolution clause).
 */
public final class StreamEdgeSchemaValidator {

    private StreamEdgeSchemaValidator() {
    }

    public static void validate(StreamModel model) {
        if (model.getEdges() == null || model.getEdges().isEmpty()) {
            return;
        }
        StreamSchemaRegistry registry = StreamSchemaRegistry.resolveSchemas(model);

        Map<String, List<StreamEdgeModel>> inByTarget = new LinkedHashMap<>();
        Map<String, List<StreamEdgeModel>> outBySource = new LinkedHashMap<>();
        for (StreamEdgeModel e : model.getEdges()) {
            requireKnownSchema(e, registry);
            if (e.getSchema() != null) {
                // only schema-declaring edges participate in pairing; dangling refs
                // above still fail fast for every declared edge
                if (e.getOutputTag() == null && !isSelfLoop(e)) {
                    inByTarget.computeIfAbsent(e.getTo(), k -> new ArrayList<>()).add(e);
                    outBySource.computeIfAbsent(e.getFrom(), k -> new ArrayList<>()).add(e);
                }
            }
        }

        // pairing scope: transforms touched by at least one schema-declaring edge
        for (Map.Entry<String, List<StreamEdgeModel>> en : inByTarget.entrySet()) {
            List<StreamEdgeModel> outs = outBySource.get(en.getKey());
            if (outs == null) {
                continue;
            }
            for (StreamEdgeModel in : en.getValue()) {
                for (StreamEdgeModel out : outs) {
                    checkCompatible(in, out, registry);
                }
            }
        }
    }

    private static boolean isSelfLoop(StreamEdgeModel e) {
        return e.getFrom() != null && e.getFrom().equals(e.getTo());
    }

    private static void requireKnownSchema(StreamEdgeModel e, StreamSchemaRegistry registry) {
        if (e.getSchema() != null && !registry.contains(e.getSchema())) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "edge schema")
                    .param(ARG_DETAIL, "edge '" + e.getId() + "' declares schema='" + e.getSchema()
                            + "' but the <schemas> registry has no such id");
        }
    }

    private static void checkCompatible(StreamEdgeModel in, StreamEdgeModel out,
                                        StreamSchemaRegistry registry) {
        if (in.getSchema() == null || out.getSchema() == null
                || in.getSchema().equals(out.getSchema())) {
            return;
        }
        List<StreamSchemaRegistry.FieldSpec> upstream = registry.resolveSchema(in.getSchema());
        List<StreamSchemaRegistry.FieldSpec> downstream = registry.resolveSchema(out.getSchema());
        Map<String, StreamSchemaRegistry.FieldSpec> downByName = new LinkedHashMap<>();
        for (StreamSchemaRegistry.FieldSpec f : downstream) {
            downByName.putIfAbsent(f.getName(), f);
        }
        for (StreamSchemaRegistry.FieldSpec f : upstream) {
            StreamSchemaRegistry.FieldSpec target = downByName.get(f.getName());
            if (target == null) {
                throw fail(in, out, "downstream schema '" + out.getSchema()
                        + "' has no field '" + f.getName() + "' (upstream '"
                        + in.getSchema() + "' declares it)");
            }
            if (!java.util.Objects.equals(target.getType(), f.getType())) {
                throw fail(in, out, "field '" + f.getName() + "' type mismatch: upstream '"
                        + in.getSchema() + "' = " + f.getType() + ", downstream '"
                        + out.getSchema() + "' = " + target.getType());
            }
        }
    }

    private static StreamException fail(StreamEdgeModel in, StreamEdgeModel out, String detail) {
        return (StreamException) new StreamException(ERR_STREAM_INVALID_ARG)
                .param(ARG_ARG_NAME, "edge schema")
                .param(ARG_DETAIL, "adjacent edge schemas are incompatible at the shared "
                        + "transform '" + in.getTo() + "' (upstream edge '" + in.getId()
                        + "' -> downstream edge '" + out.getId() + "'): " + detail);
    }
}
