//__XGEN_FORCE_OVERRIDE__
    package io.nop.ai.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopAiQuotaWalletInputBean extends CrudInputBase {

    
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


        private String _periodType;

    
        @PropMeta(propId=3)
    
        public String getPeriodType(){
            return _periodType;
        }

        public void setPeriodType(String value){
            this._periodType = value;
        }


        private String _periodStart;

    
        @PropMeta(propId=4)
    
        public String getPeriodStart(){
            return _periodStart;
        }

        public void setPeriodStart(String value){
            this._periodStart = value;
        }


        private Long _creditLimit;

    
        @PropMeta(propId=5)
    
        public Long getCreditLimit(){
            return _creditLimit;
        }

        public void setCreditLimit(Long value){
            this._creditLimit = value;
        }


        private Long _creditUsed;

    
        @PropMeta(propId=6)
    
        public Long getCreditUsed(){
            return _creditUsed;
        }

        public void setCreditUsed(Long value){
            this._creditUsed = value;
        }


    }
