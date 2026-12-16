import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { FluxTestError } from './errors.js';
let cachedSource = null;
/**
 * Resolve the axe-core browser bundle. pnpm does not hoist, so a bare root
 * resolve fails; the primary path is this package's explicit `axe-core`
 * devDependency, with a fallback through the `@axe-core/playwright` context
 * (which carries axe-core as its own dependency).
 */
export function resolveAxeSource() {
    if (cachedSource)
        return cachedSource;
    const here = fileURLToPath(import.meta.url);
    const candidates = [
        () => createRequire(here).resolve('axe-core/axe.min.js'),
        () => {
            const axePlaywright = createRequire(here).resolve('@axe-core/playwright/package.json');
            return createRequire(axePlaywright).resolve('axe-core/axe.min.js');
        },
        () => path.join(path.dirname(here), '../../../node_modules/axe-core/axe.min.js'),
    ];
    const errors = [];
    for (const attempt of candidates) {
        try {
            cachedSource = readFileSync(attempt(), 'utf8');
            return cachedSource;
        }
        catch (err) {
            errors.push(String(err instanceof Error ? err.message : err));
        }
    }
    throw new FluxTestError('axe-source-unavailable', `cannot resolve axe-core/axe.min.js: ${errors.join(' | ')}`);
}
/** Reset the memoized bundle (test hook). */
export function resetAxeSourceCache() {
    cachedSource = null;
}
/** Analysis expression run via Runtime.evaluate after axe-core injection. */
export function buildAxeRunExpression(options) {
    const runOnly = options.withRules?.length
        ? `runOnly: { type: 'rule', values: ${JSON.stringify(options.withRules)} }`
        : options.withTags?.length
            ? `runOnly: { type: 'tags', values: ${JSON.stringify(options.withTags)} }`
            : '';
    return `(async function () {
  const axe = window.axe;
  if (!axe) throw new Error('axe-core not injected');
  const results = await axe.run(document, { ${runOnly} });
  return {
    violations: results.violations.map((v) => ({
      id: v.id,
      impact: v.impact ?? null,
      tags: v.tags,
      nodeCount: v.nodes.length,
      nodes: v.nodes.map((n) => ({ target: n.target, html: n.html })),
    })),
    passes: results.passes.length,
    incomplete: results.incomplete.length,
    inapplicable: results.inapplicable.length,
  };
})()`;
}
