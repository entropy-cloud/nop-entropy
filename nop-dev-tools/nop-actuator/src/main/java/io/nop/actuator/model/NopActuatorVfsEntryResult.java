/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of the vfs endpoint (design §7.8): metadata of the requested path and its bounded children.
 */
@DataBean
public class NopActuatorVfsEntryResult {
    private NopActuatorResultMeta meta;
    private String path;
    private boolean exists;
    private boolean directory;
    private String resolvedPath;
    private NopActuatorLayerRef layer;
    private Integer total;
    private List<NopActuatorVfsEntry> children = new ArrayList<>();

    public NopActuatorResultMeta getMeta() {
        return meta;
    }

    public void setMeta(NopActuatorResultMeta meta) {
        this.meta = meta;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public boolean isExists() {
        return exists;
    }

    public void setExists(boolean exists) {
        this.exists = exists;
    }

    public boolean isDirectory() {
        return directory;
    }

    public void setDirectory(boolean directory) {
        this.directory = directory;
    }

    public String getResolvedPath() {
        return resolvedPath;
    }

    public void setResolvedPath(String resolvedPath) {
        this.resolvedPath = resolvedPath;
    }

    public NopActuatorLayerRef getLayer() {
        return layer;
    }

    public void setLayer(NopActuatorLayerRef layer) {
        this.layer = layer;
    }

    public Integer getTotal() {
        return total;
    }

    public void setTotal(Integer total) {
        this.total = total;
    }

    public List<NopActuatorVfsEntry> getChildren() {
        return children;
    }

    public void setChildren(List<NopActuatorVfsEntry> children) {
        this.children = children == null ? new ArrayList<>() : children;
    }
}
