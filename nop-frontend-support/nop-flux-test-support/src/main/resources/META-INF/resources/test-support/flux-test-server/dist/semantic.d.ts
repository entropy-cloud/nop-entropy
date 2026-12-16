/**
 * TR6 semantic attachment shape — single in-package source shared by the runner
 * record face and the viewer report face. The why view is re-exported from the
 * driver (the structural authority for the AssertResultPayload contract), so
 * runner, viewer and driver can never drift; type-only, no runtime cost and no
 * Node imports (the static HTML viewer bundle includes it).
 */
export type { WhySemanticView, SchemaFrameView } from '@nop-chaos/flux-test-driver';
import type { WhySemanticView, SchemaFrameView } from '@nop-chaos/flux-test-driver';
/** Structured kernel evidence attached to a semantic assertion (expect.cid/why/scope). */
export interface AssertionSemantic {
    cid?: string | number;
    why?: WhySemanticView;
    scopePath?: string;
    /** WT4 cid→schema code frame (absent = unmounted/kernel degraded — honest absence). */
    schemaFrame?: SchemaFrameView;
}
//# sourceMappingURL=semantic.d.ts.map