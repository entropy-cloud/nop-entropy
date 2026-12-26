//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    
    import java.util.Map;

    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiGatewayTokenOutputBean {

    
        private String _id;

    
        @PropMeta(propId=1)
    
        public String getId(){
            return _id;
        }

        public void setId(String value){
            this._id = value;
        }


        private String _tokenHash;

    
        @PropMeta(propId=2)
    
        public String getTokenHash(){
            return _tokenHash;
        }

        public void setTokenHash(String value){
            this._tokenHash = value;
        }


        private String _userId;

    
        @PropMeta(propId=3)
    
        public String getUserId(){
            return _userId;
        }

        public void setUserId(String value){
            this._userId = value;
        }


        private String _scope;

    
        @PropMeta(propId=4)
    
        public String getScope(){
            return _scope;
        }

        public void setScope(String value){
            this._scope = value;
        }


        private java.sql.Timestamp _expireTime;

    
        @PropMeta(propId=5)
    
        public java.sql.Timestamp getExpireTime(){
            return _expireTime;
        }

        public void setExpireTime(java.sql.Timestamp value){
            this._expireTime = value;
        }


        private Long _quotaLimit;

    
        @PropMeta(propId=6)
    
        public Long getQuotaLimit(){
            return _quotaLimit;
        }

        public void setQuotaLimit(Long value){
            this._quotaLimit = value;
        }


        private Boolean _enabled;

    
        @PropMeta(propId=7)
    
        public Boolean getEnabled(){
            return _enabled;
        }

        public void setEnabled(Boolean value){
            this._enabled = value;
        }


        private Integer _version;

    
        @PropMeta(propId=8)
    
        public Integer getVersion(){
            return _version;
        }

        public void setVersion(Integer value){
            this._version = value;
        }


        private String _createdBy;

    
        @PropMeta(propId=9)
    
        public String getCreatedBy(){
            return _createdBy;
        }

        public void setCreatedBy(String value){
            this._createdBy = value;
        }


        private java.sql.Timestamp _createTime;

    
        @PropMeta(propId=10)
    
        public java.sql.Timestamp getCreateTime(){
            return _createTime;
        }

        public void setCreateTime(java.sql.Timestamp value){
            this._createTime = value;
        }


        private String _updatedBy;

    
        @PropMeta(propId=11)
    
        public String getUpdatedBy(){
            return _updatedBy;
        }

        public void setUpdatedBy(String value){
            this._updatedBy = value;
        }


        private java.sql.Timestamp _updateTime;

    
        @PropMeta(propId=12)
    
        public java.sql.Timestamp getUpdateTime(){
            return _updateTime;
        }

        public void setUpdateTime(java.sql.Timestamp value){
            this._updateTime = value;
        }


        private String _quotaUnit;

    
        @PropMeta(propId=13)
    
        public String getQuotaUnit(){
            return _quotaUnit;
        }

        public void setQuotaUnit(String value){
            this._quotaUnit = value;
        }


    }
