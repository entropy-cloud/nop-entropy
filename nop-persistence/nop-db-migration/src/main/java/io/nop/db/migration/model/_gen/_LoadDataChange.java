package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 批量加载 CSV（v3 WI1）。文件路径是迁移资源空间内的 VFS 路径：
 * relativeToMigrationFile=false 时相对资源根；true 时相对本迁移 XML 所在目录。
 * 路径必须是规范化相对路径：禁止绝对路径、反斜杠、scheme 与 .. 段。
 * 列映射 <column name header index type optional/>：
 * - header=true（缺省）：只按 CSV 表头标签绑定，文件列顺序与列声明顺序都无语义；
 * name 是目标表列，column.header 是来源标签（省略=name，显式空串/重复绑定/重复标签是错误）；
 * 匹配前仅扣除文件起始的一个 UTF-8 BOM，其余标签原样匹配（不 trim、不改大小写）。
 * optional=true 且表头整列不存在时从 INSERT 列清单省略该列，让数据库 DEFAULT 生效。
 * - header=false：每列必须给显式 0-based index，目标列由 name 指定；不得再声明 column.header/optional；
 * 所有数据行字段数必须一致，index 越界是类型化错误。
 * type ∈ STRING|NUMERIC|BOOLEAN|DATE|TIMESTAMP（缺省 STRING）。
 * deleteKey 声明可逆（逗号分隔数据列/表列名），缺省不可逆：
 * 可逆时回滚按 CSV 中该键列的值生成 DELETE 补偿；key 唯一性为作者契约。
 * dryRun="skip|execute"：dry-run 下 skip=不读文件不执行；execute=只校验文件存在、
 * checksum、列映射、类型转换与上限，零插入（迁移级 dry-run 不写账本）。
 * 账本以文件指纹（sha256 + 数据行数 + 字节数）存于 beforeImage JSON 证据子键。
 * maxBytes 默认 64 MiB，maxRows 默认 1,000,000 数据行（不含 header），显式覆盖不得为 0 或负数；
 * 上限在首插前预检。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _LoadDataChange extends io.nop.db.migration.model.DbChangeModel {
    
    /**
     *  
     * xml name: batchSize
     * 
     */
    private int _batchSize  = 1000;
    
    /**
     *  
     * xml name: charset
     * 
     */
    private java.lang.String _charset ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private KeyedList<io.nop.db.migration.model.LoadDataColumnModel> _columns = KeyedList.emptyList();
    
    /**
     *  
     * xml name: deleteKey
     * 
     */
    private java.lang.String _deleteKey ;
    
    /**
     *  
     * xml name: dryRun
     * 
     */
    private io.nop.db.migration.ScriptDryRun _dryRun ;
    
    /**
     *  
     * xml name: file
     * 
     */
    private java.lang.String _file ;
    
    /**
     *  
     * xml name: header
     * 
     */
    private boolean _header  = true;
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: maxBytes
     * 
     */
    private long _maxBytes  = 67108864;
    
    /**
     *  
     * xml name: maxRows
     * 
     */
    private long _maxRows  = 1000000;
    
    /**
     *  
     * xml name: quoteChar
     * 
     */
    private java.lang.String _quoteChar ;
    
    /**
     *  
     * xml name: relativeToMigrationFile
     * 
     */
    private boolean _relativeToMigrationFile  = false;
    
    /**
     *  
     * xml name: separator
     * 
     */
    private java.lang.String _separator ;
    
    /**
     *  
     * xml name: tableName
     * 
     */
    private java.lang.String _tableName ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     * 
     * xml name: batchSize
     *  
     */
    
    public int getBatchSize(){
      return _batchSize;
    }

    
    public void setBatchSize(int value){
        checkAllowChange();
        
        this._batchSize = value;
           
    }

    
    /**
     * 
     * xml name: charset
     *  
     */
    
    public java.lang.String getCharset(){
      return _charset;
    }

    
    public void setCharset(java.lang.String value){
        checkAllowChange();
        
        this._charset = value;
           
    }

    
    /**
     * 
     * xml name: 
     *  
     */
    
    public java.util.List<io.nop.db.migration.model.LoadDataColumnModel> getColumns(){
      return _columns;
    }

    
    public void setColumns(java.util.List<io.nop.db.migration.model.LoadDataColumnModel> value){
        checkAllowChange();
        
        this._columns = KeyedList.fromList(value, io.nop.db.migration.model.LoadDataColumnModel::getName);
           
    }

    
    public io.nop.db.migration.model.LoadDataColumnModel getColumn(String name){
        return this._columns.getByKey(name);
    }

    public boolean hasColumn(String name){
        return this._columns.containsKey(name);
    }

    public void addColumn(io.nop.db.migration.model.LoadDataColumnModel item) {
        checkAllowChange();
        java.util.List<io.nop.db.migration.model.LoadDataColumnModel> list = this.getColumns();
        if (list == null || list.isEmpty()) {
            list = new KeyedList<>(io.nop.db.migration.model.LoadDataColumnModel::getName);
            setColumns(list);
        }
        list.add(item);
    }
    
    public java.util.Set<String> keySet_columns(){
        return this._columns.keySet();
    }

    public boolean hasColumns(){
        return !this._columns.isEmpty();
    }
    
    /**
     * 
     * xml name: deleteKey
     *  
     */
    
    public java.lang.String getDeleteKey(){
      return _deleteKey;
    }

    
    public void setDeleteKey(java.lang.String value){
        checkAllowChange();
        
        this._deleteKey = value;
           
    }

    
    /**
     * 
     * xml name: dryRun
     *  
     */
    
    public io.nop.db.migration.ScriptDryRun getDryRun(){
      return _dryRun;
    }

    
    public void setDryRun(io.nop.db.migration.ScriptDryRun value){
        checkAllowChange();
        
        this._dryRun = value;
           
    }

    
    /**
     * 
     * xml name: file
     *  
     */
    
    public java.lang.String getFile(){
      return _file;
    }

    
    public void setFile(java.lang.String value){
        checkAllowChange();
        
        this._file = value;
           
    }

    
    /**
     * 
     * xml name: header
     *  
     */
    
    public boolean isHeader(){
      return _header;
    }

    
    public void setHeader(boolean value){
        checkAllowChange();
        
        this._header = value;
           
    }

    
    /**
     * 
     * xml name: id
     *  
     */
    
    public java.lang.String getId(){
      return _id;
    }

    
    public void setId(java.lang.String value){
        checkAllowChange();
        
        this._id = value;
           
    }

    
    /**
     * 
     * xml name: maxBytes
     *  
     */
    
    public long getMaxBytes(){
      return _maxBytes;
    }

    
    public void setMaxBytes(long value){
        checkAllowChange();
        
        this._maxBytes = value;
           
    }

    
    /**
     * 
     * xml name: maxRows
     *  
     */
    
    public long getMaxRows(){
      return _maxRows;
    }

    
    public void setMaxRows(long value){
        checkAllowChange();
        
        this._maxRows = value;
           
    }

    
    /**
     * 
     * xml name: quoteChar
     *  
     */
    
    public java.lang.String getQuoteChar(){
      return _quoteChar;
    }

    
    public void setQuoteChar(java.lang.String value){
        checkAllowChange();
        
        this._quoteChar = value;
           
    }

    
    /**
     * 
     * xml name: relativeToMigrationFile
     *  
     */
    
    public boolean isRelativeToMigrationFile(){
      return _relativeToMigrationFile;
    }

    
    public void setRelativeToMigrationFile(boolean value){
        checkAllowChange();
        
        this._relativeToMigrationFile = value;
           
    }

    
    /**
     * 
     * xml name: separator
     *  
     */
    
    public java.lang.String getSeparator(){
      return _separator;
    }

    
    public void setSeparator(java.lang.String value){
        checkAllowChange();
        
        this._separator = value;
           
    }

    
    /**
     * 
     * xml name: tableName
     *  
     */
    
    public java.lang.String getTableName(){
      return _tableName;
    }

    
    public void setTableName(java.lang.String value){
        checkAllowChange();
        
        this._tableName = value;
           
    }

    
    /**
     * 
     * xml name: 
     *  
     */
    
    public java.lang.String getType(){
      return _type;
    }

    
    public void setType(java.lang.String value){
        checkAllowChange();
        
        this._type = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
           this._columns = io.nop.api.core.util.FreezeHelper.deepFreeze(this._columns);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("batchSize",this.getBatchSize());
        out.putNotNull("charset",this.getCharset());
        out.putNotNull("columns",this.getColumns());
        out.putNotNull("deleteKey",this.getDeleteKey());
        out.putNotNull("dryRun",this.getDryRun());
        out.putNotNull("file",this.getFile());
        out.putNotNull("header",this.isHeader());
        out.putNotNull("id",this.getId());
        out.putNotNull("maxBytes",this.getMaxBytes());
        out.putNotNull("maxRows",this.getMaxRows());
        out.putNotNull("quoteChar",this.getQuoteChar());
        out.putNotNull("relativeToMigrationFile",this.isRelativeToMigrationFile());
        out.putNotNull("separator",this.getSeparator());
        out.putNotNull("tableName",this.getTableName());
        out.putNotNull("type",this.getType());
    }

    public LoadDataChange cloneInstance(){
        LoadDataChange instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(LoadDataChange instance){
        super.copyTo(instance);
        
        instance.setBatchSize(this.getBatchSize());
        instance.setCharset(this.getCharset());
        instance.setColumns(this.getColumns());
        instance.setDeleteKey(this.getDeleteKey());
        instance.setDryRun(this.getDryRun());
        instance.setFile(this.getFile());
        instance.setHeader(this.isHeader());
        instance.setId(this.getId());
        instance.setMaxBytes(this.getMaxBytes());
        instance.setMaxRows(this.getMaxRows());
        instance.setQuoteChar(this.getQuoteChar());
        instance.setRelativeToMigrationFile(this.isRelativeToMigrationFile());
        instance.setSeparator(this.getSeparator());
        instance.setTableName(this.getTableName());
        instance.setType(this.getType());
    }

    protected LoadDataChange newInstance(){
        return (LoadDataChange) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
