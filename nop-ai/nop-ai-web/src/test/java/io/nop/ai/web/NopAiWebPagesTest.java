
package io.nop.ai.web;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.module.ModuleManager;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.web.page.PageProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class NopAiWebPagesTest extends JunitBaseTestCase {

    @Inject
    PageProvider pageProvider;

    @Test
    public void testValidateAllPages() {
        List<IResource> pageFiles = new ArrayList<>();
        ModuleManager.instance().getEnabledModules(true).forEach(module -> {
            pageFiles.addAll(VirtualFileSystem.instance().findAll("/" + module.getModuleId(), "pages/*/*.page.yaml"));
        });
        assertFalse(pageFiles.isEmpty(), "expected at least one page definition to validate");

        pageProvider.validateAllPages();

        for (IResource resource : pageFiles) {
            assertNotNull(pageProvider.getPage(resource.getPath(), "zh-CN"),
                    "page should be loadable after validation: " + resource.getPath());
        }
    }

    /**
     * plan 2688 Phase 3（页装配显式钉）：NopAiQuotaWallet 管理 CRUD 页（2684 产物）+
     * 余额查询页（2688 balance.page.yaml）真实装载（GenPage/AMIS 编译通过）。
     */
    @Test
    public void testQuotaWalletPagesLoadable() {
        for (String path : new String[]{
                "/nop/ai/pages/NopAiQuotaWallet/main.page.yaml",
                "/nop/ai/pages/NopAiQuotaWallet/picker.page.yaml",
                "/nop/ai/pages/NopAiQuotaWallet/balance.page.yaml"}) {
            IResource resource = VirtualFileSystem.instance().getResource(path);
            assertTrue(resource.exists(), "wallet page resource exists: " + path);
            assertNotNull(pageProvider.getPage(path, "zh-CN"), "wallet page loadable: " + path);
        }
    }
}
