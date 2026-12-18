package io.nop.code.service.adapter;

import io.nop.code.core.adapter.INopModelAdapter;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.resource.IResource;
import io.nop.xlang.xmeta.IObjPropMeta;
import io.nop.xlang.xmeta.impl.ObjMetaImpl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * xmeta 适配器（WI4）：ObjMetaImpl → XDSL_META 根 + FIELD 子节点。
 * 产出只读转换；id 置空、parentId 填父 qualifiedName，由落库方后赋值。
 */
public class XMetaModelAdapter implements INopModelAdapter {

    @Override
    public Set<String> getSupportedFileTypes() {
        // xmeta 已注册为平台组件模型，直接消费 loadComponentModel 产物
        Set<String> types = new HashSet<>();
        types.add("xmeta");
        return types;
    }

    @Override
    public List<CodeSymbol> adaptSymbols(IResource resource, Object model) {
        if (!(model instanceof ObjMetaImpl))
            return new ArrayList<>();

        ObjMetaImpl meta = (ObjMetaImpl) model;
        List<CodeSymbol> out = new ArrayList<>();

        // 根符号名取资源文件名（ObjMeta 无稳定 getName；路径即身份）
        String baseName = resource.getName();
        CodeSymbol root = newSymbol(CodeSymbolKind.XDSL_META, baseName, null, resource.getPath());
        if (meta.getDisplayName() != null)
            root.setDocumentation(meta.getDisplayName());
        out.add(root);

        if (meta.getProps() != null) {
            for (IObjPropMeta prop : meta.getProps()) {
                CodeSymbol field = newSymbol(CodeSymbolKind.FIELD,
                        root.getQualifiedName() + "#" + prop.getName(),
                        root.getQualifiedName(), resource.getPath());
                field.setName(prop.getName());
                field.setFieldType(String.valueOf(prop.getType()));
                field.setSignature(prop.getDisplayName());
                out.add(field);
            }
        }
        return out;
    }

    static CodeSymbol newSymbol(CodeSymbolKind kind, String qualifiedName, String parentQualifiedName, String filePath) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setKind(kind);
        symbol.setQualifiedName(qualifiedName);
        symbol.setName(qualifiedName.contains("#")
                ? qualifiedName.substring(qualifiedName.lastIndexOf('#') + 1)
                : qualifiedName);
        symbol.setParentId(parentQualifiedName);
        symbol.setFilePath(filePath);
        symbol.setLanguage("MODEL");
        return symbol;
    }
}
