export declare const DEV_SERVER_PORT_RANGE = 200;
/**
 * Worktree-derived dev-server port: 4175 + (sha256(root) first-12-hex-chars mod 200).
 * The slice(0, 12) truncation is part of the contract — a full-digest BigInt mod
 * would yield different anchors (main worktree: truncated 178 → 4353 vs full 90 → 4265).
 */
export declare function deriveDevServerPort(worktreeRoot: string): number;
/** Walk up from startDir to the nearest ancestor holding `.git` (file or dir) or `pnpm-workspace.yaml`; fall back to startDir. */
export declare function resolveWorktreeRoot(startDir?: string): string;
//# sourceMappingURL=worktree-port.d.ts.map