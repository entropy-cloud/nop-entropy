package io.nop.code.core.resdep;

import io.nop.core.resource.IResource;

import java.util.List;
import java.util.Set;

/**
 * 资源级语义边提取 SPI（WI6，plan 2615；设计 deep-nop-analysis-design.md §4.3）。
 *
 * 独立于符号级 ISemanticEdgeExtractor（后者输入 SymbolTable/CallGraph，无法表达
 * 资源路径边）。实现约定：
 * <ul>
 *   <li>getSupportedFileTypes() 声明可提取的文件后缀，遍历方据此分派。</li>
 *   <li>extract 接收资源与（如可用）已加载模型对象；实现只读，不得修改模型。</li>
 *   <li>返回 {@link ResourceEdgeFact} 列表（fromPath 由调用方补齐为资源路径）；
 *       无法静态解析的引用以 resolved=false 事实显式落库（诚实信封），不静默丢弃。</li>
 * </ul>
 */
public interface IResourceEdgeExtractor {

    Set<String> getSupportedFileTypes();

    /**
     * @param resource        资源
     * @param model           已加载模型对象（XNode/Map 等；未注册类型为 null，实现自加载）
     * @param collectedPaths  本次索引运行已收集的资源路径集（用于解析目标）
     */
    List<ResourceEdgeFact> extract(IResource resource, Object model, Set<String> collectedPaths);
}
