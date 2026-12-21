/**
 * REST workbench argument helpers (design 03-frontend-architecture): type
 * string → control mapping and form value assembly. Pure functions, DOM-free.
 */

/**
 * Maps an SDL type text to an input control kind (design D-06: the string type
 * only drives control selection, not validation semantics).
 * Returns 'number' | 'boolean' | 'json' | 'text'.
 */
export function argControlType(typeText) {
    const base = (typeText || 'String').replace(/[[\]!]/g, '').trim();
    if (['Int', 'Long', 'Short', 'Byte', 'Float', 'Double', 'BigDecimal', 'BigInteger'].includes(base))
        return 'number';
    if (base === 'Boolean')
        return 'boolean';
    if (['Map', 'Any', 'Object'].includes(base) || base.endsWith('Input'))
        return 'json';
    return 'text';
}

/**
 * Assembles the request args object from the form values.
 * - number: parsed as number when possible, raw string kept otherwise
 * - boolean: 'true'/'false' → boolean
 * - json: parsed via JSON.parse (invalid JSON throws with the arg name)
 * - text: verbatim; empty string → omitted
 */
export function buildArgsJson(argDefs, values) {
    const out = {};
    for (const def of argDefs || []) {
        const raw = values ? values[def.name] : undefined;
        if (raw == null || raw === '')
            continue;
        const kind = argControlType(def.type);
        if (kind === 'number') {
            const num = Number(raw);
            out[def.name] = Number.isNaN(num) ? raw : num;
        } else if (kind === 'boolean') {
            if (raw === 'true')
                out[def.name] = true;
            else if (raw === 'false')
                out[def.name] = false;
            else
                out[def.name] = raw;
        } else if (kind === 'json') {
            try {
                out[def.name] = typeof raw === 'string' ? JSON.parse(raw) : raw;
            } catch (e) {
                const err = new Error(`Argument "${def.name}" is not valid JSON: ${e.message}`);
                err.argName = def.name;
                throw err;
            }
        } else {
            out[def.name] = raw;
        }
    }
    return out;
}

/**
 * Builds the cURL preview for the Try-it-out echo (P0-7). Token values are
 * masked so they never appear on screen or in history copies.
 */
export function buildCurl(url, token, bodyText) {
    const lines = [`curl -X POST '${url}'`];
    if (token)
        lines.push(`  -H 'x-access-token: <redacted>'`);
    lines.push(`  -H 'Content-Type: application/json'`);
    if (bodyText)
        lines.push(`  -d '${bodyText.replace(/'/g, "'\\''")}'`);
    return lines.join(' \\\n');
}
