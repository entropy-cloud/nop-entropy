/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.List;

/**
 * xdef-bound authoring DTO for the projection model entry file
 * {@code /nop/schema/projection/projection-model.xdef} (root element {@code <projectionModel>}).
 *
 * <p>This is the authoring surface cached by the XDSL registry — not the canonical plan. The
 * model declares the source/target types plus named sub-node containers for params and computed
 * fields. The canonical counterpart is {@code io.nop.constraint.projection.ProjectionModel},
 * produced by {@code ProjectionModelCompiler} (roadmap WI9). See
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 5.</p>
 */
public class ProjectionDslModel extends AbstractComponentModel {

    private String sourceType;
    private String targetType;

    private List<ConstraintParamDsl> params = new ArrayList<>();
    private List<ProjectionFieldDsl> fields = new ArrayList<>();

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        checkAllowChange();
        this.sourceType = sourceType;
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        checkAllowChange();
        this.targetType = targetType;
    }

    public List<ConstraintParamDsl> getParams() {
        return params;
    }

    public void setParams(List<ConstraintParamDsl> params) {
        checkAllowChange();
        this.params = params == null ? new ArrayList<>() : new ArrayList<>(params);
    }

    public List<ProjectionFieldDsl> getFields() {
        return fields;
    }

    public void setFields(List<ProjectionFieldDsl> fields) {
        checkAllowChange();
        this.fields = fields == null ? new ArrayList<>() : new ArrayList<>(fields);
    }

    @Override
    public void freeze(boolean cascade) {
        super.freeze(cascade);
        if (cascade) {
            freezeChildren(params);
            freezeChildren(fields);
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
        XNode node = XNode.make(getLocation(), "projectionModel");
        if (sourceType != null)
            node.setAttr("sourceType", sourceType);
        if (targetType != null)
            node.setAttr("targetType", targetType);

        if (params != null && !params.isEmpty()) {
            XNode wrapper = node.makeChild("params");
            for (ConstraintParamDsl param : params) {
                if (param != null)
                    wrapper.appendChild(param.toNode());
            }
        }
        if (fields != null && !fields.isEmpty()) {
            XNode wrapper = node.makeChild("fields");
            for (ProjectionFieldDsl field : fields) {
                if (field != null)
                    wrapper.appendChild(field.toNode());
            }
        }
        return node;
    }

    public ProjectionDslModel cloneInstance() {
        ProjectionDslModel copy = new ProjectionDslModel();
        copyTo(copy);
        copy.setSourceType(sourceType);
        copy.setTargetType(targetType);
        copy.setParams(cloneParams(params));
        copy.setFields(cloneFields(fields));
        return copy;
    }

    private List<ConstraintParamDsl> cloneParams(List<ConstraintParamDsl> list) {
        if (list == null)
            return null;
        List<ConstraintParamDsl> copy = new ArrayList<>(list.size());
        for (ConstraintParamDsl item : list)
            copy.add(item == null ? null : item.cloneInstance());
        return copy;
    }

    private List<ProjectionFieldDsl> cloneFields(List<ProjectionFieldDsl> list) {
        if (list == null)
            return null;
        List<ProjectionFieldDsl> copy = new ArrayList<>(list.size());
        for (ProjectionFieldDsl item : list)
            copy.add(item == null ? null : item.cloneInstance());
        return copy;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ProjectionDslModel[sourceType=");
        sb.append(sourceType).append(", targetType=").append(targetType)
                .append(", params=").append(params == null ? 0 : params.size())
                .append(", fields=").append(fields == null ? 0 : fields.size())
                .append(']');
        return sb.toString();
    }
}
