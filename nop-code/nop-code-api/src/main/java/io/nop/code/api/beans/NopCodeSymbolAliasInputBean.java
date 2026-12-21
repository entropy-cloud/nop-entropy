//__XGEN_FORCE_OVERRIDE__
    package io.nop.code.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopCodeSymbolAliasInputBean extends CrudInputBase {

    
        private String _id;

    
        @PropMeta(propId=1)
    
        public String getId(){
            return _id;
        }

        public void setId(String value){
            this._id = value;
        }


        private String _indexId;

    
        @PropMeta(propId=2)
    
        public String getIndexId(){
            return _indexId;
        }

        public void setIndexId(String value){
            this._indexId = value;
        }


        private String _oldKey;

    
        @PropMeta(propId=3)
    
        public String getOldKey(){
            return _oldKey;
        }

        public void setOldKey(String value){
            this._oldKey = value;
        }


        private String _newKey;

    
        @PropMeta(propId=4)
    
        public String getNewKey(){
            return _newKey;
        }

        public void setNewKey(String value){
            this._newKey = value;
        }


        private String _reason;

    
        @PropMeta(propId=5)
    
        public String getReason(){
            return _reason;
        }

        public void setReason(String value){
            this._reason = value;
        }


        private String _status;

    
        @PropMeta(propId=6)
    
        public String getStatus(){
            return _status;
        }

        public void setStatus(String value){
            this._status = value;
        }


        private String _oldSymbolId;

    
        @PropMeta(propId=7)
    
        public String getOldSymbolId(){
            return _oldSymbolId;
        }

        public void setOldSymbolId(String value){
            this._oldSymbolId = value;
        }


        private String _newSymbolId;

    
        @PropMeta(propId=8)
    
        public String getNewSymbolId(){
            return _newSymbolId;
        }

        public void setNewSymbolId(String value){
            this._newSymbolId = value;
        }


        private java.sql.Timestamp _createdAt;

    
        @PropMeta(propId=9)
    
        public java.sql.Timestamp getCreatedAt(){
            return _createdAt;
        }

        public void setCreatedAt(java.sql.Timestamp value){
            this._createdAt = value;
        }


        private java.sql.Timestamp _validFrom;

    
        @PropMeta(propId=10)
    
        public java.sql.Timestamp getValidFrom(){
            return _validFrom;
        }

        public void setValidFrom(java.sql.Timestamp value){
            this._validFrom = value;
        }


        private java.sql.Timestamp _validTo;

    
        @PropMeta(propId=11)
    
        public java.sql.Timestamp getValidTo(){
            return _validTo;
        }

        public void setValidTo(java.sql.Timestamp value){
            this._validTo = value;
        }


        private java.sql.Timestamp _deletedAt;

    
        @PropMeta(propId=12)
    
        public java.sql.Timestamp getDeletedAt(){
            return _deletedAt;
        }

        public void setDeletedAt(java.sql.Timestamp value){
            this._deletedAt = value;
        }


        private String _deleteReason;

    
        @PropMeta(propId=13)
    
        public String getDeleteReason(){
            return _deleteReason;
        }

        public void setDeleteReason(String value){
            this._deleteReason = value;
        }


    }
