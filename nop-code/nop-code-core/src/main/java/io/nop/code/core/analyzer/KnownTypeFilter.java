package io.nop.code.core.analyzer;

import java.util.Set;

/**
 * plan 2649 F-03 裁定（白名单前置过滤，非解析判定）：返回类型的短名落在语言内建/已知
 * 不可在本文件解析的类型集合中时，不登记 PENDING unresolvedRef——这些引用永远无法由
 * 重解析管线回填，批量登记只会污染 unresolved 表并抬高重解析成本（宁缺毋错）。
 * 两种语言共用一份，避免各写一份语义不一致的过滤（findings F-10 教训）。
 */
public final class KnownTypeFilter {

    /** Java：void/原始类型 + 常见 java.lang/java.util 并发类型（按简单名匹配） */
    private static final Set<String> JAVA_KNOWN = Set.of(
            "void", "boolean", "byte", "short", "int", "long", "char", "float", "double",
            "String", "Integer", "Long", "Double", "Float", "Boolean", "Byte", "Short",
            "Character", "Object", "Class", "Number", "Math", "System", "Thread", "Runnable",
            "Iterable", "Comparable", "Exception", "RuntimeException", "Throwable",
            "BigInteger", "BigDecimal",
            "List", "Set", "Map", "Collection", "Optional", "Future", "CompletableFuture",
            "CompletionStage");

    /** TypeScript：语言内建类型 + 常见标准库泛型外壳 */
    private static final Set<String> TS_KNOWN = Set.of(
            "any", "unknown", "never", "void", "string", "number", "boolean", "object",
            "symbol", "bigint", "null", "undefined",
            "Promise", "Array", "ReadonlyArray", "Record", "Partial", "Required",
            "Map", "Set", "Date", "RegExp", "Error", "JSON", "Math", "Function");

    public static boolean isKnownJavaType(String shortName) {
        return shortName != null && JAVA_KNOWN.contains(shortName);
    }

    public static boolean isKnownTypeScriptType(String shortName) {
        return shortName != null && TS_KNOWN.contains(shortName);
    }

    private KnownTypeFilter() {
    }
}
