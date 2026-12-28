/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.api.core.beans.TreeBean;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for the {@code <select>} node
 * ({@code /nop/schema/constraint/constraint-select.xdef}): an element binder over a collection
 * domain. The {@code <filter>} child reuses the existing filter-bean ({@code TreeBean});
 * no second filter DSL is introduced.
 */
public class ConstraintSelectDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String var;
    private String domain;
    private TreeBean filter;
    private ConstraintExprDsl expr;

    public String getVar() {
        return var;
    }

    public void setVar(String var) {
        checkAllowChange();
        this.var = var;
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        checkAllowChange();
        this.domain = domain;
    }

    public TreeBean getFilter() {
        return filter;
    }

    public void setFilter(TreeBean filter) {
        checkAllowChange();
        this.filter = filter;
    }

    public ConstraintExprDsl getExpr() {
        return expr;
    }

    public void setExpr(ConstraintExprDsl expr) {
        checkAllowChange();
        this.expr = expr;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "select");
        if (var != null)
            node.setAttr("var", var);
        if (domain != null)
            node.setAttr("domain", domain);
        if (filter != null)
            node.appendChild(XNode.fromTreeBean(filter));
        if (expr != null)
            node.appendChild(expr.toNode());
        return node;
    }

    public ConstraintSelectDsl cloneInstance() {
        ConstraintSelectDsl copy = new ConstraintSelectDsl();
        copyTo(copy);
        copy.setVar(var);
        copy.setDomain(domain);
        copy.setFilter(filter);
        copy.setExpr(expr == null ? null : expr.cloneInstance());
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintSelectDsl[var=" + var + ", domain=" + domain + "]";
    }
}
