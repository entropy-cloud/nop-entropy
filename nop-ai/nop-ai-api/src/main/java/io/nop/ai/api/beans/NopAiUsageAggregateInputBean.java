//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiUsageAggregateInputBean extends CrudInputBase {

    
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


        private Long _costCredit;

    
        @PropMeta(propId=15)
    
        public Long getCostCredit(){
            return _costCredit;
        }

        public void setCostCredit(Long value){
            this._costCredit = value;
        }


    }
