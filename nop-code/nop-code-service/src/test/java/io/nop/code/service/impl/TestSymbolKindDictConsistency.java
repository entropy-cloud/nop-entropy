package io.nop.code.service.impl;

import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.api.core.beans.DictBean;
import io.nop.api.core.beans.DictOptionBean;
import io.nop.core.dict.DictProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 45 Phase 1: symbol_kind 字典三源一致性——orm.xml 内联 dict（唯一事实源）、
 * codegen 生成的 symbol_kind.dict.yaml（`__XGEN_FORCE_OVERRIDE__` 生成物，禁手改）、
 * {@link CodeSymbolKind} 枚举三处对 CONFIG_VAR(112) 的声明必须一致。
 */
public class TestSymbolKindDictConsistency {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    void testEnumDeclaresConfigVar112() {
        assertEquals(112, CodeSymbolKind.CONFIG_VAR.getValue());
        assertEquals("CONFIG_VAR", CodeSymbolKind.CONFIG_VAR.name());
    }

    @Test
    void testGeneratedDictYamlDeclaresConfigVar112() {
        DictBean dict = DictProvider.instance().getDict(null, "code/symbol_kind", null, null);
        assertNotNull(dict, "generated symbol_kind dict must be loadable");
        DictOptionBean option = dict.getOptions() == null ? null : dict.getOptions().stream()
                .filter(o -> "112".equals(String.valueOf(o.getValue()))
                        && "配置变量".equals(o.getLabel()))
                .findFirst().orElse(null);
        assertNotNull(option, "generated dict yaml must contain CONFIG_VAR option (label=配置变量, value=112)");
        assertEquals("112", String.valueOf(option.getValue()));
        assertEquals("配置变量", option.getLabel());
    }

    @Test
    void testOrmModelInlineDictDeclaresConfigVar112() throws Exception {
        Path ormModel = resolveRepoPath("nop-code/model/nop-code.orm.xml");
        assertTrue(Files.exists(ormModel), "orm model must exist at " + ormModel);
        String xml = Files.readString(ormModel);
        assertTrue(xml.contains("<option code=\"CONFIG_VAR\" label=\"配置变量\" value=\"112\"/>"),
                "orm.xml inline symbol_kind dict is the single source of truth and must declare CONFIG_VAR=112");
    }

    private static Path resolveRepoPath(String relative) {
        // Surefire working dir = module dir (nop-code/nop-code-service)；向上两级到仓库根。
        Path moduleDir = Paths.get(System.getProperty("user.dir"));
        Path candidate = moduleDir.resolve(relative);
        if (Files.exists(candidate))
            return candidate;
        return moduleDir.getParent().getParent().resolve(relative);
    }
}
