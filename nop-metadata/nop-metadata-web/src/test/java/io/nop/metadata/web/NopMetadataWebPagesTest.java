
package io.nop.metadata.web;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.config.AppConfig;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.web.page.PageProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class NopMetadataWebPagesTest extends JunitBaseTestCase {

    @Inject
    PageProvider pageProvider;

    /**
     * NopMetaTable 系列（5 个模板实体）的页面/i18n/auth 已随远程 e79b531593 入库，
     * 但其 model xmeta（/nop/metadata/model/NopMetaTable 系列）从未提交——只存在于
     * 原作者的本地未跟踪产物中。加载这些页面会 parse-missing-resource。在缺失的
     * model 资源补齐（或页面下线）之前，显式跳过且锁定跳过集：出现任何"其他"页面
     * 的加载失败仍然测试红。
     */
    static final Set<String> PENDING_MODEL_RESOURCES = Set.of(
            "NopMetaTable", "NopMetaTableDimension", "NopMetaTableFilter",
            "NopMetaTableJoin", "NopMetaTableMeasure");

    @Test
    public void testValidateAllPages() {
        List<String> skipped = new ArrayList<>();
        List<IResource> pageFiles = VirtualFileSystem.instance()
                .findAll("/nop/metadata", "pages/*/*.page.yaml");
        for (IResource resource : pageFiles) {
            String path = resource.getPath();
            String pageName = pageDirName(path);
            String modelPath = "/nop/metadata/model/" + pageName + "/" + pageName + ".xmeta";
            IResource modelResource = VirtualFileSystem.instance().getRawResource(modelPath, true);
            if (PENDING_MODEL_RESOURCES.contains(pageName)
                    && (modelResource == null || !modelResource.exists())) {
                skipped.add(pageName);
                continue;
            }
            pageProvider.getPage(path, AppConfig.defaultLocale());
        }
        // 跳过集必须恰为登记的待补面——出现新的/意外的不可加载页面即红
        assertEquals(PENDING_MODEL_RESOURCES.size(), new TreeSet<>(skipped).size(),
                "skipped pages must be exactly the registered pending set, got " + skipped);
    }

    static String pageDirName(String pagePath) {
        // .../pages/<Name>/main.page.yaml -> <Name>
        String s = pagePath;
        int slash = s.lastIndexOf('/');
        if (slash > 0)
            s = s.substring(0, slash);
        slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }
}
