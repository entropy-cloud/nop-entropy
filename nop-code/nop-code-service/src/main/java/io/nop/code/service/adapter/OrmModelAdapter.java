package io.nop.code.service.adapter;

import io.nop.code.core.adapter.INopModelAdapter;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.resource.IResource;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmModel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * orm.xml 适配器（WI4）：per-file OrmModel（审查核实：loadComponentModel 按路径缓存，
 * 无跨文件合并重复）→ 每实体 ORM_ENTITY + ORM_FIELD 子节点。
 */
public class OrmModelAdapter implements INopModelAdapter {

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("orm.xml");
        return types;
    }

    @Override
    public List<CodeSymbol> adaptSymbols(IResource resource, Object model) {
        List<CodeSymbol> out = new ArrayList<>();
        if (!(model instanceof OrmModel))
            return out;

        OrmModel ormModel = (OrmModel) model;
        if (ormModel.getEntityModels() == null)
            return out;

        for (IEntityModel entity : ormModel.getEntityModels()) {
            // 多根：每实体一棵根（根 parentId=null）
            CodeSymbol entitySymbol = XMetaModelAdapter.newSymbol(CodeSymbolKind.ORM_ENTITY,
                    entity.getName(), null, resource.getPath());
            entitySymbol.setName(entity.getName());
            if (entity.getTableName() != null)
                entitySymbol.setSignature(entity.getTableName());
            out.add(entitySymbol);

            if (entity.getColumns() == null)
                continue;
            for (io.nop.orm.model.IColumnModel col : entity.getColumns()) {
                CodeSymbol field = XMetaModelAdapter.newSymbol(CodeSymbolKind.ORM_FIELD,
                        entity.getName() + "#" + col.getCode(), entity.getName(), resource.getPath());
                field.setName(col.getCode());
                field.setFieldType(col.getStdSqlType() != null ? col.getStdSqlType().name() : null);
                field.setSignature(col.getCode());
                out.add(field);
            }
        }
        return out;
    }
}
