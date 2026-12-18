package io.nop.code.service.api;

import java.util.Collection;

/**
 * 资源依赖索引服务：遍历 VFS 加载全部 XDSL 模型，以 ResourceDependsManager.collectDepends
 * 包裹加载收集依赖集，聚合为 NopResourceDependency 边集合落库（roadmap WI1，
 * 设计见 nop-code/design/deep-nop-analysis-design.md §4.1）。
 */
public interface IResourceDependencyIndexService {

    /**
     * 全量构建：对 vfsPath 下的全部已注册模型资源做依赖收集并落库为资源依赖边。
     * 边的 deltaLayer/layerPriority 按 _delta/{layer}/ 路径前缀推导；
     * 单模型加载失败记 self-edge（toPath=fromPath, resolved=false），不中断整体索引。
     *
     * @return 落库边数
     */
    int indexResourceDependencies(String indexId, String vfsPath);

    /**
     * 增量重建：对变更路径（作为 fromPath 或 toPath 命中的边）先删旧边；
     * 对被删边中以变更路径为 toPath 的 fromPath 资源集合，重跑依赖收集重建其出边（反向依赖修复）。
     *
     * @return 重建后落库边数
     */
    int rebuildEdgesForChangedPaths(String indexId, Collection<String> changedVfsPaths);
}
