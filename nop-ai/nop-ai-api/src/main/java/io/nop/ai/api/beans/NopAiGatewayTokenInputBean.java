//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiGatewayTokenInputBean extends CrudInputBase {

    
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


        private String _quotaUnit;

    
        @PropMeta(propId=13)
    
        public String getQuotaUnit(){
            return _quotaUnit;
        }

        public void setQuotaUnit(String value){
            this._quotaUnit = value;
        }


    }
