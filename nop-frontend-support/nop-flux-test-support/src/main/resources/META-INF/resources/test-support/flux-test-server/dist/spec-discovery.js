import { readdirSync, statSync } from 'node:fs';
import path from 'node:path';
export function collectSpecFiles(args) {
    const specArg = args.spec;
    if (specArg && specArg.length) {
        const list = Array.isArray(specArg) ? specArg : [specArg];
        const resolved = list.map((p) => path.resolve(p));
        // Dedupe while keeping first-seen order; sort like --dir mode for stable
        // dispatch order.
        return [...new Set(resolved)].sort();
    }
    const dir = path.resolve(args.dir ?? 'tests/e2e/flux');
    const out = [];
    const walk = (d) => {
        for (const name of readdirSync(d)) {
            const full = path.join(d, name);
            if (statSync(full).isDirectory())
                walk(full);
            else if (name.endsWith('.flux-spec.ts'))
                out.push(full);
        }
    };
    walk(dir);
    return out.sort();
}
