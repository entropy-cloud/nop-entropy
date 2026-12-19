/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * VFS subtree inventory of model resources (design §7.2). {@code total} is null because the tree would
 * need an unbounded walk to count.
 */
@DataBean
public class NopActuatorModelInventory {
    private String path;
    private int depth;
    private Integer total;
    private List<NopActuatorModelEntry> entries = new ArrayList<>();

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public int getDepth() {
        return depth;
    }

    public void setDepth(int depth) {
        this.depth = depth;
    }

    public Integer getTotal() {
        return total;
    }

    public void setTotal(Integer total) {
        this.total = total;
    }

    public List<NopActuatorModelEntry> getEntries() {
        return entries;
    }

    public void setEntries(List<NopActuatorModelEntry> entries) {
        this.entries = entries == null ? new ArrayList<>() : entries;
    }
}
