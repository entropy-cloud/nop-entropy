/**
 * REST workbench backed by the official Swagger UI bundle (vendor/,
 * Apache-2.0). Spec generation from the biz tree (local endpoint or remote
 * SDL), with proxy interception for remote connections (design D-05) and the
 * R-2b manual JSON mode fallback when no introspection is available.
 */

import {h, clear} from './components.js';
import {buildOpenApi, buildProxyInterceptors} from '../core/openapi.js';

export function createRestWorkbench({getConnection, getEnv, schemaProvider, bizTreeProvider}) {
    const mount = h('div', {class: 'aw-swagger-mount', id: 'aw-swagger-mount'});
    const statusLine = h('div', {class: 'aw-status'});
    const manualHost = h('div', {class: 'aw-rest__manual', hidden: true});

    function sources() {
        const local = bizTreeProvider();
        if (local && local.length > 0)
            return {tree: local, origin: 'local'};
        const schema = schemaProvider();
        if (schema && Object.keys(schema.types || {}).length > 0)
            return {tree: schema.bizTree(), origin: 'remote'};
        return {tree: null, origin: null};
    }

    function mountSwagger() {
        if (typeof window === 'undefined' || !window.SwaggerUIBundle) {
            degrade('Swagger UI vendor bundle missing: expected /api-workbench/vendor/swagger-ui-bundle.js.');
            return;
        }
        const {tree, origin} = sources();
        if (!tree || tree.length === 0) {
            degrade('No operation tree available (remote requires admin). Manual JSON mode still works below.');
            renderManual();
            return;
        }
        const connection = getConnection();
        const baseUrl = envBase(connection);
        const spec = buildOpenApi(tree, {
            title: 'Nop Platform REST API',
            baseUrl: baseUrl + '/'
        });
        statusLine.textContent = `spec source: ${origin === 'local' ? 'bizTree endpoint' : 'remote SDL'} · ${Object.keys(spec.paths).length} operations`;

        let interceptors;
        if (connection && connection.remote) {
            interceptors = buildProxyInterceptors({
                proxyPath: '/r/ApiWorkbench__proxy',
                remoteToken: connection.token,
                workbenchToken: connection.workbenchToken,
                targetBase: baseUrl
            });
        } else {
            const token = connection ? connection.token : null;
            interceptors = {
                requestInterceptor(req) {
                    if (token)
                        req.headers = {...(req.headers || {}), 'x-access-token': token};
                    return req;
                },
                responseInterceptor: res => res
            };
        }

        window.SwaggerUIBundle({
            dom_id: '#aw-swagger-mount',
            spec,
            dom_node: undefined,
            requestInterceptor: interceptors.requestInterceptor,
            responseInterceptor: interceptors.responseInterceptor,
            withCredentials: false
        });
    }

    function envBase(connection) {
        if (!connection)
            return '';
        const env = getEnv();
        return env.interpolate((connection.url || '').replace(/\/+$/, ''));
    }

    function degrade(message) {
        statusLine.textContent = message;
        clear(mount);
        mount.append(h('div', {class: 'aw-meta aw-pad'}, message));
    }

    /** R-2b fallback: raw JSON call without introspection. */
    function renderManual() {
        // idempotent: degrade path and the bottom call may both invoke this
        clear(manualHost);
        const pathInput = h('input', {class: 'aw-input', placeholder: 'Demo__echo 或 NopAuthUser__get'});
        const bodyInput = h('textarea', {class: 'aw-editor aw-editor--small',
            spellcheck: 'false', placeholder: '{"args": {"id": "1"}}'});
        const out = h('pre', {class: 'aw-pre'});
        const btn = h('button', {class: 'aw-btn aw-btn--primary', onclick: async () => {
            const connection = getConnection();
            if (!connection) {
                statusLine.textContent = 'Select a connection first.';
                return;
            }
            const base = envBase(connection);
            const url = `${base}/r/${pathInput.value}`;
            try {
                const headers = {'Content-Type': 'application/json'};
                if (connection.token)
                    headers['x-access-token'] = connection.token;
                const response = await fetch(url, {method: 'POST', headers, body: bodyInput.value || '{}'});
                out.textContent = `HTTP ${response.status}\n\n${await response.text()}`;
            } catch (e) {
                out.textContent = String(e);
            }
        }}, 'Execute (manual)');
        manualHost.append(h('div', {class: 'aw-docs__subtitle'}, 'Manual mode (R-2b)'),
                pathInput, bodyInput, btn, out);
    }

    const panel = h('div', {class: 'aw-rest'},
            h('div', {class: 'aw-pane__head'},
                    h('span', {class: 'aw-pane__title'}, 'Swagger UI'),
                    h('button', {
                        class: 'aw-btn',
                        onclick: () => {
                            manualHost.hidden = !manualHost.hidden;
                        }
                    }, 'Manual JSON mode'),
                    h('span', {class: 'aw-status'}, statusLine)),
            mount,
            manualHost);

    mountSwagger();
    renderManual();
    return panel;
}
