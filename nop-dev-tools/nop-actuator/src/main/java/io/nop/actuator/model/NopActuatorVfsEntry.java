/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * One VFS child entry (design §7.8). {@code size}/{@code lastModified} are null unless stat was requested.
 */
@DataBean
public class NopActuatorVfsEntry {
    private String name;
    private String path;
    private boolean directory;
    private boolean exists;
    private String resolvedPath;
    private NopActuatorLayerRef layer;
    private Long size;
    private Long lastModified;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public boolean isDirectory() {
        return directory;
    }

    public void setDirectory(boolean directory) {
        this.directory = directory;
    }

    public boolean isExists() {
        return exists;
    }

    public void setExists(boolean exists) {
        this.exists = exists;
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

    public Long getSize() {
        return size;
    }

    public void setSize(Long size) {
        this.size = size;
    }

    public Long getLastModified() {
        return lastModified;
    }

    public void setLastModified(Long lastModified) {
        this.lastModified = lastModified;
    }
}
