/**
 * GraphQL workbench: query / variables / headers panes, completion, execute,
 * result tree and error display (P0-1, P0-3, P0-4). All rendering is text-only.
 */

import {h, clear, prettyJson} from './components.js';
import {executeGraphql} from '../core/transport.js';
import {suggestCompletions, autoExpandSelection} from '../core/completion.js';

export function createGraphQLWorkbench({getConnection, getEnv, schemaProvider, history, onError}) {
    const queryEditor = h('textarea', {
        class: 'aw-editor',
        spellcheck: 'false',
        placeholder: 'query { … }',
        oninput: () => refreshCompletions(),
        onkeydown: onEditorKeydown
    });
    const variablesEditor = h('textarea', {
        class: 'aw-editor aw-editor--small',
        spellcheck: 'false',
        placeholder: '{ "id": "1" }'
    });
    const headersEditor = h('textarea', {
        class: 'aw-editor aw-editor--small',
        spellcheck: 'false',
        placeholder: '{ "X-Custom": "value" }'
    });
    const suggestionList = h('div', {class: 'aw-completions', hidden: true});
    const resultHost = h('div', {class: 'aw-result'});
    const statusLine = h('div', {class: 'aw-status'});

    function onEditorKeydown(e) {
        if (e.key === 'Tab' && !suggestionList.hidden) {
            e.preventDefault();
            applyFirstSuggestion();
            return;
        }
        if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
            e.preventDefault();
            execute();
        }
    }

    function refreshCompletions() {
        const cursor = queryEditor.selectionStart;
        const suggestions = suggestCompletions(schemaProvider(), queryEditor.value, cursor);
        clear(suggestionList);
        if (suggestions.length === 0) {
            suggestionList.hidden = true;
            return;
        }
        suggestionList.hidden = false;
        for (const suggestion of suggestions.slice(0, 12)) {
            suggestionList.append(h('div', {
                class: 'aw-completions__item',
                onclick: () => applySuggestion(suggestion)
            }, suggestion.label, h('span', {class: 'aw-completions__detail'}, suggestion.detail)));
        }
    }

    function applyFirstSuggestion() {
        const first = suggestionList.querySelector('.aw-completions__item');
        if (first)
            first.click();
    }

    function applySuggestion(suggestion) {
        const cursor = queryEditor.selectionStart;
        const value = queryEditor.value;
        let start = cursor;
        while (start > 0 && /[_A-Za-z0-9]/.test(value[start - 1]))
            start--;
        queryEditor.value = value.slice(0, start) + suggestion.label + value.slice(cursor);
        queryEditor.selectionStart = queryEditor.selectionEnd = start + suggestion.label.length;
        suggestionList.hidden = true;
        queryEditor.focus();
    }

    /** Minimal pretty printer: one field per line with brace indentation (P0-4). */
    function prettify() {
        const text = queryEditor.value
                .replace(/\s+/g, ' ')
                .replace(/\s*([{}()])\s*/g, '$1');
        let out = '';
        let indent = 0;
        for (const ch of text) {
            if (ch === '{' || ch === '(') {
                out += ' ' + ch + '\n' + '  '.repeat(++indent);
            } else if (ch === '}' || ch === ')') {
                out += '\n' + '  '.repeat(--indent) + ch;
            } else if (ch === ',') {
                out += ',\n' + '  '.repeat(indent);
            } else {
                out += ch;
            }
        }
        queryEditor.value = out.replace(/\n\s*\n/g, '\n');
    }

    /** Expands the non-scalar field at the cursor into a selection set (P0-3). */
    function expandAtCursor() {
        const schema = schemaProvider();
        if (!schema)
            return;
        const cursor = queryEditor.selectionEnd;
        const before = queryEditor.value.slice(0, cursor);
        const nameMatch = /[_A-Za-z][_A-Za-z0-9]*$/.exec(before);
        if (!nameMatch)
            return;
        const fieldName = nameMatch[0];
        const operation = /(^|\n)\s*(mutation)\b/.test(before) ? 'mutation' : 'query';
        const expanded = autoExpandSelection(schema, operation, fieldName);
        if (!expanded)
            return;
        const after = queryEditor.value.slice(cursor);
        queryEditor.value = before.slice(0, before.length - fieldName.length) + expanded + after;
    }

    async function execute() {
        const connection = getConnection();
        if (!connection) {
            statusLine.textContent = 'Select or create a connection first.';
            return;
        }
        let variables = {};
        const variablesText = variablesEditor.value.trim();
        if (variablesText) {
            try {
                variables = JSON.parse(variablesText);
            } catch (e) {
                statusLine.textContent = 'Variables are not valid JSON: ' + e.message;
                return;
            }
        }
        statusLine.textContent = 'Executing…';
        clear(resultHost);
        const startedAt = Date.now();
        try {
            const result = await executeGraphql(connection, {
                query: queryEditor.value,
                variables,
                env: getEnv()
            });
            const elapsed = Date.now() - startedAt;
            statusLine.textContent = `HTTP ${result.status} · ${elapsed}ms`;
            resultHost.append(renderResult(result));
            if (history && connection.id)
                history.push(connection.id, {
                    kind: 'graphql',
                    label: firstLine(queryEditor.value),
                    query: queryEditor.value,
                    variables: variablesText,
                    status: result.status,
                    elapsed
                });
        } catch (e) {
            statusLine.textContent = 'Request failed';
            resultHost.append(h('div', {class: 'aw-error'}, String(e.message || e)));
            if (onError)
                onError(e);
        }
    }

    return h('div', {class: 'aw-gql'},
            h('div', {class: 'aw-gql__main'},
                    h('div', {class: 'aw-gql__editors'},
                            h('div', {class: 'aw-pane'},
                                    h('div', {class: 'aw-pane__head'},
                                            h('span', {class: 'aw-pane__title'}, 'Query'),
                                            h('button', {class: 'aw-btn', onclick: prettify, title: 'Prettify'}, '✨'),
                                            h('button', {class: 'aw-btn', onclick: expandAtCursor, title: 'Auto-expand non-scalar field at cursor (P0-3)'}, '⊕'),
                                            h('button', {class: 'aw-btn aw-btn--primary', onclick: execute}, 'Execute ▶')
                                    ),
                                    queryEditor,
                                    suggestionList
                            ),
                            h('div', {class: 'aw-pane'},
                                    h('div', {class: 'aw-pane__head'}, h('span', {class: 'aw-pane__title'}, 'Variables')),
                                    variablesEditor
                            ),
                            h('div', {class: 'aw-pane'},
                                    h('div', {class: 'aw-pane__head'}, h('span', {class: 'aw-pane__title'}, 'Headers')),
                                    headersEditor
                            )
                    ),
                    h('div', {class: 'aw-gql__result'},
                            h('div', {class: 'aw-pane__head'},
                                    h('span', {class: 'aw-pane__title'}, 'Response'),
                                    h('span', {class: 'aw-status'}, statusLine)
                            ),
                            resultHost
                    )
            )
    );

    function renderResult(result) {
        const container = h('div', {class: 'aw-result__body'});
        const data = result.data;
        if (data && data.errors) {
            container.append(h('div', {class: 'aw-error'},
                    ...data.errors.map(err => h('div', {class: 'aw-error__item'},
                            err.message || JSON.stringify(err)))));
        }
        if (data && data.data !== undefined) {
            container.append(h('pre', {class: 'aw-pre'}, prettyJson(data.data)));
        } else if (!data || data.errors === undefined) {
            container.append(h('pre', {class: 'aw-pre'}, prettyJson(data)));
        }
        return container;
    }
}

function firstLine(text) {
    const line = (text || '').split('\n').find(l => l.trim().length > 0);
    return (line || '').trim().slice(0, 80);
}
