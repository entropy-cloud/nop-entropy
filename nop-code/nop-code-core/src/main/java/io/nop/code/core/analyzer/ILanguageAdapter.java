package io.nop.code.core.analyzer;

import java.util.List;

import io.nop.code.core.model.CodeLanguage;
/**
 * 语言适配器接口
 */
public interface ILanguageAdapter {
    CodeLanguage getLanguage();

    ICodeFileAnalyzer getFileAnalyzer();

    List<String> getFileExtensions();

    List<String> getExcludePatterns();

    /**
     * 注册项目源码根（目录字符串，绝对路径），供符号求解器解析项目自身的类型
     * （跨类调用边的 calleeQualifiedName 依赖它）。默认无操作：不支持源码根概念的语言适配器直接忽略。
     * 传入空表 = 清除既有注册。索引目录入口在扫描前调用（见 CodeIndexService）。
     */
    default void setSourceRoots(List<String> sourceRoots) {
    }

    /**
     * 当前生效的源码根（未实现该概念的适配器返回空表）。索引入口用它把"调用方显式提供的
     * 依赖源码根（如 --dep-source-root）"与"项目内自动发现的根"做并集后回写。
     */
    default List<String> getSourceRoots() {
        return List.of();
    }
}
