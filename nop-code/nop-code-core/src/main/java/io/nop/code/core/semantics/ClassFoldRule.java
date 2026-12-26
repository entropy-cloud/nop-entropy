package io.nop.code.core.semantics;

/**
 * classFold 规则（拆分类折叠）。折叠仅在 {@link Guard} 全部佐证成立时应用
 * （设计 §结论 5 三重佐证防误伤）；佐证之一由语言适配器确认 extends 边。
 */
public record ClassFoldRule(String id, String subclassPattern, String baseNamePattern,
                            Guard guard, Fold fold, OwnerModel ownerModel,
                            Visibility visibility) {

    public record Guard(boolean baseInGenDir, boolean sourceModelExists) {
    }

    public record Fold(String generatedMembers) {
    }

    public record OwnerModel(String glob, String linkBy) {
    }

    public record Visibility(String generatedClass) {
    }
}
