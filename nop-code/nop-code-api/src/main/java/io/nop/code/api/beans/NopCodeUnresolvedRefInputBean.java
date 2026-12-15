//__XGEN_FORCE_OVERRIDE__
    package io.nop.code.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    import io.nop.api.core.api.CrudInputBase;
    
    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopCodeUnresolvedRefInputBean extends CrudInputBase {

    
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


        private String _fromSymbolId;

    
        @PropMeta(propId=3)
    
        public String getFromSymbolId(){
            return _fromSymbolId;
        }

        public void setFromSymbolId(String value){
            this._fromSymbolId = value;
        }


        private String _fileId;

    
        @PropMeta(propId=4)
    
        public String getFileId(){
            return _fileId;
        }

        public void setFileId(String value){
            this._fileId = value;
        }


        private String _referenceName;

    
        @PropMeta(propId=5)
    
        public String getReferenceName(){
            return _referenceName;
        }

        public void setReferenceName(String value){
            this._referenceName = value;
        }


        private String _referenceKind;

    
        @PropMeta(propId=6)
    
        public String getReferenceKind(){
            return _referenceKind;
        }

        public void setReferenceKind(String value){
            this._referenceKind = value;
        }


        private Integer _line;

    
        @PropMeta(propId=7)
    
        public Integer getLine(){
            return _line;
        }

        public void setLine(Integer value){
            this._line = value;
        }


        private Integer _column;

    
        @PropMeta(propId=8)
    
        public Integer getColumn(){
            return _column;
        }

        public void setColumn(Integer value){
            this._column = value;
        }


        private String _candidates;

    
        @PropMeta(propId=9)
    
        public String getCandidates(){
            return _candidates;
        }

        public void setCandidates(String value){
            this._candidates = value;
        }


        private String _status;

    
        @PropMeta(propId=10)
    
        public String getStatus(){
            return _status;
        }

        public void setStatus(String value){
            this._status = value;
        }


        private String _resolvedTargetId;

    
        @PropMeta(propId=11)
    
        public String getResolvedTargetId(){
            return _resolvedTargetId;
        }

        public void setResolvedTargetId(String value){
            this._resolvedTargetId = value;
        }


        private Integer _attemptCount;

    
        @PropMeta(propId=12)
    
        public Integer getAttemptCount(){
            return _attemptCount;
        }

        public void setAttemptCount(Integer value){
            this._attemptCount = value;
        }


        private java.sql.Timestamp _lastAttemptAt;

    
        @PropMeta(propId=13)
    
        public java.sql.Timestamp getLastAttemptAt(){
            return _lastAttemptAt;
        }

        public void setLastAttemptAt(java.sql.Timestamp value){
            this._lastAttemptAt = value;
        }


    }
