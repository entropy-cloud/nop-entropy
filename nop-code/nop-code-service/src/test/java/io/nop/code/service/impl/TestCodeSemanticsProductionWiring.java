package io.nop.code.service.impl;

import io.nop.code.core.analyzer.ILanguageAdapter;
import io.nop.code.core.analyzer.ProjectAnalyzer;
import io.nop.code.core.adapter.LanguageAdapterRegistry;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.semantics.CodeSemanticsEngine;
import io.nop.code.core.semantics.RefactorPolicyRule;
import io.nop.commons.util.FileHelper;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.1 (plan 37) 生产接线验证（closure audit Fix-2）：CodeIndexService 装配路径
 * 必须真实挂接 code-semantics 引擎（引擎后处理）与 extractor 边通道——
 * 否则规则文件变更触发的 full rebuild 语义阶段是 no-op。
 *
 * fixture 模型仅含 refactorPolicy（不产出符号/边），不扰动既有分析类测试。
 */
public class TestCodeSemanticsProductionWiring {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private static LanguageAdapterRegistry newRegistry() {
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new ILanguageAdapter() {
            @Override
            public CodeLanguage getLanguage() {
                return CodeLanguage.JAVA;
            }

            @Override
            public io.nop.code.core.analyzer.ICodeFileAnalyzer getFileAnalyzer() {
                return null;
            }

            @Override
            public List<String> getFileExtensions() {
                return Collections.singletonList(".java");
            }

            @Override
            public List<String> getExcludePatterns() {
                return Collections.emptyList();
            }
        });
        return registry;
    }

    @Test
    void testWiringLoadsModelsAndAttachesEngine() {
        // 测试 VFS 在 /nop/code-semantics/ 下有 wiring fixture → 引擎非空并挂接
        CodeIndexService service = new CodeIndexService(newRegistry(), new ProjectAnalyzer(newRegistry()));

        CodeSemanticsEngine engine = service.getAnalyzer().getCodeSemanticsEngine();
        assertNotNull(engine, "production assembly must attach the code-semantics engine");
        // N10.2：基线模型随 nop-code-meta 分发后，引擎 models = nop-baseline + wiring fixture
        assertEquals(2, engine.getModels().size(), "baseline + wiring fixture must both load");
        assertEquals("nop-baseline", engine.getModels().get(0).getName());

        // 基线四规则族字段断言（xdef 包装结构）
        assertEquals(1, engine.getModels().get(0).getPropertyMappings().size());
        var pm = engine.getModels().get(0).getPropertyMappings().get(0);
        assertEquals("java-bean", pm.id());
        assertEquals(3, pm.accessors().size());
        assertEquals(1, pm.excludes().size());
        assertEquals("getId", pm.excludes().get(0).pattern());
        assertEquals("io.nop.orm.IOrmEntity", pm.excludes().get(0).owner());
        assertEquals(1, engine.getModels().get(0).getStringPropPaths().size());
        assertEquals(5, engine.getModels().get(0).getStringPropPaths().get(0).contexts().size(),
                "baseline nop-prop-usage has 5 contexts (xmeta/orm.xml/BeanTool/FilterBeans/graphql)");
        assertEquals(1, engine.getModels().get(0).getClassFolds().size());
        assertEquals("nop-gen-split", engine.getModels().get(0).getClassFolds().get(0).id());

        assertEquals("wiring-refactor", engine.getModels().get(1).getRefactorPolicies().get(0).id());
        assertTrue(engine.getForbiddenEditGlobs().contains("**/_gen/**"),
                "refactorPolicy surface must be loaded (baseline + fixture)");
    }

    @Test
    void testOffSwitchDisablesEngine() {
        System.setProperty("nop.code.code-semantics.enabled", "false");
        try {
            assertNull(CodeIndexService.buildCodeSemanticsEngine(),
                    "off-switch must return null (engine not attached)");
        } finally {
            System.clearProperty("nop.code.code-semantics.enabled");
        }
        // 默认恢复为 on
        assertNotNull(CodeIndexService.buildCodeSemanticsEngine(),
                "default must be enabled (baseline loaded)");
    }
}
