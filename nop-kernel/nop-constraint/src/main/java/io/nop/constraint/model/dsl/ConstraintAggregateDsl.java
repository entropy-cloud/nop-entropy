/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.api.core.beans.TreeBean;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for the {@code <aggregate>} node
 * ({@code /nop/schema/constraint/constraint-aggregate.xdef}): reuses the
 * {@code QueryBean.aggregates} / {@code QueryAggregateFieldBean} field shape
 * (aggFunc/name/sourceField/formula/filter). It never executes QueryBean or generates SQL;
 * the aggFunc whitelist (count/sum/min/max) is enforced by the compiler.
 */
public class ConstraintAggregateDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String aggFunc;
    private String name;
    private String sourceField;
    private String formula;
    private TreeBean filter;

    public String getAggFunc() {
        return aggFunc;
    }

    public void setAggFunc(String aggFunc) {
        checkAllowChange();
        this.aggFunc = aggFunc;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getSourceField() {
        return sourceField;
    }

    public void setSourceField(String sourceField) {
        checkAllowChange();
        this.sourceField = sourceField;
    }

    public String getFormula() {
        return formula;
    }

    public void setFormula(String formula) {
        checkAllowChange();
        this.formula = formula;
    }

    public TreeBean getFilter() {
        return filter;
    }

    public void setFilter(TreeBean filter) {
        checkAllowChange();
        this.filter = filter;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "aggregate");
        if (aggFunc != null)
            node.setAttr("aggFunc", aggFunc);
        if (name != null)
            node.setAttr("name", name);
        if (sourceField != null)
            node.setAttr("sourceField", sourceField);
        if (formula != null)
            node.setAttr("formula", formula);
        if (filter != null)
            node.appendChild(XNode.fromTreeBean(filter));
        return node;
    }

    public ConstraintAggregateDsl cloneInstance() {
        ConstraintAggregateDsl copy = new ConstraintAggregateDsl();
        copyTo(copy);
        copy.setAggFunc(aggFunc);
        copy.setName(name);
        copy.setSourceField(sourceField);
        copy.setFormula(formula);
        copy.setFilter(filter);
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintAggregateDsl[aggFunc=" + aggFunc + ", name=" + name + ", sourceField=" + sourceField + "]";
    }
}
