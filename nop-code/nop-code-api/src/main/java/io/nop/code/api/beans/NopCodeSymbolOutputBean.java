//__XGEN_FORCE_OVERRIDE__
    package io.nop.code.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    
    import java.util.Map;

    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopCodeSymbolOutputBean {

    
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


        private String _fileId;

    
        @PropMeta(propId=3)
    
        public String getFileId(){
            return _fileId;
        }

        public void setFileId(String value){
            this._fileId = value;
        }


        private String _query;

    
        public String getQuery(){
            return _query;
        }

        public void setQuery(String value){
            this._query = value;
        }


        private String _kind;

    
        @PropMeta(propId=4)
    
        public String getKind(){
            return _kind;
        }

        public void setKind(String value){
            this._kind = value;
        }


        private String _kind_label;

    
        public String getKind_label(){
            return _kind_label;
        }

        public void setKind_label(String value){
            this._kind_label = value;
        }


        private String _packageName;

    
        public String getPackageName(){
            return _packageName;
        }

        public void setPackageName(String value){
            this._packageName = value;
        }


        private String _name;

    
        @PropMeta(propId=5)
    
        public String getName(){
            return _name;
        }

        public void setName(String value){
            this._name = value;
        }


        private String _qualifiedName;

    
        @PropMeta(propId=6)
    
        public String getQualifiedName(){
            return _qualifiedName;
        }

        public void setQualifiedName(String value){
            this._qualifiedName = value;
        }


        private String _accessModifier;

    
        @PropMeta(propId=7)
    
        public String getAccessModifier(){
            return _accessModifier;
        }

        public void setAccessModifier(String value){
            this._accessModifier = value;
        }


        private String _accessModifier_label;

    
        public String getAccessModifier_label(){
            return _accessModifier_label;
        }

        public void setAccessModifier_label(String value){
            this._accessModifier_label = value;
        }


        private Boolean _deprecated;

    
        @PropMeta(propId=8)
    
        public Boolean getDeprecated(){
            return _deprecated;
        }

        public void setDeprecated(Boolean value){
            this._deprecated = value;
        }


        private String _documentation;

    
        @PropMeta(propId=9)
    
        public String getDocumentation(){
            return _documentation;
        }

        public void setDocumentation(String value){
            this._documentation = value;
        }


        private Integer _line;

    
        @PropMeta(propId=10)
    
        public Integer getLine(){
            return _line;
        }

        public void setLine(Integer value){
            this._line = value;
        }


        private Integer _column;

    
        @PropMeta(propId=11)
    
        public Integer getColumn(){
            return _column;
        }

        public void setColumn(Integer value){
            this._column = value;
        }


        private Integer _endLine;

    
        @PropMeta(propId=12)
    
        public Integer getEndLine(){
            return _endLine;
        }

        public void setEndLine(Integer value){
            this._endLine = value;
        }


        private Integer _endColumn;

    
        @PropMeta(propId=13)
    
        public Integer getEndColumn(){
            return _endColumn;
        }

        public void setEndColumn(Integer value){
            this._endColumn = value;
        }


        private String _parentId;

    
        @PropMeta(propId=15)
    
        public String getParentId(){
            return _parentId;
        }

        public void setParentId(String value){
            this._parentId = value;
        }


        private String _declaringSymbolId;

    
        @PropMeta(propId=16)
    
        public String getDeclaringSymbolId(){
            return _declaringSymbolId;
        }

        public void setDeclaringSymbolId(String value){
            this._declaringSymbolId = value;
        }


        private String _superClassName;

    
        @PropMeta(propId=17)
    
        public String getSuperClassName(){
            return _superClassName;
        }

        public void setSuperClassName(String value){
            this._superClassName = value;
        }


        private Integer _modifiers;

    
        @PropMeta(propId=18)
    
        public Integer getModifiers(){
            return _modifiers;
        }

        public void setModifiers(Integer value){
            this._modifiers = value;
        }


        private String _signature;

    
        @PropMeta(propId=19)
    
        public String getSignature(){
            return _signature;
        }

        public void setSignature(String value){
            this._signature = value;
        }


        private String _returnType;

    
        @PropMeta(propId=20)
    
        public String getReturnType(){
            return _returnType;
        }

        public void setReturnType(String value){
            this._returnType = value;
        }


        private String _fieldType;

    
        @PropMeta(propId=21)
    
        public String getFieldType(){
            return _fieldType;
        }

        public void setFieldType(String value){
            this._fieldType = value;
        }


        private String _extData;

    
        @PropMeta(propId=22)
    
        public String getExtData(){
            return _extData;
        }

        public void setExtData(String value){
            this._extData = value;
        }


        private String _rawReturnType;

    
        @PropMeta(propId=23)
    
        public String getRawReturnType(){
            return _rawReturnType;
        }

        public void setRawReturnType(String value){
            this._rawReturnType = value;
        }


        private String _rawFieldType;

    
        @PropMeta(propId=24)
    
        public String getRawFieldType(){
            return _rawFieldType;
        }

        public void setRawFieldType(String value){
            this._rawFieldType = value;
        }


        private String _filePath;

    
        @PropMeta(propId=25)
    
        public String getFilePath(){
            return _filePath;
        }

        public void setFilePath(String value){
            this._filePath = value;
        }


        private String _language;

    
        @PropMeta(propId=26)
    
        public String getLanguage(){
            return _language;
        }

        public void setLanguage(String value){
            this._language = value;
        }


        private Boolean _isExported;

    
        @PropMeta(propId=27)
    
        public Boolean getIsExported(){
            return _isExported;
        }

        public void setIsExported(Boolean value){
            this._isExported = value;
        }


        private Boolean _isAsync;

    
        @PropMeta(propId=28)
    
        public Boolean getIsAsync(){
            return _isAsync;
        }

        public void setIsAsync(Boolean value){
            this._isAsync = value;
        }


        private String _typeParameters;

    
        @PropMeta(propId=29)
    
        public String getTypeParameters(){
            return _typeParameters;
        }

        public void setTypeParameters(String value){
            this._typeParameters = value;
        }


        private String _symbolKey;

    
        @PropMeta(propId=30)
    
        public String getSymbolKey(){
            return _symbolKey;
        }

        public void setSymbolKey(String value){
            this._symbolKey = value;
        }


        private Integer _symbolKeyVersion;

    
        @PropMeta(propId=31)
    
        public Integer getSymbolKeyVersion(){
            return _symbolKeyVersion;
        }

        public void setSymbolKeyVersion(Integer value){
            this._symbolKeyVersion = value;
        }


        private String _legacyId;

    
        @PropMeta(propId=32)
    
        public String getLegacyId(){
            return _legacyId;
        }

        public void setLegacyId(String value){
            this._legacyId = value;
        }


        private Map<String,Object> _index;

        public Map<String,Object> getIndex(){
            return _index;
        }

        public void setIndex(Map<String,Object> value){
            this._index = value;
        }


        private Map<String,Object> _file;

        public Map<String,Object> getFile(){
            return _file;
        }

        public void setFile(Map<String,Object> value){
            this._file = value;
        }


        private Map<String,Object> _parent;

        public Map<String,Object> getParent(){
            return _parent;
        }

        public void setParent(Map<String,Object> value){
            this._parent = value;
        }


        private Map<String,Object> _declaringSymbol;

        public Map<String,Object> getDeclaringSymbol(){
            return _declaringSymbol;
        }

        public void setDeclaringSymbol(Map<String,Object> value){
            this._declaringSymbol = value;
        }


    }
