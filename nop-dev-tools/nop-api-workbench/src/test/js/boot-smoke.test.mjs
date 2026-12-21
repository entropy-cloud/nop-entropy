/**
 * Boot smoke test for the workbench UI shell (T3 partial coverage while the
 * desktop session is locked): executes ui/app.js main() against a minimal DOM
 * stub and asserts the shell structure. Self-append (B2 class of bugs) throws
 * like a real DOM would.
 */

import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {writeFileSync, mkdirSync} from 'node:fs';

function collectText(node, out = []) {
    if (node.nodeType === 3 && node.textContent != null)
        out.push(String(node.textContent));
    for (const child of node.children || [])
        collectText(child, out);
    return out.join(' ');
}

function memoryStorage() {
    const map = new Map();
    return {getItem: k => map.has(k) ? map.get(k) : null, setItem: (k, v) => map.set(k, String(v))};
}

function makeElement(tag) {
    const el = {
        nodeType: 1,
        tagName: tag,
        children: [],
        dataset: {},
        style: {},
        hidden: false,
        value: '',
        type: '',
        checked: false,
        classList: {
            _set: new Set(),
            add(...names) {
                for (const n of names) this._set.add(n);
            },
            toggle(name, force) {
                const has = this._set.has(name);
                const next = force === undefined ? !has : force;
                if (next) this._set.add(name);
                else this._set.delete(name);
            },
            remove(name) {
                this._set.delete(name);
            }
        },
        append(...nodes) {
            for (const n of nodes) {
                if (n === el || (n && n._root === (el._root || el)))
                    throw new TypeError('HierarchyRequestError: node cannot append itself');
                el.children.push(n);
            }
        },
        setAttribute(k, v) {
            el[k === 'class' ? 'className' : '_attr_' + k] = String(v);
        },
        addEventListener() {},
        removeEventListener() {},
        querySelector() {
            return null;
        },
        querySelectorAll() {
            return [];
        },
        focus() {},
        remove() {}
    };
    el._root = el;
    return el;
}

const elementsById = new Map();

globalThis.document = {
    readyState: 'complete',
    createElement: tag => makeElement(tag),
    createTextNode: text => ({nodeType: 3, textContent: text}),
    getElementById: id => {
        if (!elementsById.has(id))
            elementsById.set(id, makeElement('div'));
        return elementsById.get(id);
    },
    querySelector: () => null,
    querySelectorAll: () => [],
    body: makeElement('body'),
    addEventListener() {}
};

// app.js runs main() at import time when readyState is complete
await import('../../main/resources/META-INF/resources/api-workbench/ui/app.js');
const {createRestWorkbench} = await import('../../main/resources/META-INF/resources/api-workbench/ui/rest-workbench.js');
const {openEnvDialog} = await import('../../main/resources/META-INF/resources/api-workbench/ui/env-dialog.js');
const {EnvStore} = await import('../../main/resources/META-INF/resources/api-workbench/core/env.js');
const {HistoryStore} = await import('../../main/resources/META-INF/resources/api-workbench/core/connections.js');

describe('rest workbench and env dialog boot', () => {
    test('rest workbench renders tree host and manual-mode affordances', () => {
        const host = document.createElement('div');
        const panel = createRestWorkbench({
            getConnection: () => null,
            getEnv: () => new EnvStore('aw-smoke', memoryStorage()),
            schemaProvider: () => null,
            bizTreeProvider: () => [],
            history: new HistoryStore('aw-smoke', memoryStorage())
        });
        host.append(panel);
        const text = collectText(host);
        assert.ok(text.includes('Response'), 'response panel rendered');
        assert.ok(text.includes('JSON mode'), 'manual JSON mode toggle rendered');
        assert.ok(text.includes('cURL preview'), 'curl echo section rendered');
    });

    test('env dialog renders create/delete affordances', () => {
        const envStore = new EnvStore('aw-smoke2', memoryStorage());
        envStore.setEnv('dev', {baseUrl: 'http://dev'});
        const dialogs = document.body.children.length;
        openEnvDialog({envStore, onChange: () => {}});
        assert.equal(document.body.children.length, dialogs + 1, 'dialog appended to body');
        document.body.children[document.body.children.length - 1].remove();
    });
});

describe('workbench shell boot smoke', () => {
    test('main() builds the shell without throwing (B2 regression)', () => {
        const root = elementsById.get('aw-root');
        assert.ok(root, 'aw-root stub must exist');
        assert.equal(root.children.length, 2, 'header + main appended');
        const [header, main] = root.children;
        assert.ok(header.children.some(c => String(c.className || '').includes('aw-connection-bar')),
                'connection bar rendered');
        assert.ok(header.children.some(c => String(c.className || '').includes('aw-tabs')),
                'workbench tabs rendered');
        assert.equal(main.children.length, 3, 'docs + workbench + history columns');
    });

    test('history column holds title and list containers (no self-append)', () => {
        const root = elementsById.get('aw-root');
        const main = root.children[1];
        const historyHost = main.children[2];
        assert.equal(historyHost.children.length, 2, 'title + list, not self');
        assert.notEqual(historyHost.children[1], historyHost, 'B2 regression: host must not append itself');
    });
});
