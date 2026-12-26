/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.orm.ddl.model.DdlColumnDef;
import io.nop.orm.ddl.model.DdlForeignKeyDef;
import io.nop.orm.ddl.model.DdlIndexDef;
import io.nop.orm.ddl.model.DdlSequenceDef;
import io.nop.orm.ddl.model.DdlTableDef;
import io.nop.orm.ddl.model.DdlUniqueKeyDef;
import io.nop.orm.ddl.model.DdlViewDef;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmUniqueKeyModel;
import io.nop.xlang.api.AbstractEvalAction;
import io.nop.xlang.api.XLang;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DDL生成器。plan 2320新增<b>显式物理表名入口</b>：带{@code physicalTableName}参数的重载
 * 将DDL定向到指定物理表（分片N表展开用），模板经{@code shardTableName ?? table.tableName}
 * 回退——不传时输出与既有方法<b>逐字节一致</b>（DdlSqlCreator公共语义不变）。
 *
 * <p>WI15 plan 2677 / D2（已锁定）：<b>全部公开入口收敛到「输入模型 → xlib 标签」单一
 * 形态</b>。输入模型为 {@link DdlTableDef} 等 {@code io.nop.orm.ddl.model} 下的纯数据
 * 类型（设计 03 §4.2）；旧 {@code IEntityModel} / {@code IColumnModel} 签名保留为兼容
 * 重载，内部构造输入模型后委托同一入口（弃用意向归 WI19）。金样验证发现的表达缺口按
 * 「类型化不支持」处理，不以第二参数形态绕过。</p>
 *
 * <p>视图/序列/外键入口在本计划 Phase 2 由基础 {@code ddl.xlib} 的
 * {@code CreateView}/{@code DropView}/{@code CreateSequence}/{@code DropSequence}/
 * {@code AddForeignKey}/{@code DropForeignKey} 标签承接；标签尚未落地的方言/阶段，
 * 入口抛类型化的 {@code ERR_SQL_FEATURE_NOT_SUPPORTED}（{@code sqlText=标签名}），
 * 绝不渲染猜测 SQL（plan Exit「无静默跳过」）。</p>
 */
public class DdlSqlCreator {
    private final String dmlLibPath;
    private final IDialect dialect;

    public static DdlSqlCreator forDialect(String dialectName) {
        return new DdlSqlCreator(dialectName);
    }

    public static DdlSqlCreator forDialect(IDialect dialect) {
        return new DdlSqlCreator(dialect);
    }

    public DdlSqlCreator(IDialect dialect) {
        this(dialect.getName(), dialect);
    }

    public DdlSqlCreator(String dialectName) {
        this.dmlLibPath = getDmlLibPath(dialectName);
        this.dialect = DialectManager.instance().getDialect(dialectName);
    }

    public DdlSqlCreator(String dialectName, IDialect dialect) {
        this.dmlLibPath = getDmlLibPath(dialectName);
        this.dialect = dialect;
    }

    static String getDmlLibPath(String dialectName) {
        String path = "/nop/orm/xlib/ddl/ddl_" + dialectName + ".xlib";
        if (VirtualFileSystem.instance().getResource(path).exists()) {
            return path;
        }
        if (dialectName.indexOf('.') > 0) {
            String basePath = "/nop/orm/xlib/ddl/ddl_" + StringHelper.firstPart(dialectName, '.') + ".xlib";
            if (VirtualFileSystem.instance().getResource(basePath).exists())
                return basePath;
        }
        return path;
    }

    /**
     * 单一渲染形态：输入模型 → 标签名 + 参数 → {@code ddl_<dialect>.xlib} 标签。
     * 标签库尚未定义该标签时（能力缺失）抛类型化错误，绝不渲染空语句或猜测 SQL。
     */
    private String renderTag(String tagName, Map<String, Object> args) {
        AbstractEvalAction action = XLang.getTagAction(dmlLibPath, tagName, false);
        if (action == null) {
            throw new NopException(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED)
                    .param(DaoErrors.ARG_SQL_TEXT, tagName);
        }
        return action.generateText(XLang.newEvalScope(args));
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> ret = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2)
            ret.put((String) kv[i], kv[i + 1]);
        return ret;
    }

    // ==================== 输入模型入口（WI15 D2 单一形态） ====================

    public String createTable(DdlTableDef table) {
        return createTable(table, false);
    }

    public String createTable(DdlTableDef table, boolean allNullable) {
        return createTable(table, allNullable, null);
    }

    /**
     * WI15 D2：输入模型建表。{@code physicalTableName} 的分片语义与
     * {@code shardTableName ?? table.tableName} 回退对齐 plan 2320。
     */
    public String createTable(DdlTableDef table, boolean allNullable, String physicalTableName) {
        return renderTag("CreateTable",
                args("table", table, "dialect", dialect, "allNullable", allNullable,
                        "shardTableName", physicalTableName));
    }

    private String createTablesTag(Collection<? extends DdlTableDef> tables, boolean allNullable,
                                   boolean includeComments) {
        return renderTag("CreateTables",
                args("tables", tables, "dialect", dialect, "allNullable", allNullable,
                        "includeComments", includeComments, "shardTableName", null));
    }

    public String dropTable(DdlTableDef table, boolean ifExists) {
        return dropTable(table, ifExists, null);
    }

    public String dropTable(DdlTableDef table, boolean ifExists, String physicalTableName) {
        return renderTag("DropTable",
                args("table", table, "dialect", dialect, "ifExists", ifExists,
                        "shardTableName", physicalTableName));
    }

    private String dropTablesTag(Collection<? extends DdlTableDef> tables, boolean ifExists) {
        return renderTag("DropTables",
                args("tables", tables, "dialect", dialect, "ifExists", ifExists, "shardTableName", null));
    }

    public String addColumn(DdlTableDef table, DdlColumnDef col) {
        return addColumn(table, col, null);
    }

    /**
     * WI15 D2：输入模型加列。{@code col.ownerEntityModel} 未绑定时绑定到 {@code table}，
     * 与模板的 {@code shardTableName ?? col.ownerEntityModel.tableName} 回退对齐。
     */
    public String addColumn(DdlTableDef table, DdlColumnDef col, String physicalTableName) {
        DdlColumnDef bound = col.getOwnerEntityModel() == null ? col.withOwner(table) : col;
        return renderTag("AddColumn",
                args("col", bound, "dialect", dialect, "shardTableName", physicalTableName));
    }

    public String dropColumn(DdlTableDef table, DdlColumnDef col) {
        return dropColumn(table, col, null);
    }

    public String dropColumn(DdlTableDef table, DdlColumnDef col, String physicalTableName) {
        DdlColumnDef bound = col.getOwnerEntityModel() == null ? col.withOwner(table) : col;
        return renderTag("DropColumn",
                args("col", bound, "dialect", dialect, "shardTableName", physicalTableName));
    }

    public String modifyColumn(DdlTableDef table, DdlColumnDef col, DdlColumnDef oldCol) {
        return modifyColumn(table, col, oldCol, null);
    }

    public String modifyColumn(DdlTableDef table, DdlColumnDef col, DdlColumnDef oldCol,
                               String physicalTableName) {
        DdlColumnDef bound = col.getOwnerEntityModel() == null ? col.withOwner(table) : col;
        return renderTag("ModifyColumn",
                args("col", bound, "oldCol", oldCol, "dialect", dialect, "shardTableName", physicalTableName));
    }

    public String addUniqueKey(DdlTableDef table, DdlUniqueKeyDef uniqueKey) {
        return addUniqueKey(table, uniqueKey, null);
    }

    public String addUniqueKey(DdlTableDef table, DdlUniqueKeyDef uniqueKey, String physicalTableName) {
        return renderTag("AddUniqueKey",
                args("table", table, "uniqueKey", uniqueKey, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    public String dropUniqueKey(DdlTableDef table, DdlUniqueKeyDef uniqueKey) {
        return dropUniqueKey(table, uniqueKey, null);
    }

    public String dropUniqueKey(DdlTableDef table, DdlUniqueKeyDef uniqueKey, String physicalTableName) {
        return renderTag("DropUniqueKey",
                args("table", table, "uniqueKey", uniqueKey, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    public String addIndex(DdlTableDef table, DdlIndexDef index) {
        return addIndex(table, index, null);
    }

    public String addIndex(DdlTableDef table, DdlIndexDef index, String physicalTableName) {
        return renderTag("AddIndex",
                args("table", table, "index", index, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    public String dropIndex(DdlTableDef table, DdlIndexDef index) {
        return dropIndex(table, index, null);
    }

    public String dropIndex(DdlTableDef table, DdlIndexDef index, String physicalTableName) {
        return renderTag("DropIndex",
                args("table", table, "index", index, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    // ---- WI15 Phase 2 承接的新能力入口（标签未落地前类型化失败） ----

    /**
     * D4：视图外壳 DDL。视图体必须是已校验的 SQL 文本（EQL 编译归 WI18）。
     * Phase 2 由 {@code CreateView} 标签承接。
     */
    public String createView(DdlViewDef view) {
        return renderTag("CreateView", args("view", view, "dialect", dialect));
    }

    public String dropView(String viewName, boolean ifExists) {
        return renderTag("DropView", args("viewName", viewName, "ifExists", ifExists, "dialect", dialect));
    }

    /**
     * D4：序列 DDL 经 {@code IDialect} 序列方法渲染（设计 03 §二允许面），不手写序列语法。
     * Phase 2 由 {@code CreateSequence} 标签承接。
     */
    public String createSequence(DdlSequenceDef sequence) {
        return renderTag("CreateSequence", args("sequence", sequence, "dialect", dialect));
    }

    public String dropSequence(String sequenceName) {
        return renderTag("DropSequence", args("sequenceName", sequenceName, "dialect", dialect));
    }

    public String addForeignKey(DdlTableDef table, DdlForeignKeyDef foreignKey) {
        return addForeignKey(table, foreignKey, null);
    }

    public String addForeignKey(DdlTableDef table, DdlForeignKeyDef foreignKey, String physicalTableName) {
        return renderTag("AddForeignKey",
                args("table", table, "foreignKey", foreignKey, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    public String dropForeignKey(DdlTableDef table, String constraintName) {
        return dropForeignKey(table, constraintName, null);
    }

    public String dropForeignKey(DdlTableDef table, String constraintName, String physicalTableName) {
        return renderTag("DropForeignKey",
                args("table", table, "constraintName", constraintName, "dialect", dialect,
                        "shardTableName", physicalTableName));
    }

    // ==================== 兼容重载（内部构造输入模型后委托） ====================

    public String createTable(IEntityModel table) {
        return createTable(table, false);
    }

    public String createTables(Collection<? extends IEntityModel> tables, boolean includeComments) {
        return createTables(tables, false, includeComments);
    }

    public String createTable(IEntityModel table, boolean allNullable) {
        return createTable(DdlTableDef.of(table), allNullable);
    }

    /**
     * plan 2320：DDL定向到指定分片物理表（模板经shardTableName回退访问模型表名之外的名字）。
     */
    public String createTable(IEntityModel table, boolean allNullable, String physicalTableName) {
        return createTable(DdlTableDef.of(table), allNullable, physicalTableName);
    }

    /**
     * 兼容重载：批量建表的 {@code tableView}/{@code not-gen} 过滤语义在适配前保持
     * （与 {@code CreateTables} 标签内过滤一致，输入模型的对应属性恒为 {@code false}）。
     */
    public String createTables(Collection<? extends IEntityModel> tables, boolean allNullable,
                               boolean includeComments) {
        return createTablesTag(tableDefsForBatch(tables), allNullable, includeComments);
    }

    public String dropTable(IEntityModel table, boolean ifExists) {
        return dropTable(DdlTableDef.of(table), ifExists);
    }

    public String dropTables(Collection<? extends IEntityModel> tables, boolean ifExists) {
        return dropTablesTag(tableDefsForBatch(tables), ifExists);
    }

    private static List<DdlTableDef> tableDefsForBatch(Collection<? extends IEntityModel> tables) {
        List<DdlTableDef> ret = new ArrayList<>(tables.size());
        for (IEntityModel table : tables) {
            if (table.isTableView() || table.containsTag("not-gen"))
                continue;
            ret.add(DdlTableDef.of(table));
        }
        return ret;
    }

    /**
     * WI2 D7：表改名。基础模板对无覆盖方言抛类型化的“不支持”（不渲染猜测 SQL），
     * 已实测方言（h2）在 {@code ddl_h2.xlib} 中提供真实语法。标量参数本身即是
     * 「输入模型 → xlib 标签」单一形态（改名无 richer 模型面，plan D2 参数清单）。
     */
    public String renameTable(String tableName, String newTableName) {
        return renderTag("RenameTable",
                args("tableName", tableName, "newTableName", newTableName, "dialect", dialect));
    }

    /**
     * WI15 Phase 3：改列名入口（基础 {@code ddl.xlib} 的 {@code RenameColumn} 标签）。
     * WI16 plan 2678 D4(a)：方言适配门完全在 xlib 层表达——基础标签对未覆盖方言投
     * 类型化“不支持”（{@code ERR_SQL_FEATURE_NOT_SUPPORTED}），已实测方言在
     * {@code ddl_{dialect}.xlib} 覆盖真实语法（mysql5.7 显式关断防继承），调用方只做
     * 错误翻译，不再用方言名集合先行判定。
     */
    public String renameColumn(String tableName, String colName, String newName) {
        return renderTag("RenameColumn",
                args("tableName", tableName, "colName", colName, "newName", newName, "dialect", dialect));
    }

    /**
     * WI15 Phase 3：表/列注释语句入口（基础 {@code AddComment} 标签，方言差异在
     * ddl_{dialect}.xlib 表达：mysql 覆盖为 {@code ALTER TABLE ... COMMENT}，mssql
     * 覆盖为空）。返回文本可能含多条语句（{@code ;} 分隔、引号内 {@code ;} 不作
     * 分隔点），由调用方拆分。
     */
    public String addComment(DdlTableDef table) {
        return renderTag("AddComment",
                args("table", table, "dialect", dialect, "shardTableName", null));
    }

    public String addTenantIdForTables(Collection<? extends IEntityModel> tables) {
        Map<String, Object> args = new HashMap<>();
        args.put("tables", tables);
        args.put("dialect", dialect);
        args.put("shardTableName", null);
        return renderTag("AddTenantIdForTables", args);
    }

    public String addTenantIdForTable(IEntityModel table, boolean addToPk) {
        Map<String, Object> args = new HashMap<>();
        args.put("table", table);
        args.put("dialect", dialect);
        args.put("addToPk", addToPk);
        args.put("shardTableName", null);
        return renderTag("AddTenantIdForTable", args);
    }

    public String addTenantIdToPrimaryKey(IEntityModel table) {
        Map<String, Object> args = new HashMap<>();
        args.put("table", table);
        args.put("dialect", dialect);
        args.put("shardTableName", null);
        return renderTag("AddTenantIdToPrimaryKey", args);
    }

    public String addColumn(IColumnModel col) {
        return addColumn(col, null);
    }

    /**
     * plan 2320：加列DDL定向到指定分片物理表（模板引用col.ownerEntityModel.tableName处
     * 经shardTableName回退重定向）。
     */
    public String addColumn(IColumnModel col, String physicalTableName) {
        DdlTableDef table = ownerTableOf(col);
        return addColumn(table, columnDefOf(col, table), physicalTableName);
    }

    public String dropColumn(IColumnModel col) {
        return dropColumn(col, null);
    }

    public String dropColumn(IColumnModel col, String physicalTableName) {
        DdlTableDef table = ownerTableOf(col);
        return dropColumn(table, columnDefOf(col, table), physicalTableName);
    }

    public String modifyColumn(IColumnModel col, IColumnModel oldCol) {
        return modifyColumn(col, oldCol, null);
    }

    public String modifyColumn(IColumnModel col, IColumnModel oldCol, String physicalTableName) {
        DdlTableDef table = ownerTableOf(col);
        return modifyColumn(table, columnDefOf(col, table), DdlColumnDef.of(oldCol, table), physicalTableName);
    }

    private static DdlTableDef ownerTableOf(IColumnModel col) {
        IEntityModel owner = col instanceof OrmColumnModel ? ((OrmColumnModel) col).getOwnerEntityModel() : null;
        return DdlTableDef.of(owner);
    }

    private static DdlColumnDef columnDefOf(IColumnModel col, DdlTableDef table) {
        DdlColumnDef def = table.getColumnByCode(col.getCode(), true);
        return def != null ? def : DdlColumnDef.of(col, table);
    }

    public String addUniqueKey(IEntityModel table, OrmUniqueKeyModel uniqueKey) {
        return addUniqueKey(table, uniqueKey, null);
    }

    public String addUniqueKey(IEntityModel table, OrmUniqueKeyModel uniqueKey, String physicalTableName) {
        return addUniqueKey(DdlTableDef.of(table), uniqueKeyDefOf(uniqueKey, table), physicalTableName);
    }

    public String dropUniqueKey(IEntityModel table, OrmUniqueKeyModel uniqueKey) {
        return dropUniqueKey(table, uniqueKey, null);
    }

    public String dropUniqueKey(IEntityModel table, OrmUniqueKeyModel uniqueKey, String physicalTableName) {
        return dropUniqueKey(DdlTableDef.of(table), uniqueKeyDefOf(uniqueKey, table), physicalTableName);
    }

    /**
     * 键列在适配时做租户列展开（与 {@code OrmUniqueKeyModel.getColumnModelsWithTenant}
     * 一致），输入模型侧解析时不再二次展开（{@code DdlTableDef.useTenant} 语义保持）。
     */
    private static DdlUniqueKeyDef uniqueKeyDefOf(OrmUniqueKeyModel uniqueKey, IEntityModel table) {
        List<String> colCodes = new ArrayList<>();
        for (IColumnModel col : uniqueKey.getColumnModelsWithTenant(table))
            colCodes.add(col.getCode());
        return new DdlUniqueKeyDef(uniqueKey.getName(), uniqueKey.getConstraint(), uniqueKey.getComment(),
                colCodes);
    }

    public String addIndex(IEntityModel table, OrmIndexModel index) {
        return addIndex(table, index, null);
    }

    public String addIndex(IEntityModel table, OrmIndexModel index, String physicalTableName) {
        return addIndex(DdlTableDef.of(table), indexDefOf(index), physicalTableName);
    }

    public String dropIndex(IEntityModel table, OrmIndexModel index) {
        return dropIndex(table, index, null);
    }

    public String dropIndex(IEntityModel table, OrmIndexModel index, String physicalTableName) {
        return dropIndex(DdlTableDef.of(table), indexDefOf(index), physicalTableName);
    }

    private static DdlIndexDef indexDefOf(OrmIndexModel index) {
        List<String> colCodes = new ArrayList<>();
        for (io.nop.orm.model.OrmIndexColumnModel col : index.getColumns())
            colCodes.add(col.getColumnCode());
        return DdlIndexDef.ofColumns(index.getName(), Boolean.TRUE.equals(index.getUnique()), colCodes);
    }
}
