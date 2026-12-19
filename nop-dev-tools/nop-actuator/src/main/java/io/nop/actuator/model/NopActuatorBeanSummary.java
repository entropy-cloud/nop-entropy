/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * One enabled IoC bean without its property values (design §7.4). {@code resolved=false} means the
 * container listed the id but had no bean definition for it.
 */
@DataBean
public class NopActuatorBeanSummary {
    private String id;
    private List<String> names = new ArrayList<>();
    private String scope;
    private List<String> beanTypes = new ArrayList<>();
    private String location;
    private boolean resolved;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public List<String> getNames() {
        return names;
    }

    public void setNames(List<String> names) {
        this.names = names == null ? new ArrayList<>() : names;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public List<String> getBeanTypes() {
        return beanTypes;
    }

    public void setBeanTypes(List<String> beanTypes) {
        this.beanTypes = beanTypes == null ? new ArrayList<>() : beanTypes;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public boolean isResolved() {
        return resolved;
    }

    public void setResolved(boolean resolved) {
        this.resolved = resolved;
    }
}
