/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource;

import io.nop.commons.lang.IDestroyable;
import io.nop.commons.lang.IRefreshable;
import io.nop.core.resource.impl.VirtualFile;
import jakarta.annotation.Nonnull;

import java.util.List;
import java.util.Set;

/**
 * 类似于Docker使用的差量文件系统，内部由多层IResourceStore组成，对外暴露为统一的路径空间，并支持差量定制。
 */
public interface IVirtualFileSystem extends IResourceStore, IDestroyable, IRefreshable {

    IResource getRawResource(String path, boolean returnNullIfExists);

    default IFile getVirtualFile(String path) {
        return new VirtualFile(this, getResource(path));
    }

    void registerNamespaceHandler(@Nonnull IResourceNamespaceHandler handler);

    void unregisterNamespaceHandler(@Nonnull IResourceNamespaceHandler handler);

    /**
     * GraalVM生成native镜像时不支持类路径扫描，需要将事先收集类路径下资源文件
     */
    Set<String> getClassPathResources();

    default void updateInMemoryLayer(IResourceStore layer) {

    }

    default IResourceStore getInMemoryLayer() {
        return null;
    }

    /**
     * 返回当前生效的差量层 id，按查找优先级从高到低排列（index 0 优先级最高）。
     * <p>
     * null 表示该实现不支持报告层信息；空列表表示支持报告但当前没有差量层。列表不包含 tenant 层、
     * 内存覆盖层和基础层。
     * <p>
     * 返回的列表不可变，调用方不得修改。每次调用返回当前 VFS 代际的快照，VFS refresh 后必须重新调用，
     * 不得跨 refresh 缓存。实现必须允许并发调用。
     */
    default List<String> getDeltaLayerIds() {
        return null;
    }

    default void refresh(boolean refreshDepends) {

    }
}
