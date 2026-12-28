/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

/**
 * Authoring DTO for a single {@code <arg>} node of a {@code <ref set="...">} rule: one named
 * argument whose value is the expression source text. Argument existence and matching against the
 * referenced constraint set params are compiler checks (roadmap WI2).
 */
public class RefArgsDsl extends AbstractComponentModel implements ConstraintDslNode {

    private String name;
    private String body;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        checkAllowChange();
        this.body = body;
    }

    public XNode toNode() {
        XNode node = XNode.make(getLocation(), "arg");
        if (name != null)
            node.setAttr("name", name);
        if (body != null)
            node.content(body);
        return node;
    }

    public RefArgsDsl cloneInstance() {
        RefArgsDsl copy = new RefArgsDsl();
        copyTo(copy);
        copy.setName(name);
        copy.setBody(body);
        return copy;
    }

    @Override
    public String toString() {
        return "RefArgsDsl[name=" + name + ", body=" + body + "]";
    }
}
