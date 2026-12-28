/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Authoring DTO for the {@code <fact>} declaration node
 * ({@code /nop/schema/constraint/constraint-fact.xdef}): declares a fact resolved via the
 * {@code IFactResolver} at runtime. {@code argTypes} is a comma separated type list; async facts
 * return UNKNOWN on timeout (runtime behavior is roadmap WI3).
 */
public class ConstraintFactDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String name;
    private List<String> argTypes = new ArrayList<>();
    private String resultType;
    private boolean async;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public List<String> getArgTypes() {
        return argTypes;
    }

    public void setArgTypes(List<String> argTypes) {
        checkAllowChange();
        this.argTypes = argTypes == null ? new ArrayList<>() : new ArrayList<>(argTypes);
    }

    public String getResultType() {
        return resultType;
    }

    public void setResultType(String resultType) {
        checkAllowChange();
        this.resultType = resultType;
    }

    public boolean isAsync() {
        return async;
    }

    public void setAsync(boolean async) {
        checkAllowChange();
        this.async = async;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "fact");
        if (name != null)
            node.setAttr("name", name);
        if (argTypes != null && !argTypes.isEmpty())
            node.setAttr("argTypes", String.join(",", argTypes));
        if (resultType != null)
            node.setAttr("resultType", resultType);
        if (async)
            node.setAttr("async", true);
        return node;
    }

    public ConstraintFactDsl cloneInstance() {
        ConstraintFactDsl copy = new ConstraintFactDsl();
        copyTo(copy);
        copy.setName(name);
        copy.setArgTypes(argTypes);
        copy.setResultType(resultType);
        copy.setAsync(async);
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintFactDsl[name=" + name + ", argTypes=" + argTypes + ", resultType=" + resultType + "]";
    }
}
