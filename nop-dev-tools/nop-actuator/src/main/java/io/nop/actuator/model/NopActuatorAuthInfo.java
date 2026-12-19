/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Authorization capability flags visible to an already authorized administrator (design §7.1).
 */
@DataBean
public class NopActuatorAuthInfo {
    private boolean userContextPresent;
    private boolean actionAuthCheckerPresent;
    private List<String> adminRoles = new ArrayList<>();

    public boolean isUserContextPresent() {
        return userContextPresent;
    }

    public void setUserContextPresent(boolean userContextPresent) {
        this.userContextPresent = userContextPresent;
    }

    public boolean isActionAuthCheckerPresent() {
        return actionAuthCheckerPresent;
    }

    public void setActionAuthCheckerPresent(boolean actionAuthCheckerPresent) {
        this.actionAuthCheckerPresent = actionAuthCheckerPresent;
    }

    public List<String> getAdminRoles() {
        return adminRoles;
    }

    public void setAdminRoles(List<String> adminRoles) {
        this.adminRoles = adminRoles == null ? new ArrayList<>() : adminRoles;
    }
}
