/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Which VFS layer a resource comes from (design §6.4). The kind is one of base/delta/tenant/in-memory/unknown;
 * the id is the layer or tenant id when the kind carries one.
 */
@DataBean
public class NopActuatorLayerRef {
    private String kind;
    private String id;

    public NopActuatorLayerRef() {
    }

    public NopActuatorLayerRef(String kind, String id) {
        this.kind = kind;
        this.id = id;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
