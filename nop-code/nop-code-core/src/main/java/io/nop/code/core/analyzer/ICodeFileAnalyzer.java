package io.nop.code.core.analyzer;

import java.util.List;

import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeLanguage;
/**
 * 代码文件分析器接口
 */
public interface ICodeFileAnalyzer {
    CodeLanguage getLanguage();

    /**
     * Analyze one file. Implementations that need the index scope override this and
     * receive a {@link CodeAnalysisContext}; the default bridges to the legacy form
     * with a null scope (tests, ad-hoc tooling).
     */
    default CodeFileAnalysisResult analyze(CodeAnalysisContext context) {
        return analyze(context.getFilePath(), context.getSourceCode());
    }

    CodeFileAnalysisResult analyze(String filePath, String sourceCode);

    List<String> getFileExtensions();

    default int countLines(String source) {
        if (source == null || source.isBlank()) {
            return 0;
        }
        return source.split("\r?\n").length;
    }
}
