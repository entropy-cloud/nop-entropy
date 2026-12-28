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
 * <p>This is the authoring surface cached by the XDSL registry — not the canonical plan.
 * See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 2.
 * Skeleton scope (roadmap WI0): top-level attributes plus named sub-node containers that
 * round-trip through {@link #toNode()}; field-level DSL completion is roadmap WI2.</p>
 */
public class ConstraintDslModel extends AbstractComponentModel {

    private String targetType;
    private String schema;
    private String phase;

    private List<XNode> params = new ArrayList<>();
    private List<XNode> facts = new ArrayList<>();
    private List<XNode> derivedProperties = new ArrayList<>();
    private List<XNode> fragments = new ArrayList<>();
    private List<XNode> rules = new ArrayList<>();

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

    public List<XNode> getParams() {
        return params;
    }

    public void setParams(List<XNode> params) {
        checkAllowChange();
        this.params = params == null ? new ArrayList<>() : params;
    }

    public List<XNode> getFacts() {
        return facts;
    }

    public void setFacts(List<XNode> facts) {
        checkAllowChange();
        this.facts = facts == null ? new ArrayList<>() : facts;
    }

    public List<XNode> getDerivedProperties() {
        return derivedProperties;
    }

    public void setDerivedProperties(List<XNode> derivedProperties) {
        checkAllowChange();
        this.derivedProperties = derivedProperties == null ? new ArrayList<>() : derivedProperties;
    }

    public List<XNode> getFragments() {
        return fragments;
    }

    public void setFragments(List<XNode> fragments) {
        checkAllowChange();
        this.fragments = fragments == null ? new ArrayList<>() : fragments;
    }

    public List<XNode> getRules() {
        return rules;
    }

    public void setRules(List<XNode> rules) {
        checkAllowChange();
        this.rules = rules == null ? new ArrayList<>() : rules;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "constraintModel");
        if (targetType != null)
            node.setAttr("targetType", targetType);
        if (schema != null)
            node.setAttr("schema", schema);
        if (phase != null)
            node.setAttr("phase", phase);

        appendChildNodes(node, "params", params);
        appendChildNodes(node, "facts", facts);
        appendChildNodes(node, "derivedProperties", derivedProperties);
        appendChildNodes(node, "fragments", fragments);
        appendChildNodes(node, "rules", rules);
        return node;
    }

    private void appendChildNodes(XNode parent, String wrapper, List<XNode> children) {
        if (children == null || children.isEmpty())
            return;
        XNode wrapperNode = parent.makeChild(wrapper);
        for (XNode child : children) {
            if (child != null)
                wrapperNode.appendChild(child.cloneInstance());
        }
    }

    public ConstraintDslModel cloneInstance() {
        ConstraintDslModel copy = new ConstraintDslModel();
        copyTo(copy);
        copy.setTargetType(targetType);
        copy.setSchema(schema);
        copy.setPhase(phase);
        copy.setParams(cloneNodes(params));
        copy.setFacts(cloneNodes(facts));
        copy.setDerivedProperties(cloneNodes(derivedProperties));
        copy.setFragments(cloneNodes(fragments));
        copy.setRules(cloneNodes(rules));
        return copy;
    }

    private List<XNode> cloneNodes(List<XNode> nodes) {
        if (nodes == null)
            return null;
        List<XNode> copy = new ArrayList<>(nodes.size());
        for (XNode node : nodes) {
            copy.add(node == null ? null : node.cloneInstance());
        }
        return copy;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintDslModel[targetType=");
        sb.append(targetType).append(", schema=").append(schema).append(", phase=").append(phase).append(']');
        return sb.toString();
    }
}
