/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.assembly;

import java.util.HashMap;
import java.util.Map;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.NodeKindResolver;
import io.nop.stream.core.assembly.OperatorProvider;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.flow.builder.SideOutputTapOperator;

/**
 * Flow-level kind resolvers for {@code StreamJobBuilder} (graph-ir WI6 S-D): kinds
 * whose operator construction needs XPL expression compilation or flow-local
 * operator classes. Registered by the IR-driven launch path; a resolver returning
 * null defers to the builder's built-in resolution.
 */
public final class FlowKindResolvers {

    private FlowKindResolvers() {
    }

    /**
     * The flow-side resolver set: today the sideOutput tap (tag + XPL condition);
     * join/cep join here as their declarative compilations land (join needs two-input
     * side-tap wiring; cep needs GraphPatternSpec → NFA compilation).
     */
    public static Map<String, NodeKindResolver> flowResolvers() {
        Map<String, NodeKindResolver> resolvers = new HashMap<>();
        resolvers.put("sideOutput", FlowKindResolvers::sideOutput);
        return resolvers;
    }

    /**
     * sideOutput node → {@link SideOutputTapOperator} provider: params.tag names the
     * side-output tag; params.condition is the raw XPL expression text (the IR keeps
     * declarations, never compiled objects) compiled here with the same scope
     * discipline as the join-key expressions ({@code event} binding, unregistered
     * scope vars allowed). Null condition = unconditional copy-all tap.
     */
    public static OperatorProvider sideOutput(GraphNode node, AssemblyContext ctx) {
        Object tagRef = node.getParams().get("tag");
        if (tagRef == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "sideOutput node '" + node.getId() + "' requires params.tag");
        }
        OutputTag<?> tag = new OutputTag(String.valueOf(tagRef),
                io.nop.stream.core.common.typeinfo.UnknownTypeInformation.INSTANCE);
        Object condRef = node.getParams().get("condition");
        final IEvalAction condition;
        if (condRef != null) {
            io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                    .allowUnregisteredScopeVar(true);
            try {
                condition = tool.compileSimpleExpr(null, String.valueOf(condRef));
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "sideOutput node '" + node.getId() + "' condition '"
                                + condRef + "' is not a valid expression: " + e.getMessage());
            }
        } else {
            condition = null;
        }
        return fnCtx -> new SideOutputTapOperator(tag, condition);
    }
}
