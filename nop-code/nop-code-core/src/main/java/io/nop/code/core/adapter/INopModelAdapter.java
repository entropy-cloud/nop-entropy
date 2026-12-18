package io.nop.code.core.adapter;

import io.nop.code.core.model.CodeSymbol;
import io.nop.core.resource.IResource;

import java.util.List;

/**
 * 平台模型适配 SPI（WI4，roadmap deep-analysis；设计 deep-nop-analysis-design.md §4.2）。
 *
 * 独立于文本驱动的 {@code ILanguageAdapter} 管线：输入已加载的模型对象
 * （BizModel/ObjMeta/OrmModel 等），输出扁平 {@link CodeSymbol} 树（parentId 结构，
 * 与 Java 符号同管线持久化）。实现约定：
 *
 * <ul>
 *   <li>getSupportedFileTypes() 声明可适配的文件后缀（如 "xbiz"），遍历方据此扩展
 *       资源枚举集；不在此列的文件不会被分派。</li>
 *   <li>后缀未注册为平台组件模型的类型（如 xbiz），由实现自加载
 *       （如 DslModelParser 直解析），不依赖 ResourceComponentManager。</li>
 *   <li>产出的 CodeSymbol 的 id 置空；parentId 填父符号的 qualifiedName
 *       （根符号 parentId 为 null），由落库方按确定性规则
 *       sha256(indexId:filePath:qualifiedName) 前 36 位赋 id 并解析 parentId。</li>
 *   <li>模型对象来自共享缓存，实现必须只读，不得修改模型。</li>
 * </ul>
 */
public interface INopModelAdapter {

    /**
     * 声明可适配的文件后缀（如 "xbiz"、"orm.xml"），用于资源枚举集扩展
     */
    java.util.Set<String> getSupportedFileTypes();

    /**
     * 将已加载模型对象适配为扁平符号树（id/parentId 置空）
     *
     * @param resource 模型资源（filePath 用于符号定位）
     * @param model    已加载的模型对象（BizModel/ObjMetaImpl/OrmModel 等）
     * @return 扁平符号列表；不支持时返回空列表（路由层保证只分派已声明类型）
     */
    List<CodeSymbol> adaptSymbols(IResource resource, Object model);
}
