//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    
    import java.util.Map;

    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiUsageAggregateOutputBean {

    
        private String _id;

    
        @PropMeta(propId=1)
    
        public String getId(){
            return _id;
        }

        public void setId(String value){
            this._id = value;
        }


        private String _userId;

    
        @PropMeta(propId=2)
    
        public String getUserId(){
            return _userId;
        }

        public void setUserId(String value){
            this._userId = value;
        }


        private String _accountKey;

    
        @PropMeta(propId=3)
    
        public String getAccountKey(){
            return _accountKey;
        }

        public void setAccountKey(String value){
            this._accountKey = value;
        }


        private String _model;

    
        @PropMeta(propId=4)
    
        public String getModel(){
            return _model;
        }

        public void setModel(String value){
            this._model = value;
        }


        private java.sql.Timestamp _windowStart;

    
        @PropMeta(propId=5)
    
        public java.sql.Timestamp getWindowStart(){
            return _windowStart;
        }

        public void setWindowStart(java.sql.Timestamp value){
            this._windowStart = value;
        }


        private Long _promptTokens;

    
        @PropMeta(propId=6)
    
        public Long getPromptTokens(){
            return _promptTokens;
        }

        public void setPromptTokens(Long value){
            this._promptTokens = value;
        }


        private Long _completionTokens;

    
        @PropMeta(propId=7)
    
        public Long getCompletionTokens(){
            return _completionTokens;
        }

        public void setCompletionTokens(Long value){
            this._completionTokens = value;
        }


        private Long _totalTokens;

    
        @PropMeta(propId=8)
    
        public Long getTotalTokens(){
            return _totalTokens;
        }

        public void setTotalTokens(Long value){
            this._totalTokens = value;
        }


        private Long _requestCount;

    
        @PropMeta(propId=9)
    
        public Long getRequestCount(){
            return _requestCount;
        }

        public void setRequestCount(Long value){
            this._requestCount = value;
        }


        private Integer _version;

    
        @PropMeta(propId=10)
    
        public Integer getVersion(){
            return _version;
        }

        public void setVersion(Integer value){
            this._version = value;
        }


        private String _createdBy;

    
        @PropMeta(propId=11)
    
        public String getCreatedBy(){
            return _createdBy;
        }

        public void setCreatedBy(String value){
            this._createdBy = value;
        }


        private java.sql.Timestamp _createTime;

    
        @PropMeta(propId=12)
    
        public java.sql.Timestamp getCreateTime(){
            return _createTime;
        }

        public void setCreateTime(java.sql.Timestamp value){
            this._createTime = value;
        }


        private String _updatedBy;

    
        @PropMeta(propId=13)
    
        public String getUpdatedBy(){
            return _updatedBy;
        }

        public void setUpdatedBy(String value){
            this._updatedBy = value;
        }


        private java.sql.Timestamp _updateTime;

    
        @PropMeta(propId=14)
    
        public java.sql.Timestamp getUpdateTime(){
            return _updateTime;
        }

        public void setUpdateTime(java.sql.Timestamp value){
            this._updateTime = value;
        }


        private Long _costCredit;

    
        @PropMeta(propId=15)
    
        public Long getCostCredit(){
            return _costCredit;
        }

        public void setCostCredit(Long value){
            this._costCredit = value;
        }


    }
