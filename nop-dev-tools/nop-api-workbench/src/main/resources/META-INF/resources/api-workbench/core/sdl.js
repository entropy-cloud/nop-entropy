/**
 * Lightweight GraphQL SDL parser for the workbench (design 03-frontend-architecture).
 * Extracts type definitions, root operation types, fields, arguments (with
 * defaults and descriptions) — enough for the documentation browser, completion
 * and building the remote REST tree from `/r/ApiWorkbench__schema` SDL.
 *
 * Scope (R-5): parsing only; formatting/validation are out of scope. Unknown
 * constructs are skipped rather than rejected so partially known schemas still
 * render in the UI.
 */

export class SdlSchema {
    constructor() {
        this.types = new Map();
        this.roots = {};
        this.scalars = new Set();
    }

    getType(name) {
        return this.types.get(name) || null;
    }

    rootFields(operation) {
        const typeName = this.roots[operation];
        const type = typeName ? this.types.get(typeName) : null;
        return type ? type.fields : [];
    }

    /**
     * Remote REST tree shape compatible with `/r/ApiWorkbench__bizTree`:
     * groups root operation fields by the `BizObj__method` prefix convention.
     */
    bizTree() {
        const tree = [];
        for (const operation of ['query', 'mutation', 'subscription']) {
            for (const field of this.rootFields(operation)) {
                const pos = field.name.indexOf('__');
                const bizObj = pos > 0 ? field.name.slice(0, pos) : operation;
                const method = pos > 0 ? field.name.slice(pos + 2) : field.name;
                let group = tree.find(g => g.bizObj === bizObj);
                if (!group) {
                    group = {bizObj, methods: []};
                    tree.push(group);
                }
                group.methods.push({
                    name: method,
                    operationId: field.name,
                    opType: operation,
                    returnType: field.type,
                    description: field.description,
                    args: field.args.map(a => ({name: a.name, type: a.type, description: a.description}))
                });
            }
        }
        for (const group of tree)
            group.methods.sort((a, b) => a.name.localeCompare(b.name));
        return tree;
    }
}

const NAME_RE = /^[_A-Za-z][_A-Za-z0-9]*$/;

export function parseSdl(sdl) {
    const schema = new SdlSchema();
    if (!sdl)
        return schema;

    const tokens = tokenize(sdl);
    let i = 0;
    while (i < tokens.length) {
        const token = tokens[i];
        if (token.value === 'schema') {
            i = parseSchemaBlock(tokens, i + 1, schema);
        } else if (token.value === 'scalar') {
            if (tokens[i + 1])
                schema.scalars.add(tokens[i + 1].value);
            i += 2;
        } else if (token.value === 'type' || token.value === 'input' || token.value === 'interface' || token.value === 'enum') {
            i = parseComposite(tokens, i, schema, token.value);
        } else if (token.value === 'union') {
            i = parseUnion(tokens, i, schema);
        } else if (token.value === 'directive') {
            i = skipBalanced(tokens, i + 1);
        } else {
            i++;
        }
    }
    return schema;
}

/**
 * Tokenizes SDL into {value, description} pairs. `"""` / `"` prose becomes a
 * description attached to the next definition; `#` comments are dropped;
 * punctuation `{ } ( ) : = , [ ]` are standalone tokens; `!` glues to the
 * preceding token (non-null marker).
 */
function tokenize(sdl) {
    const tokens = [];
    let pendingDescription = null;
    let i = 0;
    const n = sdl.length;
    while (i < n) {
        if (sdl.startsWith('"""', i)) {
            const end = sdl.indexOf('"""', i + 3);
            pendingDescription = normalizeDescription(end < 0 ? sdl.slice(i + 3) : sdl.slice(i + 3, end));
            i = end < 0 ? n : end + 3;
            continue;
        }
        const c = sdl[i];
        if (c === '"') {
            let j = i + 1;
            while (j < n && sdl[j] !== '"') {
                if (sdl[j] === '\\')
                    j++;
                j++;
            }
            pendingDescription = normalizeDescription(sdl.slice(i + 1, j));
            i = j + 1;
            continue;
        }
        if (c === '#') {
            const end = sdl.indexOf('\n', i);
            i = end < 0 ? n : end + 1;
            continue;
        }
        if (c === '{' || c === '}' || c === '(' || c === ')' || c === ':' || c === '=' || c === ',' || c === '[' || c === ']') {
            tokens.push({value: c, description: null});
            i++;
            continue;
        }
        if (c === '!' || /\s/.test(c)) {
            if (c === '!' && tokens.length > 0) {
                const last = tokens[tokens.length - 1];
                if (last.value !== '!' && !last.gluedBang && NAME_RE.test(last.value))
                    last.gluedBang = true;
            }
            i++;
            continue;
        }
        // word
        let j = i;
        while (j < n && !/[\s{}():=,\[\]!"#]/.test(sdl[j]))
            j++;
        const value = sdl.slice(i, j);
        const isDefKeyword = /^(type|input|interface|enum|union|scalar|schema|directive)$/.test(value);
        tokens.push({value, description: isDefKeyword ? null : pendingDescription});
        // descriptions attach to the definition NAME; keep them pending across
        // the definition keyword.
        if (!isDefKeyword)
            pendingDescription = null;
        i = j;
    }
    return tokens;
}

function normalizeDescription(text) {
    return (text || '').replace(/\s+/g, ' ').trim();
}

function parseSchemaBlock(tokens, i, schema) {
    let expectName = false;
    let currentOp = null;
    while (i < tokens.length && tokens[i].value !== '}') {
        const v = tokens[i].value;
        if (v === 'query' || v === 'mutation' || v === 'subscription') {
            currentOp = v;
            expectName = true;
        } else if (currentOp && NAME_RE.test(v)) {
            schema.roots[currentOp] = v;
            currentOp = null;
            expectName = false;
        }
        i++;
    }
    return i + 1;
}

function parseComposite(tokens, i, schema, kind) {
    const name = tokens[i + 1] ? tokens[i + 1].value : null;
    const def = {
        kind,
        name,
        description: tokens[i + 1] ? tokens[i + 1].description : null,
        fields: [],
        values: [],
        memberTypes: [],
        interfaces: []
    };
    let j = i + 2;
    while (j < tokens.length && tokens[j].value !== '{') {
        if (tokens[j].value === 'implements') {
            j++;
            while (j < tokens.length && tokens[j].value !== '{' && tokens[j].value !== '}') {
                if (tokens[j].value !== '&')
                    def.interfaces.push(tokens[j].value);
                j++;
            }
            continue;
        }
        j++;
    }
    if (tokens[j] && tokens[j].value === '{') {
        j++;
        while (j < tokens.length && tokens[j].value !== '}') {
            if (kind === 'enum') {
                if (tokens[j].value !== ',')
                    def.values.push({name: tokens[j].value, description: tokens[j].description});
                j++;
            } else {
                j = parseField(tokens, j, def);
            }
        }
        j++;
    }
    if (name)
        schema.types.set(name, def);
    return j;
}

function parseField(tokens, j, def) {
    if (tokens[j].value === ',')
        j++;
    const field = {
        name: tokens[j] ? tokens[j].value : '',
        description: tokens[j] ? tokens[j].description : null,
        args: [],
        type: null
    };
    j++;
    if (tokens[j] && tokens[j].value === '(') {
        j++;
        while (j < tokens.length && tokens[j].value !== ')') {
            if (tokens[j].value === ',') {
                j++;
                continue;
            }
            const arg = {
                name: tokens[j].value,
                description: tokens[j].description,
                type: null,
                hasDefault: false,
                default: undefined
            };
            j++;
            if (tokens[j] && tokens[j].value === ':') {
                j++;
                const type = readType(tokens, j);
                arg.type = type.text;
                j = type.end;
            }
            if (tokens[j] && tokens[j].value === '=') {
                j++;
                arg.hasDefault = true;
                arg.default = tokens[j] ? tokens[j].value : undefined;
                while (j < tokens.length && tokens[j].value !== ',' && tokens[j].value !== ')')
                    j++;
            }
            field.args.push(arg);
        }
        j++;
    }
    if (tokens[j] && tokens[j].value === ':') {
        j++;
        const type = readType(tokens, j);
        field.type = type.text;
        j = type.end;
    }
    def.fields.push(field);
    return j;
}

/**
 * Reads a type expression starting at `j` (e.g. `[ NopAuthUser_Input! ]` or
 * `String!`) and returns its source text plus the index after it.
 */
function readType(tokens, j) {
    let text = '';
    let depth = 0;
    let end = j;
    while (end < tokens.length) {
        const token = tokens[end];
        const v = token.value;
        if (v === '[') {
            depth++;
            text += v;
        } else if (v === ']') {
            depth--;
            text += v;
        } else if (v === '!') {
            text += '!';
        } else if (NAME_RE.test(v) || v === '.') {
            text += v;
            if (token.gluedBang) {
                // non-null marker was glued into the name token during tokenize
                text += '!';
                end++;
                if (depth === 0)
                    break;
                continue;
            }
        } else {
            break;
        }
        end++;
        if (depth === 0) {
            // continue only when the very next token is a bang (e.g. [X]!)
            if (tokens[end] && tokens[end].value === '!')
                continue;
            break;
        }
    }
    return {text: text || 'Any', end};
}

function parseUnion(tokens, i, schema) {
    const name = tokens[i + 1] ? tokens[i + 1].value : null;
    const def = {kind: 'union', name, description: null, fields: [], values: [], memberTypes: [], interfaces: []};
    let j = i + 2;
    while (j < tokens.length && tokens[j].value !== '=' && tokens[j].value !== '{')
        j++;
    if (tokens[j] && tokens[j].value === '=') {
        j++;
        while (j < tokens.length && tokens[j].value !== '}') {
            if (tokens[j].value !== '|')
                def.memberTypes.push(tokens[j].value);
            j++;
        }
    }
    if (name)
        schema.types.set(name, def);
    return j;
}

function skipBalanced(tokens, i) {
    // skip until end of directive definition (conservatively: to EOF or closing brace run)
    while (i < tokens.length && tokens[i].value !== '}')
        i++;
    return i + 1;
}
