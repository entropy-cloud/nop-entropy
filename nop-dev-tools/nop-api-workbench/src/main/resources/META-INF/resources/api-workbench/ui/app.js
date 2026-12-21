/**
 * Workbench shell: connection bar, GraphQL/REST workbench tabs, docs & history
 * sidebars. Bootstraps the state core and wires the panels together.
 */

import {h, clear} from './components.js';
import {createDocsPanel} from './docs.js';
import {createGraphQLWorkbench} from './graphql-workbench.js';
import {createRestWorkbench} from './rest-workbench.js';
import {openConnectionDialog} from './connection-dialog.js';
import {openEnvDialog} from './env-dialog.js';
import {ConnectionStore, HistoryStore} from '../core/connections.js';
import {EnvStore} from '../core/env.js';
import {parseSdl} from '../core/sdl.js';

const NAMESPACE = 'nop-api-workbench';

const connections = new ConnectionStore(NAMESPACE);
const history = new HistoryStore(NAMESPACE);
const envs = new EnvStore(NAMESPACE);
let introspectionOk = false;

let schema = parseSdl(null);
let sdlSource = null;
let localBizTree = null;

async function loadSchema(connection) {
    if (!connection) {
        schema = parseSdl(null);
        return;
    }
    if (sdlSource && connection.remote === false)
        return;
    const base = (connection.url || '').replace(/\/+$/, '');
    const url = connection.remote
            ? '/r/ApiWorkbench__proxy'
            : base + '/r/ApiWorkbench__schema';
    introspectionOk = false;
    try {
        let text;
        if (connection.remote) {
            const response = await fetch('/r/ApiWorkbench__proxy', {
                method: 'POST',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({
                    target: base + '/r/ApiWorkbench__schema',
                    method: 'GET',
                    headers: connection.token ? {'x-access-token': [connection.token]} : {}
                })
            });
            const envelope = await response.json();
            text = envelope.body ? JSON.parse(envelope.body).sdl : null;
        } else {
            const headers = {'Accept': 'application/json'};
            if (connection.token)
                headers['x-access-token'] = connection.token;
            const response = await fetch(url, {headers});
            const payload = await response.json();
            text = payload && payload.sdl;
        }
        schema = parseSdl(text || null);
        sdlSource = text || null;
        introspectionOk = Boolean(text);
    } catch (e) {
        // introspection is optional: the workbench degrades to manual mode (R-2a)
        schema = parseSdl(null);
        sdlSource = null;
    }
}

function currentConnection() {
    return connections.current();
}

function currentEnv() {
    return envs;
}

function bizTreeProvider() {
    return localBizTree;
}

async function loadBizTree(connection) {
    if (!connection || connection.remote) {
        localBizTree = null;
        return;
    }
    try {
        const base = (connection.url || '').replace(/\/+$/, '');
        const headers = {'Accept': 'application/json'};
        if (connection.token)
            headers['x-access-token'] = connection.token;
        const response = await fetch(base + '/r/ApiWorkbench__bizTree', {headers});
        const payload = await response.json();
        localBizTree = Array.isArray(payload) ? payload : null;
    } catch (e) {
        localBizTree = null;
    }
}

function renderConnectionBar(host) {
    clear(host);
    const list = connections.list();
    const select = h('select', {class: 'aw-select'},
            list.map(c => h('option', {
                value: c.id,
                selected: c.id === connections.state.currentId
            }, `${c.name}${c.remote ? ' ↗' : ''} · ${c.url}`))
    );
    select.addEventListener('change', async () => {
        connections.select(select.value);
        await refreshConnection();
        rerender();
    });

    const envSelect = h('select', {class: 'aw-select aw-select--env', title: 'Environment'},
            h('option', {value: ''}, '(no environment)'),
            Object.keys(envs.state.envs).map(name => h('option', {
                value: name,
                selected: envs.state.current === name
            }, name))
    );
    envSelect.addEventListener('change', () => {
        if (envSelect.value)
            envs.select(envSelect.value);
        rerender();
    });

    const envManageBtn = h('button', {
        class: 'aw-btn',
        title: 'Manage environments',
        onclick: () => {
            openEnvDialog({envStore: envs, onChange: () => rerender()});
        }
    }, '⚙');

    const badge = introspectionOk
            ? h('span', {class: 'aw-badge aw-badge--ok', title: 'Schema introspection available'}, 'introspection ✓')
            : h('span', {class: 'aw-badge aw-badge--warn',
                title: 'Introspection unavailable: GraphQL works via manual query; REST uses manual JSON mode (R-2a/R-2b)'},
            'manual mode');

    host.append(
            h('span', {class: 'aw-brand'}, 'API Workbench'),
            select,
            h('button', {
                class: 'aw-btn',
                title: 'Edit current connection',
                onclick: () => {
                    const connection = currentConnection();
                    if (!connection)
                        return;
                    openConnectionDialog({connection, onSave: async updated => {
                        connections.update(connection.id, updated);
                        await refreshConnection();
                        rerender();
                    }});
                }
            }, '✎'),
            h('button', {
                class: 'aw-btn',
                onclick: () => {
                    openConnectionDialog({connection: null, onSave: async created => {
                        connections.add({...created, workbenchToken: ''});
                        await refreshConnection();
                        rerender();
                    }});
                }
            }, '+ Connection'),
            envSelect,
            envManageBtn,
            badge,
            h('button', {
                class: 'aw-btn',
                onclick: async () => {
                    const connection = currentConnection();
                    if (!connection)
                        return;
                    const username = prompt('Username:');
                    if (!username)
                        return;
                    const password = prompt('Password:');
                    if (!password)
                        return;
                    await remoteLogin(connection, username, password);
                }
            }, '⎋ Login'),
            h('button', {
                class: 'aw-btn',
                onclick: async () => {
                    const connection = currentConnection();
                    if (!connection || !connection.remote)
                        return;
                    const hostName = prompt('Host to trust:', new URL(connection.url).host);
                    if (!hostName)
                        return;
                    try {
                        await callWorkbench('trustHost', {host: hostName});
                        alert('Trusted: ' + hostName + ' (memory-only until restart)');
                    } catch (e) {
                        alert('Trust failed: ' + e.message);
                    }
                }
            }, '✋ Trust host')
    );
}

async function refreshConnection() {
    introspectionOk = false;
    await loadSchema(currentConnection());
    await loadBizTree(currentConnection());
}

async function callWorkbench(operation, args) {
    const connection = currentConnection();
    const headers = {'Content-Type': 'application/json'};
    if (connection && connection.workbenchToken)
        headers['x-access-token'] = connection.workbenchToken;
    const response = await fetch(`/r/ApiWorkbench__${operation}`, {
        method: operation === 'trustedHosts' ? 'GET' : 'POST',
        headers,
        body: operation === 'trustedHosts' ? undefined : JSON.stringify(args)
    });
    if (!response.ok)
        throw new Error('HTTP ' + response.status);
    return response.json();
}

async function remoteLogin(connection, username, password) {
    const target = (connection.url || '').replace(/\/+$/, '');
    const headers = {'Content-Type': 'application/json'};
    if (connection.workbenchToken)
        headers['x-access-token'] = connection.workbenchToken;
    const response = await fetch('/r/ApiWorkbench__remoteLogin', {
        method: 'POST',
        headers,
        body: JSON.stringify({target, username, password})
    });
    const payload = await response.json();
    try {
        const body = typeof payload.body === 'string' ? JSON.parse(payload.body) : payload.body;
        const token = body && body.data && (body.data.access_token || body.data.accessToken);
        if (token) {
            connections.update(connection.id, {token});
            alert('Login ok; token saved in browser storage.');
        } else {
            alert('Login response: ' + JSON.stringify(body).slice(0, 300));
        }
    } catch (e) {
        alert('Login response (raw): ' + String(payload.body).slice(0, 300));
    }
}

function renderHistory(host) {
    clear(host);
    const connection = currentConnection();
    if (!connection) {
        host.append(h('div', {class: 'aw-meta'}, 'No connection selected.'));
        return;
    }
    const entries = history.forConnection(connection.id).slice(0, 30);
    if (entries.length === 0) {
        host.append(h('div', {class: 'aw-meta'}, 'No history yet.'));
        return;
    }
    host.append(h('div', {class: 'aw-history'},
            ...entries.map(entry => h('div', {
                class: 'aw-history__item',
                onclick: () => replayHistory(entry)
            }, h('div', {class: 'aw-history__label'}, entry.label || '(untitled)'),
                    h('div', {class: 'aw-history__meta'}, `${entry.kind} · HTTP ${entry.status ?? '—'} · ${entry.elapsed ?? '?'}ms`)))
    ));
}

function replayHistory(entry) {
    if (entry.kind !== 'graphql')
        return;
    const queryEditor = document.querySelector('.aw-gql .aw-editor');
    if (queryEditor) {
        queryEditor.value = entry.query || '';
        const variablesEditors = document.querySelectorAll('.aw-editor--small');
        if (variablesEditors[0])
            variablesEditors[0].value = entry.variables || '';
    }
}

async function main() {
    const appRoot = document.getElementById('aw-root');
    if (!appRoot)
        return;

    const connectionBar = h('div', {class: 'aw-connection-bar'});
    const workbenchHost = h('div', {class: 'aw-workbench-host'});
    const docsHost = h('div', {class: 'aw-side aw-side--left'});
    const historyList = h('div', {class: 'aw-side__list'});
    const historyHost = h('div', {class: 'aw-side aw-side--right'},
            h('div', {class: 'aw-side__title'}, 'History'),
            historyList);

    const docsPanel = createDocsPanel(() => schema);
    docsHost.append(h('div', {class: 'aw-side__title'}, 'Schema Docs'), docsPanel);

    const workbenches = {
        graphql: createGraphQLWorkbench({
            getConnection: currentConnection,
            getEnv: currentEnv,
            schemaProvider: () => schema,
            history
        }),
        rest: createRestWorkbench({
            getConnection: currentConnection,
            getEnv: currentEnv,
            schemaProvider: () => schema,
            bizTreeProvider,
            history
        })
    };
    let activeWorkbench = 'graphql';

    function rerender() {
        renderConnectionBar(connectionBar);
        clear(workbenchHost);
        workbenchHost.append(workbenches[activeWorkbench]);
        renderHistory(historyList);
        for (const tab of tabs.querySelectorAll('.aw-tab'))
            tab.classList.toggle('aw-tab--active', tab.dataset.workbench === activeWorkbench);
    }

    const tabs = h('div', {class: 'aw-tabs'},
            h('button', {class: 'aw-tab aw-tab--active', dataset: {workbench: 'graphql'}, onclick: () => {
                activeWorkbench = 'graphql';
                rerender();
            }}, 'GraphQL'),
            h('button', {class: 'aw-tab', dataset: {workbench: 'rest'}, onclick: () => {
                activeWorkbench = 'rest';
                rerender();
            }}, 'REST')
    );

    appRoot.append(
            h('header', {class: 'aw-header'}, connectionBar, tabs),
            h('main', {class: 'aw-layout'},
                    docsHost,
                    workbenchHost,
                    historyHost
            )
    );

    await refreshConnection();
    rerender();
}

if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', main);
} else {
    main();
}
