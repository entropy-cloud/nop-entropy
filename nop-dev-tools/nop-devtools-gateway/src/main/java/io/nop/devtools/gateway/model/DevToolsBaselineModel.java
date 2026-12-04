/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.List;

/**
 * DevTools 视觉基线模型（plan 2598 WI2）。由 {@code xdef:bean-package} +
 * {@code xdef:name} 约定生成，xdef canonical 定义见
 * {@code _vfs/nop/schema/devtools/baseline.xdef}。
 *
 * <p>字段对齐 nop-chaos-flux {@code packages/nop-debugger/protocol/visual-baseline.schema.json}（v1 冻结）。
 */
@DataBean
public class DevToolsBaselineModel {
    private String key;
    private String imageRef;
    private Double createdAt;
    private String schemaFingerprint;
    private BaselineViewportModel viewport;
    private List<BaselineIgnoreRegionModel> ignoreRegions;

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getImageRef() {
        return imageRef;
    }

    public void setImageRef(String imageRef) {
        this.imageRef = imageRef;
    }

    public Double getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Double createdAt) {
        this.createdAt = createdAt;
    }

    public String getSchemaFingerprint() {
        return schemaFingerprint;
    }

    public void setSchemaFingerprint(String schemaFingerprint) {
        this.schemaFingerprint = schemaFingerprint;
    }

    public BaselineViewportModel getViewport() {
        return viewport;
    }

    public void setViewport(BaselineViewportModel viewport) {
        this.viewport = viewport;
    }

    public List<BaselineIgnoreRegionModel> getIgnoreRegions() {
        return ignoreRegions;
    }

    public void setIgnoreRegions(List<BaselineIgnoreRegionModel> ignoreRegions) {
        this.ignoreRegions = ignoreRegions;
    }

    @DataBean
    public static class BaselineViewportModel {
        private Integer width;
        private Integer height;

        public Integer getWidth() {
            return width;
        }

        public void setWidth(Integer width) {
            this.width = width;
        }

        public Integer getHeight() {
            return height;
        }

        public void setHeight(Integer height) {
            this.height = height;
        }
    }

    @DataBean
    public static class BaselineIgnoreRegionModel {
        private String reason;
        private String cid;
        private BaselineRectModel rect;

        public String getReason() {
            return reason;
        }

        public void setReason(String reason) {
            this.reason = reason;
        }

        public String getCid() {
            return cid;
        }

        public void setCid(String cid) {
            this.cid = cid;
        }

        public BaselineRectModel getRect() {
            return rect;
        }

        public void setRect(BaselineRectModel rect) {
            this.rect = rect;
        }
    }

    /** schema-aware ignore region 的像素矩形（canonical visual-baseline.schema.json）。 */
    @DataBean
    public static class BaselineRectModel {
        private Double x;
        private Double y;
        private Double width;
        private Double height;

        public Double getX() {
            return x;
        }

        public void setX(Double x) {
            this.x = x;
        }

        public Double getY() {
            return y;
        }

        public void setY(Double y) {
            this.y = y;
        }

        public Double getWidth() {
            return width;
        }

        public void setWidth(Double width) {
            this.width = width;
        }

        public Double getHeight() {
            return height;
        }

        public void setHeight(Double height) {
            this.height = height;
        }
    }

}
