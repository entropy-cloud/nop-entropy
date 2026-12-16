import type { RunSummary } from '../runner.js';
export declare function renderTerminal(summary: RunSummary): string;
export declare function createTerminalReporter(): {
    name: 'list';
    report(summary: RunSummary): {
        stdout: string;
    };
};
//# sourceMappingURL=terminal.d.ts.map