package io.nop.code.core.adapter;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 平台模型适配器注册表（WI4，镜像 LanguageAdapterRegistry 结构）。
 * 按文件后缀路由：分派时只匹配适配器显式声明的后缀，无静默错配。
 */
public class ModelAdapterRegistry {

    private final Map<String, INopModelAdapter> adaptersByFileType = new LinkedHashMap<>();

    public INopModelAdapter getAdapter(String fileType) {
        return adaptersByFileType.get(fileType);
    }

    public void registerAdapter(INopModelAdapter adapter) {
        for (String fileType : adapter.getSupportedFileTypes()) {
            adaptersByFileType.put(fileType, adapter);
        }
    }

    public void setAdapters(Collection<INopModelAdapter> adapterList) {
        if (adapterList != null) {
            for (INopModelAdapter adapter : adapterList) {
                registerAdapter(adapter);
            }
        }
    }

    /**
     * 全部适配器声明的文件后缀并集（供资源枚举集扩展）
     */
    public Set<String> getAllSupportedFileTypes() {
        return new LinkedHashSet<>(adaptersByFileType.keySet());
    }
}
