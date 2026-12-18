package io.nop.code.service.adapter;

import io.nop.biz.model.BizActionModel;
import io.nop.biz.model.BizLoaderModel;
import io.nop.biz.model.BizModel;
import io.nop.code.core.adapter.INopModelAdapter;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.resource.IResource;
import io.nop.xlang.xdsl.DslModelParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * xbiz 适配器（WI4）：xbiz 未注册为平台组件模型（审查 Blocker 裁定），经
 * DslModelParser 自加载（BizObjectBuilder.loadBizModel 同径），输出
 * XDSL_BIZ 根 + BIZ_METHOD 子节点（actions + loaders）。
 */
public class XBizModelAdapter implements INopModelAdapter {

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("xbiz");
        return types;
    }

    @Override
    public List<CodeSymbol> adaptSymbols(IResource resource, Object model) {
        List<CodeSymbol> out = new ArrayList<>();
        BizModel bizModel;
        if (model instanceof BizModel) {
            // 已是解析好的模型（平台未来注册 biz 模型类型时走此分支）
            bizModel = (BizModel) model;
        } else {
            // xbiz 未注册组件模型：自加载（与 BizObjectBuilder.loadBizModel 同径）
            Object parsed = new DslModelParser(io.nop.biz.BizConstants.XDEF_BIZ)
                    .parseFromResource(resource, true);
            if (!(parsed instanceof BizModel))
                return out;
            bizModel = (BizModel) parsed;
        }

        String baseName = resource.getName();
        CodeSymbol root = XMetaModelAdapter.newSymbol(CodeSymbolKind.XDSL_BIZ, baseName, null, resource.getPath());
        out.add(root);

        String rootQn = root.getQualifiedName();
        if (bizModel.getActions() != null) {
            for (BizActionModel action : bizModel.getActions()) {
                CodeSymbol method = XMetaModelAdapter.newSymbol(CodeSymbolKind.BIZ_METHOD,
                        rootQn + "#" + action.getName(), rootQn, resource.getPath());
                method.setName(action.getName());
                method.setSignature(buildActionSignature(action));
                out.add(method);
            }
        }
        if (bizModel.getLoaders() != null) {
            for (BizLoaderModel loader : bizModel.getLoaders()) {
                CodeSymbol method = XMetaModelAdapter.newSymbol(CodeSymbolKind.BIZ_METHOD,
                        rootQn + "#" + loader.getName(), rootQn, resource.getPath());
                method.setName(loader.getName());
                out.add(method);
            }
        }
        return out;
    }

    private String buildActionSignature(BizActionModel action) {
        StringBuilder sb = new StringBuilder(action.getName()).append('(');
        if (action.getArgs() != null) {
            for (int i = 0; i < action.getArgs().size(); i++) {
                if (i > 0)
                    sb.append(", ");
                sb.append(action.getArgs().get(i).getName());
            }
        }
        return sb.append(')').toString();
    }
}
