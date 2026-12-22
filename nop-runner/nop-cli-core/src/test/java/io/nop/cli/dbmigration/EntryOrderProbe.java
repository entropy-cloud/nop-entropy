/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.dbmigration;

import jakarta.annotation.PostConstruct;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Records the runtime creation order of the container-level entry probe. One instance per
 * probe bean; the creation order is the order of {@link #CREATED}.
 */
public class EntryOrderProbe {

    static final List<String> CREATED = Collections.synchronizedList(new ArrayList<>());

    private String name;

    public void setName(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    @PostConstruct
    public void init() {
        CREATED.add(name);
    }

    static void clear() {
        CREATED.clear();
    }

    static List<String> created() {
        synchronized (CREATED) {
            return new ArrayList<>(CREATED);
        }
    }
}
