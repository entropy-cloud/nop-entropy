/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.assembly;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.xlang.xdef.IXDefinition;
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
        resolvers.put("joinSideTag", FlowKindResolvers::joinSideTag);
        resolvers.put("join", FlowKindResolvers::join);
        resolvers.put("cep", FlowKindResolvers::cep);
        return resolvers;
    }

    /**
     * joinSideTag node → {@code JoinSideTagFunction} map provider. params: side
     * ("left"/"right"), keyExprs (comma-separated raw XPL).
     */
    public static OperatorProvider joinSideTag(GraphNode node, AssemblyContext ctx) {
        Object side = node.getParams().get("side");
        Object keyExprsRef = node.getParams().get("keyExprs");
        if (side == null || keyExprsRef == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "joinSideTag node '" + node.getId() + "' requires params.side and "
                            + "params.keyExprs");
        }
        boolean left = "left".equals(side);
        List<IEvalAction> actions = new java.util.ArrayList<>();
        io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                .allowUnregisteredScopeVar(true);
        for (String text : String.valueOf(keyExprsRef).split(",")) {
            String expr = text.trim();
            try {
                actions.add(tool.compileSimpleExpr(null, expr));
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "joinSideTag node '" + node.getId() + "' key expr '" + expr
                                + "' is not a valid expression: " + e.getMessage());
            }
        }
        io.nop.stream.flow.builder.functions.JoinSideTagFunction fn =
                new io.nop.stream.flow.builder.functions.JoinSideTagFunction(left, actions);
        return fnCtx -> new io.nop.stream.core.operators.StreamMap(fn);
    }

    /**
     * cep node → {@code CepOperator} provider (keyed shape): the IR pattern XML
     * (canonical pattern.xdef subtree, carried in AssemblyContext.patternXml) is bound
     * through the production DslModelParser → CepPatternModel → Pattern chain, and the
     * operator constructs exactly as the keyed PatternStreamBuilder path (AR-10: the
     * key class is captured from the first live key at runtime). The select function
     * is a PatternProcessFunction bean; timeout handling engages when it implements
     * {@code TimedOutPartialMatchHandler}.
     */
    public static OperatorProvider cep(GraphNode node, AssemblyContext ctx) {
        Object patternRef = node.getParams().get("patternRef");
        Object selectBean = node.getParams().get("bean");
        if (patternRef == null || selectBean == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' requires params.patternRef and params.bean");
        }
        String xml = ctx.patternXml(String.valueOf(patternRef));
        if (xml == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' references pattern '" + patternRef
                            + "' which the assembly context has no declaration for");
        }
        io.nop.core.lang.xml.XNode patternNode =
                io.nop.core.lang.xml.parse.XNodeParser.instance().parseFromText(null, xml);
        io.nop.xlang.xdsl.DslModelParser parser = new io.nop.xlang.xdsl.DslModelParser();
        Object modelObj;
        try {
            IXDefinition xdef = io.nop.xlang.xmeta.SchemaLoader.loadXDefinition(
                    "/nop/schema/stream/pattern.xdef");
            modelObj = parser.parseWithXDef(xdef, patternNode);
        } catch (Exception e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' pattern '" + patternRef
                            + "' failed to bind: " + e.getMessage());
        }
        io.nop.stream.cep.model.CepPatternModel patternModel =
                (io.nop.stream.cep.model.CepPatternModel) modelObj;
        io.nop.stream.cep.pattern.Pattern pattern =
                (io.nop.stream.cep.pattern.Pattern)
                        new io.nop.stream.cep.model.builder.CepPatternBuilder()
                                .buildFromModel(patternModel);
        io.nop.stream.cep.functions.PatternProcessFunction<Object, Object> selectFn =
                (io.nop.stream.cep.functions.PatternProcessFunction<Object, Object>)
                        ctx.getFunctionResolver().resolve(String.valueOf(selectBean),
                                io.nop.stream.cep.functions.PatternProcessFunction.class);
        boolean timeoutHandling = selectFn instanceof io.nop.stream.cep.functions.TimedOutPartialMatchHandler;
        io.nop.stream.cep.nfa.compiler.NFACompiler.NFAFactory<Object> nfaFactory =
                io.nop.stream.cep.nfa.compiler.NFACompiler.compileFactory(pattern, timeoutHandling);
        final io.nop.stream.cep.operator.CepOperator<Object, Object, Object> operator =
                new io.nop.stream.cep.operator.CepOperator<>(null, false, nfaFactory, null,
                        pattern.getAfterMatchSkipStrategy(), selectFn, null);
        if (operator.isShareable()) {
            return fnCtx -> operator;
        }
        return operator.provider();
    }

    /**
     * join node → {@code EquiJoinOperator} provider. params: joinType (INNER/LEFT/
     * RIGHT/FULL), window (duration ms, null = unwindowed), timeout/leftTimeout/
     * rightTimeout.
     */
    public static OperatorProvider join(GraphNode node, AssemblyContext ctx) {
        String joinType = String.valueOf(node.getParams().getOrDefault("joinType", "INNER"));
        Long windowDuration = node.getParams().get("window") instanceof Number n ? n.longValue() : null;
        long timeout = node.getParams().get("timeout") instanceof Number t ? t.longValue() : 0L;
        long leftTimeout = node.getParams().get("leftTimeout") instanceof Number lt ? lt.longValue() : timeout;
        long rightTimeout = node.getParams().get("rightTimeout") instanceof Number rt ? rt.longValue() : timeout;
        io.nop.stream.core.model.JoinType type;
        try {
            type = io.nop.stream.core.model.JoinType.valueOf(joinType);
        } catch (IllegalArgumentException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "join node '" + node.getId() + "' has unknown joinType '" + joinType + "'");
        }
        final io.nop.stream.core.operators.join.EquiJoinOperator op =
                new io.nop.stream.core.operators.join.EquiJoinOperator(type, windowDuration,
                        leftTimeout, rightTimeout);
        return fnCtx -> op.provider().setup(fnCtx);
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
