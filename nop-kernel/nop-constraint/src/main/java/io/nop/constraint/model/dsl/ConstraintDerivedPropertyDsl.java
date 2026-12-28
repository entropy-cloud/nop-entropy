/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Authoring DTO for the {@code <derivedProperty>} declaration node
 * ({@code /nop/schema/constraint/constraint-derived.xdef}): a pure, deterministic, typed value
 * definition. The value is expressed with exactly one of the authoring sub-nodes
 * {@code <expr>}/{@code <select>}/{@code <aggregate>}; {@code opaque=true} forces UNPROVABLE in
 * proof (roadmap WI6). Value cardinality and dependency checks are compiler work (roadmap WI2).
 */
public class ConstraintDerivedPropertyDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String name;
    private String sourceType;
    private String resultType;
    private List<String> dependencies = new ArrayList<>();
    private boolean opaque;
    private ConstraintExprDsl expr;
    private ConstraintSelectDsl select;
    private ConstraintAggregateDsl aggregate;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        checkAllowChange();
        this.sourceType = sourceType;
    }

    public String getResultType() {
        return resultType;
    }

    public void setResultType(String resultType) {
        checkAllowChange();
        this.resultType = resultType;
    }

    public List<String> getDependencies() {
        return dependencies;
    }

    public void setDependencies(List<String> dependencies) {
        checkAllowChange();
        this.dependencies = dependencies == null ? new ArrayList<>() : new ArrayList<>(dependencies);
    }

    public boolean isOpaque() {
        return opaque;
    }

    public void setOpaque(boolean opaque) {
        checkAllowChange();
        this.opaque = opaque;
    }

    public ConstraintExprDsl getExpr() {
        return expr;
    }

    public void setExpr(ConstraintExprDsl expr) {
        checkAllowChange();
        this.expr = expr;
    }

    public ConstraintSelectDsl getSelect() {
        return select;
    }

    public void setSelect(ConstraintSelectDsl select) {
        checkAllowChange();
        this.select = select;
    }

    public ConstraintAggregateDsl getAggregate() {
        return aggregate;
    }

    public void setAggregate(ConstraintAggregateDsl aggregate) {
        checkAllowChange();
        this.aggregate = aggregate;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "derivedProperty");
        if (name != null)
            node.setAttr("name", name);
        if (sourceType != null)
            node.setAttr("sourceType", sourceType);
        if (resultType != null)
            node.setAttr("resultType", resultType);
        if (dependencies != null && !dependencies.isEmpty())
            node.setAttr("dependencies", String.join(",", dependencies));
        if (opaque)
            node.setAttr("opaque", true);
        if (expr != null)
            node.appendChild(expr.toNode());
        if (select != null)
            node.appendChild(select.toNode());
        if (aggregate != null)
            node.appendChild(aggregate.toNode());
        return node;
    }

    public ConstraintDerivedPropertyDsl cloneInstance() {
        ConstraintDerivedPropertyDsl copy = new ConstraintDerivedPropertyDsl();
        copyTo(copy);
        copy.setName(name);
        copy.setSourceType(sourceType);
        copy.setResultType(resultType);
        copy.setDependencies(dependencies);
        copy.setOpaque(opaque);
        copy.setExpr(expr == null ? null : expr.cloneInstance());
        copy.setSelect(select == null ? null : select.cloneInstance());
        copy.setAggregate(aggregate == null ? null : aggregate.cloneInstance());
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintDerivedPropertyDsl[name=" + name + ", resultType=" + resultType
                + ", opaque=" + opaque + "]";
    }
}
