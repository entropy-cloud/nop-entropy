/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for the {@code <param>} declaration node
 * ({@code /nop/schema/constraint/constraint-param.xdef}): a named, typed parameter with an
 * optional default value.
 *
 * <p>Field-level authoring surface (roadmap WI2); semantic validation happens in the compiler.
 * See {@code ai-dev/design/nop-constraint/03-dsl-and-xdef.md} section 2.</p>
 */
public class ConstraintParamDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String name;
    private String type;
    private boolean required;
    private String defaultValue;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        checkAllowChange();
        this.type = type;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        checkAllowChange();
        this.required = required;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public void setDefaultValue(String defaultValue) {
        checkAllowChange();
        this.defaultValue = defaultValue;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "param");
        if (name != null)
            node.setAttr("name", name);
        if (type != null)
            node.setAttr("type", type);
        if (required)
            node.setAttr("required", true);
        if (defaultValue != null)
            node.setAttr("defaultValue", defaultValue);
        return node;
    }

    public ConstraintParamDsl cloneInstance() {
        ConstraintParamDsl copy = new ConstraintParamDsl();
        copyTo(copy);
        copy.setName(name);
        copy.setType(type);
        copy.setRequired(required);
        copy.setDefaultValue(defaultValue);
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintParamDsl[name=" + name + ", type=" + type + ", required=" + required + "]";
    }
}
