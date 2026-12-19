package io.nop.code.service.adapter;

import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.resource.IResource;
import io.nop.xlang.xdsl.DslNodeLoader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * view.xml 适配器（WI6，plan 2615 F1 裁定）：xview 未注册组件模型时经
 * `DslNodeLoader.loadDslNodeFromResource` 直接得 XNode（免 bean 绑定与
 * xdef post-parse 脚本），输出 XDSL_VIEW 页面级根符号（设计 §4.2「简化为页面级」）。
 */
public class ViewModelAdapter implements io.nop.code.core.adapter.INopModelAdapter {

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("view.xml");
        return types;
    }

    @Override
    public List<CodeSymbol> adaptSymbols(IResource resource, Object model) {
        List<CodeSymbol> out = new ArrayList<>();
        io.nop.core.lang.xml.XNode node;
        if (model instanceof io.nop.core.lang.xml.XNode) {
            node = (io.nop.core.lang.xml.XNode) model;
        } else {
            // xview 未注册组件模型：DslNodeLoader 直解析（plan F1 裁定）
            node = DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource,
                    "/nop/schema/xui/xview.xdef", io.nop.core.resource.IResourceDslNodeLoader.ResolvePhase.raw);
            if (node == null)
                return out;
        }
        String baseName = resource.getName();
        CodeSymbol root = XMetaModelAdapter.newSymbol(CodeSymbolKind.XDSL_VIEW, baseName, null, resource.getPath());
        String bizObjName = node.attrText("bizObjName");
        if (bizObjName != null)
            root.setSignature(bizObjName);
        out.add(root);
        return out;
    }
}
