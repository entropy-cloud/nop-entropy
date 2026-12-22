/**
 * GraphQL workbench backed by the official GraphiQL component (vendor/,
 * MIT — the same component Quarkus embeds). Our layer contributes what
 * GraphiQL cannot do by itself:
 * - the multi-connection transport (local same-origin / proxy for remote,
 *   design D-05) behind a dynamic fetcher,
 * - the workspace: connection selection, login flow, trust management.
 *
 * GraphiQL provides the P0 editor UX: schema-aware completion, documentation
 * explorer, variables/header editors, history. All rendering stays text-only
 * inside our shell; GraphiQL's own rendering is component-internal.
 */

import {h, clear} from './components.js';
import {executeGraphql} from '../core/transport.js';

export function createGraphQLWorkbench({getConnection, getEnv, history}) {
    const mount = h('div', {class: 'aw-graphiql-mount', id: 'aw-graphiql-mount'});
    const hint = h('div', {class: 'aw-meta aw-pad'});

    function degrade(message) {
        clear(mount);
        hint.textContent = message;
    }

    function mountGraphiQL() {
        if (typeof window === 'undefined' || !window.GraphiQL || !window.ReactDOM || !window.React) {
            degrade('GraphiQL vendor bundle missing: expected /api-workbench/vendor/{react,react-dom,graphiql.min.js}.');
            return;
        }
        const fetcher = async gqlParams => {
            const connection = getConnection();
            if (!connection)
                return {errors: [{message: 'Select or create a connection first (top bar).'}]};
            const result = await executeGraphql(connection, {
                query: gqlParams.query,
                variables: gqlParams.variables,
                operationName: gqlParams.operationName,
                env: getEnv()
            });
            if (history && connection.id)
                history.push(connection.id, {
                    kind: 'graphql',
                    label: firstLine(gqlParams.query),
                    query: gqlParams.query,
                    variables: JSON.stringify(gqlParams.variables || {}),
                    status: result.status,
                    elapsed: null
                });
            return result.data; // {data, errors} — GraphiQL's ExecutionResult
        };

        const root = window.ReactDOM.createRoot(mount);
        root.render(window.React.createElement(window.GraphiQL, {
            fetcher,
            defaultQuery: 'query {\n  \n}'
        }));
    }

    mountGraphiQL();

    return h('div', {class: 'aw-gql-full'},
            h('div', {class: 'aw-meta aw-pad'}, hint),
            mount);
}

function firstLine(text) {
    const line = (text || '').split('\n').find(l => l.trim().length > 0);
    return (line || '').trim().slice(0, 80);
}
