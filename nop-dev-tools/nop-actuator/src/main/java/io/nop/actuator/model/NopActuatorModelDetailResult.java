/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Result of the model endpoint (design §7.3): source metadata plus an optional bounded content view.
 */
@DataBean
public class NopActuatorModelDetailResult {
    private NopActuatorResultMeta meta;
    private String path;
    private boolean exists;
    private String resolvedPath;
    private NopActuatorLayerRef layer;
    private String modelType;
    private String fileType;
    private String xdefPath;
    private long size;
    private long lastModified;
    private boolean tracked;
    private Long dependencyVersion;
    private NopActuatorErrorInfo loadError;
    private NopActuatorContent content;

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

    public String getModelType() {
        return modelType;
    }

    public void setModelType(String modelType) {
        this.modelType = modelType;
    }

    public String getFileType() {
        return fileType;
    }

    public void setFileType(String fileType) {
        this.fileType = fileType;
    }

    public String getXdefPath() {
        return xdefPath;
    }

    public void setXdefPath(String xdefPath) {
        this.xdefPath = xdefPath;
    }

    public long getSize() {
        return size;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public long getLastModified() {
        return lastModified;
    }

    public void setLastModified(long lastModified) {
        this.lastModified = lastModified;
    }

    public boolean isTracked() {
        return tracked;
    }

    public void setTracked(boolean tracked) {
        this.tracked = tracked;
    }

    public Long getDependencyVersion() {
        return dependencyVersion;
    }

    public void setDependencyVersion(Long dependencyVersion) {
        this.dependencyVersion = dependencyVersion;
    }

    public NopActuatorErrorInfo getLoadError() {
        return loadError;
    }

    public void setLoadError(NopActuatorErrorInfo loadError) {
        this.loadError = loadError;
    }

    public NopActuatorContent getContent() {
        return content;
    }

    public void setContent(NopActuatorContent content) {
        this.content = content;
    }
}
