/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.auth.IUserContext;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Minimal user context fixture for container tests: an identity plus roles, no persistence and no login.
 */
public class TestUserContext implements IUserContext {
    private String userId;
    private String userName;
    private String tenantId;
    private String sessionId;
    private String locale;
    private String timeZone;
    private String deptId;
    private String deptName;
    private String openId;
    private String nickName;
    private String primaryRole;
    private String accessToken;
    private String refreshToken;
    private long lastAccessTime;
    private boolean dirty;
    private final Set<String> roles = new LinkedHashSet<>();
    private final Map<String, Object> attrs = new LinkedHashMap<>();

    public TestUserContext(String userId, String... roles) {
        this.userId = userId;
        this.userName = userId;
        for (String role : roles) {
            this.roles.add(role);
        }
    }

    @Override
    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    @Override
    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    @Override
    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    @Override
    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    @Override
    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    @Override
    public String getDeptId() {
        return deptId;
    }

    public void setDeptId(String deptId) {
        this.deptId = deptId;
    }

    @Override
    public String getDeptName() {
        return deptName;
    }

    public void setDeptName(String deptName) {
        this.deptName = deptName;
    }

    @Override
    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    @Override
    public String getOpenId() {
        return openId;
    }

    public void setOpenId(String openId) {
        this.openId = openId;
    }

    @Override
    public String getNickName() {
        return nickName;
    }

    public void setNickName(String nickName) {
        this.nickName = nickName;
    }

    @Override
    public String getPrimaryRole() {
        return primaryRole;
    }

    public void setPrimaryRole(String primaryRole) {
        this.primaryRole = primaryRole;
    }

    @Override
    public boolean isUserInRole(String roleId) {
        return roles.contains(roleId);
    }

    @Override
    public boolean isUserInAnyRole(Collection<String> roleIds) {
        for (String roleId : roleIds) {
            if (roles.contains(roleId))
                return true;
        }
        return false;
    }

    @Override
    public Set<String> getRoles() {
        return roles;
    }

    @Override
    public void addRole(String roleId) {
        roles.add(roleId);
    }

    @Override
    public void removeRole(String roleId) {
        roles.remove(roleId);
    }

    @Override
    public String getAccessToken() {
        return accessToken;
    }

    @Override
    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    @Override
    public String getRefreshToken() {
        return refreshToken;
    }

    @Override
    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    @Override
    public long getLastAccessTime() {
        return lastAccessTime;
    }

    @Override
    public void setLastAccessTime(long lastAccessTime) {
        this.lastAccessTime = lastAccessTime;
    }

    @Override
    public Map<String, Object> getAttrs() {
        return attrs;
    }

    @Override
    public Object getAttr(String name) {
        return attrs.get(name);
    }

    @Override
    public void setAttr(String name, Object value) {
        attrs.put(name, value);
    }

    @Override
    public boolean dirty() {
        return dirty;
    }

    @Override
    public void clearDirty() {
        dirty = false;
    }

    @Override
    public void markDirty() {
        dirty = true;
    }
}
