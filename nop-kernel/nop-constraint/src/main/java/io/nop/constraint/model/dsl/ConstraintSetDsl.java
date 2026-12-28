/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Authoring DTO for the {@code <constraintSet>} fragment node
 * ({@code /nop/schema/constraint/constraint-set.xdef}): a named, reusable fragment with declared
 * subject type. Fragment id uniqueness and Ref/ForEach assignability are compiler checks
 * (roadmap WI2).
 */
public class ConstraintSetDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String id;
    private String subjectType;
    private List<ConstraintParamDsl> params = new ArrayList<>();
    private List<ConstraintRuleDsl> rules = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        checkAllowChange();
        this.id = id;
    }

    public String getSubjectType() {
        return subjectType;
    }

    public void setSubjectType(String subjectType) {
        checkAllowChange();
        this.subjectType = subjectType;
    }

    public List<ConstraintParamDsl> getParams() {
        return params;
    }

    public void setParams(List<ConstraintParamDsl> params) {
        checkAllowChange();
        this.params = params == null ? new ArrayList<>() : new ArrayList<>(params);
    }

    public List<ConstraintRuleDsl> getRules() {
        return rules;
    }

    public void setRules(List<ConstraintRuleDsl> rules) {
        checkAllowChange();
        this.rules = rules == null ? new ArrayList<>() : new ArrayList<>(rules);
    }

    @Override
    public void freeze(boolean cascade) {
        super.freeze(cascade);
        if (cascade) {
            for (ConstraintParamDsl param : params) {
                if (param != null)
                    param.freeze(true);
            }
            for (ConstraintRuleDsl rule : rules) {
                if (rule != null)
                    rule.freeze(true);
            }
        }
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "constraintSet");
        if (id != null)
            node.setAttr("id", id);
        if (subjectType != null)
            node.setAttr("subjectType", subjectType);
        appendChildren(node, "params", params);
        appendChildren(node, "rules", rules);
        return node;
    }

    private void appendChildren(XNode parent, String wrapper, List<? extends ConstraintDslNode> children) {
        if (children == null || children.isEmpty())
            return;
        XNode wrapperNode = parent.makeChild(wrapper);
        for (ConstraintDslNode child : children) {
            if (child != null)
                wrapperNode.appendChild(child.toNode());
        }
    }

    public ConstraintSetDsl cloneInstance() {
        ConstraintSetDsl copy = new ConstraintSetDsl();
        copyTo(copy);
        copy.setId(id);
        copy.setSubjectType(subjectType);
        if (params == null) {
            copy.setParams(null);
        } else {
            List<ConstraintParamDsl> clonedParams = new ArrayList<>(params.size());
            for (ConstraintParamDsl param : params)
                clonedParams.add(param == null ? null : param.cloneInstance());
            copy.setParams(clonedParams);
        }
        if (rules == null) {
            copy.setRules(null);
        } else {
            List<ConstraintRuleDsl> clonedRules = new ArrayList<>(rules.size());
            for (ConstraintRuleDsl rule : rules)
                clonedRules.add(rule == null ? null : rule.cloneInstance());
            copy.setRules(clonedRules);
        }
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintSetDsl[id=" + id + ", subjectType=" + subjectType + ", rules=" + rules.size() + "]";
    }
}
