/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * One registered model type and its supported file types (design §7.2).
 */
@DataBean
public class NopActuatorModelTypeInfo {
    private String modelType;
    private String xdefPath;
    private String xdslFileType;
    private List<String> fileTypes = new ArrayList<>();
    private String primaryLoaderFileType;
    private String primarySaverFileType;
    private boolean supportVersion;
    private String resolveInDir;
    private List<String> transformerNames = new ArrayList<>();

    public String getModelType() {
        return modelType;
    }

    public void setModelType(String modelType) {
        this.modelType = modelType;
    }

    public String getXdefPath() {
        return xdefPath;
    }

    public void setXdefPath(String xdefPath) {
        this.xdefPath = xdefPath;
    }

    public String getXdslFileType() {
        return xdslFileType;
    }

    public void setXdslFileType(String xdslFileType) {
        this.xdslFileType = xdslFileType;
    }

    public List<String> getFileTypes() {
        return fileTypes;
    }

    public void setFileTypes(List<String> fileTypes) {
        this.fileTypes = fileTypes == null ? new ArrayList<>() : fileTypes;
    }

    public String getPrimaryLoaderFileType() {
        return primaryLoaderFileType;
    }

    public void setPrimaryLoaderFileType(String primaryLoaderFileType) {
        this.primaryLoaderFileType = primaryLoaderFileType;
    }

    public String getPrimarySaverFileType() {
        return primarySaverFileType;
    }

    public void setPrimarySaverFileType(String primarySaverFileType) {
        this.primarySaverFileType = primarySaverFileType;
    }

    public boolean isSupportVersion() {
        return supportVersion;
    }

    public void setSupportVersion(boolean supportVersion) {
        this.supportVersion = supportVersion;
    }

    public String getResolveInDir() {
        return resolveInDir;
    }

    public void setResolveInDir(String resolveInDir) {
        this.resolveInDir = resolveInDir;
    }

    public List<String> getTransformerNames() {
        return transformerNames;
    }

    public void setTransformerNames(List<String> transformerNames) {
        this.transformerNames = transformerNames == null ? new ArrayList<>() : transformerNames;
    }
}
