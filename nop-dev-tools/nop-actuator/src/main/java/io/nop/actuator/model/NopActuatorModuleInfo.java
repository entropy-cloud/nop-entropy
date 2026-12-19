/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Identity of the actuator module as seen at runtime (design §7.1).
 */
@DataBean
public class NopActuatorModuleInfo {
    private String moduleId;
    private String moduleName;
    private String version;
    private boolean classpathPresent;

    public String getModuleId() {
        return moduleId;
    }

    public void setModuleId(String moduleId) {
        this.moduleId = moduleId;
    }

    public String getModuleName() {
        return moduleName;
    }

    public void setModuleName(String moduleName) {
        this.moduleName = moduleName;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public boolean isClasspathPresent() {
        return classpathPresent;
    }

    public void setClasspathPresent(boolean classpathPresent) {
        this.classpathPresent = classpathPresent;
    }
}
