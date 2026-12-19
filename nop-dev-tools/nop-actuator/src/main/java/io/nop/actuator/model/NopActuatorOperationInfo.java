/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * One GraphQL operation with its arguments and authorization metadata (design §7.7).
 */
@DataBean
public class NopActuatorOperationInfo {
    private String operationType;
    private String name;
    private String bizObjName;
    private String actionName;
    private String description;
    private String returnType;
    private List<NopActuatorOperationArg> args = new ArrayList<>();
    private NopActuatorOperationAuth auth;

    public String getOperationType() {
        return operationType;
    }

    public void setOperationType(String operationType) {
        this.operationType = operationType;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getBizObjName() {
        return bizObjName;
    }

    public void setBizObjName(String bizObjName) {
        this.bizObjName = bizObjName;
    }

    public String getActionName() {
        return actionName;
    }

    public void setActionName(String actionName) {
        this.actionName = actionName;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getReturnType() {
        return returnType;
    }

    public void setReturnType(String returnType) {
        this.returnType = returnType;
    }

    public List<NopActuatorOperationArg> getArgs() {
        return args;
    }

    public void setArgs(List<NopActuatorOperationArg> args) {
        this.args = args == null ? new ArrayList<>() : args;
    }

    public NopActuatorOperationAuth getAuth() {
        return auth;
    }

    public void setAuth(NopActuatorOperationAuth auth) {
        this.auth = auth;
    }
}
