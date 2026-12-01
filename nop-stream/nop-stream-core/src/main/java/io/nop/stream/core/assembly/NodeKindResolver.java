/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import io.nop.stream.core.model.graph.GraphNode;

/**
 * Pluggable per-kind operator provider resolution (graph-ir WI6 S-D): higher layers
 * (nop-stream-flow) register resolvers for declarative kinds whose operator
 * construction needs layer-specific resources (XPL expression compilation, side
 * output tags, pattern compilation) — extending {@code StreamJobBuilder}'s
 * core-resolvable kind set without a core→flow dependency.
 *
 * <p>Registered resolvers run BEFORE the builder's built-in kinds; a resolver
 * returning null defers to the built-in resolution (fail-typed for unsupported
 * kinds — No-Silent-No-Op preserved).
 */
@FunctionalInterface
public interface NodeKindResolver {

    /**
     * @param node the IR operator node (kind/params/window/keying declarations)
     * @param ctx  the assembly context (bean/xpl resolution, connector catalog)
     * @return the node's operator provider, or null to defer to built-in resolution
     */
    OperatorProvider resolve(GraphNode node, AssemblyContext ctx);
}
