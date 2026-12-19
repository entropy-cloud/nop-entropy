/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.store;

import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceStore;

import java.util.List;
import java.util.Set;

/**
 * DefaultVirtualFileSystem内部实现时使用的接口。
 */
public interface IDeltaResourceStore extends IResourceStore {
    Set<String> getClassPathFiles();

    IResource getSuperResource(String path, boolean returnNullIfNotExists);

    IResource getRawResource(String path);

    void updateInMemoryLayer(IResourceStore resourceStore);

    IResourceStore getInMemoryLayer();

    /**
     * 返回当前生效的差量层 id，按查找优先级从高到低排列（index 0 优先级最高）。
     * <p>
     * null 表示该实现不支持报告层信息；空列表表示支持报告但当前没有差量层。列表不包含 tenant 层、
     * 内存覆盖层和基础层。
     * <p>
     * 返回的列表不可变，调用方不得修改。每次调用返回当前状态的快照。
     * 实现必须允许并发调用。
     */
    default List<String> getDeltaLayerIds() {
        return null;
    }
}
