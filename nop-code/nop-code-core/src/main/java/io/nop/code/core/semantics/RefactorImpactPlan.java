package io.nop.code.core.semantics;

import java.util.List;

/** N10.4 (plan 40)：rename 影响计划（面 → 文件集 + 逐文件处置动作 + 空面原因）。 */
public record RefactorImpactPlan(java.util.Set<String> affectedFiles,
                                 List<FileAction> fileActions,
                                 java.util.Map<String, String> zeroFaceReasons) {

    public record FileAction(String filePath, String action, String hint) {
        public boolean isRedirectToModel() {
            return RefactorImpactPlanner.ACTION_REDIRECT_TO_MODEL.equals(action);
        }
    }

    public List<FileAction> actionsFor(String filePath) {
        return fileActions.stream().filter(a -> a.filePath().equals(filePath)).toList();
    }
}
