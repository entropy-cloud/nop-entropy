/**
 * REST workbench (design 02-api-contract / 03-frontend-architecture):
 * - Service tree from the local bizTree endpoint, or the remote SDL (bizTree())
 *   fetched through the proxy.
 * - Parameter form generated from arg definitions (type → control) with a JSON
 *   manual mode fallback (R-2b) when introspection is unavailable.
 * - Try-it-out loop: Execute → curl echo + response code/headers/body (P0-7).
 */

import {h, clear, prettyJson} from './components.js';
import {executeRest} from '../core/transport.js';
import {argControlType, buildArgsJson, buildCurl} from '../core/rest-args.js';

export function createRestWorkbench({getConnection, getEnv, schemaProvider, bizTreeProvider, history, onError}) {
    let selectedMethod = null;
    let manualMode = false;

    const treeHost = h('div', {class: 'aw-rest__tree'});
    const methodTitle = h('div', {class: 'aw-docs__title'}, 'Select an operation');
    const formHost = h('div', {class: 'aw-rest__form'});
    const curlHost = h('pre', {class: 'aw-pre aw-rest__curl'});
    const responseHost = h('div', {class: 'aw-result'});
    const statusLine = h('div', {class: 'aw-status'});

    const jsonModeToggle = h('button', {
        class: 'aw-btn',
        title: 'Toggle manual JSON mode (works without remote admin introspection)',
        onclick: () => {
            manualMode = !manualMode;
            jsonModeToggle.textContent = manualMode ? 'Form mode' : 'JSON mode';
            renderMethod(selectedMethod);
        }
    }, 'JSON mode');

    function availableMethods() {
        const local = bizTreeProvider();
        if (local && local.length > 0)
            return {source: 'local', tree: local};
        // remote fallback: derive from the SDL the docs panel already parsed
        const schema = schemaProvider();
        if (schema)
            return {source: 'remote', tree: schema.bizTree()};
        return {source: null, tree: []};
    }

    function renderTree() {
        clear(treeHost);
        const {source, tree} = availableMethods();
        if (!source) {
            treeHost.append(h('div', {class: 'aw-meta'},
                    'No operation tree available (remote requires admin). Manual JSON mode still works.'));
            return;
        }
        const nodes = tree.map(group => ({
            label: group.bizObj,
            children: group.methods.map(m => ({label: `${m.name} (${m.opType})`, data: m}))
        }));
        const ul = h('ul', {class: 'aw-tree', role: 'tree'});
        for (const node of nodes) {
            const li = h('li', {class: 'aw-tree__item', role: 'treeitem'},
                    h('span', {class: 'aw-tree__toggle aw-tree__toggle--leaf'}, '·'),
                    h('span', {class: 'aw-tree__label'}, node.label));
            const nested = h('ul', {class: 'aw-tree', role: 'group'});
            for (const child of node.children) {
                nested.append(h('li', {class: 'aw-tree__item', role: 'treeitem'},
                        h('span', {class: 'aw-tree__toggle aw-tree__toggle--leaf'}, '·'),
                        h('span', {
                            class: 'aw-tree__label',
                            onclick: () => renderMethod(child.data)
                        }, child.label)));
            }
            li.append(nested);
            treeHost.append(li);
        }
        treeHost.append(h('div', {class: 'aw-meta'}, `source: ${source === 'local' ? 'bizTree endpoint' : 'remote SDL'}`));
    }

    function renderMethod(method) {
        selectedMethod = method;
        clear(formHost);
        if (!method) {
            methodTitle.textContent = 'Select an operation';
            return;
        }
        methodTitle.textContent = `${method.operationId} · ${method.opType}`;
        formHost.append(h('div', {class: 'aw-docs__meta'}, method.description || ''));

        if (manualMode || !method.args || method.args.length === 0) {
            if (method.args && method.args.length === 0 && !manualMode) {
                formHost.append(h('div', {class: 'aw-meta'}, 'This operation takes no arguments.'));
            } else {
                const textarea = h('textarea', {
                    class: 'aw-editor aw-editor--small',
                    spellcheck: 'false',
                    placeholder: '{"arg1": "value"}'
                });
                textarea.dataset.role = 'json-args';
                formHost.append(h('div', {class: 'aw-docs__subtitle'}, 'Arguments (raw JSON)'),
                        textarea);
            }
            formHost.append(h('button', {class: 'aw-btn aw-btn--primary', onclick: execute}, 'Execute ▶'));
            return;
        }

        for (const arg of method.args) {
            const kind = argControlType(arg.type);
            const input = kind === 'boolean'
                    ? h('select', {class: 'aw-select'},
                            h('option', {value: ''}, '—'),
                            h('option', {value: 'true'}, 'true'),
                            h('option', {value: 'false'}, 'false'))
                    : h('input', {
                        class: 'aw-input',
                        type: kind === 'number' ? 'number' : 'text',
                        step: 'any',
                        placeholder: kind === 'json' ? '{"key": "value"}' : ''
                    });
            input.dataset.argName = arg.name;
            formHost.append(h('div', {class: 'aw-rest__arg'},
                    h('label', {class: 'aw-rest__arg-label'},
                            h('code', {class: 'aw-code-inline'}, arg.name),
                            h('span', {class: 'aw-docs__meta'}, `: ${arg.type}`),
                            arg.description ? h('span', {class: 'aw-docs__desc'}, ` — ${arg.description}`) : null),
                    input));
        }
        formHost.append(h('button', {class: 'aw-btn aw-btn--primary', onclick: execute}, 'Execute ▶'));
    }

    function collectArgs(method) {
        if (manualMode) {
            const textarea = formHost.querySelector('[data-role="json-args"]');
            if (!textarea || !textarea.value.trim())
                return {};
            return JSON.parse(textarea.value);
        }
        const values = {};
        formHost.querySelectorAll('[data-arg-name]').forEach(input => {
            values[input.dataset.argName] = input.value;
        });
        return buildArgsJson(method.args, values);
    }

    async function execute() {
        const connection = getConnection();
        if (!connection) {
            statusLine.textContent = 'Select or create a connection first.';
            return;
        }
        if (!selectedMethod) {
            statusLine.textContent = 'Select an operation in the tree.';
            return;
        }
        let args;
        try {
            args = collectArgs(selectedMethod);
        } catch (e) {
            statusLine.textContent = e.message;
            return;
        }

        const env = getEnv();
        const base = env.interpolate((connection.url || '').replace(/\/+$/, ''));
        const url = `${base}/r/${selectedMethod.operationId}`;
        const bodyText = JSON.stringify({args});
        clear(curlHost);
        curlHost.append(buildCurl(url, connection.token, bodyText));
        statusLine.textContent = 'Executing…';
        clear(responseHost);

        const startedAt = Date.now();
        try {
            const result = await executeRest(connection, {
                operationId: selectedMethod.operationId,
                args,
                env
            });
            const elapsed = Date.now() - startedAt;
            statusLine.textContent = `HTTP ${result.status} · ${elapsed}ms`;
            responseHost.append(renderResponse(result));
            if (history && connection.id)
                history.push(connection.id, {
                    kind: 'rest',
                    label: selectedMethod.operationId,
                    query: bodyText,
                    status: result.status,
                    elapsed
                });
        } catch (e) {
            statusLine.textContent = 'Request failed';
            responseHost.append(h('div', {class: 'aw-error'}, String(e.message || e)));
            if (onError)
                onError(e);
        }
    }

    function renderResponse(result) {
        const container = h('div', {class: 'aw-result__body'});
        container.append(h('div', {class: 'aw-docs__subtitle'}, 'Response headers'));
        const headers = result.headers || {};
        const headerNames = Object.keys(headers);
        if (headerNames.length === 0) {
            container.append(h('div', {class: 'aw-meta'}, '(none returned)'));
        } else {
            for (const name of headerNames)
                container.append(h('div', {class: 'aw-docs__meta'}, `${name}: ${JSON.stringify(headers[name])}`));
        }
        container.append(h('div', {class: 'aw-docs__subtitle'}, 'Response body'));
        container.append(h('pre', {class: 'aw-pre'}, prettyJson(result.data)));
        return container;
    }

    renderTree();

    return h('div', {class: 'aw-rest'},
            h('div', {class: 'aw-rest__layout'},
                    h('div', {class: 'aw-rest__left'}, treeHost),
                    h('div', {class: 'aw-rest__right'},
                            h('div', {class: 'aw-pane__head'},
                                    methodTitle,
                                    jsonModeToggle,
                                    h('span', {class: 'aw-status'}, statusLine)
                            ),
                            formHost,
                            h('div', {class: 'aw-docs__subtitle'}, 'cURL preview'),
                            curlHost,
                            h('div', {class: 'aw-pane__head'}, h('span', {class: 'aw-pane__title'}, 'Response')),
                            responseHost
                    )
            )
    );
}
