/**
 * TR6 semantic attachment shape — single in-package source shared by the runner
 * record face and the viewer report face. The why view is re-exported from the
 * driver (the structural authority for the AssertResultPayload contract), so
 * runner, viewer and driver can never drift; type-only, no runtime cost and no
 * Node imports (the static HTML viewer bundle includes it).
 */
export {};
