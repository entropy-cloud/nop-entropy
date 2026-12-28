/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for the {@code <expr>} expression node
 * ({@code /nop/schema/constraint/constraint-expr.xdef}): the expression source text is captured
 * verbatim (the xpl-fn domain authoring form); the compiler (roadmap WI2) lowers the recognizable
 * subset to canonical expressions and keeps the rest as runtime-only {@code OpaqueExpr}.
 *
 * <p>Only the child-node form exists; an {@code expr=} attribute shorthand is not part of the
 * authoring surface and is rejected at parse time.</p>
 */
public class ConstraintExprDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String body;
    private String resultType;

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        checkAllowChange();
        this.body = body;
    }

    public String getResultType() {
        return resultType;
    }

    public void setResultType(String resultType) {
        checkAllowChange();
        this.resultType = resultType;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "expr");
        if (resultType != null)
            node.setAttr("resultType", resultType);
        if (body != null)
            node.content(body);
        return node;
    }

    public ConstraintExprDsl cloneInstance() {
        ConstraintExprDsl copy = new ConstraintExprDsl();
        copyTo(copy);
        copy.setBody(body);
        copy.setResultType(resultType);
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintExprDsl[body=" + body + ", resultType=" + resultType + "]";
    }
}
