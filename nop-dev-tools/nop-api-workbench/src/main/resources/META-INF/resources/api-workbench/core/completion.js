/**
 * Pure completion logic for the GraphQL editor (P0-1/P0-3). DOM-free so the
 * rules stay unit-testable; the editor layer only consumes the suggestions.
 */

const NAME_BEFORE_CURSOR = /[_A-Za-z][_A-Za-z0-9]*$/;

/**
 * Computes completion suggestions for the query text at the cursor offset.
 * Returns [{label, detail, kind}] where kind is 'field'|'arg'|'type'|'keyword'.
 */
export function suggestCompletions(schema, text, cursor) {
    if (!schema)
        return [];
    const before = text.slice(0, cursor);
    const prefixMatch = NAME_BEFORE_CURSOR.exec(before);
    const prefix = prefixMatch ? prefixMatch[0].toLowerCase() : '';

    const context = detectContext(schema, before, cursor);
    let suggestions = [];
    if (context.kind === 'root') {
        suggestions = context.operation
                ? schema.rootFields(context.operation).map(f => ({
                    label: f.name, detail: f.type || '', kind: 'field'
                }))
                : [];
    } else if (context.kind === 'selection') {
        suggestions = completeSelection(schema, context.typeName, context.fieldPath);
    } else if (context.kind === 'arg') {
        suggestions = completeArgs(schema, context.typeName, context.operation, context.fieldName);
    }

    if (prefix)
        suggestions = suggestions.filter(s => s.label.toLowerCase().startsWith(prefix));
    return suggestions.slice(0, 30);
}

/**
 * True when the field at the cursor is a non-scalar that has sub-selections
 * (P0-3 leaf expansion): callers use `autoExpandSelection` below.
 */
export function autoExpandSelection(schema, operation, fieldName, argText = '') {
    const root = schema.getType(schema.roots[operation] || '');
    if (!root)
        return '';
    const field = root.fields.find(f => f.name === fieldName);
    if (!field)
        return fieldName;
    const inner = argText ? `${fieldName}(${argText})` : fieldName;
    const typeName = baseTypeName(field.type);
    const type = schema.getType(typeName);
    if (!type || !type.fields || type.fields.length === 0)
        return inner; // scalar leaf: no expansion
    const leaves = type.fields.map(child => {
        const childType = schema.getType(baseTypeName(child.type));
        if (childType && childType.fields && childType.fields.length > 0) {
            // non-scalar child: one level deep only
            return `${child.name} { ${childType.fields.slice(0, 3).map(c => c.name).join(' ')} }`;
        }
        return child.name;
    });
    return `${inner} {\n  ${leaves.join('\n  ')}\n}`;
}

function completeSelection(schema, typeName, fieldPath) {
    const type = schema.getType(typeName);
    if (!type || !type.fields)
        return [];
    const lastField = fieldPath[fieldPath.length - 1];
    if (!lastField) {
        return type.fields.map(f => ({label: f.name, detail: f.type || '', kind: 'field'}));
    }
    const current = type.fields.find(f => f.name === lastField);
    if (!current)
        return type.fields.map(f => ({label: f.name, detail: f.type || '', kind: 'field'}));
    const nested = schema.getType(baseTypeName(current.type));
    if (nested && nested.fields)
        return nested.fields.map(f => ({label: f.name, detail: f.type || '', kind: 'field'}));
    return [];
}

function completeArgs(schema, typeName, operation, fieldName) {
    const type = schema.getType(typeName);
    if (!type)
        return [];
    const field = type.fields.find(f => f.name === fieldName);
    if (!field)
        return [];
    return field.args.map(a => ({label: `${a.name}:`, detail: a.type || '', kind: 'arg'}));
}

function detectContext(schema, before, cursor) {
    // find the active root operation keyword
    const rootMatch = /(^|\n)\s*(query|mutation|subscription)\b/g;
    let operation = null;
    let m;
    while ((m = rootMatch.exec(before)) !== null)
        operation = m[2];

    const rootType = schema.getType(schema.roots[operation] || '');
    if (!rootType)
        return {kind: operation ? 'root' : 'keyword', operation};

    // scan the text maintaining a selection stack: each '{' resolves against
    // the last field name seen at the current level.
    const stack = [{typeName: rootType.name, path: []}];
    let lastFieldName = null;
    let i = 0;
    const n = before.length;
    while (i < n) {
        const c = before[i];
        if (/\s/.test(c)) {
            i++;
            continue;
        }
        if (c === '(') {
            // argument list: skip it; the name before '(' stays lastFieldName
            let depth = 0;
            i++;
            while (i < n) {
                if (before[i] === '(')
                    depth++;
                else if (before[i] === ')') {
                    if (depth === 0)
                        break;
                    depth--;
                } else if (before[i] === '"') {
                    i = skipString(before, i);
                }
                i++;
            }
            i++;
            continue;
        }
        if (c === '"') {
            i = skipString(before, i);
            continue;
        }
        if (c === '{') {
            const top = stack[stack.length - 1];
            const type = schema.getType(top.typeName);
            let nextTypeName = null;
            if (type && type.fields) {
                const field = type.fields.find(f => f.name === lastFieldName);
                nextTypeName = field ? baseTypeName(field.type) : top.typeName;
            }
            stack.push({typeName: nextTypeName || top.typeName, path: [...top.path, lastFieldName].filter(Boolean)});
            lastFieldName = null;
            i++;
            continue;
        }
        if (c === '}') {
            if (stack.length > 1)
                stack.pop();
            lastFieldName = null;
            i++;
            continue;
        }
        // word or punctuation
        const match = /^[_A-Za-z][_A-Za-z0-9]*/.exec(before.slice(i));
        if (match && !['query', 'mutation', 'subscription'].includes(match[0])) {
            lastFieldName = match[0];
            i += match[0].length;
        } else {
            i++;
        }
    }

    const top = stack[stack.length - 1];
    if (stack.length === 1)
        return {kind: 'root', operation};
    return {kind: 'selection', typeName: top.typeName, fieldPath: top.path, operation};
}

function skipString(text, start) {
    let i = start + 1;
    while (i < text.length) {
        if (text[i] === '\\')
            i++;
        else if (text[i] === '"')
            return i;
        i++;
    }
    return i;
}

function baseTypeName(typeText) {
    return (typeText || '').replace(/[[\]!]/g, '').trim();
}
