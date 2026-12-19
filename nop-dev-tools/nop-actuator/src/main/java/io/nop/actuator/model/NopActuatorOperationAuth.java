/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Authorization metadata of one operation (design §7.7). {@code permissionSets} keeps the AND-groups of
 * the source {@code MultiCsvSet}: each entry is one OR-set, the outer list is an AND.
 */
@DataBean
public class NopActuatorOperationAuth {
    private boolean publicAccess;
    private List<String> roles = new ArrayList<>();
    private List<List<String>> permissionSets = new ArrayList<>();
    private boolean skipWhenNoAuth;

    public boolean isPublicAccess() {
        return publicAccess;
    }

    public void setPublicAccess(boolean publicAccess) {
        this.publicAccess = publicAccess;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles == null ? new ArrayList<>() : roles;
    }

    public List<List<String>> getPermissionSets() {
        return permissionSets;
    }

    public void setPermissionSets(List<List<String>> permissionSets) {
        this.permissionSets = permissionSets == null ? new ArrayList<>() : permissionSets;
    }

    public boolean isSkipWhenNoAuth() {
        return skipWhenNoAuth;
    }

    public void setSkipWhenNoAuth(boolean skipWhenNoAuth) {
        this.skipWhenNoAuth = skipWhenNoAuth;
    }
}
