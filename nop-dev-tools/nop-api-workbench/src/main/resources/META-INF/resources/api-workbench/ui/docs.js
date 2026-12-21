/**
 * Documentation browser over the parsed SDL (P0-2): searchable type tree with
 * a detail pane rendering descriptions as text (R-6: no HTML injection).
 */

import {h, clear, renderTree} from './components.js';

export function createDocsPanel(schemaProvider) {
    const searchInput = h('input', {
        class: 'aw-input',
        type: 'search',
        placeholder: 'Search types & fields…',
        oninput: () => render(searchInput.value.trim().toLowerCase())
    });
    const treeHost = h('div', {class: 'aw-docs__tree'});
    const detailHost = h('div', {class: 'aw-docs__detail'});

    function render(filter) {
        clear(treeHost);
        const schema = schemaProvider();
        if (!schema)
            return;
        const nodes = [];
        for (const type of schema.types.values()) {
            const matchesType = !filter || type.name.toLowerCase().includes(filter);
            const children = type.fields
                    ? type.fields
                            .filter(f => !filter || matchesType || f.name.toLowerCase().includes(filter))
                            .map(f => ({
                                label: `${f.name}: ${f.type || ''}`,
                                data: {kind: 'field', type, field: f}
                            }))
                    : [];
            if (type.values && type.values.length > 0) {
                children.push(...type.values.map(v => ({
                    label: v.name,
                    data: {kind: 'value', type, value: v}
                })));
            }
            if (matchesType || children.length > 0) {
                nodes.push({
                    label: `${type.name} (${type.kind})`,
                    data: {kind: 'type', type},
                    children: filter ? children : children,
                    expanded: Boolean(filter)
                });
            }
        }
        treeHost.append(renderTree(nodes, {onSelect: showDetail}));
    }

    function showDetail(node) {
        clear(detailHost);
        if (!node || !node.data)
            return;
        const {kind, type, field, value} = node.data;
        if (kind === 'field') {
            detailHost.append(
                    h('div', {class: 'aw-docs__title'}, `${type.name}.${field.name}`),
                    field.description ? h('p', {class: 'aw-docs__desc'}, field.description) : null,
                    h('div', {class: 'aw-docs__meta'}, `returns ${field.type || 'Any'}`),
                    field.args && field.args.length > 0
                            ? h('div', {class: 'aw-docs__args'},
                            h('div', {class: 'aw-docs__subtitle'}, 'Arguments'),
                            ...field.args.map(a => h('div', {class: 'aw-docs__arg'},
                                    h('code', {class: 'aw-code-inline'}, a.name),
                                    h('span', {class: 'aw-docs__meta'}, `: ${a.type || 'Any'}`),
                                    a.description ? h('span', {class: 'aw-docs__desc'}, ` — ${a.description}`) : null)))
                            : null
            );
        } else if (kind === 'type') {
            detailHost.append(
                    h('div', {class: 'aw-docs__title'}, type.name),
                    type.description ? h('p', {class: 'aw-docs__desc'}, type.description) : null,
                    h('div', {class: 'aw-docs__meta'}, `${type.kind}${type.interfaces && type.interfaces.length ? ' implements ' + type.interfaces.join(' & ') : ''}`)
            );
        } else if (kind === 'value') {
            detailHost.append(
                    h('div', {class: 'aw-docs__title'}, `${type.name}.${value.name}`),
                    value.description ? h('p', {class: 'aw-docs__desc'}, value.description) : null
            );
        }
    }

    return h('div', {class: 'aw-docs'},
            h('div', {class: 'aw-docs__search'}, searchInput),
            treeHost,
            detailHost
    );
}
