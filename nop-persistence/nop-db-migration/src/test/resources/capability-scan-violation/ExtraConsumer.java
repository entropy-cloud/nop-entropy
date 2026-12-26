package capability.scan.violation;

import io.nop.dao.dialect.IDialect;

/**
 * Red-proof fixture for the T2 capability inventory source scan
 * ({@code TestDialectCapabilityConsistency}): this file lives outside the production
 * source tree, so the real-tree scan never sees it. The fixture test points the scanner
 * at this directory and asserts that an {@code isSupport*} consumer missing from the
 * inventory list is detected as an inventory gap — the mechanism that turns a newly
 * added production consumer into a red build instead of a silent pass.
 */
public final class ExtraConsumer {

    private ExtraConsumer() {
    }

    public static boolean probe(IDialect dialect) {
        return dialect.isSupportSavePoint();
    }
}
