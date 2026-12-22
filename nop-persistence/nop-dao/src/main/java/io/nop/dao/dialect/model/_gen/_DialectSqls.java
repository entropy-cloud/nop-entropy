package io.nop.dao.dialect.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.dao.dialect.model.DialectSqls;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/orm/dialect.xdef <p>
 * 
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _DialectSqls extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: columnExists
     * 
     */
    private java.lang.String _columnExists ;
    
    /**
     *  
     * xml name: createSequence
     * 
     */
    private java.lang.String _createSequence ;
    
    /**
     *  
     * xml name: dateLiteral
     * 在数据库层面将字符串转换为**日期**类型的表达式，如 `DATE '{value:yyyy-MM-dd}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalDate` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    private java.lang.String _dateLiteral ;
    
    /**
     *  
     * xml name: dateTimeLiteral
     * 在数据库层面将字符串转换为**日期时间**类型的表达式，如 `TIMESTAMP '{value:yyyy-MM-dd HH:mm:ss}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalDateTime` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    private java.lang.String _dateTimeLiteral ;
    
    /**
     *  
     * xml name: dropSequence
     * 
     */
    private java.lang.String _dropSequence ;
    
    /**
     *  
     * xml name: dropTable
     * 
     */
    private java.lang.String _dropTable ;
    
    /**
     *  
     * xml name: escapeSlash
     * 对sql字符串字面量进行转义时，是否需要将\转义为\\
     */
    private java.lang.Boolean _escapeSlash ;
    
    /**
     *  
     * xml name: exceptKeyword
     * 集合算子 EXCEPT 输出的关键字，如 Oracle 配置 minus。特殊值 none = 方言无该集合算子，
     * 编译含 EXCEPT [ ALL] 的查询时显式报错（WI3 版本门）。未配置时使用缺省关键字 except
     */
    private java.lang.String _exceptKeyword ;
    
    /**
     *  
     * xml name: falseString
     * 
     */
    private java.lang.String _falseString  = "0";
    
    /**
     *  
     * xml name: forUpdate
     * 在锁定选中行的语法中，追加到 select 语句的部分，如
     * `select xxx from x where y for update` 中的 `for update`
     */
    private java.lang.String _forUpdate ;
    
    /**
     *  
     * xml name: forUpdateNowait
     * WI12（plan 38）：`FOR UPDATE NOWAIT` 的锁后缀文本（presence = 能力 + 文本二合一）。
     * 已配置 = 方言支持 nowait 锁选项且输出该文本；未配置 = EQL 编译 nowait=true 的查询时
     * 编译期报错（nop.err.eql.dialect-not-support-feature, feature=forUpdateNowait）。
     * 消费点 = AstToSqlGenerator.printForUpdate（SqlQuerySelect.nowait）。
     * 继承链显式关断形态 = `<forUpdateNowait x:override="replace"/>`（空 = 未配置）。
     */
    private java.lang.String _forUpdateNowait ;
    
    /**
     *  
     * xml name: forUpdateSkipLocked
     * WI12（plan 38 交付②）：`FOR UPDATE SKIP LOCKED` 的锁后缀文本。值面契约与
     * `<forUpdateNowait>` 一致（presence = 能力 + 文本二合一；未配置 = 编译期报错
     * feature=forUpdateSkipLocked；继承链显式关断 = `x:override="replace"` 空覆盖）。
     * 消费点 = AstToSqlGenerator.printForUpdate（SqlQuerySelect.skipLocked）。
     */
    private java.lang.String _forUpdateSkipLocked ;
    
    /**
     *  
     * xml name: foreignKeyExists
     * 
     */
    private java.lang.String _foreignKeyExists ;
    
    /**
     *  
     * xml name: indexExists
     * 
     */
    private java.lang.String _indexExists ;
    
    /**
     *  
     * xml name: insertKeyword
     * 
     */
    private java.lang.String _insertKeyword ;
    
    /**
     *  
     * xml name: intersectKeyword
     * 集合算子 INTERSECT 输出的关键字。特殊值 none = 方言无该集合算子，
     * 编译含 INTERSECT [ ALL] 的查询时显式报错（WI3 版本门；MySQL <= 8.0.30、MariaDB <= 10.2
     * 无 INTERSECT/EXCEPT）。未配置时使用缺省关键字 intersect
     */
    private java.lang.String _intersectKeyword ;
    
    /**
     *  
     * xml name: lockHint
     * 在 `from table_name` 后面追加的关于锁的 SQL 语句，如
     * `SELECT xxx FROM x WITH (TABLOCKX)` 中的 `WITH (TABLOCKX)`
     */
    private java.lang.String _lockHint ;
    
    /**
     *  
     * xml name: selectFromDual
     * 
     */
    private java.lang.String _selectFromDual ;
    
    /**
     *  
     * xml name: sequenceExists
     * 
     */
    private java.lang.String _sequenceExists ;
    
    /**
     *  
     * xml name: sequenceNextVal
     * 通过 {sequenceName}来表示参数
     */
    private java.lang.String _sequenceNextVal ;
    
    /**
     *  
     * xml name: sqlIntervalLiteral
     * WI1 BUG-5 骨架（WI7b 是逐方言模板内容的唯一 owner）：INTERVAL 字面量的
     * 数据库层输出模板。未配置时为空。占位符形态由 WI7b 裁定（如 {value}/{unit}），
     * 本 WI 不填任何方言模板内容。
     */
    private java.lang.String _sqlIntervalLiteral ;
    
    /**
     *  
     * xml name: tableExists
     * 对象存在性检查模板，参数通常为字符串字面量：
     * schemaName, tableName, columnName, indexName, constraintName, sequenceName, viewName
     */
    private java.lang.String _tableExists ;
    
    /**
     *  
     * xml name: timeLiteral
     * 在数据库层面将字符串转换为**时间**类型的表达式，如 `TIME '{value:HH:mm:ss}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalTime` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    private java.lang.String _timeLiteral ;
    
    /**
     *  
     * xml name: timestampLiteral
     * 在数据库层面将字符串转换为**时间戳**类型的表达式，如 `TIMESTAMP '{value:yyyy-MM-dd HH:mm:ss.nnnnnnnnn}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `Timestamp` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    private java.lang.String _timestampLiteral ;
    
    /**
     *  
     * xml name: trueString
     * 
     */
    private java.lang.String _trueString  = "1";
    
    /**
     *  
     * xml name: updateKeyword
     * 
     */
    private java.lang.String _updateKeyword ;
    
    /**
     *  
     * xml name: validationQuery
     * 
     */
    private java.lang.String _validationQuery ;
    
    /**
     *  
     * xml name: viewExists
     * 
     */
    private java.lang.String _viewExists ;
    
    /**
     * 
     * xml name: columnExists
     *  
     */
    
    public java.lang.String getColumnExists(){
      return _columnExists;
    }

    
    public void setColumnExists(java.lang.String value){
        checkAllowChange();
        
        this._columnExists = value;
           
    }

    
    /**
     * 
     * xml name: createSequence
     *  
     */
    
    public java.lang.String getCreateSequence(){
      return _createSequence;
    }

    
    public void setCreateSequence(java.lang.String value){
        checkAllowChange();
        
        this._createSequence = value;
           
    }

    
    /**
     * 
     * xml name: dateLiteral
     *  在数据库层面将字符串转换为**日期**类型的表达式，如 `DATE '{value:yyyy-MM-dd}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalDate` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    
    public java.lang.String getDateLiteral(){
      return _dateLiteral;
    }

    
    public void setDateLiteral(java.lang.String value){
        checkAllowChange();
        
        this._dateLiteral = value;
           
    }

    
    /**
     * 
     * xml name: dateTimeLiteral
     *  在数据库层面将字符串转换为**日期时间**类型的表达式，如 `TIMESTAMP '{value:yyyy-MM-dd HH:mm:ss}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalDateTime` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    
    public java.lang.String getDateTimeLiteral(){
      return _dateTimeLiteral;
    }

    
    public void setDateTimeLiteral(java.lang.String value){
        checkAllowChange();
        
        this._dateTimeLiteral = value;
           
    }

    
    /**
     * 
     * xml name: dropSequence
     *  
     */
    
    public java.lang.String getDropSequence(){
      return _dropSequence;
    }

    
    public void setDropSequence(java.lang.String value){
        checkAllowChange();
        
        this._dropSequence = value;
           
    }

    
    /**
     * 
     * xml name: dropTable
     *  
     */
    
    public java.lang.String getDropTable(){
      return _dropTable;
    }

    
    public void setDropTable(java.lang.String value){
        checkAllowChange();
        
        this._dropTable = value;
           
    }

    
    /**
     * 
     * xml name: escapeSlash
     *  对sql字符串字面量进行转义时，是否需要将\转义为\\
     */
    
    public java.lang.Boolean getEscapeSlash(){
      return _escapeSlash;
    }

    
    public void setEscapeSlash(java.lang.Boolean value){
        checkAllowChange();
        
        this._escapeSlash = value;
           
    }

    
    /**
     * 
     * xml name: exceptKeyword
     *  集合算子 EXCEPT 输出的关键字，如 Oracle 配置 minus。特殊值 none = 方言无该集合算子，
     * 编译含 EXCEPT [ ALL] 的查询时显式报错（WI3 版本门）。未配置时使用缺省关键字 except
     */
    
    public java.lang.String getExceptKeyword(){
      return _exceptKeyword;
    }

    
    public void setExceptKeyword(java.lang.String value){
        checkAllowChange();
        
        this._exceptKeyword = value;
           
    }

    
    /**
     * 
     * xml name: falseString
     *  
     */
    
    public java.lang.String getFalseString(){
      return _falseString;
    }

    
    public void setFalseString(java.lang.String value){
        checkAllowChange();
        
        this._falseString = value;
           
    }

    
    /**
     * 
     * xml name: forUpdate
     *  在锁定选中行的语法中，追加到 select 语句的部分，如
     * `select xxx from x where y for update` 中的 `for update`
     */
    
    public java.lang.String getForUpdate(){
      return _forUpdate;
    }

    
    public void setForUpdate(java.lang.String value){
        checkAllowChange();
        
        this._forUpdate = value;
           
    }

    
    /**
     * 
     * xml name: forUpdateNowait
     *  WI12（plan 38）：`FOR UPDATE NOWAIT` 的锁后缀文本（presence = 能力 + 文本二合一）。
     * 已配置 = 方言支持 nowait 锁选项且输出该文本；未配置 = EQL 编译 nowait=true 的查询时
     * 编译期报错（nop.err.eql.dialect-not-support-feature, feature=forUpdateNowait）。
     * 消费点 = AstToSqlGenerator.printForUpdate（SqlQuerySelect.nowait）。
     * 继承链显式关断形态 = `<forUpdateNowait x:override="replace"/>`（空 = 未配置）。
     */
    
    public java.lang.String getForUpdateNowait(){
      return _forUpdateNowait;
    }

    
    public void setForUpdateNowait(java.lang.String value){
        checkAllowChange();
        
        this._forUpdateNowait = value;
           
    }

    
    /**
     * 
     * xml name: forUpdateSkipLocked
     *  WI12（plan 38 交付②）：`FOR UPDATE SKIP LOCKED` 的锁后缀文本。值面契约与
     * `<forUpdateNowait>` 一致（presence = 能力 + 文本二合一；未配置 = 编译期报错
     * feature=forUpdateSkipLocked；继承链显式关断 = `x:override="replace"` 空覆盖）。
     * 消费点 = AstToSqlGenerator.printForUpdate（SqlQuerySelect.skipLocked）。
     */
    
    public java.lang.String getForUpdateSkipLocked(){
      return _forUpdateSkipLocked;
    }

    
    public void setForUpdateSkipLocked(java.lang.String value){
        checkAllowChange();
        
        this._forUpdateSkipLocked = value;
           
    }

    
    /**
     * 
     * xml name: foreignKeyExists
     *  
     */
    
    public java.lang.String getForeignKeyExists(){
      return _foreignKeyExists;
    }

    
    public void setForeignKeyExists(java.lang.String value){
        checkAllowChange();
        
        this._foreignKeyExists = value;
           
    }

    
    /**
     * 
     * xml name: indexExists
     *  
     */
    
    public java.lang.String getIndexExists(){
      return _indexExists;
    }

    
    public void setIndexExists(java.lang.String value){
        checkAllowChange();
        
        this._indexExists = value;
           
    }

    
    /**
     * 
     * xml name: insertKeyword
     *  
     */
    
    public java.lang.String getInsertKeyword(){
      return _insertKeyword;
    }

    
    public void setInsertKeyword(java.lang.String value){
        checkAllowChange();
        
        this._insertKeyword = value;
           
    }

    
    /**
     * 
     * xml name: intersectKeyword
     *  集合算子 INTERSECT 输出的关键字。特殊值 none = 方言无该集合算子，
     * 编译含 INTERSECT [ ALL] 的查询时显式报错（WI3 版本门；MySQL <= 8.0.30、MariaDB <= 10.2
     * 无 INTERSECT/EXCEPT）。未配置时使用缺省关键字 intersect
     */
    
    public java.lang.String getIntersectKeyword(){
      return _intersectKeyword;
    }

    
    public void setIntersectKeyword(java.lang.String value){
        checkAllowChange();
        
        this._intersectKeyword = value;
           
    }

    
    /**
     * 
     * xml name: lockHint
     *  在 `from table_name` 后面追加的关于锁的 SQL 语句，如
     * `SELECT xxx FROM x WITH (TABLOCKX)` 中的 `WITH (TABLOCKX)`
     */
    
    public java.lang.String getLockHint(){
      return _lockHint;
    }

    
    public void setLockHint(java.lang.String value){
        checkAllowChange();
        
        this._lockHint = value;
           
    }

    
    /**
     * 
     * xml name: selectFromDual
     *  
     */
    
    public java.lang.String getSelectFromDual(){
      return _selectFromDual;
    }

    
    public void setSelectFromDual(java.lang.String value){
        checkAllowChange();
        
        this._selectFromDual = value;
           
    }

    
    /**
     * 
     * xml name: sequenceExists
     *  
     */
    
    public java.lang.String getSequenceExists(){
      return _sequenceExists;
    }

    
    public void setSequenceExists(java.lang.String value){
        checkAllowChange();
        
        this._sequenceExists = value;
           
    }

    
    /**
     * 
     * xml name: sequenceNextVal
     *  通过 {sequenceName}来表示参数
     */
    
    public java.lang.String getSequenceNextVal(){
      return _sequenceNextVal;
    }

    
    public void setSequenceNextVal(java.lang.String value){
        checkAllowChange();
        
        this._sequenceNextVal = value;
           
    }

    
    /**
     * 
     * xml name: sqlIntervalLiteral
     *  WI1 BUG-5 骨架（WI7b 是逐方言模板内容的唯一 owner）：INTERVAL 字面量的
     * 数据库层输出模板。未配置时为空。占位符形态由 WI7b 裁定（如 {value}/{unit}），
     * 本 WI 不填任何方言模板内容。
     */
    
    public java.lang.String getSqlIntervalLiteral(){
      return _sqlIntervalLiteral;
    }

    
    public void setSqlIntervalLiteral(java.lang.String value){
        checkAllowChange();
        
        this._sqlIntervalLiteral = value;
           
    }

    
    /**
     * 
     * xml name: tableExists
     *  对象存在性检查模板，参数通常为字符串字面量：
     * schemaName, tableName, columnName, indexName, constraintName, sequenceName, viewName
     */
    
    public java.lang.String getTableExists(){
      return _tableExists;
    }

    
    public void setTableExists(java.lang.String value){
        checkAllowChange();
        
        this._tableExists = value;
           
    }

    
    /**
     * 
     * xml name: timeLiteral
     *  在数据库层面将字符串转换为**时间**类型的表达式，如 `TIME '{value:HH:mm:ss}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `LocalTime` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    
    public java.lang.String getTimeLiteral(){
      return _timeLiteral;
    }

    
    public void setTimeLiteral(java.lang.String value){
        checkAllowChange();
        
        this._timeLiteral = value;
           
    }

    
    /**
     * 
     * xml name: timestampLiteral
     *  在数据库层面将字符串转换为**时间戳**类型的表达式，如 `TIMESTAMP '{value:yyyy-MM-dd HH:mm:ss.nnnnnnnnn}'`，
     * 其中，`{value:<pattern>}` 表示 JDBC 层按 `<pattern>` 对 `Timestamp` 进行格式化，且
     * `{value:}` 为固定形式，只有 `<pattern>` 是可变的，并采用 `DateTimeFormatter` 的格式规范
     */
    
    public java.lang.String getTimestampLiteral(){
      return _timestampLiteral;
    }

    
    public void setTimestampLiteral(java.lang.String value){
        checkAllowChange();
        
        this._timestampLiteral = value;
           
    }

    
    /**
     * 
     * xml name: trueString
     *  
     */
    
    public java.lang.String getTrueString(){
      return _trueString;
    }

    
    public void setTrueString(java.lang.String value){
        checkAllowChange();
        
        this._trueString = value;
           
    }

    
    /**
     * 
     * xml name: updateKeyword
     *  
     */
    
    public java.lang.String getUpdateKeyword(){
      return _updateKeyword;
    }

    
    public void setUpdateKeyword(java.lang.String value){
        checkAllowChange();
        
        this._updateKeyword = value;
           
    }

    
    /**
     * 
     * xml name: validationQuery
     *  
     */
    
    public java.lang.String getValidationQuery(){
      return _validationQuery;
    }

    
    public void setValidationQuery(java.lang.String value){
        checkAllowChange();
        
        this._validationQuery = value;
           
    }

    
    /**
     * 
     * xml name: viewExists
     *  
     */
    
    public java.lang.String getViewExists(){
      return _viewExists;
    }

    
    public void setViewExists(java.lang.String value){
        checkAllowChange();
        
        this._viewExists = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("columnExists",this.getColumnExists());
        out.putNotNull("createSequence",this.getCreateSequence());
        out.putNotNull("dateLiteral",this.getDateLiteral());
        out.putNotNull("dateTimeLiteral",this.getDateTimeLiteral());
        out.putNotNull("dropSequence",this.getDropSequence());
        out.putNotNull("dropTable",this.getDropTable());
        out.putNotNull("escapeSlash",this.getEscapeSlash());
        out.putNotNull("exceptKeyword",this.getExceptKeyword());
        out.putNotNull("falseString",this.getFalseString());
        out.putNotNull("forUpdate",this.getForUpdate());
        out.putNotNull("forUpdateNowait",this.getForUpdateNowait());
        out.putNotNull("forUpdateSkipLocked",this.getForUpdateSkipLocked());
        out.putNotNull("foreignKeyExists",this.getForeignKeyExists());
        out.putNotNull("indexExists",this.getIndexExists());
        out.putNotNull("insertKeyword",this.getInsertKeyword());
        out.putNotNull("intersectKeyword",this.getIntersectKeyword());
        out.putNotNull("lockHint",this.getLockHint());
        out.putNotNull("selectFromDual",this.getSelectFromDual());
        out.putNotNull("sequenceExists",this.getSequenceExists());
        out.putNotNull("sequenceNextVal",this.getSequenceNextVal());
        out.putNotNull("sqlIntervalLiteral",this.getSqlIntervalLiteral());
        out.putNotNull("tableExists",this.getTableExists());
        out.putNotNull("timeLiteral",this.getTimeLiteral());
        out.putNotNull("timestampLiteral",this.getTimestampLiteral());
        out.putNotNull("trueString",this.getTrueString());
        out.putNotNull("updateKeyword",this.getUpdateKeyword());
        out.putNotNull("validationQuery",this.getValidationQuery());
        out.putNotNull("viewExists",this.getViewExists());
    }

    public DialectSqls cloneInstance(){
        DialectSqls instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(DialectSqls instance){
        super.copyTo(instance);
        
        instance.setColumnExists(this.getColumnExists());
        instance.setCreateSequence(this.getCreateSequence());
        instance.setDateLiteral(this.getDateLiteral());
        instance.setDateTimeLiteral(this.getDateTimeLiteral());
        instance.setDropSequence(this.getDropSequence());
        instance.setDropTable(this.getDropTable());
        instance.setEscapeSlash(this.getEscapeSlash());
        instance.setExceptKeyword(this.getExceptKeyword());
        instance.setFalseString(this.getFalseString());
        instance.setForUpdate(this.getForUpdate());
        instance.setForUpdateNowait(this.getForUpdateNowait());
        instance.setForUpdateSkipLocked(this.getForUpdateSkipLocked());
        instance.setForeignKeyExists(this.getForeignKeyExists());
        instance.setIndexExists(this.getIndexExists());
        instance.setInsertKeyword(this.getInsertKeyword());
        instance.setIntersectKeyword(this.getIntersectKeyword());
        instance.setLockHint(this.getLockHint());
        instance.setSelectFromDual(this.getSelectFromDual());
        instance.setSequenceExists(this.getSequenceExists());
        instance.setSequenceNextVal(this.getSequenceNextVal());
        instance.setSqlIntervalLiteral(this.getSqlIntervalLiteral());
        instance.setTableExists(this.getTableExists());
        instance.setTimeLiteral(this.getTimeLiteral());
        instance.setTimestampLiteral(this.getTimestampLiteral());
        instance.setTrueString(this.getTrueString());
        instance.setUpdateKeyword(this.getUpdateKeyword());
        instance.setValidationQuery(this.getValidationQuery());
        instance.setViewExists(this.getViewExists());
    }

    protected DialectSqls newInstance(){
        return (DialectSqls) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
