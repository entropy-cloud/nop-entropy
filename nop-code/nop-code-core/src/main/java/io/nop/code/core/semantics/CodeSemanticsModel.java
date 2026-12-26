package io.nop.code.core.semantics;

import java.util.Collections;
import java.util.List;

/**
 * N10.1: {@code code-semantics} DSL 的强类型模型（语法见
 * {@code /nop/code/schema/code-semantics.xdef}，设计
 * {@code ai-dev/design/nop-code/platform-semantics-design.md} §3.1）。
 *
 * <p>四类规则彼此独立、可按需组合；每条规则携带非空 {@code id} 作为其命名空间
 * 标识。模型不可变；多个模型可同时装载，冲突消解见 {@code CodeSemanticsConflictResolver}
 * （设计 §4.2：特异性优先 → 置信度 → 模型装载序）。</p>
 */
public final class CodeSemanticsModel {
    private final String name;
    private final List<PropertyMappingRule> propertyMappings;
    private final List<StringPropPathRule> stringPropPaths;
    private final List<ClassFoldRule> classFolds;
    private final List<RefactorPolicyRule> refactorPolicies;
    private final List<UsagePolicyRule> usagePolicies;

    /** 兼容既有调用面（Plan 45 前的四族签名）：usagePolicies 视为空。 */
    public CodeSemanticsModel(String name, List<PropertyMappingRule> propertyMappings,
                              List<StringPropPathRule> stringPropPaths,
                              List<ClassFoldRule> classFolds,
                              List<RefactorPolicyRule> refactorPolicies) {
        this(name, propertyMappings, stringPropPaths, classFolds, refactorPolicies, null);
    }

    public CodeSemanticsModel(String name, List<PropertyMappingRule> propertyMappings,
                              List<StringPropPathRule> stringPropPaths,
                              List<ClassFoldRule> classFolds,
                              List<RefactorPolicyRule> refactorPolicies,
                              List<UsagePolicyRule> usagePolicies) {
        this.name = name;
        this.propertyMappings = immutable(propertyMappings);
        this.stringPropPaths = immutable(stringPropPaths);
        this.classFolds = immutable(classFolds);
        this.refactorPolicies = immutable(refactorPolicies);
        this.usagePolicies = immutable(usagePolicies);
    }

    private static <T> List<T> immutable(List<T> list) {
        return list == null ? Collections.emptyList() : Collections.unmodifiableList(list);
    }

    public String getName() {
        return name;
    }

    public List<PropertyMappingRule> getPropertyMappings() {
        return propertyMappings;
    }

    public List<StringPropPathRule> getStringPropPaths() {
        return stringPropPaths;
    }

    public List<ClassFoldRule> getClassFolds() {
        return classFolds;
    }

    public List<RefactorPolicyRule> getRefactorPolicies() {
        return refactorPolicies;
    }

    public List<UsagePolicyRule> getUsagePolicies() {
        return usagePolicies;
    }
}
