package io.nop.code.service.adapter;

import io.nop.code.core.adapter.INopModelAdapter;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.lang.json.JObject;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IResource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * page.yaml/flux.yaml 适配器（WI6，plan 2615 F2 裁定）：无 page.xdef，
 * 禁用 xdsl merge（会编译 xpl 引入运行时 nop-web 依赖）——schema-less
 * `JsonTool.parseBeanFromResource` 读 Map，输出 FLUX_PAGE 页面级根符号。
 */
public class PageModelAdapter implements INopModelAdapter {

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("page.yaml");
        types.add("flux.yaml");
        return types;
    }

    @Override
    public List<CodeSymbol> adaptSymbols(IResource resource, Object model) {
        List<CodeSymbol> out = new ArrayList<>();
        String baseName = resource.getName();
        CodeSymbol root = XMetaModelAdapter.newSymbol(CodeSymbolKind.FLUX_PAGE, baseName, null, resource.getPath());
        try {
            JObject obj = JsonTool.parseBeanFromResource(resource, JObject.class, true);
            if (obj != null) {
                Object genExtends = obj.get("x:gen-extends");
                if (genExtends != null)
                    root.setDocumentation(String.valueOf(genExtends));
            }
        } catch (Exception e) {
            // 解析失败仍保留页面级符号（WARN 由调用方统一记录；此处符号语义降级为仅路径）
            root.setDocumentation("parse-failed");
        }
        out.add(root);
        return out;
    }
}
