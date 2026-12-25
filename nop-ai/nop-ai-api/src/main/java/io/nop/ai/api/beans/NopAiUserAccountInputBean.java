//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiUserAccountInputBean extends CrudInputBase {

    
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


        private String _provider;

    
        @PropMeta(propId=3)
    
        public String getProvider(){
            return _provider;
        }

        public void setProvider(String value){
            this._provider = value;
        }


        private String _modelClass;

    
        @PropMeta(propId=4)
    
        public String getModelClass(){
            return _modelClass;
        }

        public void setModelClass(String value){
            this._modelClass = value;
        }


        private String _model;

    
        @PropMeta(propId=5)
    
        public String getModel(){
            return _model;
        }

        public void setModel(String value){
            this._model = value;
        }


        private String _accountKey;

    
        @PropMeta(propId=6)
    
        public String getAccountKey(){
            return _accountKey;
        }

        public void setAccountKey(String value){
            this._accountKey = value;
        }


        private String _accountBaseUrl;

    
        @PropMeta(propId=7)
    
        public String getAccountBaseUrl(){
            return _accountBaseUrl;
        }

        public void setAccountBaseUrl(String value){
            this._accountBaseUrl = value;
        }


        private Integer _priority;

    
        @PropMeta(propId=8)
    
        public Integer getPriority(){
            return _priority;
        }

        public void setPriority(Integer value){
            this._priority = value;
        }


        private Boolean _enabled;

    
        @PropMeta(propId=9)
    
        public Boolean getEnabled(){
            return _enabled;
        }

        public void setEnabled(Boolean value){
            this._enabled = value;
        }


    }
