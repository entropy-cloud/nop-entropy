/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Authoring DTO for the {@code <definitions>} node
 * ({@code /nop/schema/constraint/constraint-definitions.xdef}): a named collection of reusable
 * constraint set fragments, modeled after {@code record-mappings.xdef <definitions>}.
 */
public class ConstraintDefinitionsDsl extends AbstractComponentModel implements ConstraintDslNode {

    private List<ConstraintSetDsl> constraintSets = new ArrayList<>();

    public List<ConstraintSetDsl> getConstraintSets() {
        return constraintSets;
    }

    public void setConstraintSets(List<ConstraintSetDsl> constraintSets) {
        checkAllowChange();
        this.constraintSets = constraintSets == null ? new ArrayList<>() : new ArrayList<>(constraintSets);
    }

    @Override
    public void freeze(boolean cascade) {
        super.freeze(cascade);
        if (cascade) {
            for (ConstraintSetDsl set : constraintSets) {
                if (set != null)
                    set.freeze(true);
            }
        }
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "definitions");
        if (constraintSets != null && !constraintSets.isEmpty()) {
            XNode wrapper = node.makeChild("constraintSets");
            for (ConstraintSetDsl set : constraintSets) {
                if (set != null)
                    wrapper.appendChild(set.toNode());
            }
        }
        return node;
    }

    public ConstraintDefinitionsDsl cloneInstance() {
        ConstraintDefinitionsDsl copy = new ConstraintDefinitionsDsl();
        copyTo(copy);
        if (constraintSets == null) {
            copy.setConstraintSets(null);
        } else {
            List<ConstraintSetDsl> clonedSets = new ArrayList<>(constraintSets.size());
            for (ConstraintSetDsl set : constraintSets)
                clonedSets.add(set == null ? null : set.cloneInstance());
            copy.setConstraintSets(clonedSets);
        }
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintDefinitionsDsl[constraintSets=" + constraintSets.size() + "]";
    }
}
