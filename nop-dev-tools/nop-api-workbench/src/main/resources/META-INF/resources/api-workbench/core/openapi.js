/**
 * OpenAPI 3 document generation from the workbench biz tree (Swagger UI mount,
 * design 03-frontend-architecture): paths follow the platform REST convention
 * `POST /r/{operationId}` with a loose args schema. Pure functions, DOM-free.
 */

/**
 * Builds an OpenAPI 3 document from a biz tree
 * (`[{bizObj, methods:[{name, operationId, opType, args, description}]}]`).
 * Each operation becomes `POST /r/{operationId}` with
 * `application/json` body `{args: {...}}` (loose object schema — the platform
 * accepts arbitrary JSON args; per-arg validation is a P2 successor).
 */
export function buildOpenApi(tree, {title = 'Nop Platform API', baseUrl = '/'} = {}) {
    const paths = {};
    for (const group of tree || []) {
        for (const method of group.methods || []) {
            const path = `/r/${method.operationId}`;
            const properties = {};
            const required = [];
            for (const arg of method.args || []) {
                properties[arg.name] = schemaForType(arg.type, arg.description);
                if ((arg.type || '').endsWith('!'))
                    required.push(arg.name);
            }
            const bodySchema = {
                type: 'object',
                properties: {args: {type: 'object', properties, required}}
            };
            paths[path] = {
                post: {
                    operationId: method.operationId,
                    summary: `${group.bizObj}__${method.name}`,
                    description: method.description || '',
                    tags: [group.bizObj],
                    requestBody: {
                        required: true,
                        content: {'application/json': {schema: bodySchema}}
                    },
                    responses: {
                        '200': {
                            description: 'operation result',
                            content: {'application/json': {}}
                        }
                    }
                }
            };
        }
    }
    return {
        openapi: '3.0.3',
        info: {title, version: '1.0'},
        servers: [{url: baseUrl}],
        paths
    };
}

function schemaForType(typeText, description) {
    const base = (typeText || '').replace(/[[\]!]/g, '').trim();
    const schema = {};
    if (description)
        schema.description = description;
    if (['Int', 'Long', 'Short', 'Byte', 'Float', 'Double', 'BigDecimal', 'BigInteger'].includes(base))
        schema.type = 'number';
    else if (base === 'Boolean')
        schema.type = 'boolean';
    else if (['Map', 'Any', 'Object'].includes(base))
        schema.type = 'object';
    else if (base === 'String' || base === 'ID')
        schema.type = 'string';
    else
        schema.type = 'object'; // domain/input types: loose object
    if ((typeText || '').startsWith('['))
        return {type: 'array', items: schema};
    return schema;
}

/**
 * Builds Swagger UI interceptor pair that routes every request through the
 * workbench proxy (`POST /r/ApiWorkbench__proxy`, envelope format), so remote
 * targets work same-origin without CORS (design D-05).
 *
 * requestInterceptor: wraps {target, method, headers, body} envelope.
 * responseInterceptor: unwraps {status, headers, body} back into a Response.
 */
export function buildProxyInterceptors({proxyPath, remoteToken, workbenchToken, targetBase}) {
    return {
        requestInterceptor(req) {
            const original = req.url;
            const headers = {...(req.headers || {})};
            if (remoteToken)
                headers['x-access-token'] = remoteToken;
            const body = req.body;
            req.url = proxyPath;
            req.method = 'POST';
            req.headers = {'Content-Type': 'application/json'};
            if (workbenchToken)
                req.headers['x-access-token'] = workbenchToken;
            req.__awOriginalUrl = original;
            req.__awTargetHeaders = headers;
            req.__awBody = body;
            req.body = JSON.stringify({
                target: original,
                method: req.__awOriginalMethod || 'POST',
                headers: Object.fromEntries(Object.entries(headers).map(([k, v]) => [k, [v]])),
                body: body == null ? [] : Array.from(new TextEncoder().encode(
                        typeof body === 'string' ? body : JSON.stringify(body)))
            });
            return req;
        },
        async responseInterceptor(response) {
            try {
                const text = await response.text();
                const envelope = JSON.parse(text);
                if (envelope.status == null)
                    return response; // not a proxy envelope (e.g. error page)
                const headers = {};
                Object.entries(envelope.headers || {}).forEach(([k, v]) => {
                    headers[k] = Array.isArray(v) ? v[0] : v;
                });
                headers['x-remote-status'] = String(envelope.status);
                return new Response(envelope.body == null ? '' : String(envelope.body), {
                    status: 200, // transport-level status; real remote status surfaced via x-remote-status
                    headers
                });
            } catch (e) {
                return response;
            }
        }
    };
}
