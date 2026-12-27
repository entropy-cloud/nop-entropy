import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import path from 'node:path';
const DEV_SERVER_BASE_PORT = 4175;
export const DEV_SERVER_PORT_RANGE = 200;
/**
 * Worktree-derived dev-server port: 4175 + (sha256(root) first-12-hex-chars mod 200).
 * The slice(0, 12) truncation is part of the contract — a full-digest BigInt mod
 * would yield different anchors (main worktree: truncated 178 → 4353 vs full 90 → 4265).
 */
export function deriveDevServerPort(worktreeRoot) {
    const digest = createHash('sha256').update(path.resolve(worktreeRoot)).digest('hex');
    return DEV_SERVER_BASE_PORT + (parseInt(digest.slice(0, 12), 16) % DEV_SERVER_PORT_RANGE);
}
/** Walk up from startDir to the nearest ancestor holding `.git` (file or dir) or `pnpm-workspace.yaml`; fall back to startDir. */
export function resolveWorktreeRoot(startDir = process.cwd()) {
    const start = path.resolve(startDir);
    let current = start;
    for (;;) {
        if (existsSync(path.join(current, '.git')) || existsSync(path.join(current, 'pnpm-workspace.yaml'))) {
            return current;
        }
        const parent = path.dirname(current);
        if (parent === current)
            return start;
        current = parent;
    }
}
