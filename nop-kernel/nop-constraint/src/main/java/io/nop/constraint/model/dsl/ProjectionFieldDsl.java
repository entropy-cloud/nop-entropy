/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for the {@code <field>} declaration node of
 * {@code /nop/schema/projection/projection-model.xdef}: one computed entry of the projected DTO
 * value tree. The expression source text is captured verbatim; purity classification (the
 * conservative navigation/arithmetic subset) is {@code ProjectionModelCompiler} work (roadmap
 * WI9). An optional {@code source} attribute records the authored origin of the field.
 */
public class ProjectionFieldDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String name;
    private String expr;
    private String source;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getExpr() {
        return expr;
    }

    public void setExpr(String expr) {
        checkAllowChange();
        this.expr = expr;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        checkAllowChange();
        this.source = source;
    }

    @Override
    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "field");
        if (name != null)
            node.setAttr("name", name);
        if (expr != null)
            node.setAttr("expr", expr);
        if (source != null)
            node.setAttr("source", source);
        return node;
    }

    public ProjectionFieldDsl cloneInstance() {
        ProjectionFieldDsl copy = new ProjectionFieldDsl();
        copyTo(copy);
        copy.setName(name);
        copy.setExpr(expr);
        copy.setSource(source);
        return copy;
    }

    @Override
    public String toString() {
        return "ProjectionFieldDsl[name=" + name + ", expr=" + expr + "]";
    }
}
