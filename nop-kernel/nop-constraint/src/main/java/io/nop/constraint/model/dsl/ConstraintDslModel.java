/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * xdef-bound authoring DTO for the constraint model entry file
 * {@code /nop/schema/constraint/constraint-model.xdef} (root element {@code <constraintModel>}).
 *
 * <p>This is the authoring surface cached by the XDSL registry — not the canonical plan. The model
 * entry declares the target type/schema/phase plus named sub-node containers for params, facts,
 * derived properties, reusable fragments ({@code <constraintSet>}) and top-level rules. At most one
 * top-level rule is accepted by the compiler (the canonical plan has a single root rule).
 * See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 2 and
 * {@code ai-dev/design/nop-constraint/03-dsl-and-xdef.md} section 2.</p>
 */
public class ConstraintDslModel extends AbstractComponentModel implements ConstraintDslNode {

    private String targetType;
    private String schema;
    private String phase;

    private List<ConstraintParamDsl> params = new ArrayList<>();
    private List<ConstraintFactDsl> facts = new ArrayList<>();
    private List<ConstraintDerivedPropertyDsl> derivedProperties = new ArrayList<>();
    private List<ConstraintSetDsl> fragments = new ArrayList<>();
    private List<ConstraintRuleDsl> rules = new ArrayList<>();

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        checkAllowChange();
        this.targetType = targetType;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        checkAllowChange();
        this.schema = schema;
    }

    public String getPhase() {
        return phase;
    }

    public void setPhase(String phase) {
        checkAllowChange();
        this.phase = phase;
    }

    public List<ConstraintParamDsl> getParams() {
        return params;
    }

    public void setParams(List<ConstraintParamDsl> params) {
        checkAllowChange();
        this.params = params == null ? new ArrayList<>() : new ArrayList<>(params);
    }

    public List<ConstraintFactDsl> getFacts() {
        return facts;
    }

    public void setFacts(List<ConstraintFactDsl> facts) {
        checkAllowChange();
        this.facts = facts == null ? new ArrayList<>() : new ArrayList<>(facts);
    }

    public List<ConstraintDerivedPropertyDsl> getDerivedProperties() {
        return derivedProperties;
    }

    public void setDerivedProperties(List<ConstraintDerivedPropertyDsl> derivedProperties) {
        checkAllowChange();
        this.derivedProperties = derivedProperties == null ? new ArrayList<>()
                : new ArrayList<>(derivedProperties);
    }

    public List<ConstraintSetDsl> getFragments() {
        return fragments;
    }

    public void setFragments(List<ConstraintSetDsl> fragments) {
        checkAllowChange();
        this.fragments = fragments == null ? new ArrayList<>() : new ArrayList<>(fragments);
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
            freezeChildren(params);
            freezeChildren(facts);
            freezeChildren(derivedProperties);
            freezeChildren(fragments);
            freezeChildren(rules);
        }
    }

    private void freezeChildren(List<? extends AbstractComponentModel> children) {
        if (children == null)
            return;
        for (AbstractComponentModel child : children) {
            if (child != null)
                child.freeze(true);
        }
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "constraintModel");
        if (targetType != null)
            node.setAttr("targetType", targetType);
        if (schema != null)
            node.setAttr("schema", schema);
        if (phase != null)
            node.setAttr("phase", phase);

        appendChildren(node, "params", params);
        appendChildren(node, "facts", facts);
        appendChildren(node, "derivedProperties", derivedProperties);
        appendChildren(node, "fragments", fragments);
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

    public ConstraintDslModel cloneInstance() {
        ConstraintDslModel copy = new ConstraintDslModel();
        copyTo(copy);
        copy.setTargetType(targetType);
        copy.setSchema(schema);
        copy.setPhase(phase);
        copy.setParams(cloneList(params));
        copy.setFacts(cloneList(facts));
        copy.setDerivedProperties(cloneList(derivedProperties));
        copy.setFragments(cloneList(fragments));
        copy.setRules(cloneList(rules));
        return copy;
    }

    private <T extends AbstractComponentModel> List<T> cloneList(List<T> list) {
        if (list == null)
            return null;
        List<T> copy = new ArrayList<>(list.size());
        for (T item : list) {
            copy.add(cloneItem(item));
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private <T extends AbstractComponentModel> T cloneItem(T item) {
        if (item == null)
            return null;
        if (item instanceof ConstraintParamDsl)
            return (T) ((ConstraintParamDsl) item).cloneInstance();
        if (item instanceof ConstraintFactDsl)
            return (T) ((ConstraintFactDsl) item).cloneInstance();
        if (item instanceof ConstraintDerivedPropertyDsl)
            return (T) ((ConstraintDerivedPropertyDsl) item).cloneInstance();
        if (item instanceof ConstraintSetDsl)
            return (T) ((ConstraintSetDsl) item).cloneInstance();
        if (item instanceof ConstraintRuleDsl)
            return (T) ((ConstraintRuleDsl) item).cloneInstance();
        throw new IllegalStateException("Unsupported constraint DSL child type: " + item.getClass().getName());
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintDslModel[targetType=");
        sb.append(targetType).append(", schema=").append(schema).append(", phase=").append(phase)
                .append(", fragments=").append(fragments.size()).append(", rules=").append(rules.size())
                .append(']');
        return sb.toString();
    }
}
