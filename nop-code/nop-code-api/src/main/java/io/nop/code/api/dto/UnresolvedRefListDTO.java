package io.nop.code.api.dto;

import java.io.Serializable;
import java.util.List;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class UnresolvedRefListDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    private String indexId;
    private boolean refTablePopulated;
    private List<UnresolvedRefDTO> refs;

    public String getIndexId() {
        return indexId;
    }

    public void setIndexId(String indexId) {
        this.indexId = indexId;
    }

    public boolean isRefTablePopulated() {
        return refTablePopulated;
    }

    public void setRefTablePopulated(boolean refTablePopulated) {
        this.refTablePopulated = refTablePopulated;
    }

    public List<UnresolvedRefDTO> getRefs() {
        return refs;
    }

    public void setRefs(List<UnresolvedRefDTO> refs) {
        this.refs = refs;
    }
}
