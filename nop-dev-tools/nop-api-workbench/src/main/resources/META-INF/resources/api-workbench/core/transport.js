/**
 * Request execution abstraction (design 03-frontend-architecture):
 * - LocalTransport talks to the hosting application same-origin (cookie auth).
 * - ProxyTransport routes remote connections through
 *   POST /r/ApiWorkbench__proxy, injecting the connection token as
 *   x-access-token (design D-05); the server never persists credentials.
 *
 * fetchImpl is injectable for tests (default: global fetch).
 */

const PROXY_ENDPOINT = '/r/ApiWorkbench__proxy';

function defaultFetch(url, init) {
    if (typeof fetch === 'undefined')
        throw new Error('fetch is unavailable in this runtime');
    return fetch(url, init);
}

/** Sends a GraphQL-over-HTTP request to the connection's /graphql endpoint. */
export async function executeGraphql(connection, options, fetchImpl = defaultFetch) {
    const url = resolveUrl(connection, '/graphql', options.env);
    const headers = {'Content-Type': 'application/json', ...(connection.headers || {})};
    const payload = {
        query: options.query,
        variables: options.variables || {},
        operationName: options.operationName || undefined
    };
    return sendWithAuth(connection, url, headers, payload, fetchImpl);
}

/** Sends a REST request to `{connection.url}/r/{operationId}`. */
export async function executeRest(connection, options, fetchImpl = defaultFetch) {
    const operationId = options.operationId;
    const url = resolveUrl(connection, `/r/${operationId}`, options.env);
    const headers = {'Content-Type': 'application/json', ...(connection.headers || {})};
    return sendWithAuth(connection, url, headers, {args: options.args ?? {}}, fetchImpl);
}

function resolveUrl(connection, path, env) {
    const base = (connection.url || '').replace(/\/+$/, '');
    const interpolated = env ? env.interpolate(base) : base;
    return interpolated + path;
}

async function sendWithAuth(connection, url, headers, payload, fetchImpl) {
    if (connection.remote) {
        return proxyRequest(connection, url, headers, payload, fetchImpl);
    }
    if (connection.token)
        headers['x-access-token'] = connection.token;
    const response = await fetchImpl(url, {
        method: 'POST',
        headers,
        body: JSON.stringify(payload)
    });
    return normalizeResponse(response);
}

async function proxyRequest(connection, url, headers, payload, fetchImpl) {
    if (connection.token)
        headers['x-access-token'] = connection.token;
    const body = JSON.stringify({
        target: url,
        method: 'POST',
        headers: Object.fromEntries(Object.entries(headers).map(([k, v]) => [k, [v]])),
        body: stringToBytes(JSON.stringify(payload))
    });
    const proxyHeaders = {'Content-Type': 'application/json'};
    const workbenchToken = connection.workbenchToken;
    if (workbenchToken)
        proxyHeaders['x-access-token'] = workbenchToken;

    const response = await fetchImpl(PROXY_ENDPOINT, {
        method: 'POST',
        headers: proxyHeaders,
        body
    });
    const envelope = await response.json();
    if (envelope.status == null)
        throw new Error(envelope.message || 'proxy request failed');
    // The workbench endpoint returns the raw remote response body text.
    let data;
    try {
        data = JSON.parse(envelope.body);
    } catch (e) {
        data = envelope.body;
    }
    return {status: envelope.status, headers: envelope.headers || {}, data};
}

async function normalizeResponse(response) {
    const headers = {};
    if (response.headers && typeof response.headers.forEach === 'function')
        response.headers.forEach((v, k) => {
            headers[k] = v;
        });
    const text = await response.text();
    let data;
    try {
        data = JSON.parse(text);
    } catch (e) {
        data = text;
    }
    return {status: response.status, headers, data};
}

function stringToBytes(text) {
    // UTF-8 encode so multi-byte content (Chinese queries, passwords) survives
    // the JSON array transport into the Java byte[] argument.
    return Array.from(new TextEncoder().encode(text));
}
